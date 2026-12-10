package org.bsl.carbooking.car;
import org.bsl.carbooking.car.CarDtos.*;
import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.Role;
import org.bsl.carbooking.mail.MailConfigService;
import org.bsl.carbooking.model.NotificationType;
import org.bsl.carbooking.service.NotificationService;
import org.bsl.carbooking.model.User;
import org.bsl.carbooking.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.dao.OptimisticLockingFailureException;
import java.time.LocalDateTime;
import java.time.Clock;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

@Service
public class CarBookingService {
  private final CarBookingRepository bookings;
  private final CarAuditRepository audit;
  private final VehicleRepository vehicles;
  private final DriverRepository drivers;
  private final UserRepository users;
  private final CarMailService mail;
  private final MailConfigService mailConfig;
  private final Clock clock;
  private final NotificationService notifications;
  private CarBookingWriteGate writeGate;
  private AppSocketPublisher appEvents;
  private org.bsl.carbooking.employee.EmployeeDirectoryService employeeDirectory;
  @org.springframework.beans.factory.annotation.Autowired
  void configureEmployeeDirectory(org.bsl.carbooking.employee.EmployeeDirectoryService directory){this.employeeDirectory=directory;}
  @org.springframework.beans.factory.annotation.Autowired
  void configureAppEvents(AppSocketPublisher publisher){this.appEvents=publisher;}
  private void publishApprovalChange(){if(appEvents!=null)appEvents.publish("CAR_APPROVAL_CHANGED");}
  private void publishRequestEdit(){if(appEvents!=null)appEvents.publish("CAR_REQUEST_EDITED");}
  private RecurringScheduleRepository recurringSchedules;
  @org.springframework.beans.factory.annotation.Autowired
  void configureRecurringSchedules(RecurringScheduleRepository schedules){this.recurringSchedules=schedules;}
  private boolean scheduleAllowsSharing(String id){return recurringSchedules!=null && recurringSchedules.findById(id).map(s->s.allowSharedTrip).orElse(false);}
  private void validateSharing(List<CarBooking> members){
    if(!SharedTripPolicy.sharingAllowed(members,this::scheduleAllowsSharing))throw AppException.conflict("PRIVATE_TRIP","This recurring schedule does not allow shared trips.");
  }
  private void validateSharedWindow(List<CarBooking> members,LocalDateTime pickup,LocalDateTime end){
    if(!SharedTripPolicy.preservesWindow(members,pickup,end))throw AppException.badRequest("RECURRING_TIME_LOCKED","Shared trips must keep the recurring booking departure and arrival times.");
  }
  private boolean testResetEnabled;
  private static final org.slf4j.Logger RESET_LOG=org.slf4j.LoggerFactory.getLogger(CarBookingService.class);
  @org.springframework.beans.factory.annotation.Value("${app.car-booking.test-reset-enabled:false}")
  void configureTestReset(boolean enabled){this.testResetEnabled=enabled;}
  private boolean canResetTestData(User actor){return testResetEnabled && actor!=null && actor.isEnabled() && actor.getRole()==Role.ADMIN;}
  public record TestResetResult(long bookingsDeleted,long auditEventsDeleted,long notificationsDeleted,long emailsDeleted) {}
  /** Deliberate hard reset for a dedicated test database only; never enabled by default. */
  public synchronized TestResetResult clearTestBookingData(String confirmation,User actor){
    if(!canResetTestData(actor))throw AppException.forbidden("Test reset is disabled or Admin permission is required.");
    if(!"CLEAR ALL".equals(confirmation))throw AppException.badRequest("RESET_CONFIRMATION","Type CLEAR ALL to confirm.");
    if(writeGate==null)throw AppException.conflict("RESET_UNAVAILABLE","Test reset is unavailable.");
    RESET_LOG.warn("Car booking test reset requested by user {}",actor.getId());
    TestResetResult result=write(()->writeGate.clearTestBookingData());
    if(appEvents!=null)appEvents.publish("DATA_CHANGED");
    RESET_LOG.warn("Car booking test reset completed by user {}: {}",actor.getId(),result);
    return result;
  }
  @org.springframework.beans.factory.annotation.Autowired
  void configureWriteGate(CarBookingWriteGate gate){this.writeGate=gate;}
  private <T> T write(java.util.function.Supplier<T> work){java.util.function.Supplier<T> scoped=()->CarMailService.inOperation(work);return writeGate==null?scoped.get():writeGate.execute(scoped);}
  public CarBookingService(CarBookingRepository b,CarAuditRepository a,VehicleRepository v,DriverRepository d,
                           UserRepository u,CarMailService m,Clock clock,NotificationService notifications,MailConfigService mailConfig){bookings=b;audit=a;vehicles=v;drivers=d;users=u;mail=m;this.clock=clock;this.notifications=notifications;this.mailConfig=mailConfig;}
  private static String required(String value,String field){
    if(value==null || value.isBlank())throw AppException.badRequest("REQUIRED_FIELD",field+" is required.");
    String s=value.trim();if(s.length()>500)throw AppException.badRequest("INVALID_FIELD",field+" is too long.");return s;
  }
  private static String note(String s){return s==null?"":s.trim();}
  private CarBooking get(String id){return bookings.findById(id).orElseThrow(()->AppException.notFound("Car booking not found."));}
  private boolean canManageCars(User user){return user!=null && user.isEnabled() && user.getRole()!=null && user.getRole().canManageCars();}
  private String reviewerRole(User user){return user.getRole()==Role.ADMIN?"Admin":user.getRole()==Role.CAR_MANAGER?"Car Booking Manager":"Manager";}
  private void requireCarManager(User user){if(!canManageCars(user))throw AppException.forbidden("Car Booking Manager or Admin permission required.");}
  private boolean eligibleReviewer(User user){return user!=null&&user.isEnabled()&&user.getRole()!=null&&user.getRole()!=Role.VIEWER&&user.getId()!=null;}
  private boolean designatedManager(CarBooking b,User user){
    if(!eligibleReviewer(user)||Objects.equals(b.requesterId,user.getId()))return false;
    if(note(user.getEmail()).isEmpty()||!note(user.getEmail()).equalsIgnoreCase(note(b.managerEmail)))return false;
    return (note(b.managerId).isEmpty()||Objects.equals(b.managerId,user.getId()))&&(employeeDirectory==null||employeeDirectory.canApprove(user));
  }
  /** Email links never grant an Admin override or access to an unrelated request. */
  public CarBooking emailReview(String id,User actor){
    CarBooking b=get(id);
    if(!designatedManager(b,actor))throw AppException.forbidden("Sign in with the designated approver's company account.");
    return b;
  }
  private void requireManager(CarBooking b,User user){
    if(!eligibleReviewer(user))throw AppException.forbidden("Manager permission required.");
    if(Objects.equals(b.requesterId,user.getId()))throw AppException.forbidden("You cannot review your own request.");
    if(!canManageCars(user)&&!designatedManager(b,user))throw AppException.forbidden("Only the manager named in this request may approve or reject it.");
  }
  private void ensureCanRead(CarBooking b,User user){
    if(user!=null && user.isEnabled() && (canManageCars(user) || Objects.equals(b.requesterId,user.getId()) || designatedManager(b,user)))return;
    throw AppException.forbidden("This car booking is not visible to you.");
  }
  private String reviewAuditNote(CarBooking b,User actor){
    return canManageCars(actor)&&!designatedManager(b,actor)?reviewerRole(actor)+" override; designated manager: "+note(b.managerEmail):"";
  }
  private void log(CarBooking b,User user,String action,String details){
    CarAuditEvent event=new CarAuditEvent(b.id,action,user.getId(),user.getFullName(),details);
    event.createdAt=LocalDateTime.now(clock);audit.save(event);
  }
  private CarBooking persist(CarBooking b){
    try{return bookings.save(b);}catch(OptimisticLockingFailureException e){throw AppException.conflict("STALE_BOOKING","Request was changed by another user. Refresh and try again.");}
  }
  private void status(CarBooking b,CarBookingStatus... allowed){
    if(!Arrays.asList(allowed).contains(b.status))throw AppException.conflict("INVALID_STATUS","Operation not available while status is "+b.status+".");
  }
  public record ReportingManager(String id,String email,String name) {}
  public ReportingManager reportingManager(User user){
    String id=user.getReportingManagerId();
    if(id==null||id.isBlank())throw AppException.badRequest("MANAGER_NOT_CONFIGURED","Ask Admin to configure your reporting manager in User Management.");
    User manager=users.findById(id).filter(User::isEnabled).orElseThrow(()->AppException.badRequest("MANAGER_NOT_FOUND","Reporting manager is unavailable. Contact Admin."));
    if(Objects.equals(manager.getId(),user.getId()) || (employeeDirectory!=null?!employeeDirectory.canApprove(manager):(manager.getRole()==null || !manager.getRole().canReviewCarRequests())))throw AppException.badRequest("MANAGER_ROLE_REQUIRED","Reporting manager is invalid. Contact Admin.");
    return new ReportingManager(manager.getId(),manager.getEmail(),manager.getFullName());
  }
  public record RequestPolicy(boolean managerEmailRequired) {}
  public RequestPolicy requestPolicy(User user){
    if(!user.isEnabled() || user.getRole()==Role.VIEWER)throw AppException.forbidden("Read-only or disabled users cannot create requests.");
    boolean exempt=RecipientApprovalPolicy.isExempt(user.getEmail(),mailConfig.bookingRecipients());
    return new RequestPolicy(!exempt);
  }
  private void validateFutureTimes(LocalDateTime pickup,LocalDateTime end){
    if(pickup==null || end==null || !end.isAfter(pickup))throw AppException.badRequest("INVALID_TIME","Return time must be later than pickup time.");
    if(pickup.isBefore(LocalDateTime.now(clock).minusMinutes(1)))throw AppException.badRequest("INVALID_TIME","Pickup cannot be in the past.");
  }
  private LocalDateTime initialEnd(CreateRequest req){
    if(req.returnAt()!=null)return req.returnAt();
    // Legacy clients must still supply an end. V6 requests may omit it; the one-hour
    // planning estimate is not a reservation and must be explicitly confirmed at dispatch.
    return req.roundTrip()!=null && req.pickupAt()!=null ? req.pickupAt().plusHours(1):null;
  }
  // Compare actual booking windows (the initial one-hour estimate until dispatch confirms).
  // Adjacent windows are allowed; proposed times are not reserved until accepted.
  private static final List<CarBookingStatus> PASSENGER_BUSY = List.of(
      CarBookingStatus.PENDING_APPROVAL,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,
      CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS);
  private static AppException passengerConflict(){
    return AppException.conflict("PASSENGER_TIME_CONFLICT","A passenger already has a car request overlapping the selected time, or appears more than once. Check the passenger list or choose another time.");
  }
  private void validatePassengerWindow(List<PassengerSchedulePolicy.Identity> passengers,LocalDateTime pickup,LocalDateTime end,Set<String> excluded){
    if(PassengerSchedulePolicy.hasDuplicates(passengers))throw passengerConflict();
    if(passengers.isEmpty()||pickup==null||end==null||!end.isAfter(pickup))return;
    for(CarBooking other:bookings.findByStatusInAndPickupAtLessThanAndReturnAtGreaterThanOrderByPickupAtAscIdAsc(PASSENGER_BUSY,end,pickup)){
      if(excluded.contains(other.id)||!PASSENGER_BUSY.contains(other.status)||other.pickupAt==null||other.returnAt==null)continue;
      // A waiting return with no confirmed/requested pickup is not a reservation.
      if(returnLeg(other)&&other.requestedPickupAt==null&&other.status!=CarBookingStatus.ASSIGNED&&other.status!=CarBookingStatus.IN_PROGRESS)continue;
      if(pickup.isBefore(other.returnAt)&&other.pickupAt.isBefore(end)&&PassengerSchedulePolicy.overlaps(passengers,PassengerSchedulePolicy.identities(other)))throw passengerConflict();
    }
  }
  private void validatePassengerWindows(List<CarBooking> members,LocalDateTime pickup,LocalDateTime end){
    Set<String> excluded=new HashSet<>();List<PassengerSchedulePolicy.Identity> passengers=new ArrayList<>();
    for(CarBooking m:members){excluded.add(m.id);passengers.addAll(PassengerSchedulePolicy.identities(m));}
    validatePassengerWindow(passengers,pickup,end,excluded);
  }
  private void setJourneyOptions(CarBooking b,CreateRequest req){
    if(req.preferredReturnAt()!=null && (!Boolean.TRUE.equals(req.roundTrip()) || !req.preferredReturnAt().isAfter(req.pickupAt())))
      throw AppException.badRequest("INVALID_TIME","Preferred return pickup must be later than departure.");
    b.roundTrip=req.roundTrip();b.preferredReturnAt=req.preferredReturnAt();
  }
  private static boolean returnLeg(CarBooking b){return b.parentRequestId!=null;}
  /** A request owner is independent of the people who actually travel. */
  private List<PassengerDetail> validatePassengerDetails(CreateRequest req,String requesterName,String requesterEmail,String department){
    var rows=req.passengerDetails();int count=req.passengers();
    // Old single-seat clients may omit details; preserve compatibility without overriding explicit input.
    if((rows==null||rows.isEmpty())&&count==1){
      String name=note(requesterName);if(name.isEmpty())name=required(requesterEmail,"Requester name");
      var employee=employeeDirectory==null?null:employeeDirectory.lookup(requesterEmail);
      return List.of(new PassengerDetail(name,note(department),employee!=null&&employee.active()?employee.employeeId():null,PassengerAccess.email(requesterEmail)));
    }
    if(rows==null||rows.size()!=count)throw AppException.badRequest("INVALID_PASSENGER_DETAILS","Enter the full name of every passenger.");
    List<PassengerDetail> result=new ArrayList<>();
    for(var row:rows){
      if(row==null||note(row.fullName()).isEmpty()||note(row.fullName()).length()>150||note(row.department()).length()>250||note(row.employeeId()).length()>250||!PassengerAccess.validOptionalEmail(row.email()))
        throw AppException.badRequest("INVALID_PASSENGER_DETAILS","Enter valid passenger names and optional employee ID, department and email.");
      result.add(new PassengerDetail(note(row.fullName()),note(row.department()),note(row.employeeId()),PassengerAccess.email(row.email())));
    }
    return List.copyOf(result);
  }
  private void validatePassengers(int count){if(count<1||count>100)throw AppException.badRequest("INVALID_PASSENGERS","Passengers must be between 1 and 100.");}
  // Submission only validates the address. Approval still requires an enabled reviewer.
  private String normalizeManagerEmail(String email,User requester){
    String managerEmail=required(email,"Manager email").toLowerCase(Locale.ROOT);
    int at=managerEmail.indexOf('@');
    if(at<1 || at>64 || managerEmail.length()>254 ||
       !managerEmail.matches("[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*@youngonevn\\.com"))
      throw AppException.badRequest("INVALID_EMAIL","Enter a valid manager email ending in @youngonevn.com.");
    if(managerEmail.equalsIgnoreCase(note(requester.getEmail())))throw AppException.badRequest("SELF_APPROVAL","Requester cannot approve their own request.");
    return managerEmail;
  }
  private User resolveManager(String managerEmail,User requester){
    if(managerEmail==null)return null;
    User manager=users.findByEmailIgnoreCase(managerEmail).orElse(null);
    if(manager!=null&&Objects.equals(manager.getId(),requester.getId()))throw AppException.badRequest("SELF_APPROVAL","Requester cannot approve their own request.");
    return eligibleReviewer(manager)?manager:null;
  }
  public synchronized CarBooking create(CreateRequest req,User user){
    return write(()->createInside(req,user,null,null,null));
  }
  void validateScheduleManager(String email,User owner){resolveManager(normalizeManagerEmail(email,owner),owner);}
  synchronized void createScheduledOccurrence(String scheduleId,java.time.LocalDate date,RecurringScheduleRepository schedules,CarLocationService locations){
    write(()->{
      RecurringSchedule s=schedules.findById(scheduleId).orElse(null);
      if(s==null||!RecurringSchedulePolicy.dueDates(s,LocalDateTime.now(clock)).contains(date))return null;
      String id=RecurringSchedulePolicy.occurrenceId(scheduleId,date);
      if(bookings.existsById(id))return null; // includes cancelled/deleted trips; never recreate them
      User owner;
      if(s.externalRequester){owner=new User();owner.setId(s.requesterId);owner.setFullName(s.requesterName);owner.setEmail(s.requesterEmail);}
      else owner=users.findById(s.requesterId).orElseThrow(()->AppException.notFound("Scheduled requester not found."));
      if(!s.externalRequester&&employeeDirectory!=null)employeeDirectory.mapAccountProfile(owner);
      RequestPolicy policy=s.externalRequester?new RequestPolicy(true):requestPolicy(owner);
      User approver=null;
      if(policy.managerEmailRequired()){
        String authorizedBy=s.approvedById!=null?s.approvedById:s.createdById;
        approver=users.findById(authorizedBy).orElseThrow(()->AppException.forbidden("Schedule creator unavailable. Ask a fleet manager to edit the schedule."));
        requireCarManager(approver);if(Objects.equals(approver.getId(),owner.getId()))throw AppException.forbidden("You cannot pre-approve your own schedule.");
      }
      LocalDateTime start=date.atTime(s.departureTime);
      CreateRequest req=locations.resolveRequest(new LocationBookingRequest(start,start.plusMinutes(s.durationMinutes),s.pickupLocationId,s.destinationId,s.purpose,null,s.passengers,s.roundTrip,null));
      CarBooking created=createInside(req,owner,s,id,approver);
      tryScheduledAssignmentInside(created,s);
      if(created.status==CarBookingStatus.APPROVED)mail.alertAdminsExcept(created,"READY_TO_ASSIGN","Car request - assignment needed","Please allocate a car and driver.",approver);
      return null;
    });
  }
  private CarBooking createInside(CreateRequest req,User user,RecurringSchedule schedule,String id,User approver){
    boolean exempt=(schedule==null||!schedule.externalRequester)&&!requestPolicy(user).managerEmailRequired();
    boolean preapproved=approver!=null;
    boolean ready=exempt||preapproved;
    validateFutureTimes(req.pickupAt(),initialEnd(req));
    validatePassengers(req.passengers());
    var passengerDetails=schedule==null?validatePassengerDetails(req,user.getFullName(),user.getEmail(),user.getDepartment()):null;
    validatePassengerWindow(PassengerSchedulePolicy.identities(passengerDetails,user.getId(),user.getFullName(),user.getEmail(),user.getDepartment()),req.pickupAt(),initialEnd(req),Set.of());
    String managerEmail=ready?null:normalizeManagerEmail(req.managerEmail(),user);
    if(schedule==null&&managerEmail!=null&&employeeDirectory!=null)employeeDirectory.requireManager(managerEmail,user);
    User manager=resolveManager(managerEmail,user);
    CarBooking b=new CarBooking();b.id=id;if(schedule!=null){b.recurringScheduleId=schedule.id;b.preferredVehicleId=schedule.preferredVehicleId;b.preferredDriverId=schedule.preferredDriverId;b.scheduleCreatedById=schedule.createdById;b.scheduleAutoAssignmentAttempted=false;}b.requesterId=user.getId();b.requesterName=user.getFullName();b.requesterEmail=user.getEmail();b.department=user.getDepartment();
    b.managerEmail=managerEmail;b.managerId=manager==null?null:manager.getId();b.managerApprovalExempt=exempt;setJourneyOptions(b,req);b.pickupAt=req.pickupAt();b.returnAt=initialEnd(req);b.requestedPickupAt=b.pickupAt;b.requestedReturnAt=req.returnAt();
    b.pickupLocation=required(req.pickupLocation(),"Pickup location");b.destination=required(req.destination(),"Destination");
    b.pickupLocationId=req.pickupLocationId();b.destinationId=req.destinationId();
    b.purpose=required(req.purpose(),"Purpose");b.passengers=req.passengers();b.passengerDetails=passengerDetails;
    if(ready){b.status=CarBookingStatus.APPROVED;b.approvedAt=LocalDateTime.now(clock);if(preapproved)b.approvedById=approver.getId();}
    b=persist(b);
    if(schedule!=null&&!preapproved)log(b,user,"RECURRING_CREATED","Schedule: "+schedule.id);
    if(preapproved){
      log(b,approver,"RECURRING_CREATED","Schedule: "+schedule.id+"; requester: "+user.getId());
      log(b,approver,"APPROVED","Standing schedule pre-approved by fleet manager");
      notifications.notifyUser(b.requesterId,NotificationType.CAR_APPROVED,"Car request ready for assignment","Admin Team will arrange your vehicle.","CAR_BOOKING",b.id,"/my-car-bookings");
      notifications.notifyCarManagersExcept(null,NotificationType.CAR_REQUESTED,"Car assignment needed",b.requesterName+" is awaiting car assignment.","CAR_BOOKING",b.id,"/car-assignments");
      mail.send(b,"APPROVED",b.requesterEmail,"Car request approved","Admin Team will now assign a car and driver.","/my-car-bookings");
      publishApprovalChange();return b;
    }
    if(exempt){
      log(b,user,"CREATED","Manager approval exempt: enabled Email Management recipient");
      log(b,user,"APPROVAL_EXEMPT","System exemption at submission; no manual approver");
      notifications.notifyUser(b.requesterId,NotificationType.CAR_APPROVED,"Car request ready for assignment","Manager approval is not required. Admin Team will arrange your vehicle.","CAR_BOOKING",b.id,"/my-car-bookings");
      notifications.notifyCarManagersExcept(null,NotificationType.CAR_REQUESTED,"New car request - assignment needed",b.requesterName+" submitted a request exempt from manager approval.","CAR_BOOKING",b.id,"/car-assignments");
      mail.send(b,"APPROVED",b.requesterEmail,"Car request submitted - ready for assignment","Manager approval is not required. Admin Team will now assign a car and driver.","/my-car-bookings");
      if(schedule==null)mail.alertAdminsExcept(b,"READY_TO_ASSIGN","New car request - assignment needed","Manager approval is not required. Please allocate a car and driver.",user);
      return b;
    }
    log(b,user,"CREATED","Manager: "+managerEmail);
    if(manager!=null)notifications.notifyUser(manager.getId(),NotificationType.CAR_REQUESTED,"Car request awaiting approval",b.requesterName+" requested a car to "+b.destination,"CAR_BOOKING",b.id,"/manager-approvals");
    mail.send(b,"MANAGER_REVIEW",managerEmail,"Car request awaiting your approval",b.requesterName+" submitted a car request. Sign in to approve or reject.","/manager-approvals");
    mail.send(b,"SUBMITTED",b.requesterEmail,"Car request submitted","Your request has been sent to "+managerEmail+" for review.","/my-car-bookings");
    notifications.notifyCarManagersExcept(null,NotificationType.CAR_REQUESTED,"New car request — pending approval",b.requesterName+" submitted a request; assignment is locked until Manager or Admin approval.","CAR_BOOKING",b.id,"/car-assignments");
    publishApprovalChange();return b;
  }
  private void editable(CarBooking b,Long expected){
    status(b,CarBookingStatus.PENDING_APPROVAL,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,CarBookingStatus.ASSIGNED);
    checkVersion(b,expected);
  }
  private void checkVersion(CarBooking b,Long expected){if(!Objects.equals(b.version,expected))throw AppException.conflict("STALE_BOOKING","Request was changed by another user. Refresh and try again.");}
  private void clearProposal(CarBooking b){b.pendingReason=null;b.responseDeadline=null;b.proposedPickupAt=null;b.proposedReturnAt=null;}
  private void clearAssignment(CarBooking b){b.tripId=null;b.vehicleId=null;b.driverId=null;b.assignedVehiclePlate=null;b.assignedVehicleName=null;b.assignedDriverName=null;b.assignedDriverPhone=null;b.assignedAt=null;b.assignmentNote=null;}
  private String scheduleText(CarBooking b){return b.pickupAt+" – "+b.returnAt;}
  public synchronized CarBooking edit(String id,CreateRequest req,Long version,User actor){
    return write(()->{
      CarBooking b=get(id);
      requireRequestEditor(b,actor);
      editable(b,version);
      if(b.recurringScheduleId!=null)throw AppException.conflict("RECURRING_EDIT","Use recurring schedule or dispatch controls to adjust this trip.");
      if(b.status!=CarBookingStatus.PENDING_APPROVAL)return editApproved(b,req,actor);
      if(!Objects.equals(b.requesterId,actor.getId()))throw AppException.forbidden("Only the requester can edit a request awaiting approval.");
      boolean exempt=!requestPolicy(actor).managerEmailRequired();
      validateFutureTimes(req.pickupAt(),initialEnd(req));validatePassengers(req.passengers());
      var passengerDetails=validatePassengerDetails(req,b.requesterName,b.requesterEmail,b.department);
      validatePassengerWindow(PassengerSchedulePolicy.identities(passengerDetails,b.requesterId,b.requesterName,b.requesterEmail,b.department),req.pickupAt(),initialEnd(req),Set.of(b.id));
      String managerEmail=exempt?null:normalizeManagerEmail(req.managerEmail(),actor);
      if(managerEmail!=null&&employeeDirectory!=null)employeeDirectory.requireManager(managerEmail,actor);
      User manager=resolveManager(managerEmail,actor);
      String pickup=required(req.pickupLocation(),"Pickup location"),dest=required(req.destination(),"Destination"),purpose=required(req.purpose(),"Purpose");
      String before=scheduleText(b)+"; "+b.pickupLocation+" → "+b.destination+"; pax="+b.passengers+"; purpose="+b.purpose+"; manager="+note(b.managerEmail)+"; status="+b.status;
      String oldTrip=tripKey(b),oldVehicle=b.vehicleId,oldDriver=b.driverId;
      boolean assigned=b.status==CarBookingStatus.ASSIGNED;
      List<CarBooking> remaining=List.of();
      if(assigned){
        List<CarBooking> members=tripMembers(b,activeBookings());for(CarBooking m:members)status(m,CarBookingStatus.ASSIGNED);
        remaining=members.stream().filter(m->!Objects.equals(m.id,id)).toList();
      }
      setJourneyOptions(b,req);b.pickupAt=req.pickupAt();b.returnAt=initialEnd(req);b.requestedPickupAt=b.pickupAt;b.requestedReturnAt=req.returnAt();b.pickupLocation=pickup;b.destination=dest;b.pickupLocationId=req.pickupLocationId();b.destinationId=req.destinationId();b.purpose=purpose;b.passengers=req.passengers();b.passengerDetails=passengerDetails;
      b.managerApprovalExempt=exempt;b.managerId=manager==null?null:manager.getId();b.managerEmail=managerEmail;
      b.managerNote=null;b.approvedById=null;b.approvedAt=exempt?LocalDateTime.now(clock):null;b.rejectedAt=null;clearProposal(b);clearAssignment(b);
      b.status=exempt?CarBookingStatus.APPROVED:CarBookingStatus.PENDING_APPROVAL;
      CarBooking saved=persist(b);
      String after=scheduleText(saved)+"; "+saved.pickupLocation+" → "+saved.destination+"; pax="+saved.passengers+"; purpose="+saved.purpose+"; manager="+note(saved.managerEmail)+"; status="+saved.status;
      log(saved,actor,"REQUEST_EDITED","Before: "+before+"\nAfter: "+after+(assigned?"; removed from trip "+oldTrip:""));
      if(exempt)log(saved,actor,"APPROVAL_EXEMPT","Current enabled Email Management recipient; no manual approver");
      if(manager!=null)notifications.notifyUser(manager.getId(),NotificationType.CAR_REQUESTED,"Updated car request awaiting approval",saved.requesterName+" updated a car request.","CAR_BOOKING",saved.id,"/manager-approvals");
      notifications.notifyCarManagersExcept(null,NotificationType.CAR_REQUESTED,"Car request updated",saved.requesterName+(exempt?" updated a request ready for assignment.":" updated a request that requires approval."),"CAR_BOOKING",saved.id,"/car-assignments");

      publishRequestEdit();
      return saved;
    });
  }
  private void requireRequestEditor(CarBooking b,User actor){
    if(actor==null||!actor.isEnabled()||actor.getRole()==null||actor.getRole()==Role.VIEWER)
      throw AppException.forbidden("You do not have permission to edit this request.");
    if(returnLeg(b))throw AppException.conflict("INVALID_STATUS","Return trips are arranged by the Car Booking Manager.");
    if(b.status==CarBookingStatus.PENDING_APPROVAL){
      if(Objects.equals(b.requesterId,actor.getId()))return;
    }else if(canManageCars(actor)||(eligibleReviewer(actor)&&Objects.equals(b.approvedById,actor.getId())&&(employeeDirectory==null||employeeDirectory.canApprove(actor))))return;
    throw AppException.forbidden("Only the approving manager, Admin or Car Booking Manager can edit an approved request.");
  }
  /** An authorized edit does not revoke an existing approval or request another review. */
  private CarBooking editApproved(CarBooking b,CreateRequest req,User actor){
    if(!note(req.managerEmail()).equalsIgnoreCase(note(b.managerEmail)))
      throw AppException.badRequest("APPROVED_MANAGER_LOCKED","The manager email cannot be changed after approval.");
    String pickup=required(req.pickupLocation(),"Pickup location"),dest=required(req.destination(),"Destination"),purpose=required(req.purpose(),"Purpose");
    validatePassengers(req.passengers());
    var passengerDetails=validatePassengerDetails(req,b.requesterName,b.requesterEmail,b.department);
    if(req.preferredReturnAt()!=null&&(!Boolean.TRUE.equals(req.roundTrip())||req.pickupAt()==null||!req.preferredReturnAt().isAfter(req.pickupAt())))
      throw AppException.badRequest("INVALID_TIME","Preferred return pickup must be later than departure.");
    // A form submitting the displayed pickup without a returnAt must not overwrite a confirmed duration.
    boolean timeChanged=!Objects.equals(b.pickupAt,req.pickupAt())||(req.returnAt()!=null&&!Objects.equals(b.returnAt,req.returnAt()));
    boolean routeChanged=!Objects.equals(b.pickupLocationId,req.pickupLocationId())||!Objects.equals(b.destinationId,req.destinationId())||!Objects.equals(b.pickupLocation,pickup)||!Objects.equals(b.destination,dest);
    boolean journeyChanged=!Objects.equals(Boolean.TRUE.equals(b.roundTrip),Boolean.TRUE.equals(req.roundTrip()))||!Objects.equals(b.preferredReturnAt,req.preferredReturnAt());
    boolean material=timeChanged||routeChanged||journeyChanged||req.passengers()>b.passengers;
    if(!material&&b.passengers==req.passengers()&&Objects.equals(b.purpose,purpose)&&Objects.equals(b.passengerDetails,passengerDetails))return b;
    LocalDateTime end=timeChanged?initialEnd(req):b.returnAt;
    validateFutureTimes(req.pickupAt(),end);
    validatePassengerWindow(PassengerSchedulePolicy.identities(passengerDetails,b.requesterId,b.requesterName,b.requesterEmail,b.department),req.pickupAt(),end,Set.of(b.id));
    boolean assigned=b.status==CarBookingStatus.ASSIGNED;
    Set<String> previousPassengers=PassengerAccess.recipients(b);
    if(assigned&&material){for(CarBooking m:tripMembers(b,activeBookings()))status(m,CarBookingStatus.ASSIGNED);}
    String before=scheduleText(b)+"; "+b.pickupLocation+" → "+b.destination+"; pax="+b.passengers+"; purpose="+b.purpose+"; status="+b.status;
    if(timeChanged||journeyChanged){setJourneyOptions(b,req);}
    if(timeChanged){b.pickupAt=req.pickupAt();b.returnAt=end;b.requestedPickupAt=b.pickupAt;b.requestedReturnAt=req.returnAt();}
    b.pickupLocation=pickup;b.destination=dest;b.pickupLocationId=req.pickupLocationId();b.destinationId=req.destinationId();b.purpose=purpose;b.passengers=req.passengers();b.passengerDetails=passengerDetails;
    if(material){clearProposal(b);clearAssignment(b);b.status=CarBookingStatus.APPROVED;}
    CarBooking saved=persist(b);
    log(saved,actor,"REQUEST_EDITED","Before: "+before+"; After: "+scheduleText(saved)+"; "+saved.pickupLocation+" → "+saved.destination+"; pax="+saved.passengers+"; purpose="+saved.purpose+"; status="+saved.status);
    notifications.notifyUser(saved.requesterId,NotificationType.CAR_REQUESTED,"Car request updated","Your approved car request was updated. Check the latest details.","CAR_BOOKING",saved.id,"/my-car-bookings");
    notifications.notifyCarManagersExcept(null,NotificationType.CAR_REQUESTED,"Car request updated",saved.requesterName+" has an updated approved request.","CAR_BOOKING",saved.id,"/car-assignments");
    if(assigned){
      mail.sendExcept(saved,"SCHEDULE_UPDATED",saved.requesterEmail,"Car request updated","Your trip details changed. "+(material?"The old vehicle assignment was withdrawn; dispatch will arrange a new one.":"Check the updated trip details."),"/my-car-bookings",actor);
      mail.passengerChange(saved,"Shared car request updated",material?"The previous assignment was withdrawn. Check your updated trip details.":"Your trip details changed.",actor,previousPassengers);
      if(material)mail.alertAdminsExcept(saved,"READY_TO_ASSIGN","Updated request - assignment needed","Please allocate a car and driver.",actor);
    }
    publishRequestEdit();
    return saved;
  }
  /** Fleet-only targeted reduction: preserves approval, schedule, ownership and assignments. */
  public synchronized CarBooking removePassenger(String id,RemovePassengerRequest req,User actor){
    requireCarManager(actor);
    if(req==null||req.passengerIndex()==null||req.version()==null||note(req.reason()).isEmpty()||note(req.reason()).length()>500)
      throw AppException.badRequest("INVALID_PASSENGER_REMOVAL","Passenger, current version and reason are required.");
    return write(()->{
      CarBooking b=get(id);checkVersion(b,req.version());int index=req.passengerIndex();
      var remaining=PassengerRemovalPolicy.without(b,index);
      // Validate all affected legs before saving any. Historical outbound legs are never rewritten.
      CarBooking child=!returnLeg(b)&&Boolean.TRUE.equals(b.roundTrip)?bookings.findById(returnId(b)).orElse(null):null;
      int childIndex=-1;List<PassengerDetail> childRemaining=null;
      if(child!=null&&child.adminDeletedAt==null&&!CLOSED.contains(child.status)){
        if(!Objects.equals(child.parentRequestId,b.id))throw AppException.conflict("RETURN_PASSENGER_MISMATCH","Return leg link is invalid. Review the booking before removing passengers.");
        PassengerRemovalPolicy.requireUnstarted(child);
        childIndex=PassengerRemovalPolicy.linkedIndex(b,child,index);
        childRemaining=PassengerRemovalPolicy.without(child,childIndex);
      }
      CarBooking saved=applyPassengerRemoval(b,index,remaining,req.reason(),actor);
      if(childRemaining!=null)applyPassengerRemoval(child,childIndex,childRemaining,req.reason(),actor);
      publishRequestEdit();return saved;
    });
  }
  private CarBooking applyPassengerRemoval(CarBooking b,int index,List<PassengerDetail> remaining,String reason,User actor){
    PassengerDetail removed=b.passengerDetails.get(index);int before=b.passengers;
    b.passengerDetails=remaining;b.passengers=remaining.size();
    CarBooking saved=persist(b);
    log(saved,actor,"PASSENGER_REMOVED","Passenger #"+(index+1)+": "+removed.fullName()+"; employee ID: "+note(removed.employeeId())+"; seats: "+before+" → "+saved.passengers+"; reason: "+note(reason));
    notifications.notifyUser(saved.requesterId,NotificationType.CAR_REQUESTED,"Passenger list updated","A passenger was removed by the fleet team. Check the current passenger list.","CAR_BOOKING",saved.id,"/my-car-bookings");
    mail.passengerRemoved(saved,removed,reason,actor);
    return saved;
  }
  public synchronized CarBooking reschedule(String id,RescheduleRequest req,User actor){
    return write(()->{
      requireCarManager(actor);
      CarBooking b=get(id);editable(b,req.version());validateFutureTimes(req.pickupAt(),req.returnAt());
      String reason=required(req.reason(),"Reason");
      if(returnLeg(b)&&b.waitingSince!=null&&req.pickupAt().isBefore(b.waitingSince))throw tripDayMismatch();
      List<CarBooking> members=List.of(b);Vehicle v=null;Driver d=null;
      if(b.status==CarBookingStatus.ASSIGNED){List<CarBooking> all=activeBookings();members=tripMembers(b,all);for(CarBooking m:members)status(m,CarBookingStatus.ASSIGNED);
        if(!validTripResources(b,members))throw AppException.conflict("RESOURCE_IN_USE","Trip vehicle and driver assignments are inconsistent.");
        v=vehicle(b.vehicleId);d=driver(b.driverId);validateResources(v,d);
        Set<String> excluded=new HashSet<>();members.forEach(m->excluded.add(m.id));validateSchedule(req.pickupAt(),req.returnAt(),v,d,all,excluded);
      }
      validatePassengerWindows(members,req.pickupAt(),req.returnAt());
      validateLinkedLegWindow(members,req.pickupAt(),req.returnAt());
      if(members.stream().allMatch(m->Objects.equals(m.pickupAt,req.pickupAt())&&Objects.equals(m.returnAt,req.returnAt())&&!hasProposal(m)&&m.status!=CarBookingStatus.PENDING_ASSIGNMENT))return b;
      List<CarBooking> updated=new ArrayList<>();Map<String,String> prior=new HashMap<>();
      for(CarBooking m:members){prior.put(m.id,scheduleText(m));if(m.status==CarBookingStatus.ASSIGNED)rememberRequestedSchedule(m);else {m.requestedPickupAt=req.pickupAt();m.requestedReturnAt=req.returnAt();if(returnLeg(m))m.preferredReturnAt=req.pickupAt();}
        m.pickupAt=req.pickupAt();m.returnAt=req.returnAt();clearProposal(m);if(m.status==CarBookingStatus.PENDING_ASSIGNMENT)m.status=CarBookingStatus.APPROVED;updated.add(persist(m));}
      for(CarBooking m:updated){log(m,actor,"ADMIN_RESCHEDULED","Before: "+prior.get(m.id)+"; After: "+scheduleText(m)+"; Reason: "+reason);
        notifications.notifyUser(m.requesterId,NotificationType.CAR_REQUESTED,"Car schedule updated by "+reviewerRole(actor),scheduleText(m)+". "+reason,"CAR_BOOKING",m.id,"/my-car-bookings");
        mail.sendExcept(m,"SCHEDULE_UPDATED",m.requesterEmail,"Car schedule updated by "+reviewerRole(actor),"Previous schedule: "+prior.get(m.id)+"; New schedule: "+scheduleText(m)+". "+reason,"/my-car-bookings",actor);
        mail.passengerChange(m,"Shared car schedule updated","Previous schedule: "+prior.get(m.id)+"; New schedule: "+scheduleText(m),actor);
        if(m.managerId!=null)notifications.notifyUser(m.managerId,NotificationType.CAR_REQUESTED,"Car schedule updated by "+reviewerRole(actor),m.requesterName+"; "+scheduleText(m),"CAR_BOOKING",m.id,"/manager-approvals");}
      
      CarBooking saved=updated.stream().filter(m->Objects.equals(m.id,id)).findFirst().orElseThrow();
      return saved;
    });
  }
  public CarBooking read(String id,User user){CarBooking b=get(id);ensureCanRead(b,user);return b;}
  // Read-only HR profile for this booking. Never accept an arbitrary email from the client,
  // expose the directory record itself, or rewrite the booking's historical snapshot.
  public record RequesterProfile(boolean matched,String fullName,String department,String designation,String company) {}
  public RequesterProfile requesterProfile(String id,User actor){
    CarBooking b=read(id,actor);
    if(employeeDirectory!=null){
      var employee=employeeDirectory.lookup(b.requesterEmail);
      if(employee!=null&&employee.active())return new RequesterProfile(true,employee.fullName(),employee.department(),employee.designation(),employee.company());
    }
    return new RequesterProfile(false,b.requesterName,b.department,null,null);
  }
  /** One calendar week for every enabled role; existing full-detail and mutation permissions are unchanged. */
  public List<CalendarEntry> calendar(String start,User user){
    if(user==null || !user.isEnabled() || user.getRole()==null || user.getId()==null)
      throw AppException.forbidden("Calendar access requires an enabled account.");
    java.time.LocalDate day;
    try{day=java.time.LocalDate.parse(start);}
    catch(java.time.DateTimeException | NullPointerException e){throw AppException.badRequest("INVALID_DATE","Invalid calendar start date.");}
    LocalDateTime from=day.atStartOfDay(),to;
    try{to=day.plusDays(7).atStartOfDay();}
    catch(java.time.DateTimeException e){throw AppException.badRequest("INVALID_DATE","Invalid calendar start date.");}
    LocalDateTime now=LocalDateTime.now(clock);
    return bookings.findByStatusInAndPickupAtLessThanAndReturnAtGreaterThanOrderByPickupAtAscIdAsc(
        SharedCalendarPolicy.STATUSES,to,from).stream()
        .filter(b->SharedCalendarPolicy.visible(b,from,to))
        .map(b->SharedCalendarPolicy.entry(b,user,canManageCars(user)||Objects.equals(b.requesterId,user.getId())||designatedManager(b,user),now))
        .toList();
  }
  public List<CarBooking> mine(User user){return bookings.findByRequesterIdOrderByCreatedAtDesc(user.getId());}
  private boolean passengerCanTrack(CarBooking b,User user){return user!=null&&user.isEnabled()&&PassengerAccess.canTrack(b,user.getId(),user.getEmail());}
  public List<CarBooking> shared(User user){
    if(user==null||!user.isEnabled()||user.getId()==null)throw AppException.forbidden("Sign in to view shared trips.");
    String email=PassengerAccess.email(user.getEmail());if(email.isEmpty())return List.of();
    return bookings.findSharedByPassengerEmail(email).stream().filter(b->passengerCanTrack(b,user)).map(PassengerAccess::trackingView).toList();
  }
  public List<CarBooking> managerInbox(User user){
    if(!user.isEnabled())return List.of();
    if(canManageCars(user))return bookings.findAllByOrderByCreatedAtDesc().stream().filter(b->!returnLeg(b)).toList();
    if(!eligibleReviewer(user)||(employeeDirectory!=null&&!employeeDirectory.canApprove(user)))return List.of();
    String email=note(user.getEmail());
    return bookings.findForManager(user.getId(),email.isEmpty()?"(?!)":"^\\s*"+Pattern.quote(email)+"\\s*$").stream().filter(b->!returnLeg(b)&&designatedManager(b,user)).toList();
  }
  public List<CarBooking> pendingWithoutApprover(User actor){
    if(actor.getRole()!=Role.ADMIN||!actor.isEnabled())throw AppException.forbidden("Admin permission required.");
    if(employeeDirectory==null)return List.of();
    Map<String,Boolean> active=new HashMap<>();
    return bookings.findByStatusInOrderByCreatedAtDesc(List.of(CarBookingStatus.PENDING_APPROVAL)).stream().filter(b->!returnLeg(b)&&!active.computeIfAbsent(note(b.managerEmail).toLowerCase(Locale.ROOT),employeeDirectory::isSelectableApprover)).toList();
  }
  public synchronized CarBooking reassignApprover(String id,String email,Long version,User actor){
    if(actor.getRole()!=Role.ADMIN||!actor.isEnabled())throw AppException.forbidden("Admin permission required.");
    return write(()->{CarBooking b=get(id);status(b,CarBookingStatus.PENDING_APPROVAL);checkVersion(b,version);
      User requester=new User();requester.setId(b.requesterId);requester.setEmail(b.requesterEmail);
      String next=normalizeManagerEmail(email,requester);if(employeeDirectory!=null)employeeDirectory.requireManager(next,requester);
      User manager=resolveManager(next,requester);String previous=b.managerEmail;
      b.managerEmail=next;b.managerId=manager==null?null:manager.getId();CarBooking saved=persist(b);
      log(saved,actor,"MANAGER_REASSIGNED","Previous: "+note(previous)+"; New: "+next);
      if(manager!=null)notifications.notifyUser(manager.getId(),NotificationType.CAR_REQUESTED,"Car request awaiting approval",saved.requesterName+" requested a car.","CAR_BOOKING",saved.id,"/manager-approvals");
      mail.send(saved,"MANAGER_REVIEW",next,"Car request awaiting your approval",saved.requesterName+" submitted a car request. Sign in to approve or reject.","/manager-approvals");
      publishApprovalChange();return saved;
    });
  }
  public List<CarBooking> adminList(User user){requireCarManager(user);return bookings.findAllByOrderByCreatedAtDesc();}
  private static final List<CarBookingStatus> CLOSED = List.of(CarBookingStatus.COMPLETED, CarBookingStatus.UNABLE_TO_ASSIGN, CarBookingStatus.CANCELLED, CarBookingStatus.REJECTED);
  public record DispatchData(List<CarBooking> rows,long closedCount,long pendingApprovalCount,boolean testResetEnabled,Map<String,Boolean> sharedSchedulePermissions) {}
  public record HistoryPage(List<CarBooking> rows,long totalElements) {}
  public DispatchData dispatchData(User user){
    requireCarManager(user);
    List<CarBooking> rows=bookings.findByStatusInOrderByCreatedAtDesc(List.of(CarBookingStatus.APPROVED, CarBookingStatus.PENDING_ASSIGNMENT, CarBookingStatus.ASSIGNED, CarBookingStatus.IN_PROGRESS));
    Map<String,Boolean> sharing=new HashMap<>();
    for(CarBooking b:rows)if(b.recurringScheduleId!=null)sharing.computeIfAbsent(b.recurringScheduleId,this::scheduleAllowsSharing);
    return new DispatchData(rows,bookings.countByStatusIn(CLOSED),bookings.countByStatusIn(List.of(CarBookingStatus.PENDING_APPROVAL)),canResetTestData(user),sharing);
  }
  public HistoryPage adminHistory(int page,int size,String status,String q,User user){
    return adminPage(page,size,status,q,user,CLOSED);
  }
  public HistoryPage adminRequests(int page,int size,String status,String q,User user){
    return adminPage(page,size,status,q,user,Arrays.asList(CarBookingStatus.values()));
  }
  private HistoryPage adminPage(int page,int size,String status,String q,User user,List<CarBookingStatus> allowed){
    requireCarManager(user);
    if(page<0 || !List.of(5,10,20,50).contains(size))throw AppException.badRequest("INVALID_PAGE","Invalid page or page size.");
    List<CarBookingStatus> states=allowed;
    if(!"ALL".equals(status)){
      var selected=allowed.stream().filter(x->x.name().equals(status)).findFirst().orElseThrow(()->AppException.badRequest("INVALID_STATUS","Invalid history status."));
      states=List.of(selected);
    }
    String term=q==null?"":q.trim();
    if(term.length()>200)throw AppException.badRequest("INVALID_SEARCH","Search is too long.");
    var pageable=PageRequest.of(page,size,Sort.by(Sort.Order.desc("createdAt"),Sort.Order.desc("id")));
    var result=term.isEmpty()?bookings.findByStatusIn(states,pageable):bookings.searchByStatus(states,Pattern.quote(term),pageable);
    return new HistoryPage(result.getContent(),result.getTotalElements());
  }
  public List<CarAuditEvent> history(String id,User user){read(id,user);return audit.findByBookingIdOrderByCreatedAtDesc(id);}
  public synchronized CarBooking approve(String id,User actor){return approveInternal(id,actor,null,false);}
  public synchronized CarBooking approve(String id,User actor,Long version){return approveInternal(id,actor,version,true);}
  public synchronized CarBooking emailDecision(String id,String action,String reason,Long version,User actor){
    if("approve".equals(action))return approveInternal(id,actor,version,true,true);
    if("reject".equals(action))return rejectInternal(id,reason,actor,version,true,true);
    throw AppException.badRequest("INVALID_ACTION","Invalid approval action.");
  }
  private CarBooking approveInternal(String id,User actor,Long version,boolean check){return approveInternal(id,actor,version,check,false);}
  private CarBooking approveInternal(String id,User actor,Long version,boolean check,boolean emailOnly){
    return write(()->{
    CarBooking b=get(id);if(emailOnly&&!designatedManager(b,actor))throw AppException.forbidden("Only the designated approver may use this link.");requireManager(b,actor);status(b,CarBookingStatus.PENDING_APPROVAL);if(check)checkVersion(b,version);
    b.status=CarBookingStatus.APPROVED;b.approvedAt=LocalDateTime.now(clock);b.approvedById=actor.getId();b=persist(b);
    log(b,actor,"APPROVED",reviewAuditNote(b,actor));
    String reviewer=reviewerRole(actor);
    notifications.notifyUser(b.requesterId,NotificationType.CAR_APPROVED,reviewer+" approved your request","Admin Team will arrange your vehicle.","CAR_BOOKING",b.id,"/my-car-bookings");
    notifications.notifyCarManagersExcept(null,NotificationType.CAR_APPROVED,"Car assignment needed",b.requesterName+" is awaiting car assignment.","CAR_BOOKING",b.id,"/car-assignments");
    // A manual approval is a single decision for the entire journey, including its return leg.
    mail.send(b,"APPROVED",b.requesterEmail,"Car request approved",reviewer+" approved your request. Admin Team will now assign a car and driver.","/my-car-bookings");
    mail.alertAdminsExcept(b,"READY_TO_ASSIGN","Car request approved - assignment needed","Please allocate a car and driver.",actor);publishApprovalChange();return b;
    });
  }
  public synchronized CarBooking reject(String id,String reason,User actor){return rejectInternal(id,reason,actor,null,false);}
  public synchronized CarBooking reject(String id,String reason,User actor,Long version){return rejectInternal(id,reason,actor,version,true);}
  private CarBooking rejectInternal(String id,String reason,User actor,Long version,boolean check){return rejectInternal(id,reason,actor,version,check,false);}
  private CarBooking rejectInternal(String id,String reason,User actor,Long version,boolean check,boolean emailOnly){
    return write(()->{
    CarBooking b=get(id);if(emailOnly&&!designatedManager(b,actor))throw AppException.forbidden("Only the designated approver may use this link.");requireManager(b,actor);status(b,CarBookingStatus.PENDING_APPROVAL);if(check)checkVersion(b,version);
    b.managerNote=required(reason,"Rejection reason");b.status=CarBookingStatus.REJECTED;b.rejectedAt=LocalDateTime.now(clock);b=persist(b);
    String override=reviewAuditNote(b,actor);
    log(b,actor,"REJECTED",override.isEmpty()?b.managerNote:override+"; Reason: "+b.managerNote);
    notifications.notifyUser(b.requesterId,NotificationType.CAR_REJECTED,"Car request rejected",b.managerNote,"CAR_BOOKING",b.id,"/my-car-bookings");mail.send(b,"REJECTED",b.requesterEmail,"Car request rejected",b.managerNote,"/my-car-bookings");publishApprovalChange();return b;
    });
  }
  private List<CarBooking> activeBookings(){return bookings.findByStatusInOrderByCreatedAtDesc(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS));}
  private static boolean activeTrip(CarBooking b){return b.status==CarBookingStatus.ASSIGNED || b.status==CarBookingStatus.IN_PROGRESS;}
  private static String tripKey(CarBooking b){return b.tripId==null || b.tripId.isBlank()?b.id:b.tripId;}
  private static TripRoutePolicy.Route routeOf(CarBooking b){
    return new TripRoutePolicy.Route(b.pickupLocationId,b.pickupLocation,b.destinationId,b.destination);
  }
  private List<CarBooking> tripMembers(CarBooking anchor,List<CarBooking> all){
    List<CarBooking> result=new ArrayList<>(); result.add(anchor);
    for(CarBooking b:all)if(!Objects.equals(b.id,anchor.id) && activeTrip(b) && Objects.equals(tripKey(b),tripKey(anchor)))result.add(b);
    return result;
  }
  private Vehicle vehicle(String id){return vehicles.findById(id).orElseThrow(()->AppException.notFound("Vehicle not found."));}
  private Driver driver(String id){return drivers.findById(id).orElseThrow(()->AppException.notFound("Driver not found."));}
  private void validateResources(Vehicle v,Driver d){if(!v.active || !d.active)throw AppException.conflict("INACTIVE_RESOURCE","Vehicle and driver must be active.");}
  private void validateCapacity(long total,Vehicle v){
    if(total>v.seats)throw AppException.badRequest("CAPACITY","Not enough seats. This trip requires "+total+" seats, but the selected vehicle has only "+v.seats+" seats. Please select a larger vehicle.");
  }
  private LocalDateTime startOf(List<CarBooking> members){return members.stream().map(b->b.pickupAt).min(LocalDateTime::compareTo).orElseThrow();}
  private LocalDateTime endOf(List<CarBooking> members){return members.stream().map(b->b.returnAt).max(LocalDateTime::compareTo).orElseThrow();}
  private void validateSchedule(List<CarBooking> members,Vehicle v,Driver d,List<CarBooking> all,Set<String> excluded){
    if(members.stream().anyMatch(b->b.pickupAt==null||b.returnAt==null||!b.returnAt.isAfter(b.pickupAt)))
      throw AppException.badRequest("INVALID_TIME","Trip schedule is invalid.");
    validateSchedule(startOf(members),endOf(members),v,d,all,excluded);
  }
  private void validateSchedule(LocalDateTime start,LocalDateTime end,Vehicle v,Driver d,List<CarBooking> all,Set<String> excluded){
    if(start==null || end==null || !end.isAfter(start))throw AppException.badRequest("INVALID_TIME","Trip schedule is invalid.");
    Map<String,List<CarBooking>> occupied=new HashMap<>();
    for(CarBooking other:all)if(activeTrip(other)&&!excluded.contains(other.id))occupied.computeIfAbsent(tripKey(other),k->new ArrayList<>()).add(other);
    for(List<CarBooking> group:occupied.values()){
      boolean resource=group.stream().anyMatch(b->Objects.equals(b.vehicleId,v.id)||Objects.equals(b.driverId,d.id));
      if(!resource)continue;
      LocalDateTime now=LocalDateTime.now(clock);
      // A future reservation is allowed for either trip type; this does not release resources.
      if(!start.isAfter(now)&&group.stream().anyMatch(b->b.status==CarBookingStatus.IN_PROGRESS ||
          (b.status==CarBookingStatus.ASSIGNED && b.pickupAt!=null && !b.pickupAt.isAfter(now))))
        throw AppException.conflict("RESOURCE_NOT_ENDED","Vehicle or driver has an unfinished trip. End the trip before assigning these resources for an immediate departure.");
      if(group.stream().anyMatch(b->b.pickupAt==null||b.returnAt==null||!b.returnAt.isAfter(b.pickupAt)))
        throw AppException.conflict("SCHEDULE_CONFLICT","Vehicle or driver has an invalid existing schedule. Correct it before assigning resources.");
      if(startOf(group).isBefore(end) && start.isBefore(endOf(group)))throw AppException.conflict("SCHEDULE_CONFLICT","Vehicle or driver already assigned during the shared trip's reserved time.");
    }
  }
  private static LocalDateTime requestedPickup(CarBooking b){return b.requestedPickupAt==null?b.pickupAt:b.requestedPickupAt;}
  private static void rememberRequestedSchedule(CarBooking b){
    if(b.requestedPickupAt==null && !returnLeg(b))b.requestedPickupAt=b.pickupAt;
    if(b.requestedReturnAt==null && b.roundTrip==null && !returnLeg(b))b.requestedReturnAt=b.returnAt;
  }
  private static List<TripGroupingDayPolicy.Leg> groupingLegs(List<CarBooking> members){
    return members.stream().map(b->{boolean ret=returnLeg(b);boolean assigned=b.status==CarBookingStatus.ASSIGNED||b.status==CarBookingStatus.IN_PROGRESS||b.status==CarBookingStatus.COMPLETED;
      LocalDateTime fixed=assigned?b.pickupAt:ret?(b.requestedPickupAt!=null?b.requestedPickupAt:b.preferredReturnAt):requestedPickup(b);
      return new TripGroupingDayPolicy.Leg(fixed==null?null:fixed.toLocalDate(),ret&&!assigned,ret,ret?b.waitingSince:null);
    }).toList();
  }
  private static AppException tripDayMismatch(){return AppException.badRequest("TRIP_DAY_MISMATCH","Travel dates must match. Adjust the request date before grouping.");}
  private void reviewRoute(List<CarBooking> members,boolean reviewed){
    if(!TripRoutePolicy.allSame(members.stream().map(CarBookingService::routeOf).toList()))
      throw AppException.badRequest("ROUTE_MISMATCH","Only requests with the same pickup location and destination can share a trip.");
    CarBooking first=members.get(0);
    if(!TripGroupingDayPolicy.sameDay(groupingLegs(members)))throw tripDayMismatch();
    if(!reviewed && members.stream().anyMatch(b->!Objects.equals(first.pickupAt,b.pickupAt)||!Objects.equals(first.returnAt,b.returnAt)))
      throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Requests have different travel times. Review all times before confirming.");
  }
  private void setAssignment(CarBooking b,Vehicle v,Driver d,String tripId,String assignmentNote){
    b.tripId=tripId;b.vehicleId=v.id;b.driverId=d.id;b.assignedVehiclePlate=v.plateNumber;b.assignedVehicleName=v.name;b.assignedDriverName=d.fullName;b.assignedDriverPhone=d.phone;b.assignmentNote=note(assignmentNote);b.assignedAt=LocalDateTime.now(clock);
    b.status=CarBookingStatus.ASSIGNED;b.manualAssignmentRequired=null;if(b.recurringScheduleId!=null){b.scheduleAutoAssignmentAttempted=true;b.scheduleAutoAssignmentFailure=null;}b.pendingReason=null;b.responseDeadline=null;b.proposedPickupAt=null;b.proposedReturnAt=null;
  }
  private void notifyAssignment(CarBooking b,Vehicle v,Driver d,User actor,String action){
    notifyAssignment(b,v,d,actor,action,b.pickupAt,b.returnAt);
  }
  private void notifyAssignment(CarBooking b,Vehicle v,Driver d,User actor,String action,LocalDateTime previousPickup,LocalDateTime previousReturn){
    String timeChange=Objects.equals(previousPickup,b.pickupAt)&&Objects.equals(previousReturn,b.returnAt)?"":"; Previous pickup: "+previousPickup+"; Previous return: "+previousReturn+"; Confirmed departure: "+b.pickupAt+"; Confirmed return: "+b.returnAt;
    log(b,actor,action,v.plateNumber+" / "+d.fullName+" / Trip: "+tripKey(b)+"; Schedule: "+scheduleText(b)+timeChange);
    notifications.notifyUser(b.requesterId,NotificationType.CAR_ASSIGNED,"Car and driver assigned",v.plateNumber+" / "+d.fullName+"; Departure: "+b.pickupAt+"; Estimated arrival: "+b.returnAt,"CAR_BOOKING",b.id,"/my-car-bookings");
    String heading=action.equals("TRIP_RESOURCES_CHANGED")?"Car assignment updated":returnLeg(b)?"Return car assignment confirmed":"Car and driver confirmed";
    String message="Vehicle: "+v.plateNumber+" ("+v.name+"); Driver: "+d.fullName+"; Phone: "+note(d.phone)+"; Confirmed departure: "+b.pickupAt+"; Estimated arrival: "+b.returnAt+". "+note(b.assignmentNote);
    mail.sendExcept(b,"ASSIGNED",b.requesterEmail,heading,message,"/my-car-bookings",actor);
    mail.passengerAssigned(b,heading,actor);
  }

  private boolean hasProposal(CarBooking b){return b.proposedPickupAt!=null || b.proposedReturnAt!=null;}
  private void requireAssignable(CarBooking b){requireAssignable(b,false);}
  private void requireAssignable(CarBooking b,boolean explicitNewSchedule){
    status(b,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT);
    if(hasProposal(b))throw AppException.conflict("AWAITING_USER_CONFIRMATION","Requester must accept or decline the proposed schedule before assignment. Renew an expired proposal or close the request.");
    if(!explicitNewSchedule && (returnLeg(b)||b.roundTrip!=null))throw AppException.badRequest("INVALID_TIME","Confirm departure and estimated arrival before assignment.");
    if(!explicitNewSchedule&&!b.returnAt.isAfter(LocalDateTime.now(clock)))throw AppException.conflict("TRIP_EXPIRED","The requested travel window has ended. Propose a new time.");
  }
  public synchronized CarBooking assign(String id,AssignRequest req,User actor){
    return assignTrip(new BatchAssignRequest(List.of(id),req.vehicleId(),req.driverId(),req.note(),false,req.departureAt(),req.returnAt()),actor).get(0);
  }
  public synchronized List<CarBooking> assignTrip(BatchAssignRequest req,User actor){
    return write(()->{
    requireCarManager(actor);
    if(req.bookingIds()==null || req.bookingIds().isEmpty() || new HashSet<>(req.bookingIds()).size()!=req.bookingIds().size())throw AppException.badRequest("INVALID_REQUESTS","Select distinct approved requests.");
    List<CarBooking> selected=req.bookingIds().stream().map(this::get).toList(); CarBooking anchor=selected.get(0);
    LocalDateTime departure=req.departureAt(),confirmedReturn=req.returnAt();
    if(confirmedReturn!=null&&departure==null)throw AppException.badRequest("INVALID_TIME","Provide both confirmed departure and return times.");
    boolean explicitNewSchedule=departure!=null&&confirmedReturn!=null;
    for(CarBooking b:selected)requireAssignable(b,explicitNewSchedule);
    validateSharing(selected);
    reviewRoute(selected,req.routeReviewed());
    Vehicle v=vehicle(req.vehicleId());Driver d=driver(req.driverId());validateResources(v,d);
    validateCapacity(selected.stream().mapToLong(b->b.passengers).sum(),v);
    // Validate both confirmed endpoints before changing any request or reserving resources.
    if(explicitNewSchedule)validateFutureTimes(departure,confirmedReturn);
    else if(departure!=null)for(CarBooking b:selected)validateFutureTimes(departure,b.returnAt);
    validateSchedule(departure==null?startOf(selected):departure,confirmedReturn==null?endOf(selected):confirmedReturn,v,d,activeBookings(),new HashSet<>(req.bookingIds()));
    LocalDateTime sharedDeparture=departure==null?startOf(selected):departure,sharedReturn=confirmedReturn==null?endOf(selected):confirmedReturn;
    if(!TripGroupingDayPolicy.assignmentAllowed(groupingLegs(selected),sharedDeparture))throw tripDayMismatch();
    validateSharedWindow(selected,sharedDeparture,sharedReturn);
    validatePassengerWindows(selected,sharedDeparture,sharedReturn);
    validateLinkedLegWindow(selected,sharedDeparture,sharedReturn);
    String key=UUID.randomUUID().toString(); List<CarBooking> saved=new ArrayList<>();Map<String,LocalDateTime> previousPickups=new HashMap<>(),previousReturns=new HashMap<>();
    for(CarBooking b:selected){previousPickups.put(b.id,b.pickupAt);previousReturns.put(b.id,b.returnAt);rememberRequestedSchedule(b);b.pickupAt=sharedDeparture;b.returnAt=sharedReturn;setAssignment(b,v,d,key,req.note());saved.add(persist(b));}
    for(CarBooking b:saved)notifyAssignment(b,v,d,actor,"ASSIGNED",previousPickups.get(b.id),previousReturns.get(b.id));
    return saved;
    });
  }
  public synchronized CarBooking joinTrip(String id,JoinTripRequest req,User actor){
    return write(()->{
    requireCarManager(actor);
    List<String> ids=req.bookingIds()==null?List.of(id):req.bookingIds();
    if(ids.isEmpty()||!ids.contains(id)||new HashSet<>(ids).size()!=ids.size())throw AppException.badRequest("INVALID_REQUESTS","Select distinct approved requests.");
    boolean explicit=req.departureAt()!=null&&req.returnAt()!=null;
    if((req.departureAt()!=null)!=(req.returnAt()!=null))throw AppException.badRequest("INVALID_TIME","Provide both confirmed departure and return times.");
    List<CarBooking> incoming=ids.stream().map(this::get).toList();
    CarBooking anchor=get(req.targetBookingId());status(anchor,CarBookingStatus.ASSIGNED);
    List<CarBooking> all=activeBookings();List<CarBooking> members=tripMembers(anchor,all);
    Set<String> selectedIds=new HashSet<>(ids);
    if(members.stream().anyMatch(m->selectedIds.contains(m.id)))throw AppException.badRequest("INVALID_REQUESTS","Cannot join a trip to itself.");
    boolean moving=incoming.stream().anyMatch(b->b.status==CarBookingStatus.ASSIGNED);
    if(moving){
      if(!req.preserveTargetWindow())throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Confirm the destination trip's existing schedule before moving passengers.");
      CarBooking source=incoming.get(0);
      List<CarBooking> sourceMembers=tripMembers(source,all);
      if(incoming.stream().anyMatch(b->b.status!=CarBookingStatus.ASSIGNED||b.startedAt!=null)||sourceMembers.stream().anyMatch(b->b.status!=CarBookingStatus.ASSIGNED||b.startedAt!=null)||!selectedIds.equals(sourceMembers.stream().map(b->b.id).collect(java.util.stream.Collectors.toSet())))
        throw AppException.conflict("INVALID_STATUS","Select the whole unstarted source trip. Refresh if its passengers or status changed.");
      if(!validTripResources(source,sourceMembers))throw AppException.conflict("RESOURCE_IN_USE","Source trip vehicle and driver assignments are inconsistent.");
      if(incoming.stream().anyMatch(this::hasProposal))throw AppException.conflict("AWAITING_USER_CONFIRMATION","Resolve outstanding time proposals first.");
    }else for(CarBooking b:incoming)requireAssignable(b,explicit);
    for(CarBooking member:members){status(member,CarBookingStatus.ASSIGNED);if(member.startedAt!=null)throw AppException.conflict("INVALID_STATUS","Cannot join a trip that has already started.");}
    if(!validTripResources(anchor,members))throw AppException.conflict("RESOURCE_IN_USE","Trip vehicle and driver assignments are inconsistent.");
    List<CarBooking> combined=new ArrayList<>(members);combined.addAll(incoming);validateSharing(combined);reviewRoute(combined,req.routeReviewed());
    Vehicle v=vehicle(anchor.vehicleId);Driver d=driver(anchor.driverId);validateResources(v,d);
    validateCapacity(combined.stream().mapToLong(m->m.passengers).sum(),v);
    Set<String> excluded=new HashSet<>();combined.forEach(m->excluded.add(m.id));
    LocalDateTime departure=explicit?req.departureAt():startOf(members),end=explicit?req.returnAt():endOf(members);
    if(!TripGroupingDayPolicy.joinAllowed(groupingLegs(combined),startOf(members),departure))throw tripDayMismatch();
    if(req.preserveTargetWindow()){
      if(!explicit||!req.routeReviewed())throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Confirm that all incoming passengers accept the selected trip's existing departure and arrival times.");
      if(!Objects.equals(departure,startOf(members))||!Objects.equals(end,endOf(members)))throw AppException.conflict("STALE_TRIP","Selected trip time changed. Refresh and confirm again.");
    }
    validateSharedWindow(combined,departure,end);
    validatePassengerWindows(combined,departure,end);
    validateLinkedLegWindow(combined,departure,end);
    // Joining an existing trip with any fixed recurring window never moves the target trip.
    if(combined.stream().anyMatch(SharedTripPolicy::hasFixedWindow) && (!Objects.equals(departure,startOf(members)) || !Objects.equals(end,endOf(members))))
      throw AppException.badRequest("RECURRING_TIME_LOCKED","Shared trips must keep the recurring booking departure and arrival times.");
    if(members.stream().anyMatch(m->m.recurringScheduleId!=null) && (!explicit || !req.routeReviewed()))
      throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Confirm that all incoming passengers accept the recurring trip's existing departure and arrival times.");
    // A due but not yet started trip may still accept riders. Keeping its existing
    // departure is allowed while its return is future; otherwise reschedule it.
    if(!Objects.equals(departure,startOf(members)))validateFutureTimes(departure,end);
    if(!end.isAfter(departure)||!end.isAfter(LocalDateTime.now(clock)))throw AppException.badRequest("INVALID_TIME","Return time must be later than pickup time and current time.");
    if(!req.routeReviewed()&&(!Objects.equals(departure,startOf(members))||!Objects.equals(end,endOf(members))))throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Requests have different travel times. Review all times before confirming.");
    validateSchedule(departure,end,v,d,all,excluded);
    String key=tripKey(anchor);Set<String> incomingIds=new HashSet<>(ids);List<CarBooking> saved=new ArrayList<>();Map<String,LocalDateTime> oldStart=new HashMap<>(),oldEnd=new HashMap<>();
    Map<String,String> oldResources=new HashMap<>();
    for(CarBooking b:combined){
      // Fixed-target joins do not rewrite or re-notify existing passengers.
      if(req.preserveTargetWindow()&&!incomingIds.contains(b.id))continue;
      oldStart.put(b.id,b.pickupAt);oldEnd.put(b.id,b.returnAt);
      if(moving&&incomingIds.contains(b.id))oldResources.put(b.id,"Trip: "+tripKey(b)+"; "+resourceSnapshot(b));
      rememberRequestedSchedule(b);b.pickupAt=departure;b.returnAt=end;
      if(incomingIds.contains(b.id))setAssignment(b,v,d,key,anchor.assignmentNote);else b.tripId=key;
      saved.add(persist(b));}
    for(CarBooking b:saved){
      if(oldResources.containsKey(b.id))log(b,actor,"TRIP_MERGED","Before: "+oldResources.get(b.id)+"; After: Trip: "+tripKey(b)+"; "+resourceSnapshot(b));
      if(incomingIds.contains(b.id)||!Objects.equals(oldStart.get(b.id),b.pickupAt)||!Objects.equals(oldEnd.get(b.id),b.returnAt))notifyAssignment(b,v,d,actor,incomingIds.contains(b.id)?"ADDED_TO_TRIP":"SHARED_TRIP_UPDATED",oldStart.get(b.id),oldEnd.get(b.id));
    }
    return saved.stream().filter(b->Objects.equals(b.id,id)).findFirst().orElseThrow();
    });
  }
  public synchronized List<CarBooking> changeTripVehicle(String id,ChangeTripVehicleRequest req,User actor){
    return write(()->changeResources(id,req.vehicleId(),null,actor));
  }
  public synchronized List<CarBooking> changeTripResources(String id,ChangeTripResourcesRequest req,User actor){
    return write(()->changeResources(id,req.vehicleId(),req.driverId(),actor));
  }
  private List<CarBooking> changeResources(String id,String vehicleId,String driverId,User actor){
    requireCarManager(actor);CarBooking anchor=get(id);status(anchor,CarBookingStatus.ASSIGNED);
    List<CarBooking> all=activeBookings();List<CarBooking> members=tripMembers(anchor,all);
    for(CarBooking member:members)status(member,CarBookingStatus.ASSIGNED);
    String previousDriver=anchor.driverId;Vehicle v=vehicle(vehicleId);Driver d=driver(driverId==null?previousDriver:driverId);validateResources(v,d);
    validateCapacity(members.stream().mapToLong(m->m.passengers).sum(),v);
    if(members.stream().allMatch(m->Objects.equals(m.vehicleId,v.id)&&Objects.equals(m.driverId,d.id)))return members;
    Set<String> excluded=new HashSet<>();members.forEach(m->excluded.add(m.id));validateSchedule(members,v,d,all,excluded);
    List<CarBooking> saved=new ArrayList<>();for(CarBooking b:members){String before=resourceSnapshot(b);setAssignment(b,v,d,tripKey(anchor),b.assignmentNote);CarBooking changed=persist(b);saved.add(changed);log(changed,actor,"RESOURCE_CHANGE_DETAIL","Before: "+before+"; After: "+resourceSnapshot(changed));}
    for(CarBooking b:saved)notifyAssignment(b,v,d,actor,"TRIP_RESOURCES_CHANGED");
    return saved;
  }
  private String resourceSnapshot(CarBooking b){return "Vehicle: "+note(b.assignedVehiclePlate)+" ("+note(b.vehicleId)+"); Driver: "+note(b.assignedDriverName)+" ("+note(b.driverId)+")";}
  private record ResourcePlan(List<CarBooking> members,Vehicle vehicle,Driver driver) {}
  public synchronized RecurringScheduleService.ResourceChangeResult changeScheduleResources(String scheduleId,RecurringScheduleService.ResourceChange r,User actor){
    return write(()->{
      requireCarManager(actor);
      RecurringSchedule s=recurringSchedules.findById(scheduleId).orElseThrow(()->AppException.notFound("Schedule not found."));
      if(s.deletedAt!=null&&r.future())throw AppException.conflict("SCHEDULE_DELETED","Deleted schedules only allow individual trip changes.");
      if(!Objects.equals(s.version,r.scheduleVersion()))throw AppException.conflict("STALE_SCHEDULE","Schedule changed. Refresh and try again.");
      CarBooking anchor=get(r.bookingId());checkVersion(anchor,r.bookingVersion());
      if(!Objects.equals(anchor.recurringScheduleId,scheduleId))throw AppException.forbidden("Booking does not belong to this schedule.");
      status(anchor,CarBookingStatus.ASSIGNED);
      LocalDateTime now=LocalDateTime.now(clock);
      if(!RecurringSchedulePolicy.changeableAssignment(anchor,now))throw AppException.conflict("INVALID_STATUS","Only future, not started trips can be changed here.");
      String reason=required(r.reason(),"Reason");boolean changeVehicle=!note(r.vehicleId()).isBlank(),changeDriver=!note(r.driverId()).isBlank();
      if(!changeVehicle&&!changeDriver)throw AppException.badRequest("REQUIRED_FIELD","Select a replacement vehicle or driver.");
      Vehicle replacementVehicle=changeVehicle?vehicle(r.vehicleId()):null;Driver replacementDriver=changeDriver?driver(r.driverId()):null;
      if(r.future()&&changeVehicle)validateCapacity(s.passengers,replacementVehicle);
      String selectedBefore=resourceSnapshot(anchor);
      List<CarBooking> all=activeBookings();List<CarBooking> occurrences=bookings.findByRecurringScheduleIdOrderByPickupAtDesc(scheduleId);
      Map<String,CarBooking> targets=new LinkedHashMap<>();targets.put(tripKey(anchor),anchor);
      if(r.future())for(CarBooking b:occurrences)if(RecurringSchedulePolicy.sameLeg(anchor,b)&&b.status==CarBookingStatus.ASSIGNED&&RecurringSchedulePolicy.futureOccurrence(b,scheduleId,anchor.pickupAt))targets.putIfAbsent(tripKey(b),b);
      List<ResourcePlan> plans=new ArrayList<>();Set<String> excluded=new HashSet<>();
      for(CarBooking target:targets.values()){
        List<CarBooking> members=tripMembers(target,all);
        for(CarBooking m:members){status(m,CarBookingStatus.ASSIGNED);if(!RecurringSchedulePolicy.changeableAssignment(m,now))throw AppException.conflict("INVALID_STATUS","A target trip has already started or is due.");
          if(r.future()&&m.recurringScheduleId!=null&&!Objects.equals(m.recurringScheduleId,scheduleId))throw AppException.conflict("SHARED_SCHEDULE","A future trip is shared with another recurring schedule. Change that trip individually.");excluded.add(m.id);}
        Vehicle v=changeVehicle?replacementVehicle:vehicle(target.vehicleId);Driver d=changeDriver?replacementDriver:driver(target.driverId);
        validateResources(v,d);validateCapacity(members.stream().mapToLong(m->m.passengers).sum(),v);plans.add(new ResourcePlan(members,v,d));
      }
      // Validate all proposed changes before writing any booking, including conflicts between changed trips.
      for(ResourcePlan p:plans)validateSchedule(p.members(),p.vehicle(),p.driver(),all,excluded);
      for(int i=0;i<plans.size();i++)for(int j=i+1;j<plans.size();j++){
        ResourcePlan a=plans.get(i),b=plans.get(j);
        if((Objects.equals(a.vehicle().id,b.vehicle().id)||Objects.equals(a.driver().id,b.driver().id))&&RecurringSchedulePolicy.overlaps(startOf(a.members()),endOf(a.members()),startOf(b.members()),endOf(b.members())))throw AppException.conflict("SCHEDULE_CONFLICT","Replacement resource overlaps another changed trip.");
      }
      int waiting=0;
      for(ResourcePlan p:plans){String key=tripKey(p.members().get(0));for(CarBooking m:p.members()){
        String before=resourceSnapshot(m);setAssignment(m,p.vehicle(),p.driver(),key,m.assignmentNote);
        if(r.future()&&Objects.equals(m.recurringScheduleId,scheduleId)){if(changeVehicle)m.preferredVehicleId=p.vehicle().id;if(changeDriver)m.preferredDriverId=p.driver().id;}
        CarBooking saved=persist(m);log(saved,actor,"SCHEDULE_RESOURCES_CHANGED","Scope: "+(r.future()?"future":"single")+"; Before: "+before+"; After: "+resourceSnapshot(saved)+"; Reason: "+reason);
        if(!before.equals(resourceSnapshot(saved)))notifyAssignment(saved,p.vehicle(),p.driver(),actor,"TRIP_RESOURCES_CHANGED");
      }}
      if(r.future()){
        boolean returning=returnLeg(anchor);
        String before="Vehicle: "+note(RecurringSchedulePolicy.preferredVehicle(s,returning))+"; Driver: "+note(RecurringSchedulePolicy.preferredDriver(s,returning));
        for(CarBooking b:occurrences)if(RecurringSchedulePolicy.sameLeg(anchor,b)&&RecurringSchedulePolicy.futureOccurrence(b,scheduleId,anchor.pickupAt)&&b.status!=CarBookingStatus.ASSIGNED){
          String prior="Vehicle: "+note(b.preferredVehicleId)+"; Driver: "+note(b.preferredDriverId);
          if(changeVehicle)b.preferredVehicleId=replacementVehicle.id;if(changeDriver)b.preferredDriverId=replacementDriver.id;
          persist(b);log(b,actor,"SCHEDULE_PREFERENCE_CHANGED","Before: "+prior+"; After: Vehicle: "+note(b.preferredVehicleId)+"; Driver: "+note(b.preferredDriverId)+"; Reason: "+reason);waiting++;
        }
        // Changing future trips affects only the selected leg. Break the legacy link if necessary.
        if(s.roundTrip&&!Boolean.FALSE.equals(s.returnSameResources)){
          s.returnPreferredVehicleId=s.preferredVehicleId;s.returnPreferredDriverId=s.preferredDriverId;s.returnSameResources=false;
        }
        if(returning){if(changeVehicle)s.returnPreferredVehicleId=replacementVehicle.id;if(changeDriver)s.returnPreferredDriverId=replacementDriver.id;}
        else{if(changeVehicle)s.preferredVehicleId=replacementVehicle.id;if(changeDriver)s.preferredDriverId=replacementDriver.id;}
        s.updatedAt=now;s.updatedById=actor.getId();s=recurringSchedules.save(s);
        CarAuditEvent event=new CarAuditEvent("schedule:"+s.id,"SCHEDULE_RESOURCES_CHANGED",actor.getId(),actor.getFullName(),"From: "+anchor.pickupAt+"; Before: "+before+"; Leg: "+(returning?"return":"outbound")+"; After: Vehicle: "+note(RecurringSchedulePolicy.preferredVehicle(s,returning))+"; Driver: "+note(RecurringSchedulePolicy.preferredDriver(s,returning))+"; Reason: "+reason);event.createdAt=now;audit.save(event);
      }
      if(!r.future()){
        CarAuditEvent event=new CarAuditEvent("schedule:"+s.id,"SCHEDULE_SINGLE_TRIP_CHANGED",actor.getId(),actor.getFullName(),"Trip: "+anchor.id+"; Pickup: "+anchor.pickupAt+"; Before: "+selectedBefore+"; After: "+resourceSnapshot(anchor)+"; Reason: "+reason);event.createdAt=now;audit.save(event);
      }
      return new RecurringScheduleService.ResourceChangeResult(plans.size(),waiting,s);
    });
  }
  synchronized void tryScheduledAssignment(String id){
    write(()->{
      CarBooking b=get(id);
      RecurringSchedule s=b.recurringScheduleId==null?null:recurringSchedules.findById(b.recurringScheduleId).orElse(null);
      tryScheduledAssignmentInside(b,s);return null;
    });
  }
  private void tryScheduledAssignmentInside(CarBooking b,RecurringSchedule s){
      if(!RecurringSchedulePolicy.autoAssignmentCandidate(s,b,LocalDateTime.now(clock))||hasProposal(b))return;
      if(Boolean.TRUE.equals(b.advanceScheduledReturn)){
        CarBooking parent=bookings.findById(b.parentRequestId).orElse(null);
        if(parent==null||!List.of(CarBookingStatus.APPROVED,CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS,CarBookingStatus.COMPLETED).contains(parent.status))return;
      }
      // Only unassigned trips use the latest schedule preferences. Assigned and historical trips are never changed here.
      User system=new User();system.setId("SYSTEM");system.setFullName("System Scheduler");
      Vehicle v;Driver d;
      String preferredVehicle=RecurringSchedulePolicy.preferredVehicle(s,returnLeg(b)),preferredDriver=RecurringSchedulePolicy.preferredDriver(s,returnLeg(b));
      try{
        if(preferredVehicle==null||preferredDriver==null)throw AppException.badRequest("MISSING_PREFERRED_RESOURCES","Select a preferred vehicle and driver to enable automatic assignment.");
        v=vehicle(preferredVehicle);d=driver(preferredDriver);validateResources(v,d);validateCapacity(b.passengers,v);validateFutureTimes(b.pickupAt,b.returnAt);
        validatePassengerWindows(List.of(b),b.pickupAt,b.returnAt);
        validateLinkedLegWindow(List.of(b),b.pickupAt,b.returnAt);
        validateSchedule(b.pickupAt,b.returnAt,v,d,activeBookings(),Set.of(b.id));
        if(!TripGroupingDayPolicy.assignmentAllowed(groupingLegs(List.of(b)),b.pickupAt))throw tripDayMismatch();
      }catch(AppException e){
        String failure=e.getCode()+": "+e.getMessage();
        if(!Objects.equals(failure,b.scheduleAutoAssignmentFailure)){
          b.scheduleAutoAssignmentAttempted=true;b.scheduleAutoAssignmentFailure=failure;persist(b);log(b,system,"AUTO_ASSIGNMENT_SKIPPED",failure);
        }
        return; // retry next scheduler cycle while still eligible
      }
      b.preferredVehicleId=preferredVehicle;b.preferredDriverId=preferredDriver;
      setAssignment(b,v,d,UUID.randomUUID().toString(),"Automatic recurring schedule assignment");CarBooking saved=persist(b);notifyAssignment(saved,v,d,system,"AUTO_ASSIGNED");
  }
  public synchronized CarBooking pending(String id,PendingRequest req,User actor){
    return write(()->{
    requireCarManager(actor);CarBooking b=get(id);status(b,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT);
    if(returnLeg(b))throw AppException.conflict("INVALID_STATUS","Arrange return transport directly from the waiting list.");
    if(req.responseDeadline()==null || !req.responseDeadline().isAfter(LocalDateTime.now(clock)))throw AppException.badRequest("INVALID_DEADLINE","Response deadline must be in the future.");
    if((req.proposedPickupAt()==null)!=(req.proposedReturnAt()==null))
      throw AppException.badRequest("INVALID_PROPOSAL","Provide both proposed pickup and return times or neither.");
    if(req.proposedPickupAt()!=null && (!req.proposedReturnAt().isAfter(req.proposedPickupAt()) || req.proposedPickupAt().isBefore(LocalDateTime.now(clock))))
      throw AppException.badRequest("INVALID_PROPOSAL","Proposed times must form a valid future trip.");
    if(req.proposedPickupAt()!=null && req.responseDeadline().isAfter(req.proposedPickupAt()))throw AppException.badRequest("INVALID_DEADLINE","Response deadline cannot be after proposed pickup.");
    if(hasProposal(b)&&req.proposedPickupAt()==null)throw AppException.conflict("AWAITING_USER_CONFIRMATION","Provide a revised proposal or close the request; do not silently bypass confirmation.");
    if(req.proposedPickupAt()!=null)validatePassengerWindows(List.of(b),req.proposedPickupAt(),req.proposedReturnAt());
    String pendingReason=required(req.reason(),"Pending reason");
    if(b.status==CarBookingStatus.PENDING_ASSIGNMENT&&Objects.equals(b.pendingReason,pendingReason)&&Objects.equals(b.responseDeadline,req.responseDeadline())&&Objects.equals(b.proposedPickupAt,req.proposedPickupAt())&&Objects.equals(b.proposedReturnAt,req.proposedReturnAt()))return b;
    b.pendingReason=pendingReason;b.responseDeadline=req.responseDeadline();
    b.proposedPickupAt=req.proposedPickupAt();b.proposedReturnAt=req.proposedReturnAt();
    b.status=CarBookingStatus.PENDING_ASSIGNMENT;b=persist(b);
    log(b,actor,"PENDING_ASSIGNMENT",b.pendingReason);
    notifications.notifyUser(b.requesterId,NotificationType.CAR_PENDING,"Car assignment pending",b.pendingReason,"CAR_BOOKING",b.id,"/my-car-bookings");
    String suggestion=b.proposedPickupAt==null?"":". Proposed new time: "+b.proposedPickupAt+" to "+b.proposedReturnAt+". Sign in to accept or decline.";
    if(hasProposal(b))mail.sendExcept(b,"PENDING",b.requesterEmail,"Proposed schedule change",b.pendingReason+suggestion+". Reply by: "+b.responseDeadline,"/my-car-bookings",actor);return b;
    });
  }
  public synchronized CarBooking acceptProposal(String id,User actor){
    return write(()->{
    CarBooking b=get(id);if(!Objects.equals(b.requesterId,actor.getId()))throw AppException.forbidden("Only the requester can accept a proposed time.");
    status(b,CarBookingStatus.PENDING_ASSIGNMENT);
    if(b.proposedPickupAt==null || b.proposedReturnAt==null)throw AppException.conflict("NO_PROPOSAL","No proposed time to accept.");
    if(b.responseDeadline==null || !b.responseDeadline.isAfter(LocalDateTime.now(clock)) || !b.proposedPickupAt.isAfter(LocalDateTime.now(clock)))throw AppException.conflict("PROPOSAL_EXPIRED","Proposed time has passed; ask Admin for another time.");
    validatePassengerWindows(List.of(b),b.proposedPickupAt,b.proposedReturnAt);
    b.pickupAt=b.proposedPickupAt;b.returnAt=b.proposedReturnAt;b.requestedPickupAt=b.pickupAt;b.requestedReturnAt=b.returnAt;b.proposedPickupAt=null;b.proposedReturnAt=null;
    b.pendingReason=null;b.responseDeadline=null;b.status=CarBookingStatus.APPROVED;b=persist(b);
    log(b,actor,"PROPOSAL_ACCEPTED","Requester accepted new travel time.");
    mail.alertAdminsExcept(b,"PROPOSAL_ACCEPTED","New trip time accepted","Requester accepted the proposed trip time. Please assign a car and driver.",actor);return b;
    });
  }
  public synchronized CarBooking declineProposal(String id,User actor){
    return write(()->{
    CarBooking b=get(id);if(!Objects.equals(b.requesterId,actor.getId()))throw AppException.forbidden("Only the requester can decline a proposed time.");
    status(b,CarBookingStatus.PENDING_ASSIGNMENT);
    if(b.proposedPickupAt==null)throw AppException.conflict("NO_PROPOSAL","No proposed time to decline.");
    if(b.responseDeadline==null || !b.responseDeadline.isAfter(LocalDateTime.now(clock)) || !b.proposedPickupAt.isAfter(LocalDateTime.now(clock)))throw AppException.conflict("PROPOSAL_EXPIRED","The response deadline has passed. Ask Admin for a new proposal.");
    b.proposedPickupAt=null;b.proposedReturnAt=null;b.responseDeadline=null;b.pendingReason="Requester declined the suggested time. Admin must find another option.";b=persist(b);
    log(b,actor,"PROPOSAL_DECLINED",b.pendingReason);
    mail.alertAdminsExcept(b,"PROPOSAL_DECLINED","Proposed trip time declined","Requester declined the proposed time. Please find another car or send a final response.",actor);return b;
    });
  }
  public synchronized CarBooking unable(String id,String reason,User actor){
    return write(()->{
    requireCarManager(actor);CarBooking b=get(id);status(b,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT);
    if(returnLeg(b))throw AppException.conflict("INVALID_STATUS","Keep the passenger waiting or confirm self-arranged return.");
    b.closedReason=required(reason,"Closure reason");b.status=CarBookingStatus.UNABLE_TO_ASSIGN;b=persist(b);cancelAdvanceReturn(b,actor,"Outbound unable to assign");
    log(b,actor,"UNABLE_TO_ASSIGN",b.closedReason);
    notifications.notifyUser(b.requesterId,NotificationType.CAR_REJECTED,"Unable to arrange a vehicle",b.closedReason,"CAR_BOOKING",b.id,"/my-car-bookings");mail.sendExcept(b,"UNABLE_TO_ASSIGN",b.requesterEmail,"Unable to arrange a vehicle",b.closedReason,"/my-car-bookings",actor);
    mail.passengerChange(b,"Unable to arrange shared car",b.closedReason,actor);return b;
    });
  }
  // Query outside the write gate; each candidate is re-read inside the same gate used by manual operations.
  List<String> dueDepartureIds(){
    return bookings.findByStatusAndPickupAtLessThanEqualOrderByPickupAtAscIdAsc(CarBookingStatus.ASSIGNED,LocalDateTime.now(clock))
        .stream().map(b->b.id).toList();
  }
  synchronized boolean autoStartDue(String id){
    return write(()->{
      CarBooking b=bookings.findById(id).orElse(null);
      if(b==null || b.status!=CarBookingStatus.ASSIGNED || b.adminDeletedAt!=null)return false;
      LocalDateTime now=LocalDateTime.now(clock);
      List<CarBooking> all=activeBookings(), members=tripMembers(b,all);
      if(members.stream().anyMatch(m->m.status!=CarBookingStatus.ASSIGNED || m.adminDeletedAt!=null || m.pickupAt==null || m.returnAt==null || !m.returnAt.isAfter(m.pickupAt)))return false;
      if(startOf(members).isAfter(now))return false;
      if(!validTripResources(b,members) || resourceBlocksStart(b,members,all,now)||!returnDependenciesReady(members,now))return false;
      Vehicle v=vehicles.findById(b.vehicleId).orElse(null);Driver d=drivers.findById(b.driverId).orElse(null);
      if(v==null || d==null || !v.active || !d.active || members.stream().mapToLong(m->m.passengers).sum()>v.seats)return false;
      // Also catch up after outages; a past planned return NEVER completes a trip.
      markStarted(b,members,null,now);
      return true;
    });
  }
  private void validateLinkedLegWindow(List<CarBooking> members,LocalDateTime pickup,LocalDateTime end){
    for(CarBooking m:members){
      if(m.recurringScheduleId==null)continue;
      if(Boolean.TRUE.equals(m.advanceScheduledReturn)&&returnLeg(m)){
        CarBooking parent=bookings.findById(m.parentRequestId).orElse(null);
        if(parent==null)throw AppException.conflict("RETURN_NOT_READY","Outbound booking is unavailable.");
        LocalDateTime arrival=parent.status==CarBookingStatus.COMPLETED?parent.completedAt:parent.returnAt;
        if(arrival==null||pickup.isBefore(arrival))throw AppException.badRequest("INVALID_TIME","Return pickup must not precede outbound arrival.");
      }else if(!returnLeg(m)){
        CarBooking leg=bookings.findById(returnId(m)).orElse(null);
        if(leg!=null&&Boolean.TRUE.equals(leg.advanceScheduledReturn)&&List.of(CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,CarBookingStatus.ASSIGNED).contains(leg.status)&&leg.requestedPickupAt!=null&&end.isAfter(leg.pickupAt))throw AppException.badRequest("INVALID_TIME","Outbound arrival must not be after the scheduled return pickup. Adjust the return first.");
      }
    }
  }
  private boolean returnDependenciesReady(List<CarBooking> members,LocalDateTime now){
    return members.stream().allMatch(m->!Boolean.TRUE.equals(m.advanceScheduledReturn)||RecurringSchedulePolicy.advanceReturnMayStart(m,bookings.findById(m.parentRequestId).orElse(null),now));
  }
  private boolean validTripResources(CarBooking b,List<CarBooking> members){
    return b.vehicleId!=null && !b.vehicleId.isBlank() && b.driverId!=null && !b.driverId.isBlank()
        && members.stream().allMatch(m->Objects.equals(m.vehicleId,b.vehicleId)&&Objects.equals(m.driverId,b.driverId));
  }
  private boolean resourceBlocksStart(CarBooking b,List<CarBooking> members,List<CarBooking> all,LocalDateTime now){
    LocalDateTime departure=startOf(members);
    return all.stream().anyMatch(o->!Objects.equals(tripKey(o),tripKey(b))
        && (Objects.equals(o.vehicleId,b.vehicleId)||Objects.equals(o.driverId,b.driverId))
        && (o.status==CarBookingStatus.IN_PROGRESS || (o.status==CarBookingStatus.ASSIGNED
            && o.pickupAt!=null && !o.pickupAt.isAfter(now) && o.pickupAt.isBefore(departure))));
  }
  private CarBooking markStarted(CarBooking b,List<CarBooking> members,User actor,LocalDateTime now){
    boolean automatic=actor==null;CarBooking result=b;
    for(CarBooking m:members){
      m.status=CarBookingStatus.IN_PROGRESS;m.startedAt=now;m.startedAutomatically=automatic;
      CarBooking saved=persist(m);if(Objects.equals(saved.id,b.id))result=saved;
      if(automatic){
        CarAuditEvent event=new CarAuditEvent(saved.id,"TRIP_AUTO_STARTED","SYSTEM","System Scheduler","Scheduled departure: "+startOf(members)+"; Recorded at: "+now+"; Automatic status transition, not driver confirmation.");
        event.createdAt=now;audit.save(event);
      }else log(saved,actor,"TRIP_STARTED","");
    }
    return result;
  }
  public synchronized CarBooking start(String id,User actor){
    return write(()->{
    requireCarManager(actor);CarBooking b=get(id);status(b,CarBookingStatus.ASSIGNED);
    List<CarBooking> all=activeBookings();List<CarBooking> members=tripMembers(b,all);for(CarBooking m:members)status(m,CarBookingStatus.ASSIGNED);
    if(!validTripResources(b,members))throw AppException.conflict("RESOURCE_IN_USE","Trip vehicle and driver assignments are inconsistent.");
    Vehicle v=vehicle(b.vehicleId);Driver d=driver(b.driverId);validateResources(v,d);validateCapacity(members.stream().mapToLong(m->m.passengers).sum(),v);
    if(members.stream().anyMatch(m->m.pickupAt==null||m.returnAt==null||!m.returnAt.isAfter(m.pickupAt)))throw AppException.badRequest("INVALID_TIME","Trip schedule is invalid.");
    if(resourceBlocksStart(b,members,all,LocalDateTime.now(clock)))throw AppException.conflict("RESOURCE_IN_USE","Vehicle or driver is still on another trip.");
    if(members.stream().anyMatch(m->m.recurringScheduleId!=null&&!returnLeg(m))&&startOf(members).isAfter(LocalDateTime.now(clock)))throw AppException.conflict("TRIP_NOT_DUE","The scheduled departure time has not arrived.");
    if(!returnDependenciesReady(members,LocalDateTime.now(clock)))throw AppException.conflict("RETURN_NOT_READY","The outbound must be completed and the return departure time reached before starting this scheduled return.");
    // A missed scheduled start must remain recoverable, including after the planned return.
    return markStarted(b,members,actor,LocalDateTime.now(clock));
    });
  }
  // Stable child id makes recovery safe even if End Trip is retried after a process failure.
  private String returnId(CarBooking parent){return "return-"+parent.id;}
  private User schedulerActor(){User system=new User();system.setId("SYSTEM");system.setFullName("System Scheduler");return system;}
  synchronized void prepareScheduledReturn(String parentId){
    write(()->{
      CarBooking parent=get(parentId);
      RecurringSchedule schedule=parent.recurringScheduleId==null?null:recurringSchedules.findById(parent.recurringScheduleId).orElse(null);
      if(schedule==null||!schedule.active||schedule.deletedAt!=null||!RecurringSchedulePolicy.advanceReturnDue(parent,LocalDateTime.now(clock)))return null;
      CarBooking leg=ensureReturnLeg(parent);
      if(leg!=null){tryScheduledAssignmentInside(leg,schedule);notifyReturnNeeded(leg);}
      return null;
    });
  }
  private void cancelAdvanceReturn(CarBooking parent,User actor,String reason){
    if(returnLeg(parent)||parent.recurringScheduleId==null)return;
    CarBooking leg=bookings.findById(returnId(parent)).orElse(null);
    if(leg==null||!Boolean.TRUE.equals(leg.advanceScheduledReturn)||!List.of(CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,CarBookingStatus.ASSIGNED).contains(leg.status))return;
    String before=resourceSnapshot(leg);leg.status=CarBookingStatus.CANCELLED;leg.cancelledAt=LocalDateTime.now(clock);leg.closedReason=reason;clearProposal(leg);
    CarBooking saved=persist(leg);log(saved,actor,"RETURN_CANCELLED_WITH_OUTBOUND",reason+"; "+before);
    mail.sendExcept(saved,"CANCELLED",saved.requesterEmail,"Return trip cancelled",reason,"/my-car-bookings",actor);
    mail.passengerChange(saved,"Return trip cancelled",reason,actor);
  }
  private CarBooking ensureReturnLeg(CarBooking parent){
    if(!Boolean.TRUE.equals(parent.roundTrip)||returnLeg(parent))return null;
    LocalDateTime now=LocalDateTime.now(clock);
    boolean arrived=parent.status==CarBookingStatus.COMPLETED&&parent.completedAt!=null;
    boolean fixed=RecurringSchedulePolicy.fixedReturn(parent);
    boolean due=RecurringSchedulePolicy.advanceReturnDue(parent,now);
    CarBooking existing=bookings.findById(returnId(parent)).orElse(null);
    if(existing!=null){
      if(arrived&&Boolean.TRUE.equals(existing.advanceScheduledReturn)&&existing.waitingSince==null&&List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT).contains(existing.status)){
        existing.waitingSince=parent.completedAt;
        if(existing.pickupAt.isBefore(parent.completedAt)){
          String before=resourceSnapshot(existing)+"; "+scheduleText(existing);
          // Release only this passenger, never cancel other members of a shared trip.
          if(existing.status==CarBookingStatus.ASSIGNED){String key=tripKey(existing);for(CarBooking m:tripMembers(existing,activeBookings()))if(!Objects.equals(m.id,existing.id)&&(m.tripId==null||m.tripId.isBlank())){m.tripId=key;persist(m);}}
          clearAssignment(existing);clearProposal(existing);existing.status=CarBookingStatus.APPROVED;existing.requestedPickupAt=null;existing.requestedReturnAt=null;existing.preferredReturnAt=null;
          existing.pickupAt=parent.completedAt;existing.returnAt=parent.completedAt.plusHours(1);existing.scheduleAutoAssignmentFailure="Outbound arrived after planned return; arrange a new return time.";
          CarBooking saved=persist(existing);log(saved,schedulerActor(),"RETURN_REPLAN_REQUIRED","Before: "+before+"; outbound arrived: "+parent.completedAt);
          notifications.notifyCarManagersExcept(null,NotificationType.CAR_REQUESTED,"Return needs rescheduling",saved.requesterName+" arrived after the planned return time.","CAR_BOOKING",saved.id,"/car-assignments");mail.send(saved,"ASSIGNMENT_WITHDRAWN",saved.requesterEmail,"Return trip needs rescheduling","Outbound arrived after the planned return; the previous assignment is no longer valid.","/my-car-bookings");mail.passengerChange(saved,"Return trip needs rescheduling","The previous return assignment is no longer valid.",null);return saved;
        }
        return persist(existing);
      }
      return existing;
    }
    if(!arrived&&!due)return null;
    // For a future fixed return, wait until its own calendar-day window, not the outbound's.
    if(arrived&&fixed&&parent.preferredReturnAt.isAfter(now)&&!due&&!parent.preferredReturnAt.isBefore(parent.completedAt))return null;
    CarBooking leg=new CarBooking();leg.id=returnId(parent);leg.parentRequestId=parent.id;leg.roundTrip=true;
    leg.recurringScheduleId=parent.recurringScheduleId;leg.scheduleCreatedById=parent.scheduleCreatedById;
    RecurringSchedule schedule=parent.recurringScheduleId==null||recurringSchedules==null?null:recurringSchedules.findById(parent.recurringScheduleId).orElse(null);
    leg.preferredVehicleId=schedule==null?parent.preferredVehicleId:RecurringSchedulePolicy.preferredVehicle(schedule,true);
    leg.preferredDriverId=schedule==null?parent.preferredDriverId:RecurringSchedulePolicy.preferredDriver(schedule,true);
    leg.scheduleAutoAssignmentAttempted=true;leg.advanceScheduledReturn=due;
    leg.requesterId=parent.requesterId;leg.requesterName=parent.requesterName;leg.requesterEmail=parent.requesterEmail;leg.department=parent.department;
    leg.managerEmail=parent.managerEmail;leg.managerId=parent.managerId;leg.managerApprovalExempt=parent.managerApprovalExempt;
    leg.approvedAt=parent.approvedAt;leg.approvedById=parent.approvedById;leg.managerNote=parent.managerNote;
    leg.pickupLocation=parent.destination;leg.destination=parent.pickupLocation;leg.pickupLocationId=parent.destinationId;leg.destinationId=parent.pickupLocationId;
    leg.purpose=parent.purpose;leg.passengers=parent.passengers;leg.passengerDetails=parent.passengerDetails==null?null:List.copyOf(parent.passengerDetails);leg.waitingSince=arrived?parent.completedAt:null;leg.preferredReturnAt=parent.preferredReturnAt;
    leg.status=CarBookingStatus.APPROVED;
    if(due&&(!arrived||!parent.preferredReturnAt.isBefore(parent.completedAt))){
      leg.pickupAt=parent.preferredReturnAt;leg.returnAt=leg.pickupAt.plusMinutes(parent.plannedReturnDurationMinutes);
      leg.requestedPickupAt=leg.pickupAt;leg.requestedReturnAt=leg.returnAt;
      leg.scheduleAutoAssignmentAttempted=false;
    }else{
      leg.advanceScheduledReturn=false;
      if(fixed){leg.preferredReturnAt=null;leg.scheduleAutoAssignmentFailure="Fixed return time no longer feasible; arrange return manually.";}
      leg.pickupAt=leg.preferredReturnAt!=null&&leg.preferredReturnAt.isAfter(parent.completedAt)?leg.preferredReturnAt:parent.completedAt;
      leg.returnAt=leg.pickupAt.plusHours(1);
    }
    CarBooking saved=persist(leg);
    if(due)log(saved,schedulerActor(),"SCHEDULED_RETURN_CREATED","Outbound: "+parent.id+"; Return: "+scheduleText(saved));
    return saved;
  }
  List<String> completedRoundTripIds(){return bookings.findByRoundTripTrueAndStatus(CarBookingStatus.COMPLETED).stream().filter(b->!returnLeg(b)).map(b->b.id).toList();}
  private void notifyReturnNeeded(CarBooking leg){
    if(leg!=null&&leg.status==CarBookingStatus.APPROVED)mail.returnAssignmentRequired(leg);
  }
  synchronized void recoverReturnLeg(String id){write(()->{CarBooking leg=ensureReturnLeg(get(id));if(leg!=null&&(!Boolean.TRUE.equals(leg.advanceScheduledReturn)||(leg.scheduleAutoAssignmentFailure!=null&&leg.scheduleAutoAssignmentFailure.startsWith("Outbound arrived after planned return"))))notifyReturnNeeded(leg);return null;});}
  public synchronized CarBooking selfReturn(String id,DeleteBookingRequest req,User actor){
    return write(()->{
      requireCarManager(actor);CarBooking leg=get(id);checkVersion(leg,req.version());
      if(!returnLeg(leg))throw AppException.conflict("INVALID_STATUS","Only waiting return passengers can be closed this way.");
      if(Boolean.TRUE.equals(leg.advanceScheduledReturn)&&leg.waitingSince==null)throw AppException.conflict("RETURN_NOT_READY","The passenger has not completed the outbound trip.");
      status(leg,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT);
      String reason=required(req.reason(),"Reason");leg.selfReturnAt=LocalDateTime.now(clock);leg.closedReason=reason;clearProposal(leg);leg.status=CarBookingStatus.CANCELLED;
      CarBooking saved=persist(leg);log(saved,actor,"SELF_RETURN","Return arranged independently: "+reason);
      notifications.notifyUser(saved.requesterId,NotificationType.CAR_COMPLETED,"Request completed","Return arranged independently.","CAR_BOOKING",saved.id,"/my-car-bookings");mail.sendExcept(saved,"CANCELLED",saved.requesterEmail,"Return arranged independently",reason,"/my-car-bookings",actor);mail.passengerChange(saved,"Return arranged independently",reason,actor);return saved;
    });
  }
  public synchronized CarBooking finish(String id,FinishTripRequest req,User actor){
    return write(()->{
    requireCarManager(actor);
    CarBooking b=get(id);status(b,CarBookingStatus.IN_PROGRESS);
    List<CarBooking> members=tripMembers(b,activeBookings());for(CarBooking m:members)status(m,CarBookingStatus.IN_PROGRESS);
    LocalDateTime now=LocalDateTime.now(clock);CarBooking result=b;
    if(req==null || !req.driverConfirmed())throw AppException.badRequest("DRIVER_CONFIRMATION_REQUIRED","Confirm that the driver reported the trip completed.");
    LocalDateTime actual=req.completedAt()==null?now:req.completedAt();
    if(actual.isAfter(now) || members.stream().anyMatch(m->m.startedAt!=null && actual.isBefore(m.startedAt)))throw AppException.badRequest("INVALID_COMPLETION_TIME","Actual completion must be between the trip start and now.");
    String completionNote=note(req.note());if(completionNote.length()>500)throw AppException.badRequest("INVALID_FIELD","Completion note is too long.");
    for(CarBooking m:members){m.status=CarBookingStatus.COMPLETED;m.completedAt=actual;m.completionRecordedAt=now;m.completedById=actor.getId();m.driverConfirmedCompletion=true;m.completionNote=completionNote;CarBooking saved=persist(m);if(Objects.equals(saved.id,id))result=saved;
      log(saved,actor,"END_TRIP","Driver reported completion at "+actual+". Recorded at "+now+". "+completionNote);
      if(Boolean.TRUE.equals(saved.roundTrip)&&!returnLeg(saved)){
        CarBooking leg=ensureReturnLeg(saved);
        notifyReturnNeeded(leg);
        boolean assigned=leg!=null&&leg.status==CarBookingStatus.ASSIGNED;
        String returnMessage=leg==null?"Fixed return will be generated before its departure day.":assigned?"Return transport already assigned.":"Waiting for return transport.";
        String reference=leg==null?saved.id:leg.id;
        log(saved,actor,assigned?"OUTBOUND_COMPLETED_RETURN_ASSIGNED":"WAITING_FOR_RETURN","Outbound completed; "+returnMessage+" Reference: "+reference);
        notifications.notifyUser(saved.requesterId,NotificationType.CAR_COMPLETED,"Outbound completed",returnMessage,"CAR_BOOKING",reference,"/my-car-bookings");
        if(leg!=null&&!assigned)notifications.notifyCarManagersExcept(null,NotificationType.CAR_REQUESTED,"Waiting for return",saved.requesterName+" is waiting for return transport.","CAR_BOOKING",leg.id,"/car-assignments");
        // Existing completion template may imply the entire request is finished; do not send it for outbound only.
      }else{
        notifications.notifyUser(saved.requesterId,NotificationType.CAR_COMPLETED,"Trip completed","Your trip has been closed.","CAR_BOOKING",saved.id,"/my-car-bookings");
        
      }}return result;
    });
  }
  public synchronized CarBooking removeFromTrip(String id,User actor){
    return write(()->returnToAssignmentInside(id,null,false,actor).get(0));
  }
  /** Return one or all selected requests of the same unstarted trip without revoking approval. */
  public synchronized List<CarBooking> returnToAssignment(String id,ReturnToAssignmentRequest req,User actor){
    return write(()->{
      requireCarManager(actor);
      if(req==null||req.versions()==null||req.versions().isEmpty()||!req.versions().containsKey(id))
        throw AppException.badRequest("INVALID_REQUEST","Select requests to return to assignment.");
      return returnToAssignmentInside(id,req.versions(),req.wholeTrip(),actor);
    });
  }
  private List<CarBooking> returnToAssignmentInside(String id,Map<String,Long> versions,boolean wholeTrip,User actor){
    requireCarManager(actor);CarBooking b=get(id);status(b,CarBookingStatus.ASSIGNED);
    List<CarBooking> members=tripMembers(b,activeBookings());
    for(CarBooking m:members){status(m,CarBookingStatus.ASSIGNED);if(m.startedAt!=null||m.adminDeletedAt!=null)throw AppException.conflict("INVALID_STATUS","Only unstarted trips can return to assignment.");}
    Set<String> selected=versions==null?Set.of(id):versions.keySet();
    Set<String> actual=members.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet());
    if(!actual.containsAll(selected)||(wholeTrip&&!actual.equals(selected)))
      throw AppException.conflict("STALE_BOOKING","Trip membership changed. Refresh and try again.");
    if(versions!=null)for(CarBooking m:members)if(selected.contains(m.id))checkVersion(m,versions.get(m.id));
    String previousTrip=tripKey(b);
    // Preserve the old trip key for any remaining passengers, even if the anchor leaves.
    for(CarBooking m:members)if(!selected.contains(m.id)&&(m.tripId==null||m.tripId.isBlank())){m.tripId=previousTrip;persist(m);}
    List<CarBooking> saved=new ArrayList<>();
    for(CarBooking m:members)if(selected.contains(m.id)){
      String oldVehicle=m.vehicleId,oldDriver=m.driverId;
      clearAssignment(m);clearProposal(m);
      if(m.recurringScheduleId!=null)m.manualAssignmentRequired=true;
      m.status=CarBookingStatus.APPROVED;CarBooking changed=persist(m);saved.add(changed);
      log(changed,actor,"REMOVED_FROM_TRIP","Previous trip: "+previousTrip+"; vehicle: "+oldVehicle+"; driver: "+oldDriver);
      notifications.notifyUser(changed.requesterId,NotificationType.CAR_ASSIGNED,"Vehicle assignment withdrawn","Admin will arrange another trip.","CAR_BOOKING",changed.id,"/my-car-bookings");
      mail.sendExcept(changed,"ASSIGNMENT_WITHDRAWN",changed.requesterEmail,"Vehicle assignment withdrawn","Your request is approved and waiting for another vehicle.","/my-car-bookings",actor);
    mail.passengerChange(changed,"Shared car assignment withdrawn","The previous vehicle assignment is no longer valid.",actor);
    }
    if(appEvents!=null)appEvents.publish("CAR_ASSIGNMENT_WITHDRAWN");
    return saved;
  }
  public synchronized CarBooking deleteRequest(String id,DeleteBookingRequest req,User actor){
    return write(()->{
      requireCarManager(actor);
      CarBooking b=get(id);checkVersion(b,req.version());
      if(returnLeg(b))throw AppException.conflict("INVALID_STATUS","Return trips cannot be deleted. Confirm self-arranged return instead.");
      if(b.adminDeletedAt!=null)throw AppException.conflict("ALREADY_DELETED","Request has already been deleted.");
      status(b,CarBookingStatus.PENDING_APPROVAL,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,CarBookingStatus.ASSIGNED,CarBookingStatus.REJECTED,CarBookingStatus.CANCELLED,CarBookingStatus.UNABLE_TO_ASSIGN);
      String reason=required(req.reason(),"Reason");
      if(b.status==CarBookingStatus.ASSIGNED){for(CarBooking member:tripMembers(b,activeBookings()))status(member,CarBookingStatus.ASSIGNED);}
      CarBookingStatus previous=b.status;
      b.adminDeletedAt=LocalDateTime.now(clock);b.adminDeletedById=actor.getId();b.adminDeleteReason=reason;
      if(CLOSED.contains(previous)){
        CarBooking saved=persist(b);log(saved,actor,"ADMIN_DELETED","Previous status: "+previous+"; Reason: "+reason);
        notifications.notifyUser(saved.requesterId,NotificationType.CAR_CANCELLED,"Car request deleted by "+reviewerRole(actor),reason,"CAR_BOOKING",saved.id,"/my-car-bookings");
        return saved;
      }
      return cancelBooking(b,actor,true,previous);
    });
  }
  public synchronized CarBooking cancel(String id,User actor){
    return write(()->{
      CarBooking b=get(id);if(!actor.isEnabled() || (!Objects.equals(b.requesterId,actor.getId()) && !canManageCars(actor)))throw AppException.forbidden("Only requester, Car Booking Manager or Admin can cancel.");
      if(returnLeg(b))throw AppException.conflict("INVALID_STATUS","Return trips are arranged by the Car Booking Manager.");
      status(b,CarBookingStatus.PENDING_APPROVAL,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,CarBookingStatus.ASSIGNED);
      return cancelBooking(b,actor,false,b.status);
    });
  }
  private CarBooking cancelBooking(CarBooking b,User actor,boolean deleted,CarBookingStatus previous){
    b.status=CarBookingStatus.CANCELLED;b.cancelledAt=LocalDateTime.now(clock);clearProposal(b);b=persist(b);cancelAdvanceReturn(b,actor,"Outbound cancelled");
    String title=deleted?"Car request deleted by "+reviewerRole(actor):"Car request cancelled";
    String description=deleted?reviewerRole(actor)+" deleted this request. Reason: "+b.adminDeleteReason:"The car request has been cancelled.";
    log(b,actor,deleted?"ADMIN_DELETED":"CANCELLED",deleted?"Previous status: "+previous+"; Reason: "+b.adminDeleteReason:"");
    notifications.notifyUser(b.requesterId,NotificationType.CAR_CANCELLED,title,description,"CAR_BOOKING",b.id,"/my-car-bookings");
    notifications.notifyCarManagersExcept(null,NotificationType.CAR_CANCELLED,title,b.requesterName+" — "+description,"CAR_BOOKING",b.id,"/car-assignments");
    mail.sendExcept(b,"CANCELLED",b.requesterEmail,title,description,"/my-car-bookings",actor);
    mail.passengerChange(b,"Shared car request cancelled",description,actor);
    if(previous==CarBookingStatus.PENDING_APPROVAL&&!note(b.managerEmail).isEmpty())mail.sendExcept(b,"CANCELLED_MANAGER",b.managerEmail,title,description,"/manager-approvals",actor);
    if(previous!=CarBookingStatus.PENDING_APPROVAL)mail.alertAdminsExcept(b,"CANCELLED_ADMIN",title,description+" Other passengers on the shared trip are unaffected.",actor);return b;
  }
  public record VehiclePhoto(String base64) {}
  public VehiclePhoto vehiclePhoto(String id,User actor){
    requireCarManager(actor);
    return new VehiclePhoto(vehicles.findById(id).orElseThrow(()->AppException.notFound("Vehicle not found.")).photoBase64);
  }
  public VehiclePhoto bookingVehiclePhoto(String bookingId,User actor){
    CarBooking booking=get(bookingId);if(!passengerCanTrack(booking,actor))ensureCanRead(booking,actor);
    if(booking.vehicleId==null)return new VehiclePhoto(null);
    return new VehiclePhoto(vehicles.findById(booking.vehicleId).map(v->v.photoBase64).orElse(null));
  }
  public List<Vehicle> listVehicles(User actor){requireCarManager(actor);return vehicles.findAll().stream().sorted(Comparator.comparing(v->v.plateNumber)).toList();}
  public record DriverPhoto(String base64) {}
  public DriverPhoto driverPhoto(String id,User actor){
    requireCarManager(actor);
    return new DriverPhoto(drivers.findById(id).orElseThrow(()->AppException.notFound("Driver not found.")).photoBase64);
  }
  public List<Driver> listDrivers(User actor){requireCarManager(actor);return drivers.findAll().stream().sorted(Comparator.comparing(d->d.fullName)).toList();}
  public synchronized Vehicle saveVehicle(String id,VehicleRequest req,User actor){
    return write(()->{
    requireCarManager(actor);Vehicle v=id==null?new Vehicle():vehicles.findById(id).orElseThrow(()->AppException.notFound("Vehicle not found."));
    if(req.seats()<1)throw AppException.badRequest("INVALID_SEATS","At least one seat required.");
    if(id!=null && !req.active() && bookings.findByStatusInOrderByCreatedAtDesc(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)).stream().anyMatch(b->Objects.equals(b.vehicleId,id)))throw AppException.conflict("RESOURCE_IN_USE","Reassign or complete active trips before deactivating this vehicle.");
    if(id!=null){Map<String,Long> occupied=new HashMap<>();for(CarBooking b:activeBookings())if(activeTrip(b) && Objects.equals(b.vehicleId,id))occupied.merge(tripKey(b),(long)b.passengers,Long::sum);
      if(occupied.values().stream().anyMatch(n->n>req.seats()))throw AppException.conflict("CAPACITY","Passenger seats cannot be reduced below an active trip's passenger count.");}
    String plate=required(req.plateNumber(),"Plate number").toUpperCase(Locale.ROOT);
    if(vehicles.findAll().stream().anyMatch(x->x.plateNumber!=null && x.plateNumber.equalsIgnoreCase(plate) && !Objects.equals(x.id,v.id)))
      throw AppException.conflict("PLATE_EXISTS","Vehicle plate already exists.");
    v.plateNumber=plate;v.name=required(req.name(),"Vehicle name");v.type=note(req.type());v.seats=req.seats();v.active=req.active();
    if(req.photoBase64()!=null)v.photoBase64=VehiclePhotoValidator.normalize(req.photoBase64());
    return vehicles.save(v);
    });
  }
  public synchronized Driver saveDriver(String id,DriverRequest req,User actor){
    return write(()->{
    requireCarManager(actor);Driver d=id==null?new Driver():drivers.findById(id).orElseThrow(()->AppException.notFound("Driver not found."));
    if(id!=null && !req.active() && bookings.findByStatusInOrderByCreatedAtDesc(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)).stream().anyMatch(b->Objects.equals(b.driverId,id)))throw AppException.conflict("RESOURCE_IN_USE","Reassign or complete active trips before deactivating this driver.");
    d.fullName=required(req.fullName(),"Driver name");d.employeeCode=note(req.employeeCode()).isBlank()?null:note(req.employeeCode());
    d.email=note(req.email());if(!d.email.isBlank() && !d.email.matches("(?i)^[^\\s@<>]+@[^\\s@<>]+\\.[^\\s@<>]+$"))
      throw AppException.badRequest("INVALID_EMAIL","Driver email is not valid.");
    d.phone=note(req.phone());d.licenseNumber=note(req.licenseNumber());d.active=req.active();
    if(req.photoBase64()!=null)d.photoBase64=VehiclePhotoValidator.normalizeDriver(req.photoBase64());
    return drivers.save(d);
    });
  }
  public synchronized void deleteVehicle(String id,User actor){
    write(()->{
    requireCarManager(actor);if(bookings.findAll().stream().anyMatch(b->Objects.equals(b.vehicleId,id)))throw AppException.conflict("USED_RESOURCE","Vehicle has booking history; deactivate instead.");
    vehicles.deleteById(id);
    return null;
    });
  }
  public synchronized void deleteDriver(String id,User actor){
    write(()->{
    requireCarManager(actor);if(bookings.findAll().stream().anyMatch(b->Objects.equals(b.driverId,id)))throw AppException.conflict("USED_RESOURCE","Driver has booking history; deactivate instead.");
    drivers.deleteById(id);
    return null;
    });
  }
}
