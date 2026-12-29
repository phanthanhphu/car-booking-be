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
  private CarLocationRepository corridorLocations;
  @org.springframework.beans.factory.annotation.Autowired
  void configureCorridorLocations(CarLocationRepository repository){this.corridorLocations=repository;}
  private Map<String,Integer> corridorRanks(){
    Map<String,Integer> ranks=new HashMap<>();
    if(corridorLocations!=null)for(CarLocation location:corridorLocations.findAll())if(location.active&&LocationOrderPolicy.validOrder(location.sortOrder))ranks.put("id:"+location.id,location.sortOrder);
    return ranks;
  }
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
  private <T> T write(java.util.function.Supplier<T> work){
    java.util.function.Supplier<T> scoped=()->CarMailService.inOperation(work);
    T result=writeGate==null?scoped.get():writeGate.execute(scoped);
    // A final invalidation after the entire business operation, not only individual document saves.
    // A failed/no-op automatic start must not generate repeated events.
    if(appEvents!=null&&result!=null&&!Boolean.FALSE.equals(result))appEvents.publish("CAR_BOOKING_CHANGED");
    return result;
  }
  public CarBookingService(CarBookingRepository b,CarAuditRepository a,VehicleRepository v,DriverRepository d,
                           UserRepository u,CarMailService m,Clock clock,NotificationService notifications,MailConfigService mailConfig){bookings=b;audit=a;vehicles=v;drivers=d;users=u;mail=m;this.clock=clock;this.notifications=notifications;this.mailConfig=mailConfig;}
  private static String required(String value,String field){
    if(value==null || value.isBlank())throw AppException.badRequest("REQUIRED_FIELD",field+" is required.");
    String s=value.trim();if(s.length()>500)throw AppException.badRequest("INVALID_FIELD",field+" is too long.");return s;
  }
  private static String note(String s){return s==null?"":s.trim();}
  private CarBooking get(String id){return bookings.findById(id).orElseThrow(()->AppException.notFound("Car booking not found."));}
  private boolean canManageCars(User user){return user!=null && user.isEnabled() && user.getRole()!=null && user.getRole().canManageCars();}
  private TripTimelineRepository timelines;
  @org.springframework.beans.factory.annotation.Autowired
  void configureTimelines(TripTimelineRepository repository){this.timelines=repository;}
  public record ProgressStop(String key,String name,LocalDateTime arrivalAt,LocalDateTime departureAt) {}
  public record ProgressTrip(String id,String tripKey,String vehicleId,String plate,String driverId,String driver,
                             String status,LocalDateTime start,LocalDateTime end,List<ProgressStop> stops) {}
  public record ProgressBoard(LocalDateTime serverNow,List<ProgressTrip> trips,int invalidRoutes) {}

  // Only published trips. Passenger data stays behind the existing timeline permission checks.
  public ProgressBoard progress(java.time.LocalDate from,java.time.LocalDate to,User actor){
    requireCarManager(actor);
    if(from==null||to==null||from.isAfter(to)||to.equals(java.time.LocalDate.MAX))
      throw AppException.badRequest("INVALID_RANGE","Invalid date range.");
    LocalDateTime start=from.atStartOfDay(), end=to.plusDays(1).atStartOfDay();
    var matches=bookings.findByStatusInAndPickupAtLessThanAndReturnAtGreaterThanOrderByPickupAtAscIdAsc(
        List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS,CarBookingStatus.COMPLETED),end,start);
    Set<String> keys=new HashSet<>();
    for(var b:matches)if(timelineVisible(b)){
      keys.add(tripKey(b));
      if(b.continuationOfTripId!=null)keys.add(b.continuationOfTripId);
    }
    List<ProgressTrip> trips=new ArrayList<>();
    int invalidRoutes=0;
    if(!keys.isEmpty()){
      // Include the rest of a shared/overnight itinerary without a query per trip.
      Map<String,List<CarBooking>> families=new LinkedHashMap<>();
      for(var b:bookings.findProgressMembers(keys))if(timelineVisible(b)){
        String family=b.continuationOfTripId==null?tripKey(b):b.continuationOfTripId;
        families.computeIfAbsent(family,k->new ArrayList<>()).add(b);
      }
      for(var family:families.values()){
        Set<String> seen=new HashSet<>();
        for(var b:family){
          if(b.pickupAt==null||b.returnAt==null||!b.pickupAt.isBefore(end)||!b.returnAt.isAfter(start))continue;
          if(!seen.add(timelineKey(b,family)))continue;
          TimelineData data;
          try{data=timelineData(b,family,Map.of());}
          catch(AppException ex){
            if(!"TIMELINE_ROUTE".equals(ex.getCode()))throw ex;
            invalidRoutes++;
            continue;
          }
          var members=data.members();
          var first=members.get(0);
          var begin=members.stream().map(m->m.pickupAt).filter(Objects::nonNull).min(LocalDateTime::compareTo).orElseThrow();
          var finish=members.stream().map(m->m.returnAt).filter(Objects::nonNull).max(LocalDateTime::compareTo).orElseThrow();
          List<ProgressStop> stops=new ArrayList<>();
          for(var stop:data.route()){
            String key=stop.key();
            var arrival=members.stream().map(m->PlannedStopPolicy.time(m.plannedStops,key,true,null))
                .filter(Objects::nonNull).min(LocalDateTime::compareTo).orElse(null);
            var departure=members.stream().map(m->PlannedStopPolicy.time(m.plannedStops,key,false,null))
                .filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);
            if(stops.isEmpty())departure=begin;
            if(stops.size()==data.route().size()-1)arrival=finish;
            stops.add(new ProgressStop(key,stop.name(),arrival,departure));
          }
          String state=members.stream().allMatch(m->m.status==CarBookingStatus.COMPLETED)?"COMPLETED":
              members.stream().anyMatch(m->m.status==CarBookingStatus.IN_PROGRESS)?"IN_PROGRESS":"ASSIGNED";
          trips.add(new ProgressTrip(first.id,data.key(),first.vehicleId,first.assignedVehiclePlate,first.driverId,
              first.assignedDriverName,state,begin,finish,stops));
        }
      }
    }
    trips.sort(Comparator.comparing(ProgressTrip::start).thenComparing(ProgressTrip::id));
    return new ProgressBoard(LocalDateTime.now(clock),trips,invalidRoutes);
  }
  public record TimelineStop(String key,String name,LocalDateTime arrivalAt,LocalDateTime departureAt,List<String> pickups,List<String> dropoffs,LocalDateTime plannedArrivalAt,LocalDateTime plannedDepartureAt) {}
  public record TimelinePassenger(String bookingId,String name,String pickup,String destination,String pickupKey,String dropoffKey,LocalDateTime departureAt,LocalDateTime arrivalAt,String status) {}
  public record TimelineView(String tripKey,Long version,Map<String,Long> bookingVersions,boolean canEdit,String vehiclePlate,String vehicleName,String driverName,String status,LocalDateTime serverNow,List<TimelineStop> stops,List<TimelinePassenger> passengers) {}
  public record TimelineUpdate(Long version,Map<String,Long> bookingVersions,List<TripTimelinePolicy.Moment> moments,String reason,boolean confirmed) {}
  private record TimelineData(String key,List<CarBooking> members,List<TripRoutePolicy.Stop> route,TripTimeline stored,List<TripTimelinePolicy.Moment> moments) {}
  private boolean timelineVisible(CarBooking b){return b.adminDeletedAt==null&&!DispatchVisibility.pending(b)&&List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS,CarBookingStatus.COMPLETED).contains(b.status)&&b.vehicleId!=null;}
  private List<TripRoutePolicy.Stop> physicalRoute(CarBooking b){return b.tripRoute==null||b.tripRoute.isEmpty()?routeOf(b).stops():b.tripRoute;}
  private boolean timelineJoinable(CarBooking child,List<TripRoutePolicy.Stop> parent){
    if(child.continuationOfTripId==null)return false;
    if(child.runningJoinKind!=null)return true;
    List<String> a=parent.stream().map(TripRoutePolicy.Stop::key).toList(),c=physicalRoute(child).stream().map(TripRoutePolicy.Stop::key).toList();
    return !a.isEmpty()&&c.size()>1&&a.get(a.size()-1).equals(c.get(0))&&c.subList(1,c.size()).stream().noneMatch(a::contains);
  }
  private String timelineKey(CarBooking b,List<CarBooking> all){
    if(b.continuationOfTripId==null)return tripKey(b);
    CarBooking parent=all.stream().filter(m->Objects.equals(tripKey(m),b.continuationOfTripId)&&timelineVisible(m)).findFirst().orElse(null);
    return parent!=null&&timelineJoinable(b,physicalRoute(parent))?tripKey(parent):tripKey(b);
  }
  private List<CarBooking> timelineRows(CarBooking b){
    List<CarBooking> all=new ArrayList<>(bookings.findTimelineMembers(tripKey(b)));
    if(b.continuationOfTripId!=null)for(CarBooking m:bookings.findTimelineMembers(b.continuationOfTripId))if(all.stream().noneMatch(x->Objects.equals(x.id,m.id)))all.add(m);
    if(all.stream().noneMatch(x->Objects.equals(x.id,b.id)))all.add(b);return all;
  }
  private TimelineData timelineData(CarBooking b,List<CarBooking> all,Map<String,TripTimeline> storedByKey){
    String key=timelineKey(b,all);
    List<CarBooking> members=all.stream().filter(this::timelineVisible).filter(m->Objects.equals(timelineKey(m,all),key)).sorted(Comparator.comparing((CarBooking m)->!Objects.equals(tripKey(m),key)).thenComparing(m->m.pickupAt,Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(m->m.id)).toList();
    if(members.isEmpty())throw AppException.conflict("INVALID_STATUS","No published itinerary for this trip.");
    List<TripRoutePolicy.Stop> route=new ArrayList<>(physicalRoute(members.get(0)));
    try{
      if(route.size()<2||route.stream().map(TripRoutePolicy.Stop::key).distinct().count()!=route.size())throw new IllegalArgumentException("Repeated stops require separate legs.");
      Map<String,Integer> ranks=null;
      for(CarBooking m:members){List<TripRoutePolicy.Stop> next=physicalRoute(m);if(next.equals(route))continue;
        if(ranks==null)ranks=corridorRanks();route=TripTimelinePolicy.combine(route,next,ranks);}
    }catch(IllegalArgumentException e){throw AppException.conflict("TIMELINE_ROUTE",e.getMessage());}
    TripTimeline stored=storedByKey==null?timelines.findById(key).orElse(null):storedByKey.get(key);
    Map<String,TripTimelinePolicy.Moment> known=new HashMap<>();
    if(stored!=null&&stored.moments!=null)for(var m:stored.moments)known.put(m.key(),m);
    List<String> keys=route.stream().map(TripRoutePolicy.Stop::key).toList();
    List<String> recorded=stored==null||stored.moments==null?List.of():stored.moments.stream().filter(m->m.arrivalAt()!=null||m.departureAt()!=null).map(TripTimelinePolicy.Moment::key).toList();
    int prev=-1;for(String k:recorded){int index=keys.indexOf(k);if(index<=prev)throw AppException.conflict("TIMELINE_ROUTE","Recorded stops no longer match the itinerary; contact Admin.");prev=index;}
    Map<String,Set<LocalDateTime>> starts=new HashMap<>(),ends=new HashMap<>();
    for(CarBooking m:members){
      List<TripRoutePolicy.Stop> own=physicalRoute(m);if(own.size()<2)continue;
      if(m.startedAt!=null&&!Boolean.TRUE.equals(m.startedAutomatically))starts.computeIfAbsent(own.get(0).key(),k->new HashSet<>()).add(m.startedAt);
      if(m.status==CarBookingStatus.COMPLETED&&m.completedAt!=null&&Boolean.TRUE.equals(m.driverConfirmedCompletion))ends.computeIfAbsent(own.get(own.size()-1).key(),k->new HashSet<>()).add(m.completedAt);
    }
    List<TripTimelinePolicy.Moment> moments=new ArrayList<>();
    for(int i=0;i<keys.size();i++){String k=keys.get(i);var old=known.get(k);LocalDateTime arrival=old==null?null:old.arrivalAt(),departure=old==null?null:old.departureAt();
      if(arrival==null&&i>0&&ends.getOrDefault(k,Set.of()).size()==1)arrival=ends.get(k).iterator().next();
      if(departure==null&&i<keys.size()-1&&starts.getOrDefault(k,Set.of()).size()==1)departure=starts.get(k).iterator().next();
      moments.add(new TripTimelinePolicy.Moment(k,arrival,departure));}
    return new TimelineData(key,members,List.copyOf(route),stored,List.copyOf(moments));
  }
  private static TripTimelinePolicy.Moment timelineMoment(TimelineData d,String key){return d.moments().stream().filter(m->Objects.equals(m.key(),key)).findFirst().orElse(new TripTimelinePolicy.Moment(key,null,null));}
  private static String pickupKey(CarBooking b){return new TripRoutePolicy.Stop(b.pickupLocationId,b.pickupLocation).key();}
  private static String dropoffKey(CarBooking b){return new TripRoutePolicy.Stop(b.destinationId,b.destination).key();}
  private List<String> timelineNames(CarBooking b,User actor,boolean sharedOnly){
    if(b.passengerDetails==null||b.passengerDetails.isEmpty())return sharedOnly?List.of():List.of(Objects.toString(b.requesterName,"—"));
    return b.passengerDetails.stream().filter(Objects::nonNull).filter(p->!sharedOnly||PassengerAccess.email(p.email()).equals(PassengerAccess.email(actor.getEmail()))).map(p->Objects.toString(p.fullName(),"—")).toList();
  }
  private Map<String,Long> timelineVersions(TimelineData d){Map<String,Long> out=new LinkedHashMap<>();for(CarBooking m:d.members())out.put(m.id,m.version);return out;}
  private boolean timelineEditable(TimelineData d){return d.members().stream().anyMatch(m->m.status==CarBookingStatus.IN_PROGRESS||m.status==CarBookingStatus.COMPLETED);}
  private TimelineView timelineView(CarBooking b,TimelineData d,User actor){
    boolean manager=canManageCars(actor),sharedOnly=!manager&&passengerCanTrack(b,actor)&&!Objects.equals(b.requesterId,actor.getId())&&!designatedManager(b,actor);
    List<CarBooking> visible=manager?d.members():List.of(b);
    List<String> keys=manager?d.route().stream().map(TripRoutePolicy.Stop::key).toList():routeOf(b).stops().stream().map(TripRoutePolicy.Stop::key).toList();
    List<TimelineStop> stops=new ArrayList<>();
    for(var s:d.route())if(keys.contains(s.key())){var m=timelineMoment(d,s.key());List<String> pickups=new ArrayList<>(),dropoffs=new ArrayList<>();
      for(CarBooking leg:visible){if(pickupKey(leg).equals(s.key()))pickups.addAll(timelineNames(leg,actor,sharedOnly));if(dropoffKey(leg).equals(s.key()))dropoffs.addAll(timelineNames(leg,actor,sharedOnly));}
      stops.add(new TimelineStop(s.key(),s.name(),!manager&&pickupKey(b).equals(s.key())?null:m.arrivalAt(),!manager&&dropoffKey(b).equals(s.key())?null:m.departureAt(),pickups,dropoffs,!manager&&pickupKey(b).equals(s.key())?null:PlannedStopPolicy.time(b.plannedStops,s.key(),true,null),!manager&&dropoffKey(b).equals(s.key())?null:PlannedStopPolicy.time(b.plannedStops,s.key(),false,null)));}
    List<TimelinePassenger> passengers=new ArrayList<>();
    for(CarBooking leg:visible){var depart=timelineMoment(d,pickupKey(leg)).departureAt();var arrive=timelineMoment(d,dropoffKey(leg)).arrivalAt();
      for(String name:timelineNames(leg,actor,sharedOnly))passengers.add(new TimelinePassenger(leg.id,name,leg.pickupLocation,leg.destination,pickupKey(leg),dropoffKey(leg),leg.startedAt==null?null:depart,leg.status==CarBookingStatus.COMPLETED?arrive:null,leg.status.name()));}
    String state=d.members().stream().anyMatch(m->m.status==CarBookingStatus.IN_PROGRESS)?"IN_PROGRESS":d.members().stream().allMatch(m->m.status==CarBookingStatus.COMPLETED)?"COMPLETED":"ASSIGNED";
    return new TimelineView(d.key(),manager&&d.stored()!=null?d.stored().version:null,manager?timelineVersions(d):Map.of(),manager&&timelineEditable(d),b.assignedVehiclePlate,b.assignedVehicleName,b.assignedDriverName,manager?state:b.status.name(),LocalDateTime.now(clock),stops,passengers);
  }
  public TimelineView timeline(String id,User actor){CarBooking b=get(id);if(!passengerCanTrack(b,actor))ensureCanRead(b,actor);if(!timelineVisible(b))throw AppException.conflict("INVALID_STATUS","Timeline is available after dispatch approval.");return timelineView(b,timelineData(b,timelineRows(b),null),actor);}
  public synchronized TimelineView updateTimeline(String id,TimelineUpdate req,User actor){return write(()->{
    requireCarManager(actor);CarBooking b=get(id);if(!timelineVisible(b))throw AppException.conflict("INVALID_STATUS","Timeline is unavailable.");
    TimelineData d=timelineData(b,timelineRows(b),null);if(!timelineEditable(d))throw AppException.conflict("INVALID_STATUS","Actual times can only be recorded for started or completed trips.");
    if(req==null||!req.confirmed())throw AppException.badRequest("DRIVER_CONFIRMATION_REQUIRED","Confirm that these are actual times reported by the driver.");
    if(!Objects.equals(req.version(),d.stored()==null?null:d.stored().version)||!Objects.equals(req.bookingVersions(),timelineVersions(d)))throw AppException.conflict("STALE_TIMELINE","Trip or timeline changed. Reload before saving.");
    String reason=required(req.reason(),"Reason");
    validateTimelineChange(d,req.moments());
    if(d.stored()!=null&&Objects.equals(d.stored().moments,req.moments()))return timelineView(b,d,actor);
    TripTimeline record=d.stored()==null?new TripTimeline():d.stored();record.id=d.key();record.route=d.route();record.moments=List.copyOf(req.moments());record.lastReason=reason;record.updatedBy=actor.getId();record.updatedAt=LocalDateTime.now(clock);
    try{record=timelines.save(record);}catch(org.springframework.dao.OptimisticLockingFailureException|org.springframework.dao.DuplicateKeyException e){throw AppException.conflict("STALE_TIMELINE","Another user updated this timeline. Reload and try again.");}
    TimelineData saved=new TimelineData(d.key(),d.members(),d.route(),record,record.moments);
    for(CarBooking affected:d.members()){
      log(affected,actor,"TIMELINE_UPDATED","Lý do: "+reason+" | Trước: "+ClosedRoutePolicy.describeTimes(d.route(),d.moments())+" | Sau: "+ClosedRoutePolicy.describeTimes(saved.route(),saved.moments()));
    }
    notifyTimeChanges(d,saved,actor);
    return timelineView(b,saved,actor);
  });}
  private void validateTimelineChange(TimelineData d,List<TripTimelinePolicy.Moment> moments){
    try{TripTimelinePolicy.validate(d.route().stream().map(TripRoutePolicy.Stop::key).toList(),moments,LocalDateTime.now(clock));}catch(IllegalArgumentException e){throw AppException.badRequest("INVALID_TIMELINE",e.getMessage());}
    for(int i=0;i<d.moments().size();i++){var old=d.moments().get(i);var next=moments.get(i);if(old.arrivalAt()!=null&&next.arrivalAt()==null||old.departureAt()!=null&&next.departureAt()==null)throw AppException.badRequest("INVALID_TIMELINE","Correct recorded times instead of deleting them.");}
    if(moments.stream().noneMatch(m->m.arrivalAt()!=null||m.departureAt()!=null))throw AppException.badRequest("INVALID_TIMELINE","Record at least one actual time.");
    validateOtherLegTimes(d,moments);
  }
  private void notifyTimeChanges(TimelineData d,TimelineData saved,User actor){
    for(CarBooking leg:saved.members()){
      CarBooking prior=d.members().stream().filter(m->m.id.equals(leg.id)).findFirst().orElseThrow();
      if(leg.startedAt==null)continue;
      var oldStart=timelineMoment(d,pickupKey(prior)).departureAt();var oldEnd=timelineMoment(d,dropoffKey(prior)).arrivalAt();
      var newStart=timelineMoment(saved,pickupKey(leg)).departureAt();var newEnd=timelineMoment(saved,dropoffKey(leg)).arrivalAt();
      if(Objects.equals(oldStart,newStart)&&Objects.equals(oldEnd,newEnd))continue;
      String message="Actual travel times were updated by dispatch. Please review Trip Timeline in My Car Requests. This does not change the approved schedule.";
      if(!Objects.equals(leg.requesterId,actor.getId()))notifications.notifyUser(leg.requesterId,NotificationType.BOOKING_UPDATED,"Actual trip timeline updated",message,"CAR_BOOKING",leg.id,"/my-car-bookings");
      mail.sendExcept(leg,"TIMELINE_UPDATED",leg.requesterEmail,"Actual trip timeline updated",message,"/my-car-bookings",actor);
      mail.passengerChange(leg,"Actual trip timeline updated",message,actor);
    }
  }
  private void validateOtherLegTimes(TimelineData data,List<TripTimelinePolicy.Moment> moments){
    for(CarBooking m:data.members()){
      if(!Boolean.TRUE.equals(m.roundTrip))continue;
      boolean back=returnLeg(m);
      CarBooking other=bookings.findById(back?m.parentRequestId:returnId(m)).orElse(null);
      if(other==null||other.adminDeletedAt!=null||other.status!=CarBookingStatus.COMPLETED)continue;
      TimelineData paired=timelineData(other,timelineRows(other),null);
      for(var moment:moments){
        if(!moment.key().equals(back?pickupKey(m):dropoffKey(m)))continue;
        LocalDateTime arrival=back?timelineMoment(paired,dropoffKey(other)).arrivalAt():moment.arrivalAt();
        LocalDateTime departure=back?moment.departureAt():timelineMoment(paired,pickupKey(other)).departureAt();
        if(arrival!=null&&departure!=null&&departure.isBefore(arrival))
          throw AppException.badRequest("INVALID_TIMELINE","Return departure cannot precede outbound arrival.");
      }
    }
  }
  private List<CarBooking> withExpenseTimeline(List<CarBooking> rows){
    if(timelines==null)return rows;
    Map<String,TripTimeline> records=new HashMap<>();for(TripTimeline t:timelines.findAll())records.put(t.id,t);
    Map<String,List<CarBooking>> byTrip=new HashMap<>();for(CarBooking row:rows)byTrip.computeIfAbsent(tripKey(row),k->new ArrayList<>()).add(row);
    Map<String,List<CarBooking>> byParent=new HashMap<>();for(CarBooking row:rows)if(row.continuationOfTripId!=null)byParent.computeIfAbsent(row.continuationOfTripId,k->new ArrayList<>()).add(row);
    Map<String,TimelineData> cache=new HashMap<>();List<CarBooking> out=new ArrayList<>();
    for(CarBooking row:rows){CarBooking b=row.detachedView();
      if(b.status==CarBookingStatus.COMPLETED&&b.adminDeletedAt==null&&b.vehicleId!=null){
        try{List<CarBooking> candidates=new ArrayList<>(byTrip.getOrDefault(tripKey(b),List.of()));candidates.addAll(byParent.getOrDefault(tripKey(b),List.of()));
          if(b.continuationOfTripId!=null){for(CarBooking leg:byTrip.getOrDefault(b.continuationOfTripId,List.of()))if(!candidates.contains(leg))candidates.add(leg);for(CarBooking leg:byParent.getOrDefault(b.continuationOfTripId,List.of()))if(!candidates.contains(leg))candidates.add(leg);}
          String key=timelineKey(b,candidates);TimelineData d=cache.computeIfAbsent(key,k->timelineData(b,candidates,records));
          var departure=timelineMoment(d,pickupKey(b)).departureAt();var arrival=timelineMoment(d,dropoffKey(b)).arrivalAt();
          b.timelineActualPickupAt=departure;b.timelineActualDropoffAt=arrival;
          boolean chronological=true;try{TripTimelinePolicy.validate(d.route().stream().map(TripRoutePolicy.Stop::key).toList(),d.moments(),LocalDateTime.now(clock));}catch(IllegalArgumentException e){chronological=false;}
          b.timelineVerified=chronological&&d.stored()!=null&&d.stored().moments!=null&&d.stored().moments.stream().anyMatch(m->m.key().equals(pickupKey(b))&&m.departureAt()!=null)&&d.stored().moments.stream().anyMatch(m->m.key().equals(dropoffKey(b))&&m.arrivalAt()!=null)&&b.startedAt!=null&&Boolean.TRUE.equals(b.driverConfirmedCompletion)&&departure!=null&&arrival!=null&&!arrival.isBefore(departure);
        }catch(org.bsl.carbooking.exception.AppException e){b.timelineVerified=false;}
      }out.add(b);
    }return out;
  }
  private void requireDispatchManager(User user){if(!canManageCars(user)||!user.getRole().canReviewDispatch())throw AppException.forbidden("Dispatch manager approval required.");}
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
    return DispatchVisibility.publicView(b);
  }
  private void requireManager(CarBooking b,User user){
    if(!eligibleReviewer(user))throw AppException.forbidden("Manager permission required.");
    if(Objects.equals(b.requesterId,user.getId()))throw AppException.forbidden("You cannot review your own request.");
    if(user.getRole()!=Role.ADMIN&&!designatedManager(b,user))throw AppException.forbidden("Only the manager named in this request may approve or reject it.");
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
    if(activity!=null)activity.record(b,event.createdAt);
  }
  private BookingActivity activity;
  @org.springframework.beans.factory.annotation.Autowired
  void configureActivity(BookingActivity activity){this.activity=activity;}

  private CarBooking persist(CarBooking b){
    b.lastActionAt=LocalDateTime.now(clock);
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
    if(user==null||!user.isEnabled()||user.getRole()==null||user.getRole()==Role.VIEWER)throw AppException.forbidden("Read-only or disabled users cannot create requests.");
    return new RequestPolicy(user.getRole()!=Role.CAR_DISPATCHER);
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
  private static final List<CarBookingStatus> PASSENGER_BUSY = PassengerReservationPolicy.BUSY;
  private static AppException passengerConflict(boolean duplicate){
    return AppException.conflict("PASSENGER_TIME_CONFLICT",duplicate?"The same passenger appears more than once in the selected requests.":"A passenger has another request overlapping their pickup and drop-off times.");
  }
  private static LocalDateTime passengerPickup(CarBooking b,List<PlannedStopPolicy.Moment> stops,LocalDateTime fallback){return PlannedStopPolicy.time(stops,pickupKey(b),false,fallback);}
  private static LocalDateTime passengerArrival(CarBooking b,List<PlannedStopPolicy.Moment> stops,LocalDateTime fallback){return PlannedStopPolicy.time(stops,dropoffKey(b),true,fallback);}
  private void validatePassengerWindow(List<PassengerSchedulePolicy.Identity> passengers,LocalDateTime pickup,LocalDateTime end,Set<String> excluded){
    if(PassengerSchedulePolicy.hasDuplicates(passengers))throw passengerConflict(true);
    if(pickup!=null&&end!=null)for(CarBooking other:activeBookings())if(!excluded.contains(other.id)&&DispatchVisibility.pending(other)&&Boolean.TRUE.equals(other.sameReturnResources)&&other.confirmedReturnPickupAt!=null&&other.confirmedReturnArrivalAt!=null&&PassengerSchedulePolicy.windowsOverlap(pickup,end,other.confirmedReturnPickupAt,other.confirmedReturnArrivalAt)&&PassengerSchedulePolicy.overlaps(passengers,PassengerSchedulePolicy.identities(other)))throw passengerConflict(false);
    if(passengers.isEmpty()||pickup==null||end==null||!end.isAfter(pickup))return;
    // Stored trip endpoints form a broad query; narrow the result to the actual passenger leg.
    for(CarBooking other:bookings.findByStatusInAndPickupAtLessThanAndReturnAtGreaterThanOrderByPickupAtAscIdAsc(PASSENGER_BUSY,end,pickup)){
      if(excluded.contains(other.id)||!PassengerReservationPolicy.blocks(other.status)||other.pickupAt==null||other.returnAt==null)continue;
      LocalDateTime otherPickup=passengerPickup(other,other.plannedStops,other.pickupAt),otherEnd=passengerArrival(other,other.plannedStops,other.returnAt);
      if(PassengerSchedulePolicy.windowsOverlap(pickup,end,otherPickup,otherEnd)&&PassengerSchedulePolicy.overlaps(passengers,PassengerSchedulePolicy.identities(other)))throw passengerConflict(false);
    }
  }
  private void validatePassengerWindows(List<CarBooking> members,LocalDateTime pickup,LocalDateTime end){
    validatePassengerWindows(members,pickup,end,members.isEmpty()?null:members.get(0).plannedStops);
  }
  private void validatePassengerWindows(List<CarBooking> members,LocalDateTime pickup,LocalDateTime end,List<PlannedStopPolicy.Moment> stops){
    Set<String> excluded=new HashSet<>();List<PassengerSchedulePolicy.Identity> passengers=new ArrayList<>();
    for(CarBooking m:members){excluded.add(m.id);passengers.addAll(PassengerSchedulePolicy.identities(m));}
    // Preserve the existing prohibition on listing the same traveller twice in a shared trip.
    if(PassengerSchedulePolicy.hasDuplicates(passengers))throw passengerConflict(true);
    for(CarBooking m:members)validatePassengerWindow(PassengerSchedulePolicy.identities(m),passengerPickup(m,stops,pickup),passengerArrival(m,stops,end),excluded);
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
    return write(()->{
      RequestPolicy policy=requestPolicy(user);
      // Role is determined on the server. All regular requests use this entry point.
      // Dispatcher requests skip demand approval but never the first dispatch review.
      return createInside(req,user,null,null,null,false,!policy.managerEmailRequired());
    });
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
      RequestPolicy policy=new RequestPolicy(s.externalRequester||!RecipientApprovalPolicy.isExempt(owner.getEmail(),mailConfig.bookingRecipients()));
      User approver=null;
      if(policy.managerEmailRequired()){
        String authorizedBy=s.approvedById!=null?s.approvedById:s.createdById;
        approver=users.findById(authorizedBy).orElseThrow(()->AppException.forbidden("Schedule creator unavailable. Ask a fleet manager to edit the schedule."));
        if(!approver.isEnabled()||approver.getRole()==null||!(approver.getRole()==Role.ADMIN||approver.getRole().canReviewDispatch()||approver.isCanManageSchedules()))
          throw AppException.forbidden("Schedule management permission required.");
        if(Objects.equals(approver.getId(),owner.getId()))throw AppException.forbidden("You cannot pre-approve your own schedule.");
      }
      LocalDateTime start=date.atTime(s.departureTime);
      CreateRequest req=locations.resolveRequest(new LocationBookingRequest(start,start.plusMinutes(s.durationMinutes),s.pickupLocationId,s.destinationId,s.purpose,null,s.passengers,s.roundTrip,null));
      CarBooking created=createInside(req,owner,s,id,approver);
      tryScheduledAssignmentInside(created,s);
      if(created.status==CarBookingStatus.APPROVED)mail.alertAdminsExcept(created,"READY_TO_ASSIGN","Car request - assignment needed","Please allocate a car and driver.",approver);
      return null;
    });
  }
  public synchronized CarBooking createSpecial(CreateRequest req,User actor){
    return write(()->{requireCarManager(actor);return createInside(req,actor,null,null,null,true);});
  }
  private CarBooking createInside(CreateRequest req,User user,RecurringSchedule schedule,String id,User approver){return createInside(req,user,schedule,id,approver,false);}
  private CarBooking createInside(CreateRequest req,User user,RecurringSchedule schedule,String id,User approver,boolean special){return createInside(req,user,schedule,id,approver,special,false);}
  private CarBooking createInside(CreateRequest req,User user,RecurringSchedule schedule,String id,User approver,boolean special,boolean operational){
    boolean exempt=schedule!=null&&!schedule.externalRequester&&RecipientApprovalPolicy.isExempt(user.getEmail(),mailConfig.bookingRecipients());
    boolean preapproved=approver!=null;
    boolean ready=exempt||preapproved||special||operational;
    validateFutureTimes(req.pickupAt(),initialEnd(req));
    validatePassengers(req.passengers());
    var passengerDetails=schedule==null?validatePassengerDetails(req,user.getFullName(),user.getEmail(),user.getDepartment()):null;
    validatePassengerWindow(PassengerSchedulePolicy.identities(passengerDetails,user.getId(),user.getFullName(),user.getEmail(),user.getDepartment()),req.pickupAt(),initialEnd(req),Set.of());
    String managerEmail=ready?null:normalizeManagerEmail(req.managerEmail(),user);
    if(schedule==null&&managerEmail!=null&&employeeDirectory!=null)employeeDirectory.requireManager(managerEmail,user);
    User manager=resolveManager(managerEmail,user);
    CarBooking b=new CarBooking();b.id=id;if(schedule!=null){b.recurringScheduleId=schedule.id;b.preferredVehicleId=schedule.preferredVehicleId;b.preferredDriverId=schedule.preferredDriverId;b.scheduleCreatedById=schedule.createdById;b.scheduleAutoAssignmentAttempted=false;}b.requesterId=user.getId();b.requesterName=user.getFullName();b.requesterEmail=user.getEmail();b.department=user.getDepartment();
    b.managerEmail=managerEmail;b.managerId=manager==null?null:manager.getId();b.managerApprovalExempt=exempt||special||operational;b.specialRequest=special;b.operationalDispatchRequest=operational?Boolean.TRUE:null;setJourneyOptions(b,req);b.pickupAt=req.pickupAt();b.returnAt=initialEnd(req);b.requestedPickupAt=b.pickupAt;b.requestedReturnAt=req.returnAt();
    b.pickupLocation=required(req.pickupLocation(),"Pickup location");b.destination=required(req.destination(),"Destination");
    b.pickupLocationId=req.pickupLocationId();b.destinationId=req.destinationId();b.waypoints=req.waypoints()==null?List.of():List.copyOf(req.waypoints());
    b.purpose=required(req.purpose(),"Purpose");b.passengers=req.passengers();b.passengerDetails=passengerDetails;
    if(ready){b.status=CarBookingStatus.APPROVED;b.approvedAt=LocalDateTime.now(clock);if(preapproved)b.approvedById=approver.getId();}
    b=persist(b);
    notifyUnverified(b);
    if(operational){
      log(b,user,"CREATED","Operational dispatch request; ready for assignment");
      log(b,user,"APPROVAL_EXEMPT","Operational dispatch request; demand approval skipped, dispatch plan review required");
      publishApprovalChange();return b;
    }
    if(special){log(b,user,"SPECIAL_CREATED","Special dispatch request; fleet manager review required after assignment");mail.send(b,"SPECIAL_CREATED",b.requesterEmail,"Special request created","Choose the vehicle and driver, then submit for fleet manager approval.","/car-assignments");return b;}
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
    mail.send(b,"MANAGER_REVIEW",managerEmail,"Car request awaiting your approval",b.requesterName+" submitted a car request. Sign in to approve or reject."+(b.waypoints==null||b.waypoints.isEmpty()?"":" Route: "+routeOf(b).stops().stream().map(TripRoutePolicy.Stop::name).collect(java.util.stream.Collectors.joining(" → "))),"/manager-approvals");
    mail.send(b,"SUBMITTED",b.requesterEmail,"Car request submitted","Your request has been sent to "+managerEmail+" for review.","/my-car-bookings");
    notifications.notifyCarManagersExcept(null,NotificationType.CAR_REQUESTED,"New car request — pending approval",b.requesterName+" submitted a request; assignment is locked until Manager or Admin approval.","CAR_BOOKING",b.id,"/car-assignments");
    publishApprovalChange();return b;
  }
  private void editable(CarBooking b,Long expected){
    status(b,CarBookingStatus.PENDING_APPROVAL,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,CarBookingStatus.ASSIGNED);
    checkVersion(b,expected);
    if(b.continuationOfTripId!=null)throw AppException.conflict("CONTINUATION_LOCKED","Return the linked leg to assignment before editing its route or time.");
    if(b.startedAt!=null||(b.status==CarBookingStatus.ASSIGNED&&tripMembers(b,activeBookings()).stream().anyMatch(m->m.startedAt!=null||m.status==CarBookingStatus.IN_PROGRESS)))throw AppException.conflict("INVALID_STATUS","Started trips cannot be edited.");
  }
  private void checkVersion(CarBooking b,Long expected){if(!Objects.equals(b.version,expected))throw AppException.conflict("STALE_BOOKING","Request was changed by another user. Refresh and try again.");}
  private void clearProposal(CarBooking b){b.pendingReason=null;b.responseDeadline=null;b.proposedPickupAt=null;b.proposedReturnAt=null;}
  private void clearAssignment(CarBooking b){b.sameReturnResources=null;b.confirmedReturnPickupAt=null;b.confirmedReturnArrivalAt=null;b.runningJoinKind=null;b.continuationOfTripId=null;b.continuationPredecessorIds=null;b.dispatchApprovalPending=null;b.dispatchDraft=null;b.dispatchSubmissionId=null;b.dispatchApproverId=null;b.dispatchSubmittedById=null;b.dispatchSubmittedAt=null;b.dispatchReviewedById=null;b.dispatchReviewedAt=null;b.tripRoute=null;b.plannedStops=null;b.tripId=null;b.vehicleId=null;b.driverId=null;b.assignedVehiclePlate=null;b.assignedVehicleName=null;b.assignedDriverName=null;b.assignedDriverPhone=null;b.assignedAt=null;b.assignmentNote=null;}
  private String scheduleText(CarBooking b){return passengerPickup(b,b.plannedStops,b.pickupAt)+" – "+passengerArrival(b,b.plannedStops,b.returnAt);}
  public synchronized CarBooking edit(String id,CreateRequest req,Long version,User actor){
    return write(()->{
      CarBooking b=get(id);
      requireRequestEditor(b,actor);
      editable(b,version);
      if(b.status==CarBookingStatus.ASSIGNED)requireDispatchReviewed(tripMembers(b,activeBookings()));
      if(b.recurringScheduleId!=null)throw AppException.conflict("RECURRING_EDIT","Use recurring schedule or dispatch controls to adjust this trip.");
      if(b.status!=CarBookingStatus.PENDING_APPROVAL)return editApproved(b,req,actor);
      if(!Objects.equals(b.requesterId,actor.getId()))throw AppException.forbidden("Only the requester can edit a request awaiting approval.");
      requestPolicy(actor);
      // Existing pending requests keep their original approval workflow on edit.
      boolean exempt=false;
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
      setJourneyOptions(b,req);b.pickupAt=req.pickupAt();b.returnAt=initialEnd(req);b.requestedPickupAt=b.pickupAt;b.requestedReturnAt=req.returnAt();b.pickupLocation=pickup;b.destination=dest;b.pickupLocationId=req.pickupLocationId();b.destinationId=req.destinationId();b.waypoints=req.waypoints()==null?List.of():List.copyOf(req.waypoints());b.purpose=purpose;b.passengers=req.passengers();b.passengerDetails=passengerDetails;
      b.managerApprovalExempt=exempt;b.managerId=manager==null?null:manager.getId();b.managerEmail=managerEmail;
      b.managerNote=null;b.approvedById=null;b.approvedAt=exempt?LocalDateTime.now(clock):null;b.rejectedAt=null;clearProposal(b);clearAssignment(b);
      b.status=exempt?CarBookingStatus.APPROVED:CarBookingStatus.PENDING_APPROVAL;
      CarBooking saved=persist(b);
      notifyUnverified(saved);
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
    if(unverified(b)&&actor.getRole()!=Role.ADMIN)throw AppException.forbidden("Admin must verify unlisted locations.");
    if(UnverifiedLocationPolicy.contains(req.pickupLocationId(),req.destinationId(),req.waypoints()))throw AppException.badRequest("LOCATION_VERIFICATION_REQUIRED","Select verified locations before saving an approved request.");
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
    routeChanged=routeChanged||!Objects.equals(b.waypoints==null?List.of():b.waypoints,req.waypoints()==null?List.of():req.waypoints());
    boolean journeyChanged=!Objects.equals(Boolean.TRUE.equals(b.roundTrip),Boolean.TRUE.equals(req.roundTrip()))||!Objects.equals(b.preferredReturnAt,req.preferredReturnAt());
    boolean material=timeChanged||routeChanged||journeyChanged||req.passengers()>b.passengers;
    if(!material&&b.passengers==req.passengers()&&Objects.equals(b.purpose,purpose)&&Objects.equals(b.passengerDetails,passengerDetails))return b;
    if((material||b.passengers!=req.passengers()||!Objects.equals(b.passengerDetails,passengerDetails))&&hasReservedManualReturn(b))throw AppException.conflict("RETURN_PLAN_LOCKED","Withdraw the reserved return before changing the outbound request.");
    LocalDateTime end=timeChanged?initialEnd(req):b.returnAt;
    validateFutureTimes(req.pickupAt(),end);
    validatePassengerWindow(PassengerSchedulePolicy.identities(passengerDetails,b.requesterId,b.requesterName,b.requesterEmail,b.department),req.pickupAt(),end,Set.of(b.id));
    boolean verifiedNow=unverified(b);
    String originalRoute=verifiedNow?routeOf(b).stops().toString():"";
    boolean assigned=b.status==CarBookingStatus.ASSIGNED;
    Set<String> previousPassengers=PassengerAccess.recipients(b);
    if(assigned&&material){for(CarBooking m:tripMembers(b,activeBookings()))status(m,CarBookingStatus.ASSIGNED);}
    String before=scheduleText(b)+"; "+b.pickupLocation+" → "+b.destination+"; pax="+b.passengers+"; purpose="+b.purpose+"; status="+b.status;
    if(timeChanged||journeyChanged){setJourneyOptions(b,req);}
    if(timeChanged){b.pickupAt=req.pickupAt();b.returnAt=end;b.requestedPickupAt=b.pickupAt;b.requestedReturnAt=req.returnAt();}
    b.pickupLocation=pickup;b.destination=dest;b.pickupLocationId=req.pickupLocationId();b.destinationId=req.destinationId();b.waypoints=req.waypoints()==null?List.of():List.copyOf(req.waypoints());b.purpose=purpose;b.passengers=req.passengers();b.passengerDetails=passengerDetails;
    String previousTrip=tripKey(b);
    if(material){clearProposal(b);clearAssignment(b);b.status=CarBookingStatus.APPROVED;}
    CarBooking saved=persist(b);
    if(!Boolean.TRUE.equals(saved.roundTrip))cancelAdvanceReturn(saved,actor,"Outbound changed to one-way");
    if(verifiedNow)log(saved,actor,"LOCATIONS_VERIFIED","Before: "+originalRoute+"; After: "+routeOf(saved).stops());
    if(assigned&&material)refreshRemainingRoute(previousTrip,Set.of(saved.id),actor);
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
      CarBooking b=get(id);checkVersion(b,req.version());if(b.status==CarBookingStatus.ASSIGNED){List<CarBooking> members=tripMembers(b,activeBookings());if(members.stream().anyMatch(m->m.startedAt!=null||m.status==CarBookingStatus.IN_PROGRESS))throw AppException.conflict("INVALID_STATUS","Started trips cannot change passengers.");requireDispatchReviewed(members);}int index=req.passengerIndex();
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
      if(b.status==CarBookingStatus.ASSIGNED){List<CarBooking> all=activeBookings();members=tripMembers(b,all);for(CarBooking m:members)status(m,CarBookingStatus.ASSIGNED);requireNotSubmitted(members);
        if(!validTripResources(b,members))throw AppException.conflict("RESOURCE_IN_USE","Trip vehicle and driver assignments are inconsistent.");
        v=vehicle(b.vehicleId);d=driver(b.driverId);validateResources(v,d);
        Set<String> excluded=new HashSet<>();members.forEach(m->excluded.add(m.id));validateSchedule(req.pickupAt(),req.returnAt(),v,d,all,excluded);
      }
      validateLinkedLegWindow(members,req.pickupAt(),req.returnAt());
      if(members.stream().anyMatch(this::hasReservedManualReturn)&&members.stream().anyMatch(m->!Objects.equals(m.pickupAt,req.pickupAt())||!Objects.equals(m.returnAt,req.returnAt())))throw AppException.conflict("RETURN_PLAN_LOCKED","Withdraw the reserved return before rescheduling the outbound.");
      if(members.stream().anyMatch(m->Boolean.TRUE.equals(m.sameReturnResources)&&m.confirmedReturnPickupAt!=null&&req.returnAt().isAfter(m.confirmedReturnPickupAt)))throw AppException.badRequest("INVALID_TIME","Adjust the planned return before extending outbound.");
      if(members.stream().allMatch(m->Objects.equals(m.pickupAt,req.pickupAt())&&Objects.equals(m.returnAt,req.returnAt())&&!hasProposal(m)&&m.status!=CarBookingStatus.PENDING_ASSIGNMENT))return b;
      List<CarBooking> updated=new ArrayList<>();Map<String,String> prior=new HashMap<>();
      List<PlannedStopPolicy.Moment> adjustedStops;
      try{adjustedStops=PlannedStopPolicy.withWindow(physicalRoute(b),b.plannedStops,req.pickupAt(),req.returnAt());}catch(IllegalArgumentException e){throw AppException.badRequest("INVALID_PLANNED_STOPS","The new window conflicts with intermediate stop times. Return the trip to assignment and confirm the full itinerary.");}
      validatePassengerWindows(members,req.pickupAt(),req.returnAt(),adjustedStops);
      for(CarBooking m:members){prior.put(m.id,scheduleText(m));m.plannedStops=adjustedStops;if(m.status==CarBookingStatus.ASSIGNED)rememberRequestedSchedule(m);else {m.requestedPickupAt=req.pickupAt();m.requestedReturnAt=req.returnAt();if(returnLeg(m))m.preferredReturnAt=req.pickupAt();}
        m.pickupAt=req.pickupAt();m.returnAt=req.returnAt();clearProposal(m);if(m.status==CarBookingStatus.PENDING_ASSIGNMENT)m.status=CarBookingStatus.APPROVED;if(m.status==CarBookingStatus.ASSIGNED&&members.stream().anyMatch(x->!returnLeg(x)))stageDispatch(m,actor);updated.add(persist(m));}
      for(CarBooking m:updated){log(m,actor,"ADMIN_RESCHEDULED","Before: "+prior.get(m.id)+"; After: "+scheduleText(m)+"; Reason: "+reason);
        notifications.notifyUser(m.requesterId,NotificationType.CAR_REQUESTED,"Car schedule updated by "+reviewerRole(actor),scheduleText(m)+". "+reason,"CAR_BOOKING",m.id,"/my-car-bookings");
        mail.sendExcept(m,"SCHEDULE_UPDATED",m.requesterEmail,"Car schedule updated by "+reviewerRole(actor),"Previous schedule: "+prior.get(m.id)+"; New schedule: "+scheduleText(m)+". "+reason+(Boolean.TRUE.equals(m.dispatchApprovalPending)?"; Dispatch plan is not yet confirmed.":""),"/my-car-bookings",actor);
        mail.passengerChange(m,"Shared car schedule updated","Previous schedule: "+prior.get(m.id)+"; New schedule: "+scheduleText(m),actor);
        if(m.managerId!=null)notifications.notifyUser(m.managerId,NotificationType.CAR_REQUESTED,"Car schedule updated by "+reviewerRole(actor),m.requesterName+"; "+scheduleText(m),"CAR_BOOKING",m.id,"/manager-approvals");}
      
      CarBooking saved=updated.stream().filter(m->Objects.equals(m.id,id)).findFirst().orElseThrow();
      publishApprovalChange();return saved;
    });
  }
  public CarBooking read(String id,User user){CarBooking b=get(id);ensureCanRead(b,user);return canManageCars(user)&&!Objects.equals(b.requesterId,user.getId())?DispatchVisibility.internalView(publishedSnapshot(b)):publicBookingView(b);}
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
    boolean viewAll=canManageCars(user)||user.isCanViewAllDashboard();
    return bookings.findByStatusInAndPickupAtLessThanAndReturnAtGreaterThanOrderByPickupAtAscIdAsc(
        SharedCalendarPolicy.STATUSES,to,from).stream()
        .filter(b->SharedCalendarPolicy.visible(b,from,to))
        .filter(b->viewAll||Objects.equals(b.requesterId,user.getId())||passengerCanTrack(b,user)||designatedManager(b,user))
        .map(this::publishedSnapshot).map(b->SharedCalendarPolicy.entry(b,user,viewAll||Objects.equals(b.requesterId,user.getId())||designatedManager(b,user),now))
        .toList();
  }
  /** Repair display of older approved bookings with resource IDs but missing snapshots, without writing on GET. */
  private CarBooking publishedSnapshot(CarBooking b){
    if(DispatchVisibility.pending(b)||!List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS).contains(b.status))return b;
    boolean missingVehicle=b.vehicleId!=null&&(note(b.assignedVehiclePlate).isEmpty()||note(b.assignedVehicleName).isEmpty());
    boolean missingDriver=b.driverId!=null&&(note(b.assignedDriverName).isEmpty()||b.assignedDriverPhone==null);
    if(!missingVehicle&&!missingDriver)return b;
    CarBooking copy=b.detachedView();
    if(missingVehicle)vehicles.findById(b.vehicleId).ifPresent(v->{if(note(copy.assignedVehiclePlate).isEmpty())copy.assignedVehiclePlate=v.plateNumber;if(note(copy.assignedVehicleName).isEmpty())copy.assignedVehicleName=v.name;});
    if(missingDriver)drivers.findById(b.driverId).ifPresent(d->{if(note(copy.assignedDriverName).isEmpty())copy.assignedDriverName=d.fullName;if(copy.assignedDriverPhone==null)copy.assignedDriverPhone=d.phone;});
    return copy;
  }
  private CarBooking publicBookingView(CarBooking b){return DispatchVisibility.publicView(publishedSnapshot(b));}
  public List<CarBooking> mine(User user){return bookings.findByRequesterIdOrderByCreatedAtDesc(user.getId()).stream().map(this::publicBookingView).toList();}
  private boolean passengerCanTrack(CarBooking b,User user){return user!=null&&user.isEnabled()&&PassengerAccess.canTrack(b,user.getId(),user.getEmail());}
  public List<CarBooking> shared(User user){
    if(user==null||!user.isEnabled()||user.getId()==null)throw AppException.forbidden("Sign in to view shared trips.");
    String email=PassengerAccess.email(user.getEmail());if(email.isEmpty())return List.of();
    return bookings.findSharedByPassengerEmail(email).stream().filter(b->passengerCanTrack(b,user)).map(this::publishedSnapshot).map(PassengerAccess::trackingView).toList();
  }
  public List<CarBooking> managerInbox(User user){
    if(!user.isEnabled())return List.of();
    if(canManageCars(user))return bookings.findAllByOrderByCreatedAtDesc().stream().filter(b->!returnLeg(b)).map(DispatchVisibility::internalView).toList();
    if(!eligibleReviewer(user)||(employeeDirectory!=null&&!employeeDirectory.canApprove(user)))return List.of();
    String email=note(user.getEmail());
    return bookings.findForManager(user.getId(),email.isEmpty()?"(?!)":"^\\s*"+Pattern.quote(email)+"\\s*$").stream().filter(b->!returnLeg(b)&&designatedManager(b,user)).map(this::publicBookingView).toList();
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
  public List<CarBooking> adminList(User user){requireCarManager(user);return withExpenseTimeline(bookings.findAllByOrderByCreatedAtDesc()).stream().map(DispatchVisibility::internalView).toList();}
  public List<CarBooking> dashboardList(User user){
    if(user==null||!user.isEnabled())throw AppException.forbidden("Sign in to view dashboard.");
    if(canManageCars(user))return adminList(user);
    if(user.isCanViewAllDashboard())return bookings.findAllByOrderByCreatedAtDesc().stream().map(this::publicBookingView).toList();
    throw AppException.forbidden("Permission required to view all dashboard bookings.");
  }
  private static final List<CarBookingStatus> CLOSED = List.of(CarBookingStatus.COMPLETED, CarBookingStatus.UNABLE_TO_ASSIGN, CarBookingStatus.CANCELLED, CarBookingStatus.REJECTED);
  public record DispatchData(List<CarBooking> rows,long closedCount,long pendingApprovalCount,boolean testResetEnabled,Map<String,Boolean> sharedSchedulePermissions,List<DispatchPlanView> pendingJoins,long closedEntries,long completedTrips) {}
  @org.springframework.beans.factory.annotation.Autowired
  private TripHistoryQuery tripHistory;
  public TripHistoryQuery.TripPage tripHistory(int page,int size,String status,String q,User user,String order){
    requireCarManager(user);
    return tripHistory.read(page,size,status,q,order);
  }
  public record HistoryPage(List<CarBooking> rows,long totalElements) {}
  public DispatchData dispatchData(User user){
    requireCarManager(user);
    List<CarBooking> rows=bookings.findByStatusInOrderByCreatedAtDesc(List.of(CarBookingStatus.APPROVED, CarBookingStatus.PENDING_ASSIGNMENT, CarBookingStatus.ASSIGNED, CarBookingStatus.IN_PROGRESS));
    Map<String,Boolean> sharing=new HashMap<>();
    for(CarBooking b:rows)if(b.recurringScheduleId!=null)sharing.computeIfAbsent(b.recurringScheduleId,this::scheduleAllowsSharing);
    long legacy=tripHistory==null?bookings.countByStatusIn(CLOSED):0;
    var counts=tripHistory==null?new TripHistoryQuery.ClosedCounts(legacy,legacy,0):tripHistory.closedCounts();
    return new DispatchData(rows.stream().map(DispatchVisibility::internalView).toList(),counts.legs(),bookings.countByStatusIn(List.of(CarBookingStatus.PENDING_APPROVAL)),canResetTestData(user),sharing,pendingJoins(rows,null),counts.entries(),counts.trips());
  }
  public HistoryPage adminHistory(int page,int size,String status,String q,User user){
    return adminHistory(page,size,status,q,user,"activity");
  }
  public HistoryPage adminHistory(int page,int size,String status,String q,User user,String order){
    return adminPage(page,size,status,q,user,CLOSED,order);
  }
  public HistoryPage adminRequests(int page,int size,String status,String q,User user){
    return adminRequests(page,size,status,q,user,"activity");
  }
  public HistoryPage adminRequests(int page,int size,String status,String q,User user,String order){
    return adminPage(page,size,status,q,user,Arrays.asList(CarBookingStatus.values()),order);
  }
  private HistoryPage adminPage(int page,int size,String status,String q,User user,List<CarBookingStatus> allowed,String order){
    requireCarManager(user);
    if(page<0 || !List.of(5,10,20,50).contains(size))throw AppException.badRequest("INVALID_PAGE","Invalid page or page size.");
    List<CarBookingStatus> states=allowed;
    boolean dispatchState=allowed.contains(CarBookingStatus.ASSIGNED)&&Set.of("ASSIGNED","DISPATCH_DRAFT","PENDING_DISPATCH_APPROVAL").contains(status);
    if(!"ALL".equals(status)&&!dispatchState){
      var selected=allowed.stream().filter(x->x.name().equals(status)).findFirst().orElseThrow(()->AppException.badRequest("INVALID_STATUS","Invalid history status."));
      states=List.of(selected);
    }
    String term=q==null?"":q.trim();
    if(term.length()>200)throw AppException.badRequest("INVALID_SEARCH","Search is too long.");
    Sort sort=switch(order){
      case "activity" -> Sort.by(Sort.Order.desc("lastActionAt"),Sort.Order.desc("createdAt"),Sort.Order.desc("id"));
      case "schedule" -> Sort.by(Sort.Order.desc("pickupAt"),Sort.Order.desc("createdAt"),Sort.Order.desc("id"));
      case "created" -> Sort.by(Sort.Order.desc("createdAt"),Sort.Order.desc("id"));
      default -> throw AppException.badRequest("INVALID_SORT","Unknown booking order.");
    };
    var pageable=PageRequest.of(page,size,sort);
    String regex=term.isEmpty()?".*":Pattern.quote(term);
    var result=dispatchState?switch(status){
      case "DISPATCH_DRAFT"->bookings.searchDispatchDrafts(regex,pageable);
      case "PENDING_DISPATCH_APPROVAL"->bookings.searchSubmittedDispatch(regex,pageable);
      default->bookings.searchConfirmedAssignments(regex,pageable);
    }:term.isEmpty()?bookings.findByStatusIn(states,pageable):bookings.searchByStatus(states,regex,pageable);
    return new HistoryPage(result.getContent().stream().map(DispatchVisibility::internalView).toList(),result.getTotalElements());
  }
  public List<CarAuditEvent> history(String id,User user){
    CarBooking booking=get(id);ensureCanRead(booking,user);
    List<CarAuditEvent> events=audit.findByBookingIdOrderByCreatedAtDesc(id);
    if(canManageCars(user)&&!Objects.equals(booking.requesterId,user.getId()))return events;
    // These internal events may describe resources of an unpublished (even historical) draft.
    Set<String> internal=Set.of("COMPLETED_CORRECTED","TIMELINE_UPDATED","RESOURCE_CHANGE_DETAIL","TRIP_MERGED","DISPATCH_APPROVAL_REUSED","DISPATCH_DRAFT_SAVED","DISPATCH_SUBMITTED","DISPATCH_RECALLED","REMOVED_FROM_TRIP","RETURN_PLAN_UPDATED");
    return events.stream().map(e->{if(!internal.contains(e.action))return e;CarAuditEvent copy=new CarAuditEvent(e.bookingId,e.action,e.actorId,e.actorName,"");copy.id=e.id;copy.createdAt=e.createdAt;return copy;}).toList();
  }
  public record CorrectionStop(String id,String key,String name,boolean pickup,boolean dropoff){}
  public record ClosedDetails(String vehicleId,String driverId,String plate,String driverName,List<CorrectionStop> stops,
      Map<String,Long> versions,Long timelineVersion,List<CarAuditEvent> corrections,List<TripTimelinePolicy.Moment> moments,LocalDateTime serverNow,CarDtos.TripExpenses expenses){}
  public record ClosedCorrection(String vehicleId,String driverId,Map<String,String> replacements,
      Map<String,Long> versions,Long timelineVersion,String reason,boolean confirmed,List<TripTimelinePolicy.Moment> moments,CarDtos.TripExpenses expenses){
    public ClosedCorrection(String vehicleId,String driverId,Map<String,String> replacements,
        Map<String,Long> versions,Long timelineVersion,String reason,boolean confirmed,List<TripTimelinePolicy.Moment> moments){
      this(vehicleId,driverId,replacements,versions,timelineVersion,reason,confirmed,moments,null);
    }
    public ClosedCorrection(String vehicleId,String driverId,Map<String,String> replacements,
        Map<String,Long> versions,Long timelineVersion,String reason,boolean confirmed){
      this(vehicleId,driverId,replacements,versions,timelineVersion,reason,confirmed,null,null);
    }
  }
  private static Double validExpense(Double v){
    if(v==null)return null;
    if(!Double.isFinite(v)||v<0||v>1_000_000_000d)throw AppException.badRequest("INVALID_EXPENSE","Expense values must be non-negative numbers.");
    return v;
  }
  private static CarDtos.TripExpenses normalizeExpenses(CarDtos.TripExpenses e){
    if(e==null)return null;
    Double w=validExpense(e.washingFee()),a=validExpense(e.accommodationFee()),p=validExpense(e.parkingFee()),
        b=validExpense(e.botFee()),f=validExpense(e.fuelFee()),l=validExpense(e.fuelLiters());
    String c=e.checkMark()==null?null:e.checkMark().trim();
    if(c!=null&&c.isEmpty())c=null;
    if(c!=null&&c.length()>40)throw AppException.badRequest("INVALID_FIELD","Check mark is too long.");
    if(w==null&&a==null&&p==null&&b==null&&f==null&&l==null&&c==null)return null;
    return new CarDtos.TripExpenses(w,a,p,b,f,l,c);
  }
  private static String describeExpenses(CarDtos.TripExpenses e){
    if(e==null)return "none";
    List<String> parts=new ArrayList<>();
    if(e.checkMark()!=null)parts.add("check="+e.checkMark());
    if(e.washingFee()!=null)parts.add("wash="+e.washingFee());
    if(e.accommodationFee()!=null)parts.add("hotel="+e.accommodationFee());
    if(e.parkingFee()!=null)parts.add("parking="+e.parkingFee());
    if(e.botFee()!=null)parts.add("bot="+e.botFee());
    if(e.fuelFee()!=null)parts.add("fuel="+e.fuelFee());
    if(e.fuelLiters()!=null)parts.add("liters="+e.fuelLiters());
    return parts.isEmpty()?"none":String.join(", ",parts);
  }
  private TimelineData closedGroup(String id,User actor){
    requireCarManager(actor);
    CarBooking b=get(id);
    status(b,CarBookingStatus.COMPLETED);
    if(!timelineVisible(b))throw AppException.conflict("INVALID_STATUS","Trip is not editable.");
    TimelineData d=timelineData(b,timelineRows(b),null);
    if(d.members().stream().anyMatch(m->m.status!=CarBookingStatus.COMPLETED))
      throw AppException.conflict("INVALID_STATUS","Finish all linked trips before making corrections.");
    return d;
  }
  public ClosedDetails closedDetails(String id,User actor){
    TimelineData d=closedGroup(id,actor);
    CarBooking b=d.members().get(0);
    var events=audit.findByBookingIdOrderByCreatedAtDesc(id).stream()
        .filter(e->"COMPLETED_CORRECTED".equals(e.action)||"TIMELINE_UPDATED".equals(e.action)).toList();
    var stops=d.route().stream().map(stop->new CorrectionStop(stop.id(),stop.key(),stop.name(),
        d.members().stream().anyMatch(m->pickupKey(m).equals(stop.key())),
        d.members().stream().anyMatch(m->dropoffKey(m).equals(stop.key())||
            m.waypoints!=null&&m.waypoints.stream().anyMatch(w->w.key().equals(stop.key()))))).toList();
    return new ClosedDetails(b.vehicleId,b.driverId,b.assignedVehiclePlate,b.assignedDriverName,stops,
        timelineVersions(d),d.stored()==null?null:d.stored().version,events,d.moments(),LocalDateTime.now(clock),b.expenses);
  }
  public synchronized CarBooking correctCompleted(String id,ClosedCorrection req,User actor){
    return write(()->{
      TimelineData d=closedGroup(id,actor);
      if(req==null||!req.confirmed())throw AppException.badRequest("CONFIRM_REQUIRED","Confirm the correction.");
      String reason=required(req.reason(),"Reason");
      if(!timelineVersions(d).equals(req.versions())||!Objects.equals(req.timelineVersion(),d.stored()==null?null:d.stored().version))
        throw AppException.conflict("STALE_BOOKING","Trip changed. Reload before saving.");
      CarBooking anchor=d.members().get(0);
      Map<String,String> changes=req.replacements()==null?Map.of():req.replacements();
      Vehicle v=Objects.equals(anchor.vehicleId,req.vehicleId())?null:vehicle(required(req.vehicleId(),"Vehicle"));
      Driver driver=Objects.equals(anchor.driverId,req.driverId())?null:driver(required(req.driverId(),"Driver"));
      // The submitted keys describe the original route. Check it and the paired leg before remapping.
      boolean timeChanged=req.moments()!=null&&!req.moments().equals(d.moments());
      if(timeChanged)validateTimelineChange(d,req.moments());
      if(v!=null){
        if(!v.active)throw AppException.conflict("INACTIVE_RESOURCE","Inactive vehicle.");
        validateCapacity(d.members().stream().mapToLong(m->m.passengers).sum(),v);
      }
      if(driver!=null&&!driver.active)throw AppException.conflict("INACTIVE_RESOURCE","Inactive driver.");
      Map<String,TripRoutePolicy.Stop> replacements=new HashMap<>();
      for(var change:changes.entrySet()){
        String key=change.getKey();
        if(d.route().stream().noneMatch(stop->stop.key().equals(key)))throw AppException.badRequest("INVALID_LOCATION","Unknown stop.");
        CarLocation x=corridorLocations.findById(required(change.getValue(),"Location")).orElseThrow(()->AppException.notFound("Location not found."));
        boolean pickup=d.members().stream().anyMatch(m->pickupKey(m).equals(key));
        boolean drop=d.members().stream().anyMatch(m->dropoffKey(m).equals(key)||
            m.waypoints!=null&&m.waypoints.stream().anyMatch(stop->stop.key().equals(key)));
        if(!x.active||pickup&&!x.pickupAllowed||drop&&!x.destinationAllowed||!pickup&&!drop&&!x.pickupAllowed&&!x.destinationAllowed)
          throw AppException.badRequest("LOCATION_UNAVAILABLE","Location is not permitted for this stop.");
        replacements.put(key,new TripRoutePolicy.Stop(x.id,x.label()));
      }
      var route=ClosedRoutePolicy.remap(d.route(),replacements);
      CarDtos.TripExpenses nextExpenses=req.expenses()!=null?normalizeExpenses(req.expenses()):anchor.expenses;
      boolean expensesChanged=req.expenses()!=null&&!Objects.equals(nextExpenses,anchor.expenses);
      List<CarBooking> updated=new ArrayList<>();
      for(CarBooking old:d.members()){
        CarBooking m=old.detachedView();
        if(v!=null){m.vehicleId=v.id;m.assignedVehiclePlate=v.plateNumber;m.assignedVehicleName=v.name;}
        if(driver!=null){m.driverId=driver.id;m.assignedDriverName=driver.fullName;m.assignedDriverPhone=driver.phone;}
        if(expensesChanged)m.expenses=nextExpenses;
        ClosedRoutePolicy.apply(m,replacements);
        updated.add(m);
      }
      String before=resourceSnapshot(anchor)+" | "+ClosedRoutePolicy.describeRoute(d.route());
      String after=resourceSnapshot(updated.get(0))+" | "+ClosedRoutePolicy.describeRoute(route);
      if(expensesChanged){
        before+=" | expenses: "+describeExpenses(anchor.expenses);
        after+=" | expenses: "+describeExpenses(nextExpenses);
      }
      boolean bookingChanged=!before.equals(after);
      if(!bookingChanged&&!timeChanged)throw AppException.badRequest("UNCHANGED","No changes.");
      var moments=ClosedRoutePolicy.remapTimes(timeChanged?req.moments():d.moments(),replacements);
      if(timeChanged){
        before+=" | "+ClosedRoutePolicy.describeTimes(d.route(),d.moments());
        after+=" | "+ClosedRoutePolicy.describeTimes(route,moments);
      }
      TripTimeline record=d.stored();
      if(timeChanged||record!=null&&!changes.isEmpty()){
        if(record==null){record=new TripTimeline();record.id=d.key();}
        record.route=route;
        if(timeChanged)record.moments=moments;
        else if(record.moments!=null)record.moments=ClosedRoutePolicy.remapTimes(record.moments,replacements);
        record.lastReason=reason;record.updatedAt=LocalDateTime.now(clock);record.updatedBy=actor.getId();
        try{timelines.save(record);}
        catch(org.springframework.dao.OptimisticLockingFailureException|org.springframework.dao.DuplicateKeyException e){
          throw AppException.conflict("STALE_TIMELINE","Another user updated this timeline. Reload and try again.");
        }
      }
      CarBooking result=null;
      for(CarBooking m:updated){
        CarBooking saved=bookingChanged?persist(m):m;
        log(saved,actor,bookingChanged?"COMPLETED_CORRECTED":"TIMELINE_UPDATED","Lý do: "+reason+" | Trước: "+before+" | Sau: "+after);
        if(m.id.equals(id))result=saved;
      }
      if(timeChanged)notifyTimeChanges(d,new TimelineData(d.key(),updated,route,record,moments),actor);
      return result;
    });
  }
  public synchronized CarBooking updateTripExpenses(String id,CarDtos.TripExpenses req,User actor){
    return write(()->{
      requireCarManager(actor);
      CarBooking b=get(id);
      status(b,CarBookingStatus.COMPLETED);
      if(b.adminDeletedAt!=null)throw AppException.conflict("INVALID_STATUS","Deleted trip cannot be updated.");
      CarDtos.TripExpenses next=normalizeExpenses(req);
      String key=tripKey(b);
      List<CarBooking> group=bookings.findAllByOrderByCreatedAtDesc().stream()
          .filter(x->x.status==CarBookingStatus.COMPLETED&&x.adminDeletedAt==null&&Objects.equals(tripKey(x),key)).toList();
      if(group.isEmpty())group=List.of(b);
      CarBooking result=b;
      for(CarBooking m:group){
        String before=describeExpenses(m.expenses);
        m.expenses=next;
        CarBooking saved=persist(m);
        if(Objects.equals(saved.id,id))result=saved;
        log(saved,actor,"TRIP_EXPENSES_UPDATED","Trước: "+before+" | Sau: "+describeExpenses(next));
      }
      return result;
    });
  }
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
    notifyUnverified(b);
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
    return new TripRoutePolicy.Route(b.pickupLocationId,b.pickupLocation,b.destinationId,b.destination,b.waypoints);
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
    Set<String> safeExcluded=new HashSet<>(excluded);
    for(CarBooking m:members)if(overlappingLink(m)){
      List<CarBooking> parents=runningLinkParents(m,all);
      validateRunningOverlap(m,parents,v);
      parents.forEach(parent->safeExcluded.add(parent.id));
    }
    validateSchedule(startOf(members),endOf(members),v,d,all,safeExcluded);
  }
  private void validateSchedule(LocalDateTime start,LocalDateTime end,Vehicle v,Driver d,List<CarBooking> all,Set<String> excluded){
    if(start==null || end==null || !end.isAfter(start))throw AppException.badRequest("INVALID_TIME","Trip schedule is invalid.");
    if(d!=null && d.isOnLeave(start,end))throw AppException.conflict("DRIVER_ON_LEAVE","Driver "+d.fullName+" is on leave during the selected trip dates.");
    Map<String,List<CarBooking>> occupied=new HashMap<>();
    for(CarBooking other:all)if(activeTrip(other)&&!excluded.contains(other.id)){
      occupied.computeIfAbsent(tripKey(other),k->new ArrayList<>()).add(other);
      if(DispatchVisibility.pending(other)&&Boolean.TRUE.equals(other.sameReturnResources)&&other.confirmedReturnPickupAt!=null&&other.confirmedReturnArrivalAt!=null
          &&(Objects.equals(other.vehicleId,v.id)||Objects.equals(other.driverId,d.id))&&start.isBefore(other.confirmedReturnArrivalAt)&&other.confirmedReturnPickupAt.isBefore(end))
        throw AppException.conflict("SCHEDULE_CONFLICT","Vehicle or driver reserved for a pending return plan.");
    }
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
      return new TripGroupingDayPolicy.Leg(fixed==null?null:fixed.toLocalDate(),ret&&!assigned&&!(Boolean.TRUE.equals(b.advanceScheduledReturn)&&b.requestedPickupAt!=null&&b.requestedReturnAt!=null),ret,ret?b.waitingSince:null);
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
    b.runningJoinKind=null;b.continuationOfTripId=null;b.continuationPredecessorIds=null;
    b.tripId=tripId;b.vehicleId=v.id;b.driverId=d.id;b.assignedVehiclePlate=v.plateNumber;b.assignedVehicleName=v.name;b.assignedDriverName=d.fullName;b.assignedDriverPhone=d.phone;b.assignmentNote=note(assignmentNote);b.assignedAt=LocalDateTime.now(clock);
    b.status=CarBookingStatus.ASSIGNED;b.manualAssignmentRequired=null;if(b.recurringScheduleId!=null){b.scheduleAutoAssignmentAttempted=true;b.scheduleAutoAssignmentFailure=null;}b.pendingReason=null;b.responseDeadline=null;b.proposedPickupAt=null;b.proposedReturnAt=null;
  }
  private void notifyAssignment(CarBooking b,Vehicle v,Driver d,User actor,String action){
    notifyAssignment(b,v,d,actor,action,b.pickupAt,b.returnAt);
  }
  private void notifyAssignment(CarBooking b,Vehicle v,Driver d,User actor,String action,LocalDateTime previousPickup,LocalDateTime previousReturn){
    String timeChange=Objects.equals(previousPickup,b.pickupAt)&&Objects.equals(previousReturn,b.returnAt)?"":"; Previous pickup: "+previousPickup+"; Previous return: "+previousReturn+"; Confirmed departure: "+b.pickupAt+"; Confirmed return: "+b.returnAt;
    log(b,actor,action,v.plateNumber+" / "+d.fullName+" / Trip: "+tripKey(b)+"; Schedule: "+scheduleText(b)+timeChange);
    notifications.notifyUser(b.requesterId,NotificationType.CAR_ASSIGNED,"Car and driver assigned",v.plateNumber+" / "+d.fullName+"; Pickup: "+PlannedStopPolicy.time(b.plannedStops,pickupKey(b),false,b.pickupAt)+"; Estimated arrival: "+PlannedStopPolicy.time(b.plannedStops,dropoffKey(b),true,b.returnAt),"CAR_BOOKING",b.id,"/my-car-bookings");
    String heading=action.equals("TRIP_RESOURCES_CHANGED")?"Car assignment updated":returnLeg(b)?"Return car assignment confirmed":"Car and driver confirmed";
    LocalDateTime passengerPickup=PlannedStopPolicy.time(b.plannedStops,pickupKey(b),false,b.pickupAt),passengerArrival=PlannedStopPolicy.time(b.plannedStops,dropoffKey(b),true,b.returnAt);
    String message="Vehicle: "+v.plateNumber+" ("+v.name+"); Driver: "+d.fullName+"; Phone: "+note(d.phone)+"; Confirmed pickup: "+passengerPickup+"; Estimated arrival: "+passengerArrival+". "+note(b.assignmentNote)+(b.tripRoute==null?"":". Route: "+b.tripRoute.stream().map(TripRoutePolicy.Stop::name).collect(java.util.stream.Collectors.joining(" → ")));
    mail.sendExcept(b,"ASSIGNED",b.requesterEmail,heading,message,"/my-car-bookings",actor);
    mail.passengerAssigned(b,heading,actor);
  }

  private void stageDispatch(CarBooking b,User actor){
    if(Boolean.FALSE.equals(b.dispatchApprovalPending)&&b.dispatchReviewedAt!=null)b.dispatchEverApproved=true;
    b.dispatchApprovalPending=true;b.dispatchDraft=true;b.dispatchSubmissionId=null;b.dispatchApproverId=null;b.dispatchSubmittedById=null;b.dispatchSubmittedAt=null;
    b.dispatchReviewedById=null;b.dispatchReviewedAt=null;b.dispatchReviewNote=null;
  }
  private static boolean submittedDispatch(CarBooking b){return DispatchVisibility.submitted(b);}
  private void requireNotSubmitted(List<CarBooking> members){
    if(members.stream().anyMatch(CarBookingService::submittedDispatch))throw AppException.conflict("DISPATCH_APPROVAL_REQUIRED","Recall the dispatch plan before editing or merging it.");
  }
  private void requireDispatchReviewed(List<CarBooking> members){
    if(members.stream().anyMatch(DispatchVisibility::pending))
      throw AppException.conflict("DISPATCH_APPROVAL_REQUIRED","The dispatch plan is awaiting manager approval.");
  }
  private void checkDispatchVersions(List<CarBooking> members,Map<String,Long> versions){
    if(versions==null||!versions.keySet().equals(members.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet())))throw AppException.conflict("STALE_BOOKING","Dispatch plan changed. Refresh before continuing.");
    for(CarBooking m:members){status(m,CarBookingStatus.ASSIGNED);if(m.startedAt!=null||m.adminDeletedAt!=null)throw AppException.conflict("INVALID_STATUS","Only unstarted trips can be reviewed.");checkVersion(m,versions.get(m.id));}
  }
  private boolean assignedDispatchReviewer(List<CarBooking> members,User actor){return actor.getRole()==Role.ADMIN||members.stream().filter(CarBookingService::submittedDispatch).allMatch(m->m.dispatchApproverId==null||Objects.equals(m.dispatchApproverId,actor.getId()));}
  private boolean coherentSubmission(List<CarBooking> members){
    List<CarBooking> pending=members.stream().filter(DispatchVisibility::pending).toList();
    if(pending.isEmpty()||pending.stream().anyMatch(m->!submittedDispatch(m)))return false;
    CarBooking first=pending.get(0);
    return pending.stream().allMatch(m->Objects.equals(first.dispatchSubmissionId,m.dispatchSubmissionId)&&Objects.equals(first.dispatchSubmittedById,m.dispatchSubmittedById)&&Objects.equals(first.dispatchApproverId,m.dispatchApproverId));
  }
  private boolean canReviewPlan(List<CarBooking> members,User actor){return coherentSubmission(members)&&assignedDispatchReviewer(members,actor)&&members.stream().noneMatch(m->Objects.equals(m.requesterId,actor.getId())||Objects.equals(m.dispatchSubmittedById,actor.getId()));}
  private DispatchPlanView planView(CarBooking anchor,List<CarBooking> members,String state,User reviewer,String reason,boolean canReview){
    List<String> route=anchor.tripRoute==null?List.of(note(anchor.pickupLocation),note(anchor.destination)):anchor.tripRoute.stream().map(TripRoutePolicy.Stop::name).toList();
    Map<String,Long> versions=new LinkedHashMap<>();members.forEach(m->versions.put(m.id,m.version));
    CarBooking submitted=members.stream().filter(CarBookingService::submittedDispatch).findFirst().orElse(anchor);
    String submission=submitted.dispatchSubmissionId==null?"legacy:"+tripKey(anchor)+":"+submitted.dispatchSubmittedAt:submitted.dispatchSubmissionId;
    return new DispatchPlanView(tripKey(anchor),submission,anchor.id,note(anchor.assignedVehiclePlate)+" / "+note(anchor.assignedVehicleName),anchor.assignedDriverName,startOf(members),endOf(members),route,
      members.stream().map(m->new DispatchPlanView.Member(m.id,m.requesterName,m.pickupLocation,m.destination,m.passengers,m.purpose)).toList(),versions,state,submitted.dispatchSubmittedAt,reviewer==null?null:LocalDateTime.now(clock),reviewer==null?null:reviewer.getFullName(),reason,canReview,anchor.plannedStops,
      members.stream().filter(m->Boolean.TRUE.equals(m.sameReturnResources)).map(m->new DispatchPlanView.ReturnArrangement(m.id,m.requesterName,m.destination,m.pickupLocation,m.assignedVehiclePlate,m.assignedDriverName,m.confirmedReturnPickupAt,m.confirmedReturnArrivalAt)).toList());
  }
  public List<DispatchPlanView> dispatchInbox(User actor){
    requireDispatchManager(actor);List<CarBooking> active=activeBookings();List<DispatchPlanView> result=new ArrayList<>();Set<String> seen=new HashSet<>();
    for(CarBooking b:active)if(submittedDispatch(b)&&seen.add(tripKey(b))){List<CarBooking> members=tripMembers(b,active);if(coherentSubmission(members)&&assignedDispatchReviewer(members,actor)&&members.stream().allMatch(m->m.status==CarBookingStatus.ASSIGNED)&&members.stream().noneMatch(m->m.startedAt!=null||m.adminDeletedAt!=null))result.add(planView(b,members,"PENDING",null,null,canReviewPlan(members,actor)));}
    if(joins!=null)result.addAll(pendingJoins(joinRows(),actor));
    return result;
  }
  public List<DispatchPlanView> dispatchHistory(User actor){
    requireDispatchManager(actor);
    var regular=bookings.findAllByOrderByCreatedAtDesc().stream().filter(b->b.dispatchDecisionHistory!=null).flatMap(b->b.dispatchDecisionHistory.stream());
    java.util.stream.Stream<DispatchPlanView> merged=joins==null?java.util.stream.Stream.empty():
        joins.findByStateIn(List.of("APPROVED","REJECTED")).stream().map(p->p.plan);
    return java.util.stream.Stream.concat(regular,merged).sorted(Comparator.comparing(DispatchPlanView::reviewedAt,Comparator.nullsLast(Comparator.reverseOrder()))).toList();
  }
  public record DispatchReviewer(String id,String name,String email) {}
  private List<User> eligibleDispatchReviewers(List<CarBooking> members,User actor){
    Set<String> excluded=members.stream().map(m->m.requesterId).filter(Objects::nonNull).collect(java.util.stream.Collectors.toSet());excluded.add(actor.getId());
    List<User> reviewers=users.findByRoleInAndEnabledTrue(List.of(Role.CAR_MANAGER)).stream().filter(u->!excluded.contains(u.getId())&&PassengerAccess.validOptionalEmail(u.getEmail())&&!note(u.getEmail()).isEmpty()).toList();
    if(reviewers.isEmpty())reviewers=users.findByRoleInAndEnabledTrue(List.of(Role.ADMIN)).stream().filter(u->!excluded.contains(u.getId())&&PassengerAccess.validOptionalEmail(u.getEmail())&&!note(u.getEmail()).isEmpty()).toList();
    return reviewers;
  }
  public List<DispatchReviewer> dispatchReviewers(String id,User actor){
    requireCarManager(actor);CarBooking anchor=get(id);status(anchor,CarBookingStatus.ASSIGNED);List<CarBooking> members=tripMembers(anchor,activeBookings());requireNotSubmitted(members);
    if(members.stream().noneMatch(DispatchVisibility::draft))throw AppException.conflict("INVALID_STATUS","No draft dispatch plan to submit.");
    return eligibleDispatchReviewers(members,actor).stream().map(u->new DispatchReviewer(u.getId(),u.getFullName(),u.getEmail())).toList();
  }
  public synchronized List<CarBooking> submitDispatch(String id,Map<String,Long> versions,String reviewerId,User actor){return write(()->{
    requireCarManager(actor);CarBooking anchor=get(id);List<CarBooking> all=activeBookings(),members=tripMembers(anchor,all);checkDispatchVersions(members,versions);
    requireNotSubmitted(members);
    List<CarBooking> drafts=members.stream().filter(DispatchVisibility::draft).toList();
    if(drafts.isEmpty())throw AppException.conflict("INVALID_STATUS","No draft dispatch plan to submit.");
    if(!validTripResources(anchor,members)||!endOf(members).isAfter(LocalDateTime.now(clock)))throw AppException.conflict("INVALID_STATUS","Refresh the resources and schedule before submitting.");
    validateStoredPlan(anchor,members);
    Vehicle v=vehicle(anchor.vehicleId);Driver d=driver(anchor.driverId);validateResources(v,d);validateCapacity(members.stream().mapToLong(m->m.passengers).sum(),v);
    validateSchedule(members,v,d,all,members.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet()));validatePassengerWindows(members,startOf(members),endOf(members));validateLinkedLegWindow(members,startOf(members),endOf(members));validateStoredReturnPlan(members,v,d);
    List<User> reviewers=eligibleDispatchReviewers(members,actor);
    if(reviewers.isEmpty())throw AppException.conflict("NO_DISPATCH_REVIEWER","No eligible dispatch manager or administrator is available.");
    User reviewer=reviewers.stream().filter(u->Objects.equals(u.getId(),reviewerId!=null?reviewerId:actor.getReportingManagerId())).findFirst().orElse(null);
    if(reviewer==null&&reviewerId==null&&reviewers.size()==1)reviewer=reviewers.get(0);
    if(reviewer==null)throw AppException.badRequest("DISPATCH_REVIEWER_REQUIRED","Select an eligible dispatch manager.");
    String submission=UUID.randomUUID().toString();LocalDateTime now=LocalDateTime.now(clock);List<CarBooking> saved=new ArrayList<>();
    for(CarBooking m:drafts){m.dispatchApprovalPending=true;m.dispatchDraft=false;m.dispatchSubmissionId=submission;m.dispatchApproverId=reviewer.getId();m.dispatchSubmittedById=actor.getId();m.dispatchSubmittedAt=now;CarBooking changed=persist(m);saved.add(changed);log(changed,actor,"DISPATCH_SUBMITTED","Trip: "+tripKey(anchor)+"; Submission: "+submission);}
    CarBooking mailAnchor=saved.get(0);String summary=members.size()+" request(s), "+members.stream().mapToInt(m->m.passengers).sum()+" passenger(s). Review the complete trip in Manager Approvals."+(mailAnchor.plannedStops==null?"":" Planned stops: "+PlannedStopPolicy.describe(physicalRoute(mailAnchor),mailAnchor.plannedStops));
    mail.alertDispatchReviewers(mailAnchor,actor,List.of(reviewer),submission,summary);
    notifications.notifyUser(reviewer.getId(),NotificationType.CAR_REQUESTED,"Dispatch plan awaiting approval",summary,"CAR_BOOKING",mailAnchor.id,"/manager-approvals?view=dispatch&submission="+submission);
    publishApprovalChange();return saved;
  });}
  public synchronized List<CarBooking> recallDispatch(String id,Map<String,Long> versions,User actor){return write(()->{
    requireCarManager(actor);CarBooking anchor=get(id);List<CarBooking> members=tripMembers(anchor,activeBookings());checkDispatchVersions(members,versions);
    if(members.stream().noneMatch(CarBookingService::submittedDispatch))throw AppException.conflict("INVALID_STATUS","No submitted dispatch plan to recall.");
    List<CarBooking> saved=new ArrayList<>();for(CarBooking m:members)if(DispatchVisibility.pending(m)){stageDispatch(m,actor);CarBooking changed=persist(m);saved.add(changed);log(changed,actor,"DISPATCH_RECALLED","Trip: "+tripKey(anchor));}publishApprovalChange();return saved;
  });}
  public synchronized List<CarBooking> reviewDispatch(String id,DispatchDecisionRequest req,User actor){
    return write(()->{
      requireDispatchManager(actor);
      if(req==null||req.approved()==null)throw AppException.badRequest("REQUIRED_FIELD","An explicit approval decision is required.");
      CarBooking anchor=get(id);status(anchor,CarBookingStatus.ASSIGNED);
      List<CarBooking> all=activeBookings(),members=tripMembers(anchor,all);
      List<CarBooking> pending=members.stream().filter(CarBookingService::submittedDispatch).toList();
      if(members.stream().anyMatch(DispatchVisibility::draft))throw AppException.conflict("INVALID_STATUS","Submit the complete draft before reviewing.");
      if(pending.isEmpty())throw AppException.conflict("INVALID_STATUS","No dispatch plan is awaiting approval.");
      if(req.versions()==null||!req.versions().keySet().equals(members.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet())))throw AppException.conflict("STALE_BOOKING","Dispatch plan changed. Refresh before reviewing.");
      for(CarBooking m:members){status(m,CarBookingStatus.ASSIGNED);if(m.startedAt!=null||m.adminDeletedAt!=null)throw AppException.conflict("INVALID_STATUS","Only unstarted trips can be reviewed.");checkVersion(m,req.versions().get(m.id));}
      if(!canReviewPlan(members,actor))throw AppException.forbidden("Only the designated dispatch manager (or Admin) may review a plan they did not submit or request.");
      String reason=req.approved()?note(req.reason()):required(req.reason(),"Rejection reason");
      Vehicle v=null;Driver d=null;
      if(req.approved()){
        validateStoredPlan(anchor,members);
        if(!validTripResources(anchor,members))throw AppException.conflict("RESOURCE_IN_USE","Trip resources are inconsistent.");
        if(anchor.tripRoute!=null&&anchor.tripRoute.size()>2){
          try{TripRoutePolicy.confirmedPlan(members.stream().map(CarBookingService::routeOf).toList(),anchor.tripRoute.stream().map(TripRoutePolicy.Stop::key).toList());}
          catch(IllegalArgumentException e){throw AppException.conflict("ROUTE_MISMATCH",e.getMessage());}
        }
        v=vehicle(anchor.vehicleId);d=driver(anchor.driverId);validateResources(v,d);validateCapacity(members.stream().mapToLong(m->m.passengers).sum(),v);
        Set<String> excluded=members.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet());
        if(!endOf(members).isAfter(LocalDateTime.now(clock)))throw AppException.conflict("TRIP_EXPIRED","The planned travel window has ended. Withdraw and reschedule before approval.");
        validateSchedule(members,v,d,all,excluded);validatePassengerWindows(members,startOf(members),endOf(members));validateLinkedLegWindow(members,startOf(members),endOf(members));validateStoredReturnPlan(members,v,d);
      }
      DispatchPlanView snapshot=planView(anchor,members,req.approved()?"APPROVED":"REJECTED",actor,reason,false);
      CarBooking historyAnchor=pending.get(0);List<DispatchPlanView> history=new ArrayList<>(historyAnchor.dispatchDecisionHistory==null?List.of():historyAnchor.dispatchDecisionHistory);history.add(snapshot);historyAnchor.dispatchDecisionHistory=history;
      List<CarBooking> saved=new ArrayList<>();
      for(CarBooking m:pending){
        if(!req.approved()){withdrawReservedManualReturn(m,actor,"Outbound dispatch plan rejected");if(m.requestedPickupAt!=null)m.pickupAt=m.requestedPickupAt;if(m.requestedReturnAt!=null)m.returnAt=m.requestedReturnAt;clearAssignment(m);m.status=Boolean.TRUE.equals(m.specialRequest)&&!Boolean.TRUE.equals(m.dispatchEverApproved)?CarBookingStatus.REJECTED:CarBookingStatus.APPROVED;if(m.status==CarBookingStatus.REJECTED){m.closedReason=reason;m.rejectedAt=LocalDateTime.now(clock);}if(m.recurringScheduleId!=null)m.manualAssignmentRequired=true;}
        if(req.approved()){
          m.vehicleId=v.id;m.driverId=d.id;m.assignedVehiclePlate=v.plateNumber;m.assignedVehicleName=v.name;
          m.assignedDriverName=d.fullName;m.assignedDriverPhone=d.phone;m.dispatchEverApproved=true;
          m.assignedAt=LocalDateTime.now(clock);
        }
        m.dispatchApprovalPending=false;m.dispatchDraft=false;m.dispatchReviewedById=actor.getId();m.dispatchReviewedAt=LocalDateTime.now(clock);m.dispatchReviewNote=reason;
        CarBooking changed=persist(m);saved.add(changed);
      }
      if(req.approved())publishReturnPlan(saved,v,d,actor);
      for(CarBooking changed:saved){
        log(changed,actor,req.approved()?"DISPATCH_APPROVED":"DISPATCH_REJECTED",reason);
        if(req.approved()){notifyAssignment(changed,v,d,actor,"ASSIGNED");mail.sendExcept(changed,"DISPATCH_APPROVED",changed.managerEmail,"Dispatch plan approved","Vehicle and driver confirmed.","/manager-approvals",actor);}
        else {notifications.notifyUser(changed.requesterId,NotificationType.CAR_REQUESTED,"Dispatch plan rejected",reason,"CAR_BOOKING",changed.id,"/my-car-bookings");mail.sendExcept(changed,"DISPATCH_REJECTED",changed.requesterEmail,"Dispatch plan rejected",reason,"/my-car-bookings",actor);mail.sendExcept(changed,"DISPATCH_REJECTED",changed.managerEmail,"Dispatch plan rejected",reason,"/manager-approvals",actor);}
      }
      // Requesters receive their own outcome; the fleet team gets one outcome per reviewed trip.
      mail.alertAdminsExcept(saved.get(0),req.approved()?"DISPATCH_APPROVED":"DISPATCH_REJECTED",req.approved()?"Dispatch plan approved":"Dispatch plan rejected",members.size()+" request(s). "+(req.approved()?"Vehicle and driver confirmed.":reason),actor);
      publishApprovalChange();return saved;
    });
  }
  private boolean hasProposal(CarBooking b){return b.proposedPickupAt!=null || b.proposedReturnAt!=null;}
  private static boolean unverified(CarBooking b){return UnverifiedLocationPolicy.contains(b.pickupLocationId,b.destinationId,b.waypoints);}
  private void notifyUnverified(CarBooking b){
    if(unverified(b))notifications.notifyAdminsExcept(null,NotificationType.CAR_LOCATION_REQUESTED,"Verify booking locations",b.requesterName+" submitted a booking with unverified locations. Verify the notes before dispatch.","CAR_BOOKING",b.id,"/car-assignments");
  }
  private void requireAssignable(CarBooking b){requireAssignable(b,false);}
  private void requireAssignable(CarBooking b,boolean explicitNewSchedule){
    status(b,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT);
    if(unverified(b))throw AppException.conflict("LOCATION_VERIFICATION_REQUIRED","Admin must verify all route locations before assignment.");
    if(hasProposal(b))throw AppException.conflict("AWAITING_USER_CONFIRMATION","Requester must accept or decline the proposed schedule before assignment. Renew an expired proposal or close the request.");
    if(!explicitNewSchedule && (returnLeg(b)||b.roundTrip!=null))throw AppException.badRequest("INVALID_TIME","Confirm departure and estimated arrival before assignment.");
    if(!explicitNewSchedule&&!b.returnAt.isAfter(LocalDateTime.now(clock)))throw AppException.conflict("TRIP_EXPIRED","The requested travel window has ended. Propose a new time.");
  }
  private List<PlannedStopPolicy.Moment> validatePlannedStops(List<TripRoutePolicy.Stop> route,List<PlannedStopPolicy.Moment> times,LocalDateTime start,LocalDateTime end){
    try{return PlannedStopPolicy.validate(route,times,start,end);}catch(IllegalArgumentException e){throw AppException.badRequest("INVALID_PLANNED_STOPS",e.getMessage());}
  }
  private void validateStoredPlan(CarBooking anchor,List<CarBooking> members){
    if(members.stream().anyMatch(m->!Objects.equals(anchor.plannedStops,m.plannedStops)))throw AppException.conflict("INVALID_PLANNED_STOPS","Trip stop schedules differ. Refresh the trip plan.");
    validatePlannedStops(physicalRoute(anchor),anchor.plannedStops,startOf(members),endOf(members));
  }
  private boolean hasReservedManualReturn(CarBooking b){
    if(returnLeg(b)||b.recurringScheduleId!=null)return false;
    return bookings.findById(returnId(b)).map(c->Boolean.TRUE.equals(c.advanceScheduledReturn)&&c.status==CarBookingStatus.ASSIGNED).orElse(false);
  }
  private void withdrawReservedManualReturn(CarBooking parent,User actor,String reason){
    if(!hasReservedManualReturn(parent))return;
    CarBooking child=get(returnId(parent));String before=resourceSnapshot(child);child.preferredVehicleId=child.vehicleId;child.preferredDriverId=child.driverId;
    clearAssignment(child);clearProposal(child);child.status=CarBookingStatus.APPROVED;child.requestedPickupAt=null;child.requestedReturnAt=null;
    CarBooking saved=persist(child);log(saved,actor,"RETURN_PLAN_WITHDRAWN",reason+"; Before: "+before);log(parent,actor,"RETURN_PLAN_WITHDRAWN",reason+"; Return: "+saved.id);
    mail.sendExcept(saved,"ASSIGNMENT_WITHDRAWN",saved.requesterEmail,"Return assignment withdrawn",reason,"/my-car-bookings",actor);mail.passengerChange(saved,"Return assignment withdrawn",reason,actor);
  }
  private void logReturnParent(CarBooking leg,User actor,String action,String details){
    if(returnLeg(leg))bookings.findById(leg.parentRequestId).ifPresent(parent->log(parent,actor,action,"Return booking: "+leg.id+"; "+details));
  }
  private List<CarBooking> eligibleReturnPlan(List<CarBooking> members){
    List<CarBooking> round=members.stream().filter(m->Boolean.TRUE.equals(m.roundTrip)&&!returnLeg(m)&&m.recurringScheduleId==null).toList();
    if(round.isEmpty()||round.stream().anyMatch(m->m.waypoints!=null&&!m.waypoints.isEmpty())||!TripRoutePolicy.allSame(round.stream().map(CarBookingService::routeOf).toList()))
      throw AppException.badRequest("RETURN_PLAN_ROUTE","Automatic return requires ordinary round-trip requests with the same two endpoints. Arrange other returns separately.");
    return round;
  }
  private void validateReturnPlan(List<CarBooking> members,LocalDateTime outboundEnd,LocalDateTime pickup,LocalDateTime arrival,Vehicle v,Driver d){
    List<CarBooking> round=eligibleReturnPlan(members);
    if((pickup==null)!=(arrival==null))throw AppException.badRequest("INVALID_TIME","Enter both return departure and arrival, or leave both unset.");
    if(pickup==null)return; // preference only, no reservation without a time window
    if(round.stream().filter(m->m.preferredReturnAt!=null).map(m->m.preferredReturnAt.toLocalDate()).distinct().count()>1)
      throw AppException.badRequest("RETURN_DAY_MISMATCH","Different return days require separate return plans.");
    validateFutureTimes(pickup,arrival);
    if(pickup.isBefore(outboundEnd))throw AppException.badRequest("INVALID_TIME","Return departure must not precede outbound completion.");
    validateCapacity(round.stream().mapToLong(m->m.passengers).sum(),v);
    Set<String> excluded=members.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet());
    validateSchedule(pickup,arrival,v,d,activeBookings(),excluded);
    for(CarBooking m:round)validatePassengerWindow(PassengerSchedulePolicy.identities(m),pickup,arrival,excluded);
  }
  private void validateStoredReturnPlan(List<CarBooking> members,Vehicle v,Driver d){
    List<CarBooking> planned=members.stream().filter(m->Boolean.TRUE.equals(m.sameReturnResources)&&bookings.findById(returnId(m)).map(c->c.status!=CarBookingStatus.ASSIGNED).orElse(true)).toList();if(planned.isEmpty())return;
    CarBooking first=planned.get(0);
    if(planned.stream().anyMatch(m->!Objects.equals(m.confirmedReturnPickupAt,first.confirmedReturnPickupAt)||!Objects.equals(m.confirmedReturnArrivalAt,first.confirmedReturnArrivalAt)))throw AppException.conflict("RETURN_PLAN_CHANGED","Review the return schedule again.");
    validateReturnPlan(planned,endOf(members),first.confirmedReturnPickupAt,first.confirmedReturnArrivalAt,v,d);
  }
  private void setReturnPlan(CarBooking m,boolean enabled,LocalDateTime pickup,LocalDateTime arrival){
    boolean use=enabled&&Boolean.TRUE.equals(m.roundTrip)&&!returnLeg(m)&&m.recurringScheduleId==null;
    m.sameReturnResources=use?true:null;m.confirmedReturnPickupAt=use?pickup:null;m.confirmedReturnArrivalAt=use?arrival:null;
  }
  // Materialize the approved reservation as a real, independently editable return trip.
  private void publishReturnPlan(List<CarBooking> members,Vehicle v,Driver d,User actor){
    List<CarBooking> planned=members.stream().filter(m->Boolean.TRUE.equals(m.sameReturnResources)).toList();if(planned.isEmpty())return;
    String key="return-trip-"+tripKey(planned.get(0));
    for(CarBooking parent:planned){
      if(parent.confirmedReturnPickupAt==null){log(parent,actor,"RETURN_RESOURCES_PREFERRED","No confirmed time; preferred "+resourceSnapshot(parent));continue;}
      CarBooking leg=ensureReturnLeg(parent);
      if(leg==null)throw AppException.conflict("RETURN_NOT_READY","Could not prepare return booking.");
      if(leg.status==CarBookingStatus.ASSIGNED)continue; // already materialized; preserve independent edits
      if(leg.status!=CarBookingStatus.APPROVED||leg.startedAt!=null)throw AppException.conflict("INVALID_STATUS","Existing return cannot be replaced.");
      leg.pickupAt=parent.confirmedReturnPickupAt;leg.returnAt=parent.confirmedReturnArrivalAt;leg.requestedPickupAt=leg.pickupAt;leg.requestedReturnAt=leg.returnAt;leg.advanceScheduledReturn=true;
      setAssignment(leg,v,d,key,parent.assignmentNote);leg.tripRoute=routeOf(leg).stops();leg.plannedStops=validatePlannedStops(leg.tripRoute,List.of(new PlannedStopPolicy.Moment(leg.tripRoute.get(0).key(),null,leg.pickupAt),new PlannedStopPolicy.Moment(leg.tripRoute.get(1).key(),leg.returnAt,null)),leg.pickupAt,leg.returnAt);
      leg.dispatchEverApproved=true;leg.dispatchReviewedById=actor.getId();leg.dispatchReviewedAt=LocalDateTime.now(clock);
      CarBooking saved=persist(leg);log(parent,actor,"RETURN_PLAN_CONFIRMED","Return: "+saved.id+"; "+resourceSnapshot(saved)+"; "+scheduleText(saved));notifyAssignment(saved,v,d,actor,"RETURN_AUTO_ASSIGNED");
    }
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
    List<TripRoutePolicy.Route> routes=selected.stream().map(CarBookingService::routeOf).toList();
    boolean mixed=!TripRoutePolicy.allSame(routes)||routes.stream().anyMatch(r->r.waypoints()!=null&&!r.waypoints().isEmpty());
    List<TripRoutePolicy.Stop> itinerary;
    if(mixed){
      if(!req.routeReviewed())throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Review the ordered stops, timing and feasibility before assigning a multi-stop trip.");
      try{itinerary=TripRoutePolicy.confirmedPlan(routes,req.routeStopKeys());}catch(IllegalArgumentException e){throw AppException.badRequest("ROUTE_MISMATCH",e.getMessage());}
      if(!TripGroupingDayPolicy.sameDay(groupingLegs(selected)))throw tripDayMismatch();
    }else{reviewRoute(selected,req.routeReviewed());itinerary=routes.get(0).stops();}
    Vehicle v=vehicle(req.vehicleId());Driver d=driver(req.driverId());validateResources(v,d);
    validateCapacity(selected.stream().mapToLong(b->b.passengers).sum(),v);
    // Validate both confirmed endpoints before changing any request or reserving resources.
    if(explicitNewSchedule)validateFutureTimes(departure,confirmedReturn);
    else if(departure!=null)for(CarBooking b:selected)validateFutureTimes(departure,b.returnAt);
    validateSchedule(departure==null?startOf(selected):departure,confirmedReturn==null?endOf(selected):confirmedReturn,v,d,activeBookings(),new HashSet<>(req.bookingIds()));
    LocalDateTime sharedDeparture=departure==null?startOf(selected):departure,sharedReturn=confirmedReturn==null?endOf(selected):confirmedReturn;
    if(!TripGroupingDayPolicy.assignmentAllowed(groupingLegs(selected),sharedDeparture))throw tripDayMismatch();
    List<PlannedStopPolicy.Moment> stopTimes=validatePlannedStops(itinerary,req.plannedStops(),sharedDeparture,sharedReturn);
    validateSharedWindow(selected,sharedDeparture,sharedReturn);
    validatePassengerWindows(selected,sharedDeparture,sharedReturn,stopTimes);
    validateLinkedLegWindow(selected,sharedDeparture,sharedReturn);
    if(Boolean.TRUE.equals(req.sameReturnResources()))validateReturnPlan(selected,sharedReturn,req.confirmedReturnPickupAt(),req.confirmedReturnArrivalAt(),v,d);
    else if(req.confirmedReturnPickupAt()!=null||req.confirmedReturnArrivalAt()!=null)throw AppException.badRequest("INVALID_TIME","Enable automatic return before entering its schedule.");
    String key=UUID.randomUUID().toString(); List<CarBooking> saved=new ArrayList<>();Map<String,LocalDateTime> previousPickups=new HashMap<>(),previousReturns=new HashMap<>();
    for(CarBooking b:selected){previousPickups.put(b.id,b.pickupAt);previousReturns.put(b.id,b.returnAt);rememberRequestedSchedule(b);b.pickupAt=sharedDeparture;b.returnAt=sharedReturn;setAssignment(b,v,d,key,req.note());b.tripRoute=itinerary;b.plannedStops=stopTimes;setReturnPlan(b,Boolean.TRUE.equals(req.sameReturnResources()),req.confirmedReturnPickupAt(),req.confirmedReturnArrivalAt());if(selected.stream().anyMatch(m->!returnLeg(m)))stageDispatch(b,actor);saved.add(persist(b));}
    for(CarBooking b:saved)if(Boolean.TRUE.equals(b.dispatchApprovalPending))log(b,actor,"DISPATCH_DRAFT_SAVED","Trip: "+key);else notifyAssignment(b,v,d,actor,"ASSIGNED",previousPickups.get(b.id),previousReturns.get(b.id));
    publishApprovalChange();
    return saved;
    });
  }
  private JoinProposalRepository joins;
  @org.springframework.beans.factory.annotation.Autowired
  void configureJoinProposals(JoinProposalRepository repo){joins=repo;}

  public record JoinPreview(String reason,boolean requiresReview,boolean separateProposal,
                            List<DispatchReviewer> reviewers) {}
  private record JoinPlan(CarBooking anchor,List<CarBooking> incoming,List<CarBooking> combined,Vehicle vehicle,Driver driver,
                          LocalDateTime departure,LocalDateTime end,List<TripRoutePolicy.Stop> route,
                          List<PlannedStopPolicy.Moment> stops,String reason,boolean moving,boolean protectedPlan){
    boolean review(){return !"UNCHANGED".equals(reason);}
    boolean separate(){return review()&&protectedPlan;}
  }
  private List<DispatchPlanView> pendingJoins(List<CarBooking> rows,User manager){
    if(joins==null)return List.of();
    Map<String,CarBooking> current=new HashMap<>();
    for(CarBooking b:rows)current.put(b.id,b);
    List<DispatchPlanView> result=new ArrayList<>();
    for(JoinProposal p:joins.findByState("PENDING")){
      if(manager!=null&&!joinReviewer(p,manager))continue;
      if(p.current(current,LocalDateTime.now(clock)))result.add(p.view(manager!=null));
    }
    result.sort(Comparator.comparing(DispatchPlanView::submittedAt).reversed());
    return result;
  }
  private boolean joinReviewer(JoinProposal p,User actor){
    return (actor.getRole()==Role.ADMIN||Objects.equals(actor.getId(),p.reviewerId))&&
        !Objects.equals(actor.getId(),p.submittedBy)&&!p.requesterIds.contains(actor.getId());
  }
  private List<CarBooking> joinRows(){
    return bookings.findByStatusInOrderByCreatedAtDesc(List.of(CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,
        CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS));
  }
  private void checkNoPendingJoin(JoinTripRequest req){
    if(joins!=null&&pendingJoins(joinRows(),null).stream().anyMatch(p->!Collections.disjoint(p.versions().keySet(),req.versions().keySet())))
      throw AppException.conflict("JOIN_PENDING","A merge is awaiting approval. Recall it before proposing another merge.");
  }
  public synchronized JoinPreview previewJoin(String id,JoinTripRequest req,User actor){
    JoinPlan plan=prepareJoin(id,req,actor);
    checkNoPendingJoin(req);
    List<DispatchReviewer> reviewers=plan.separate()?eligibleDispatchReviewers(plan.combined(),actor).stream()
        .map(u->new DispatchReviewer(u.getId(),u.getFullName(),u.getEmail())).toList():List.of();
    return new JoinPreview(plan.reason(),plan.review(),plan.separate(),reviewers);
  }
  public synchronized DispatchPlanView proposeJoin(String id,JoinTripRequest req,String reviewerId,User actor){
    return write(()->{
      JoinPlan j=prepareJoin(id,req,actor);
      checkNoPendingJoin(req);
      if(!j.separate())throw AppException.conflict("STALE_TRIP","Refresh the merge preview.");
      User reviewer=eligibleDispatchReviewers(j.combined(),actor).stream().filter(u->Objects.equals(u.getId(),reviewerId))
          .findFirst().orElseThrow(()->AppException.badRequest("DISPATCH_REVIEWER_REQUIRED","Select an eligible dispatch manager."));
      JoinProposal p=new JoinProposal();
      p.id="join-"+UUID.randomUUID();p.sourceId=id;p.submittedBy=actor.getId();p.reviewerId=reviewerId;
      p.request=req;p.reasonCode=j.reason();p.state="PENDING";
      p.requesterIds=j.combined().stream().map(b->b.requesterId).filter(Objects::nonNull).distinct().toList();
      CarBooking copy=j.anchor().detachedView();
      copy.tripRoute=j.route();copy.plannedStops=j.stops();copy.pickupAt=j.departure();copy.returnAt=j.end();
      p.plan=new DispatchPlanView(tripKey(copy),p.id,copy.id,note(copy.assignedVehiclePlate)+" / "+note(copy.assignedVehicleName),
          copy.assignedDriverName,j.departure(),j.end(),j.route().stream().map(TripRoutePolicy.Stop::name).toList(),
          j.combined().stream().map(b->new DispatchPlanView.Member(b.id,b.requesterName,b.pickupLocation,b.destination,b.passengers,b.purpose,j.incoming().contains(b))).toList(),
          req.versions(),p.state,LocalDateTime.now(clock),null,null,j.reason(),false,j.stops(),List.of());
      joins.save(p);
      for(CarBooking b:j.combined())log(b,actor,"JOIN_PROPOSED",p.id+"; "+j.reason()+"; Target: "+tripKey(copy));
      String summary="Proposed merge for "+j.combined().size()+" requests. Current assignments remain valid until approved.";
      mail.alertDispatchReviewers(copy,actor,List.of(reviewer),p.id,summary);
      notifications.notifyUser(reviewerId,NotificationType.CAR_REQUESTED,"Merge awaiting approval",summary,"CAR_BOOKING",copy.id,
          "/manager-approvals?view=dispatch&submission="+p.id);
      publishApprovalChange();return p.plan;
    });
  }
  private JoinProposal pendingJoin(String id){
    return joins.findById(id).filter(p->"PENDING".equals(p.state))
        .orElseThrow(()->AppException.conflict("STALE_TRIP","This merge is no longer pending."));
  }
  public synchronized void recallJoin(String id,User actor){
    write(()->{
      requireCarManager(actor);JoinProposal p=pendingJoin(id);
      p.state="RECALLED";joins.save(p);
      for(String key:p.plan.versions().keySet())bookings.findById(key).ifPresent(b->log(b,actor,"JOIN_RECALLED",id));
      publishApprovalChange();return true;
    });
  }
  public synchronized DispatchPlanView decideJoin(String id,DispatchDecisionRequest req,User actor){
    return write(()->{
      requireDispatchManager(actor);JoinProposal p=pendingJoin(id);
      if(!joinReviewer(p,actor))throw AppException.forbidden("Only an eligible dispatch reviewer may decide this merge.");
      if(req==null||req.approved()==null||!p.plan.versions().equals(req.versions()))
        throw AppException.conflict("STALE_TRIP","Refresh the merge preview.");
      Map<String,CarBooking> rows=new HashMap<>();
      for(CarBooking b:joinRows())rows.put(b.id,b);
      if(!p.current(rows,LocalDateTime.now(clock)))throw AppException.conflict("STALE_TRIP","This merge is no longer pending.");
      String reason=req.approved()?note(req.reason()):required(req.reason(),"Rejection reason");
      if(req.approved()){
        JoinPlan j=prepareJoin(p.sourceId,p.request,actor);
        if(!j.separate()||!Objects.equals(j.reason(),p.reasonCode))
          throw AppException.conflict("STALE_TRIP","Refresh the merge preview.");
        applyJoin(p.sourceId,j,actor,p);
      }
      p.state=req.approved()?"APPROVED":"REJECTED";
      var old=p.plan;
      p.plan=new DispatchPlanView(old.tripId(),p.id,old.anchorId(),old.vehicle(),old.driver(),old.departureAt(),old.arrivalAt(),
          old.route(),old.members(),old.versions(),p.state,old.submittedAt(),LocalDateTime.now(clock),actor.getFullName(),reason,
          false,old.plannedStops(),old.returnArrangements());
      joins.save(p);
      for(String key:p.plan.versions().keySet())log(rows.get(key),actor,"JOIN_"+p.state,p.id+"; "+reason);
      CarBooking source=rows.get(p.sourceId);
      String title=req.approved()?"Merge approved":"Merge rejected";
      String msg=req.approved()?"The shared trip is confirmed.":"Original assignments retained. "+reason;
      notifications.notifyUser(p.submittedBy,NotificationType.CAR_REQUESTED,title,msg,"CAR_BOOKING",p.sourceId,"/car-assignments");
      mail.alertAdminsExcept(source,req.approved()?"DISPATCH_APPROVED":"DISPATCH_REJECTED",title,msg,actor);
      publishApprovalChange();return p.plan;
    });
  }
  public synchronized CarBooking joinTrip(String id,JoinTripRequest req,User actor){
    return write(()->{
      requireCarManager(actor);
      CarBooking target=get(req.targetBookingId());
      if(target.status==CarBookingStatus.IN_PROGRESS){
        if(req.extraCost())throw AppException.conflict("JOIN_REVIEW_REQUIRED","Cost changes require a separate plan before departure.");
        if(req.plannedStops()!=null)throw AppException.badRequest("INVALID_PLANNED_STOPS","Use the separate running-trip continuation workflow.");
        return joinRunningContinuation(id,req,actor,joinIncoming(id,req),target);
      }
      JoinPlan j=prepareJoin(id,req,actor);
      checkNoPendingJoin(req);
      if(j.separate())throw AppException.conflict("JOIN_REVIEW_REQUIRED","Submit a separate merge proposal for approval.");
      return applyJoin(id,j,actor,null);
    });
  }
  private List<CarBooking> joinIncoming(String id,JoinTripRequest req){
    List<String> ids=req.bookingIds()==null?List.of(id):req.bookingIds();
    if(ids.isEmpty()||!ids.contains(id)||new HashSet<>(ids).size()!=ids.size())throw AppException.badRequest("INVALID_REQUESTS","Select distinct approved requests.");
    if((req.departureAt()!=null)!=(req.returnAt()!=null))throw AppException.badRequest("INVALID_TIME","Provide both confirmed departure and return times.");
    List<CarBooking> incoming=ids.stream().map(this::get).toList();
    if(incoming.stream().anyMatch(b->b.adminDeletedAt!=null||b.startedAt!=null))throw AppException.conflict("INVALID_STATUS","Only unstarted requests can be merged.");
    if(incoming.stream().anyMatch(CarBookingService::unverified))throw AppException.conflict("LOCATION_VERIFICATION_REQUIRED","Admin must verify all route locations before assignment.");
    return incoming;
  }
  private JoinPlan prepareJoin(String id,JoinTripRequest req,User actor){
    requireCarManager(actor);
    List<CarBooking> incoming=joinIncoming(id,req);
    List<String> ids=incoming.stream().map(b->b.id).toList();
    boolean explicit=req.departureAt()!=null&&req.returnAt()!=null;
    CarBooking anchor=get(req.targetBookingId());
    status(anchor,CarBookingStatus.ASSIGNED);
    List<CarBooking> all=activeBookings();List<CarBooking> members=tripMembers(anchor,all);
    requireNotSubmitted(members);
    if(members.stream().anyMatch(m->m.continuationOfTripId!=null)||incoming.stream().anyMatch(m->m.continuationOfTripId!=null))throw AppException.conflict("CONTINUATION_LOCKED","Withdraw the continuation before merging it elsewhere.");
    if(!req.preserveTargetWindow()&&(!req.scheduleChangeConfirmed()||!explicit||!req.routeReviewed()))throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Confirm the revised schedule for all passengers before merging.");
    Set<String> selectedIds=new HashSet<>(ids);
    if(members.stream().anyMatch(m->selectedIds.contains(m.id)))throw AppException.badRequest("INVALID_REQUESTS","Cannot join a trip to itself.");
    boolean moving=incoming.stream().anyMatch(b->b.status==CarBookingStatus.ASSIGNED);
    if(moving){
      
      CarBooking source=incoming.get(0);
      List<CarBooking> sourceMembers=tripMembers(source,all);requireNotSubmitted(sourceMembers);
      if(incoming.stream().anyMatch(b->b.status!=CarBookingStatus.ASSIGNED||b.startedAt!=null)||sourceMembers.stream().anyMatch(b->b.status!=CarBookingStatus.ASSIGNED||b.startedAt!=null)||!selectedIds.equals(sourceMembers.stream().map(b->b.id).collect(java.util.stream.Collectors.toSet())))
        throw AppException.conflict("INVALID_STATUS","Select the whole unstarted source trip. Refresh if its passengers or status changed.");
      if(!validTripResources(source,sourceMembers))throw AppException.conflict("RESOURCE_IN_USE","Source trip vehicle and driver assignments are inconsistent.");
      if(incoming.stream().anyMatch(this::hasProposal))throw AppException.conflict("AWAITING_USER_CONFIRMATION","Resolve outstanding time proposals first.");
    }else for(CarBooking b:incoming)requireAssignable(b,explicit);
    for(CarBooking member:members){status(member,CarBookingStatus.ASSIGNED);if(member.startedAt!=null||member.adminDeletedAt!=null)throw AppException.conflict("INVALID_STATUS","Cannot join a trip that has already started or was deleted.");}
    if(!validTripResources(anchor,members))throw AppException.conflict("RESOURCE_IN_USE","Trip vehicle and driver assignments are inconsistent.");
    List<CarBooking> combined=new ArrayList<>(members);combined.addAll(incoming);validateSharing(combined);
    if(combined.stream().anyMatch(m->returnLeg(m)&&Boolean.TRUE.equals(m.advanceScheduledReturn)&&m.recurringScheduleId==null&&m.waitingSince==null))throw AppException.conflict("RETURN_NOT_READY","Complete the outbound before merging a reserved return into another trip.");
    if(incoming.stream().anyMatch(m->!returnLeg(m)&&Boolean.TRUE.equals(m.sameReturnResources)))throw AppException.conflict("RETURN_PLAN_LOCKED","Withdraw the planned return before merging this outbound trip.");
    List<TripRoutePolicy.Route> routes=combined.stream().map(CarBookingService::routeOf).toList();
    List<TripRoutePolicy.Stop> oldItinerary=anchor.tripRoute==null?routeOf(anchor).stops():anchor.tripRoute;
    List<TripRoutePolicy.Stop> itinerary;
    if(TripRoutePolicy.allSame(routes)&&routes.stream().allMatch(r->r.waypoints()==null||r.waypoints().isEmpty())){reviewRoute(combined,req.routeReviewed());itinerary=oldItinerary;}
    else{if(!req.routeReviewed())throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Confirm the new physical itinerary before merging.");try{itinerary=TripRoutePolicy.confirmedPlan(routes,req.routeStopKeys());}catch(IllegalArgumentException e){throw AppException.badRequest("ROUTE_MISMATCH",e.getMessage());}}
    boolean routeChanged=!oldItinerary.stream().map(TripRoutePolicy.Stop::key).toList().equals(itinerary.stream().map(TripRoutePolicy.Stop::key).toList());
    if(routeChanged&&members.stream().anyMatch(SharedTripPolicy::hasFixedWindow))throw AppException.badRequest("RECURRING_ROUTE_LOCKED","Keep the recurring trip route unchanged.");
    Vehicle v=vehicle(anchor.vehicleId);Driver d=driver(anchor.driverId);validateResources(v,d);
    validateCapacity(combined.stream().mapToLong(m->m.passengers).sum(),v);
    Set<String> excluded=new HashSet<>();combined.forEach(m->excluded.add(m.id));
    LocalDateTime departure=explicit?req.departureAt():startOf(members),end=explicit?req.returnAt():endOf(members);
    if(!TripGroupingDayPolicy.joinAllowed(groupingLegs(combined),startOf(members),departure))throw tripDayMismatch();
    if(req.preserveTargetWindow()){
      if(!explicit||!req.routeReviewed())throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Confirm that all incoming passengers accept the selected trip's existing departure and arrival times.");
      if(!Objects.equals(departure,startOf(members))||!Objects.equals(end,endOf(members)))throw AppException.conflict("STALE_TRIP","Selected trip time changed. Refresh and confirm again.");
    }
    boolean scheduleChanged=!Objects.equals(departure,startOf(members))||!Objects.equals(end,endOf(members));
    List<PlannedStopPolicy.Moment> stopTimes=validatePlannedStops(itinerary,req.plannedStops()!=null?req.plannedStops():!routeChanged&&!scheduleChanged?anchor.plannedStops:null,departure,end);
    if(anchor.plannedStops!=null&&stopTimes==null)throw AppException.badRequest("INVALID_PLANNED_STOPS","Confirm the revised stop schedule before merging.");
    // A two-stop legacy trip already defines both endpoint times.
    if(anchor.plannedStops==null&&itinerary.size()==2&&!routeChanged&&!scheduleChanged)stopTimes=null;
    boolean stopScheduleChanged=!Objects.equals(anchor.plannedStops,stopTimes);
    if(stopScheduleChanged&&anchor.plannedStops!=null&&members.stream().anyMatch(SharedTripPolicy::hasFixedWindow))throw AppException.badRequest("RECURRING_TIME_LOCKED","Keep the recurring trip stop times unchanged.");

    {
      if(req.versions()==null||!req.versions().keySet().equals(combined.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet())))throw AppException.conflict("STALE_TRIP","Trip membership changed. Refresh and confirm again.");
      for(CarBooking m:combined)checkVersion(m,req.versions().get(m.id));
    }
    if(!req.preserveTargetWindow()){
      if(combined.stream().anyMatch(m->m.recurringScheduleId!=null))throw AppException.badRequest("RECURRING_TIME_LOCKED","Keep the recurring trip window unchanged.");
      validateFutureTimes(departure,end);
    }
    validateSharedWindow(combined,departure,end);
    validatePassengerWindows(combined,departure,end,stopTimes);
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
    String reason=req.extraCost()?"COST":DispatchVisibility.joinReason(members,incoming,departure,end,routeChanged,scheduleChanged,stopScheduleChanged);
    if(members.stream().anyMatch(m->!returnLeg(m)&&Boolean.TRUE.equals(m.sameReturnResources)&&
        (!DispatchVisibility.reviewedAssignment(m)||routeChanged||scheduleChanged||stopScheduleChanged)))
      throw AppException.conflict("RETURN_PLAN_LOCKED","Review the linked return before changing this outbound itinerary.");
    boolean live=combined.stream().anyMatch(b->b.status==CarBookingStatus.ASSIGNED&&!DispatchVisibility.pending(b));
    return new JoinPlan(anchor,incoming,combined,v,d,departure,end,itinerary,stopTimes,reason,moving,live);
  }
  private CarBooking applyJoin(String id,JoinPlan j,User actor,JoinProposal approval){
    CarBooking anchor=j.anchor(),result=null;
    String key=tripKey(anchor);
    boolean reuse=!j.review(),draft=j.review()&&approval==null;
    LocalDateTime reviewedAt=LocalDateTime.now(clock);
    List<CarBooking> saved=new ArrayList<>();
    Map<String,CarBooking> previous=new HashMap<>();
    Set<String> incoming=j.incoming().stream().map(b->b.id).collect(java.util.stream.Collectors.toSet());
    for(CarBooking b:j.combined()){
      if(reuse&&!incoming.contains(b.id))continue;
      previous.put(b.id,b.detachedView());
      rememberRequestedSchedule(b);
      b.pickupAt=j.departure();b.returnAt=j.end();
      if(incoming.contains(b.id))setAssignment(b,j.vehicle(),j.driver(),key,anchor.assignmentNote);
      else b.tripId=key;
      b.tripRoute=j.route();b.plannedStops=j.stops();
      if(draft)stageDispatch(b,actor);
      else{
        b.dispatchDraft=false;b.dispatchApprovalPending=false;b.dispatchEverApproved=true;
        b.dispatchSubmissionId=reuse?anchor.dispatchSubmissionId:approval.id;
        b.dispatchApproverId=reuse?anchor.dispatchApproverId:approval.reviewerId;
        b.dispatchSubmittedById=reuse?anchor.dispatchSubmittedById:approval.submittedBy;
        b.dispatchSubmittedAt=reuse?anchor.dispatchSubmittedAt:approval.plan.submittedAt();
        b.dispatchReviewedById=reuse?anchor.dispatchReviewedById:actor.getId();
        b.dispatchReviewedAt=reuse?anchor.dispatchReviewedAt:reviewedAt;
        b.dispatchReviewNote=reuse?anchor.dispatchReviewNote:"Approved trip merge";
      }
      CarBooking changed=persist(b);saved.add(changed);if(id.equals(b.id))result=changed;
    }
    for(CarBooking b:saved){
      CarBooking old=previous.get(b.id);
      if(reuse)log(b,actor,"DISPATCH_APPROVAL_REUSED","Joined unchanged approved plan: "+key+"; Original submission: "+note(anchor.dispatchSubmissionId)+"; Original reviewer: "+note(anchor.dispatchReviewedById)+"; Approved at: "+anchor.dispatchReviewedAt);
      if(j.moving()&&incoming.contains(b.id))log(b,actor,"TRIP_MERGED","Before: "+tripKey(old)+"; "+resourceSnapshot(old)+"; After: "+key+"; "+resourceSnapshot(b));
      if(draft)log(b,actor,"DISPATCH_DRAFT_SAVED","Trip: "+key);
      else notifyAssignment(b,j.vehicle(),j.driver(),actor,incoming.contains(b.id)?"ADDED_TO_TRIP":"SHARED_TRIP_UPDATED",old.pickupAt,old.returnAt);
    }
    if(reuse)log(anchor,actor,"PASSENGERS_JOINED","Trip: "+key+"; Added: "+String.join(", ",incoming));
    publishApprovalChange();return result;
  }
  /** A running vehicle may reserve one independently tracked linked passenger leg.
   * Never put future passengers into the running trip's start/end lifecycle. */
  private CarBooking joinRunningContinuation(String id,JoinTripRequest req,User actor,List<CarBooking> incoming,CarBooking anchor){
    if(incoming.size()!=1 || !Objects.equals(incoming.get(0).id,id))throw AppException.badRequest("INVALID_REQUESTS","Select one onward request at a time.");
    CarBooking next=incoming.get(0);requireAssignable(next,true);
    if(next.adminDeletedAt!=null||next.startedAt!=null||next.recurringScheduleId!=null||returnLeg(next)||Boolean.TRUE.equals(next.roundTrip))throw AppException.conflict("INVALID_STATUS","Only an unstarted regular one-way request can be connected to a running trip.");
    List<CarBooking> all=activeBookings(),members=tripMembers(anchor,all);
    if(members.stream().anyMatch(m->m.status!=CarBookingStatus.IN_PROGRESS||m.startedAt==null||m.adminDeletedAt!=null||DispatchVisibility.pending(m)))throw AppException.conflict("INVALID_STATUS","The preceding trip is not consistently in progress.");
    if(!validTripResources(anchor,members)||members.stream().anyMatch(m->overlappingLink(m)||m.recurringScheduleId!=null||returnLeg(m)||Boolean.TRUE.equals(m.roundTrip)))throw AppException.conflict("RESOURCE_IN_USE","Only a regular running one-way trip can be extended.");
    String key=tripKey(anchor);
    if(all.stream().anyMatch(m->Objects.equals(m.continuationOfTripId,key)))throw AppException.conflict("CONTINUATION_EXISTS","This running trip already has an onward leg. Refresh the assignments.");
    List<TripRoutePolicy.Stop> route=anchor.tripRoute==null||anchor.tripRoute.isEmpty()?routeOf(anchor).stops():anchor.tripRoute;
    if(members.stream().anyMatch(m->m.tripRoute!=null&&!m.tripRoute.isEmpty()&&!m.tripRoute.equals(route))||members.stream().anyMatch(m->(m.tripRoute==null||m.tripRoute.isEmpty())&&!TripRoutePolicy.sameRoute(routeOf(anchor),routeOf(m))))throw AppException.conflict("ROUTE_MISMATCH","The running trip itinerary is inconsistent.");
    List<String> parentKeys=route.stream().map(TripRoutePolicy.Stop::key).toList(),childKeys=routeOf(next).stops().stream().map(TripRoutePolicy.Stop::key).toList();
    RunningJoinPolicy.Kind kind=RunningJoinPolicy.classify(parentKeys,childKeys,corridorRanks());
    if(kind==null)throw AppException.badRequest("ROUTE_MISMATCH","The pickup and destination must follow the configured corridor, or start at the preceding final stop.");
    if((kind!=RunningJoinPolicy.Kind.ONWARD||req.pickupPosition()!=null)&&!Set.of("ahead","at").contains(Objects.toString(req.pickupPosition(),"")))throw AppException.badRequest("DRIVER_CONFIRMATION_REQUIRED","Confirm the vehicle has not passed the pickup point.");
    if(!req.routeReviewed()||!req.scheduleChangeConfirmed())throw AppException.badRequest("ROUTE_REVIEW_REQUIRED","Confirm with the driver that the pickup has not been passed and confirm the schedule with the passenger.");
    Set<String> expected=members.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet());expected.add(next.id);
    if(req.versions()==null||!req.versions().keySet().equals(expected))throw AppException.conflict("STALE_TRIP","Trip membership changed. Refresh and confirm again.");
    for(CarBooking m:members)checkVersion(m,req.versions().get(m.id));checkVersion(next,req.versions().get(next.id));
    LocalDateTime pickup=req.departureAt(),end=req.returnAt(),now=LocalDateTime.now(clock);
    if(!RunningJoinPolicy.validWindow(kind,startOf(members),endOf(members),pickup,end,now))throw AppException.badRequest("INVALID_TIME","Choose a future pickup and arrival consistent with the running route and its planned window.");
    if(requestedPickup(next)==null||!Objects.equals(requestedPickup(next).toLocalDate(),pickup.toLocalDate()))throw tripDayMismatch();
    Vehicle v=vehicle(anchor.vehicleId);Driver d=driver(anchor.driverId);validateResources(v,d);validateCapacity(next.passengers,v);
    boolean overlap=kind!=RunningJoinPolicy.Kind.ONWARD;
    Set<String> excluded=new HashSet<>(Set.of(next.id));
    if(overlap){
      if(!pickup.toLocalDate().equals(startOf(members).toLocalDate()))throw tripDayMismatch();
      // Legacy parent members start/end together. Until actual drop-off is recorded,
      // reserve every existing seat, never infer that a passenger has left the vehicle.
      validateCapacity(members.stream().mapToLong(m->m.passengers).sum()+next.passengers,v);
      members.forEach(m->excluded.add(m.id));
    }
    validatePassengerWindows(List.of(next),pickup,end);validateSchedule(pickup,end,v,d,all,excluded);
    LocalDateTime oldPickup=next.pickupAt,oldEnd=next.returnAt;
    rememberRequestedSchedule(next);next.pickupAt=pickup;next.returnAt=end;
    setAssignment(next,v,d,UUID.randomUUID().toString(),"Linked "+kind+" leg of trip "+key);
    next.runningJoinKind=overlap?kind.name():null;
    next.continuationOfTripId=key;next.continuationPredecessorIds=members.stream().map(m->m.id).toList();next.tripRoute=routeOf(next).stops();
    boolean reuse=kind==RunningJoinPolicy.Kind.OVERLAP&&RunningJoinPolicy.isSubsequence(parentKeys,childKeys)
        &&(!(Boolean.TRUE.equals(next.specialRequest)||Boolean.TRUE.equals(next.operationalDispatchRequest))||Boolean.TRUE.equals(next.dispatchEverApproved))
        &&members.stream().allMatch(m->Boolean.TRUE.equals(m.dispatchEverApproved)&&m.dispatchReviewedAt!=null&&m.dispatchReviewedById!=null&&!m.dispatchReviewedById.isBlank());
    if(reuse){next.dispatchApprovalPending=false;next.dispatchDraft=false;next.dispatchSubmissionId=anchor.dispatchSubmissionId;next.dispatchApproverId=anchor.dispatchApproverId;next.dispatchSubmittedById=anchor.dispatchSubmittedById;next.dispatchSubmittedAt=anchor.dispatchSubmittedAt;next.dispatchReviewedById=anchor.dispatchReviewedById;next.dispatchReviewedAt=anchor.dispatchReviewedAt;next.dispatchReviewNote=anchor.dispatchReviewNote;next.dispatchEverApproved=true;}
    else stageDispatch(next,actor);
    CarBooking saved=persist(next);
    log(saved,actor,reuse?"DISPATCH_APPROVAL_REUSED":"CONTINUATION_DRAFT_SAVED","Linked trip: "+key+"; "+kind+"; pickup position: "+note(req.pickupPosition())+"; driver and passenger confirmed by dispatcher; schedule: "+scheduleText(saved));
    if(reuse)notifyAssignment(saved,v,d,actor,"ADDED_TO_TRIP",oldPickup,oldEnd);
    publishApprovalChange();return saved;
  }
  private static boolean overlappingLink(CarBooking b){return b.continuationOfTripId!=null&&("OVERLAP".equals(b.runningJoinKind)||"EXTENSION".equals(b.runningJoinKind));}
  private List<CarBooking> runningLinkParents(CarBooking b,List<CarBooking> all){
    if(b.continuationPredecessorIds==null||b.continuationPredecessorIds.isEmpty())throw AppException.conflict("CONTINUATION_NOT_READY","Missing linked trip. Return to assignment.");
    List<CarBooking> parents=all.stream().filter(m->Objects.equals(tripKey(m),b.continuationOfTripId)).toList();
    if(!new HashSet<>(b.continuationPredecessorIds).equals(parents.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet()))||parents.stream().anyMatch(m->m.status!=CarBookingStatus.IN_PROGRESS||m.adminDeletedAt!=null||m.startedAt==null||DispatchVisibility.pending(m)||!Objects.equals(m.vehicleId,b.vehicleId)||!Objects.equals(m.driverId,b.driverId)))throw AppException.conflict("CONTINUATION_NOT_READY","The running trip has changed or passed its final stop. Return this request to assignment.");
    return parents;
  }
  private void validateRunningOverlap(CarBooking b,List<CarBooking> parents,Vehicle v){
    validateCapacity(parents.stream().mapToLong(m->m.passengers).sum()+b.passengers,v);
    var anchor=parents.get(0);var route=anchor.tripRoute==null||anchor.tripRoute.isEmpty()?routeOf(anchor).stops():anchor.tripRoute;
    var kind=RunningJoinPolicy.classify(route.stream().map(TripRoutePolicy.Stop::key).toList(),routeOf(b).stops().stream().map(TripRoutePolicy.Stop::key).toList(),corridorRanks());
    if(kind==null||!kind.name().equals(b.runningJoinKind))throw AppException.conflict("ROUTE_MISMATCH","Location order or linked route changed. Return to assignment.");
  }
  private boolean continuationReady(CarBooking b){
    if(b.continuationOfTripId==null||overlappingLink(b))return true;
    return allPredecessorsCompleted(b);
  }
  private boolean allPredecessorsCompleted(CarBooking b){
    if(b.continuationPredecessorIds==null||b.continuationPredecessorIds.isEmpty())return false;
    for(String id:b.continuationPredecessorIds){CarBooking prev=bookings.findById(id).orElse(null);
      if(prev==null||!Objects.equals(tripKey(prev),b.continuationOfTripId)||prev.status!=CarBookingStatus.COMPLETED||!Boolean.TRUE.equals(prev.driverConfirmedCompletion)||prev.completedAt==null||!Objects.equals(prev.vehicleId,b.vehicleId)||!Objects.equals(prev.driverId,b.driverId))return false;
    }return true;
  }
  public synchronized List<CarBooking> changeTripVehicle(String id,ChangeTripVehicleRequest req,User actor){
    return write(()->changeResources(id,req.vehicleId(),null,req.versions(),actor));
  }
  public synchronized List<CarBooking> changeTripResources(String id,ChangeTripResourcesRequest req,User actor){
    return write(()->changeResources(id,req.vehicleId(),req.driverId(),req.versions(),actor,req));
  }
  private List<CarBooking> changeResources(String id,String vehicleId,String driverId,Map<String,Long> versions,User actor){return changeResources(id,vehicleId,driverId,versions,actor,null);}
  private List<CarBooking> changeResources(String id,String vehicleId,String driverId,Map<String,Long> versions,User actor,ChangeTripResourcesRequest request){
    requireCarManager(actor);CarBooking anchor=get(id);status(anchor,CarBookingStatus.ASSIGNED);
    List<CarBooking> all=activeBookings();List<CarBooking> members=tripMembers(anchor,all);
    for(CarBooking member:members){status(member,CarBookingStatus.ASSIGNED);if(member.startedAt!=null||member.adminDeletedAt!=null)throw AppException.conflict("INVALID_STATUS","Only unstarted trips can change resources.");}
    requireNotSubmitted(members);
    if(members.stream().anyMatch(m->m.continuationOfTripId!=null))throw AppException.conflict("CONTINUATION_LOCKED","Withdraw the onward leg before changing its resources.");
    if(versions!=null)checkDispatchVersions(members,versions);
    String previousDriver=anchor.driverId;Vehicle v=vehicle(vehicleId);Driver d=driver(driverId==null?previousDriver:driverId);validateResources(v,d);
    validateCapacity(members.stream().mapToLong(m->m.passengers).sum(),v);
    boolean resourceChanged=members.stream().anyMatch(m->!Objects.equals(m.vehicleId,v.id)||!Objects.equals(m.driverId,d.id));
    boolean editReturn=request!=null&&request.sameReturnResources()!=null;
    if(editReturn&&!members.stream().allMatch(DispatchVisibility::draft))throw AppException.conflict("INVALID_STATUS","Edit the draft return plan before submitting, or edit the separate approved return trip.");
    if(editReturn&&Boolean.TRUE.equals(request.sameReturnResources()))validateReturnPlan(members,endOf(members),request.confirmedReturnPickupAt(),request.confirmedReturnArrivalAt(),v,d);
    if(!editReturn&&members.stream().anyMatch(m->DispatchVisibility.pending(m)&&Boolean.TRUE.equals(m.sameReturnResources)))validateStoredReturnPlan(members,v,d);
    String reason=request==null?"":note(request.reason());if(reason.length()>500)throw AppException.badRequest("INVALID_FIELD","Reason is too long.");
    if(resourceChanged&&members.stream().anyMatch(m->returnLeg(m)&&Boolean.TRUE.equals(m.advanceScheduledReturn)&&m.recurringScheduleId==null))reason=required(reason,"Reason for changing return resources");
    if(!resourceChanged&&!editReturn)return members;
    Set<String> excluded=new HashSet<>();members.forEach(m->excluded.add(m.id));validateSchedule(members,v,d,all,excluded);
    List<CarBooking> saved=new ArrayList<>();for(CarBooking b:members){String before=resourceSnapshot(b);setAssignment(b,v,d,tripKey(anchor),b.assignmentNote);if(editReturn)setReturnPlan(b,Boolean.TRUE.equals(request.sameReturnResources()),request.confirmedReturnPickupAt(),request.confirmedReturnArrivalAt());CarBooking changed=persist(b);saved.add(changed);log(changed,actor,"RESOURCE_CHANGE_DETAIL","Before: "+before+"; After: "+resourceSnapshot(changed)+"; Reason: "+reason);if(resourceChanged&&!DispatchVisibility.pending(changed))logReturnParent(changed,actor,"RETURN_RESOURCES_CHANGED","Before: "+before+"; After: "+resourceSnapshot(changed)+"; Reason: "+reason);if(editReturn)log(changed,actor,"RETURN_PLAN_UPDATED","Enabled: "+changed.sameReturnResources+"; Pickup: "+changed.confirmedReturnPickupAt+"; Arrival: "+changed.confirmedReturnArrivalAt);}
    for(CarBooking b:saved)if(!DispatchVisibility.pending(b))notifyAssignment(b,v,d,actor,"TRIP_RESOURCES_CHANGED");
    publishApprovalChange();return saved;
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
        List<CarBooking> members=tripMembers(target,all);requireDispatchReviewed(members);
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
        if(parent==null||DispatchVisibility.pending(parent)||!List.of(CarBookingStatus.APPROVED,CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS,CarBookingStatus.COMPLETED).contains(parent.status))return;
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
      setAssignment(b,v,d,UUID.randomUUID().toString(),"Automatic recurring schedule assignment");
      b.tripRoute=routeOf(b).stops();
      if(!returnLeg(b))stageDispatch(b,system);
      CarBooking saved=persist(b);
      if(Boolean.TRUE.equals(saved.dispatchApprovalPending))log(saved,system,"DISPATCH_DRAFT_SAVED","Recurring trip: "+tripKey(saved));else notifyAssignment(saved,v,d,system,"AUTO_ASSIGNED");
      publishApprovalChange();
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
  public synchronized CarBooking acceptProposal(String id,User actor){return acceptProposalInside(id,actor,null,false);}
  public synchronized CarBooking acceptProposal(String id,User actor,Long expected){return acceptProposalInside(id,actor,expected,true);}
  private CarBooking acceptProposalInside(String id,User actor,Long expected,boolean verifyVersion){
    return write(()->{
    CarBooking b=get(id);if(actor==null||!actor.isEnabled()||actor.getRole()==null||actor.getRole()==Role.VIEWER||!Objects.equals(b.requesterId,actor.getId()))throw AppException.forbidden("Only the requester can accept a proposed time.");
    if(verifyVersion)checkVersion(b,expected);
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
  public synchronized CarBooking declineProposal(String id,User actor){return declineProposalInside(id,actor,null,false);}
  public synchronized CarBooking declineProposal(String id,User actor,Long expected){return declineProposalInside(id,actor,expected,true);}
  private CarBooking declineProposalInside(String id,User actor,Long expected,boolean verifyVersion){
    return write(()->{
    CarBooking b=get(id);if(actor==null||!actor.isEnabled()||actor.getRole()==null||actor.getRole()==Role.VIEWER||!Objects.equals(b.requesterId,actor.getId()))throw AppException.forbidden("Only the requester can decline a proposed time.");
    if(verifyVersion)checkVersion(b,expected);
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
    mail.sendExcept(b,"UNABLE_TO_ASSIGN",b.managerEmail,"Unable to arrange a vehicle",b.closedReason,"/manager-approvals",actor);mail.passengerChange(b,"Unable to arrange shared car",b.closedReason,actor);return b;
    });
  }
  // Query outside the write gate; each candidate is re-read inside the same gate used by manual operations.
  List<String> dueDepartureIds(){
    return bookings.findByStatusAndPickupAtLessThanEqualOrderByPickupAtAscIdAsc(CarBookingStatus.ASSIGNED,LocalDateTime.now(clock))
        .stream().filter(b->!DispatchVisibility.pending(b)&&b.continuationOfTripId==null&&b.returnAt!=null&&b.returnAt.isAfter(LocalDateTime.now(clock))).map(b->b.id).toList();
  }
  synchronized boolean autoStartDue(String id){
    return write(()->{
      CarBooking b=bookings.findById(id).orElse(null);
      if(b==null || b.status!=CarBookingStatus.ASSIGNED || b.adminDeletedAt!=null)return false;
      LocalDateTime now=LocalDateTime.now(clock);
      List<CarBooking> all=activeBookings(), members=tripMembers(b,all);
      if(members.stream().anyMatch(DispatchVisibility::pending))return false;
      if(members.stream().anyMatch(m->m.status!=CarBookingStatus.ASSIGNED || m.startedAt!=null || m.adminDeletedAt!=null || m.pickupAt==null || m.returnAt==null || !m.returnAt.isAfter(m.pickupAt)))return false;
      if(startOf(members).isAfter(now)||!endOf(members).isAfter(now)||members.stream().anyMatch(m->m.continuationOfTripId!=null))return false;
      if(!validTripResources(b,members) || resourceBlocksStart(b,members,all,now)||!returnDependenciesReady(members,now))return false;
      Vehicle v=vehicles.findById(b.vehicleId).orElse(null);Driver d=drivers.findById(b.driverId).orElse(null);
      if(v==null || d==null || !v.active || !d.active || members.stream().mapToLong(m->m.passengers).sum()>v.seats)return false;
      // Catch up only while the planned travel window is still open; overdue trips require manual review.
      markStarted(b,members,null,now);
      return true;
    });
  }
  private void validateLinkedLegWindow(List<CarBooking> members,LocalDateTime pickup,LocalDateTime end){
    for(CarBooking m:members){
      if(returnLeg(m)&&m.waitingSince!=null&&pickup.isBefore(m.waitingSince))throw AppException.badRequest("INVALID_TIME","Return pickup must not precede outbound arrival.");
      if(Boolean.TRUE.equals(m.advanceScheduledReturn)&&returnLeg(m)){
        CarBooking parent=bookings.findById(m.parentRequestId).orElse(null);
        if(parent==null)throw AppException.conflict("RETURN_NOT_READY","Outbound booking is unavailable.");
        if(m.recurringScheduleId==null&&(!List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS,CarBookingStatus.COMPLETED).contains(parent.status)||DispatchVisibility.pending(parent)))throw AppException.conflict("RETURN_NOT_READY","Approve the outbound plan before arranging its reserved return.");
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
        && !(overlappingLink(b)&&Objects.equals(tripKey(o),b.continuationOfTripId)&&Objects.equals(o.vehicleId,b.vehicleId)&&Objects.equals(o.driverId,b.driverId))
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
        CarAuditEvent event=new CarAuditEvent(saved.id,"TRIP_AUTO_STARTED","SYSTEM","System Scheduler","Scheduled departure: "+startOf(members)+"; Recorded at: "+now+"; "+resourceSnapshot(saved)+"; Automatic status transition, not driver confirmation.");
        event.createdAt=now;audit.save(event);
        if(activity!=null)activity.record(saved,now);
      }else log(saved,actor,"TRIP_STARTED",resourceSnapshot(saved)+
          (returnLeg(saved)&&startOf(members).isAfter(now)?"; Early return confirmed; Scheduled: "+saved.pickupAt+"; Actual: "+now:""));
      logReturnParent(saved,automatic?schedulerActor():actor,"RETURN_TRIP_STARTED",resourceSnapshot(saved)+"; Recorded: "+now+(automatic?"; Automatic status transition":""));
    }
    return result;
  }
  public synchronized CarBooking start(String id,User actor){return start(id,actor,false,null);}
  public synchronized CarBooking start(String id,User actor,boolean pickupConfirmed,Long version){
    return start(id,actor,pickupConfirmed,version,null);
  }
  private void checkEarlyReturn(List<CarBooking> members,List<CarBooking> all,Vehicle v,Driver d,
                                LocalDateTime now,EarlyReturnStart request){
    if(request==null||!request.earlyReturnConfirmed())
      throw AppException.conflict("RETURN_NOT_READY","Confirm early departure for the return trip.");
    checkDispatchVersions(members,request.versions());
    for(CarBooking m:members){
      if(m.continuationOfTripId!=null||m.recurringScheduleId!=null&&!returnLeg(m))
        throw AppException.conflict("TRIP_NOT_DUE","The scheduled departure time has not arrived.");
      if(!returnLeg(m))continue;
      CarBooking parent=bookings.findById(m.parentRequestId).orElse(null);
      if(parent==null||parent.status!=CarBookingStatus.COMPLETED||parent.adminDeletedAt!=null||
          parent.completedAt==null||parent.completedAt.isAfter(now)||parent.completedAt.isAfter(m.pickupAt)||
          m.waitingSince==null||m.waitingSince.isAfter(now)||m.waitingSince.isAfter(m.pickupAt))
        throw AppException.conflict("RETURN_NOT_READY","Complete the outbound trip before starting the return.");
    }
    // Check the actual travel interval without changing the approved schedule.
    LocalDateTime expectedEnd=now.plus(java.time.Duration.between(startOf(members),endOf(members)));
    Set<String> ids=members.stream().map(m->m.id).collect(java.util.stream.Collectors.toSet());
    validateSchedule(now,expectedEnd,v,d,all,ids);
    validatePassengerWindows(members,now,expectedEnd,null);
  }
  public synchronized CarBooking start(String id,User actor,boolean pickupConfirmed,Long version,EarlyReturnStart early){
    return write(()->{
    requireCarManager(actor);CarBooking b=get(id);status(b,CarBookingStatus.ASSIGNED);
    List<CarBooking> all=activeBookings();List<CarBooking> members=tripMembers(b,all);for(CarBooking m:members){status(m,CarBookingStatus.ASSIGNED);if(m.startedAt!=null||m.adminDeletedAt!=null)throw AppException.conflict("INVALID_STATUS","Only unstarted, non-deleted trips may start.");}
    requireDispatchReviewed(members);
    if(!validTripResources(b,members))throw AppException.conflict("RESOURCE_IN_USE","Trip vehicle and driver assignments are inconsistent.");
    Vehicle v=vehicle(b.vehicleId);Driver d=driver(b.driverId);validateResources(v,d);validateCapacity(members.stream().mapToLong(m->m.passengers).sum(),v);
    if(overlappingLink(b)){
      if(!pickupConfirmed)throw AppException.badRequest("DRIVER_CONFIRMATION_REQUIRED","Confirm actual pickup of the additional passengers with the driver.");
      checkVersion(b,version);validateRunningOverlap(b,runningLinkParents(b,all),v);
      if(!endOf(members).isAfter(LocalDateTime.now(clock)))throw AppException.conflict("TRIP_EXPIRED","Linked pickup window has ended. Return to assignment.");
      validatePassengerWindows(members,startOf(members),endOf(members));
    }
    if(members.stream().anyMatch(m->m.pickupAt==null||m.returnAt==null||!m.returnAt.isAfter(m.pickupAt)))throw AppException.badRequest("INVALID_TIME","Trip schedule is invalid.");
    LocalDateTime now=LocalDateTime.now(clock);
    if(resourceBlocksStart(b,members,all,now))throw AppException.conflict("RESOURCE_IN_USE","Vehicle or driver is still on another trip.");
    if(members.stream().anyMatch(m->m.continuationOfTripId!=null||m.recurringScheduleId!=null&&!returnLeg(m))&&startOf(members).isAfter(now))throw AppException.conflict("TRIP_NOT_DUE","The scheduled departure time has not arrived.");
    if(members.stream().anyMatch(m->!continuationReady(m)))throw AppException.conflict("CONTINUATION_NOT_READY","Complete the preceding trip with driver confirmation before starting this onward leg.");
    boolean earlyReturn=startOf(members).isAfter(now)&&members.stream().anyMatch(CarBookingService::returnLeg);
    if(earlyReturn){
      checkEarlyReturn(members,all,v,d,now,early);
    }else{
      if(early!=null&&early.earlyReturnConfirmed()){
        checkDispatchVersions(members,early.versions());
        if(members.stream().noneMatch(CarBookingService::returnLeg))
          throw AppException.conflict("STALE_BOOKING","Dispatch plan changed. Refresh before continuing.");
      }
      if(!returnDependenciesReady(members,now))throw AppException.conflict("RETURN_NOT_READY","The outbound must be completed and the return departure time reached before starting this scheduled return.");
    }
    return markStarted(b,members,actor,now);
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
    if(returnLeg(parent))return;
    CarBooking leg=bookings.findById(returnId(parent)).orElse(null);
    if(leg==null||!Boolean.TRUE.equals(leg.advanceScheduledReturn)||!List.of(CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,CarBookingStatus.ASSIGNED).contains(leg.status))return;
    String before=resourceSnapshot(leg);leg.status=CarBookingStatus.CANCELLED;leg.cancelledAt=LocalDateTime.now(clock);leg.closedReason=reason;clearProposal(leg);
    CarBooking saved=persist(leg);log(saved,actor,"RETURN_CANCELLED_WITH_OUTBOUND",reason+"; "+before);
    mail.sendExcept(saved,"CANCELLED",saved.requesterEmail,"Return trip cancelled",reason,"/my-car-bookings",actor);
    mail.passengerChange(saved,"Return trip cancelled",reason,actor);
  }
  private CarBooking newReturnLeg(CarBooking parent,boolean arrived,boolean due){
    CarBooking leg=new CarBooking();leg.id=returnId(parent);leg.parentRequestId=parent.id;leg.roundTrip=true;
    leg.recurringScheduleId=parent.recurringScheduleId;leg.scheduleCreatedById=parent.scheduleCreatedById;
    RecurringSchedule schedule=parent.recurringScheduleId==null||recurringSchedules==null?null:recurringSchedules.findById(parent.recurringScheduleId).orElse(null);
    leg.preferredVehicleId=schedule==null?parent.preferredVehicleId:RecurringSchedulePolicy.preferredVehicle(schedule,true);
    leg.preferredDriverId=schedule==null?parent.preferredDriverId:RecurringSchedulePolicy.preferredDriver(schedule,true);
    // The last crew is a suggestion, never a reservation for an unassigned return.
    if(Boolean.TRUE.equals(parent.sameReturnResources)||parent.recurringScheduleId==null&&leg.preferredVehicleId==null&&leg.preferredDriverId==null){
      leg.preferredVehicleId=parent.vehicleId;leg.preferredDriverId=parent.driverId;
    }
    leg.scheduleAutoAssignmentAttempted=true;leg.advanceScheduledReturn=due;
    leg.requesterId=parent.requesterId;leg.requesterName=parent.requesterName;leg.requesterEmail=parent.requesterEmail;leg.department=parent.department;
    leg.managerEmail=parent.managerEmail;leg.managerId=parent.managerId;leg.managerApprovalExempt=parent.managerApprovalExempt;
    leg.approvedAt=parent.approvedAt;leg.approvedById=parent.approvedById;leg.managerNote=parent.managerNote;
    leg.pickupLocation=parent.destination;leg.destination=parent.pickupLocation;leg.pickupLocationId=parent.destinationId;leg.destinationId=parent.pickupLocationId;
    if(parent.waypoints!=null){List<TripRoutePolicy.Stop> reverse=new ArrayList<>(parent.waypoints);Collections.reverse(reverse);leg.waypoints=reverse;}
    leg.purpose=parent.purpose;leg.passengers=parent.passengers;leg.passengerDetails=parent.passengerDetails==null?null:List.copyOf(parent.passengerDetails);leg.waitingSince=arrived?parent.completedAt:null;leg.preferredReturnAt=parent.preferredReturnAt;
    return leg;
  }
  private CarBooking ensureReturnLeg(CarBooking parent){
    if(!Boolean.TRUE.equals(parent.roundTrip)||returnLeg(parent))return null;
    LocalDateTime now=LocalDateTime.now(clock);
    boolean arrived=parent.status==CarBookingStatus.COMPLETED&&parent.completedAt!=null;
    boolean fixed=RecurringSchedulePolicy.fixedReturn(parent);
    boolean manualAdvance=Boolean.TRUE.equals(parent.sameReturnResources)&&parent.confirmedReturnPickupAt!=null&&parent.confirmedReturnArrivalAt!=null&&!DispatchVisibility.pending(parent)&&parent.status==CarBookingStatus.ASSIGNED;
    boolean due=manualAdvance||RecurringSchedulePolicy.advanceReturnDue(parent,now);
    CarBooking existing=bookings.findById(returnId(parent)).orElse(null);
    if(existing!=null){
      if((manualAdvance||arrived&&existing.waitingSince==null)&&existing.recurringScheduleId==null&&Boolean.TRUE.equals(existing.advanceScheduledReturn)&&existing.startedAt==null&&
          (existing.status==CarBookingStatus.APPROVED||existing.status==CarBookingStatus.CANCELLED&&"Outbound changed to one-way".equals(existing.closedReason))&&
          (existing.requestedPickupAt==null||existing.status==CarBookingStatus.CANCELLED)){
        existing.status=CarBookingStatus.APPROVED;existing.closedReason=null;existing.cancelledAt=null;
        existing.pickupLocation=parent.destination;existing.destination=parent.pickupLocation;existing.pickupLocationId=parent.destinationId;existing.destinationId=parent.pickupLocationId;
        List<TripRoutePolicy.Stop> reverse=new ArrayList<>(parent.waypoints==null?List.of():parent.waypoints);Collections.reverse(reverse);existing.waypoints=reverse;
        existing.passengers=parent.passengers;existing.passengerDetails=parent.passengerDetails==null?null:List.copyOf(parent.passengerDetails);existing.purpose=parent.purpose;
        if(Boolean.TRUE.equals(parent.sameReturnResources)){existing.preferredVehicleId=parent.vehicleId;existing.preferredDriverId=parent.driverId;}
        if(arrived){existing.waitingSince=parent.completedAt;existing.preferredReturnAt=parent.preferredReturnAt;existing.pickupAt=parent.preferredReturnAt!=null&&parent.preferredReturnAt.isAfter(parent.completedAt)?parent.preferredReturnAt:parent.completedAt;existing.returnAt=existing.pickupAt.plusHours(1);}
        if(manualAdvance){existing.pickupAt=parent.confirmedReturnPickupAt;existing.returnAt=parent.confirmedReturnArrivalAt;}
        return persist(existing);
      }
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
    CarBooking leg=newReturnLeg(parent,arrived,due);
    leg.status=CarBookingStatus.APPROVED;
    if(manualAdvance){leg.pickupAt=parent.confirmedReturnPickupAt;leg.returnAt=parent.confirmedReturnArrivalAt;leg.requestedPickupAt=leg.pickupAt;leg.requestedReturnAt=leg.returnAt;}
    else if(due&&(!arrived||!parent.preferredReturnAt.isBefore(parent.completedAt))){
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
  // Driver kept the vehicle with the group. Record both actual legs without
  // opening a temporary waiting request or notifying dispatch to allocate it.
  public synchronized CarBooking finishRoundTrip(String id,RoundTripFinishRequest req,User actor){
    return write(()->{
      requireCarManager(actor);
      if(req==null||!req.driverConfirmed())throw AppException.badRequest("DRIVER_CONFIRMATION_REQUIRED","Confirm both legs with the driver.");
      CarBooking anchor=get(id);
      status(anchor,CarBookingStatus.IN_PROGRESS);
      List<CarBooking> all=activeBookings(), members=tripMembers(anchor,all);
      LocalDateTime now=LocalDateTime.now(clock);
      LocalDateTime arrival=req.outboundArrivalAt(), departure=req.returnDepartureAt();
      LocalDateTime end=req.completedAt()==null?now:req.completedAt();
      String memo=note(req.note());
      if(memo.length()>500||arrival==null||departure==null||departure.isBefore(arrival)||!end.isAfter(departure)||end.isAfter(now))
        throw AppException.badRequest("INVALID_COMPLETION_TIME","Check outbound arrival, return departure and completion times.");
      Set<String> ids=new HashSet<>();
      for(CarBooking m:members)ids.add(m.id);
      if(req.versions()==null||!ids.equals(req.versions().keySet()))
        throw AppException.conflict("STALE_BOOKING","Trip membership changed. Refresh and try again.");
      if(!validTripResources(anchor,members)||!TripRoutePolicy.allSame(members.stream().map(CarBookingService::routeOf).toList()))
        throw AppException.conflict("SEPARATE_RETURN","Different routes or crews require separate returns.");
      String key="return-trip-"+tripKey(anchor);
      List<CarBooking> returns=new ArrayList<>();
      Set<String> excluded=new HashSet<>(ids);
      Set<String> existingReturns=new HashSet<>();
      // Check the complete group before the first write, including existing reservations.
      for(CarBooking m:members){
        checkVersion(m,req.versions().get(m.id));
        status(m,CarBookingStatus.IN_PROGRESS);
        if(!Boolean.TRUE.equals(m.roundTrip)||returnLeg(m)||m.adminDeletedAt!=null||m.recurringScheduleId!=null||
            m.continuationOfTripId!=null||DispatchVisibility.pending(m)||m.waypoints!=null&&!m.waypoints.isEmpty()||
            m.startedAt==null||!arrival.isAfter(req.outboundDepartureAt()==null?m.startedAt:req.outboundDepartureAt()))
          throw AppException.conflict("SEPARATE_RETURN","Use separate legs for this trip or check the actual arrival.");
        CarBooking leg=bookings.findById(returnId(m)).orElse(null);
        if(leg!=null){
          existingReturns.add(leg.id);
          if(req.returnVersions()!=null)checkVersion(leg,req.returnVersions().get(leg.id));
          boolean assigned=leg.status==CarBookingStatus.ASSIGNED;
          boolean waiting=leg.status==CarBookingStatus.APPROVED||leg.status==CarBookingStatus.PENDING_ASSIGNMENT;
          if(!Objects.equals(leg.parentRequestId,m.id)||(!assigned&&!waiting)||
              leg.adminDeletedAt!=null||leg.startedAt!=null||DispatchVisibility.pending(leg)||hasProposal(leg)||
              leg.continuationOfTripId!=null||leg.recurringScheduleId!=null||leg.waypoints!=null&&!leg.waypoints.isEmpty()||
              (assigned||leg.tripId!=null&&!leg.tripId.isBlank())&&!key.equals(leg.tripId)||
              !Objects.equals(leg.passengers,m.passengers)||!Objects.equals(leg.passengerDetails,m.passengerDetails)||
              !Objects.equals(leg.pickupLocation,m.destination)||!Objects.equals(leg.destination,m.pickupLocation)||
              !Objects.equals(leg.pickupLocationId,m.destinationId)||!Objects.equals(leg.destinationId,m.pickupLocationId))
            throw AppException.conflict("SEPARATE_RETURN","The return has its own plan. Finish the outbound only.");
          leg=leg.detachedView();
        }else leg=newReturnLeg(m,false,false);
        if(leg.status!=CarBookingStatus.ASSIGNED){
          clearProposal(leg);
          leg.manualAssignmentRequired=null;
          leg.tripId=key;leg.vehicleId=m.vehicleId;leg.driverId=m.driverId;
          leg.assignedVehiclePlate=m.assignedVehiclePlate;leg.assignedVehicleName=m.assignedVehicleName;
          leg.assignedDriverName=m.assignedDriverName;leg.assignedDriverPhone=m.assignedDriverPhone;
          leg.assignedAt=m.assignedAt;leg.pickupAt=departure;leg.returnAt=end;
          leg.tripRoute=routeOf(leg).stops();
        }
        LocalDateTime planned=leg.status==CarBookingStatus.ASSIGNED?leg.pickupAt:(m.confirmedReturnPickupAt!=null?m.confirmedReturnPickupAt:m.preferredReturnAt);
        if(planned!=null&&!planned.toLocalDate().equals(departure.toLocalDate()))
          throw AppException.conflict("SEPARATE_RETURN","Return dates differ. Finish the outbound only.");
        excluded.add(leg.id);returns.add(leg);
      }
      if(req.returnVersions()!=null&&!existingReturns.equals(req.returnVersions().keySet()))
        throw AppException.conflict("STALE_BOOKING","Return bookings changed. Refresh and try again.");
      CarBooking crew=returns.get(0);
      if(!validTripResources(crew,returns))
        throw AppException.conflict("SEPARATE_RETURN","The group has multiple return crews.");
      boolean different=!Objects.equals(crew.vehicleId,anchor.vehicleId)||!Objects.equals(crew.driverId,anchor.driverId);
      if(different&&(!req.confirmDifferentReturn()||req.returnVersions()==null||req.outboundDepartureAt()==null||
          returns.stream().anyMatch(r->r.version==null)))
        throw AppException.conflict("RETURN_CONFIRMATION_REQUIRED","Confirm the assigned return vehicle and driver.");
      for(CarBooking other:all)if(!excluded.contains(other.id)&&
          (key.equals(tripKey(other))||Objects.equals(other.continuationOfTripId,tripKey(anchor))||
           Objects.equals(other.continuationOfTripId,key)||ids.contains(other.parentRequestId)))
        throw AppException.conflict("SEPARATE_RETURN","Linked legs must be handled separately.");
      if(members.stream().filter(m->m.preferredReturnAt!=null).map(m->m.preferredReturnAt.toLocalDate()).distinct().count()>1)
        throw AppException.conflict("SEPARATE_RETURN","Different return days require separate return plans.");
      LocalDateTime first=members.stream().map(m->m.startedAt).min(LocalDateTime::compareTo).orElseThrow();
      if(req.outboundDepartureAt()!=null&&req.outboundDepartureAt().isBefore(first))first=req.outboundDepartureAt();
      for(CarBooking other:all)if(!excluded.contains(other.id)){
        boolean outVehicle=Objects.equals(other.vehicleId,anchor.vehicleId);
        boolean outDriver=Objects.equals(other.driverId,anchor.driverId);
        boolean backVehicle=Objects.equals(other.vehicleId,crew.vehicleId);
        boolean backDriver=Objects.equals(other.driverId,crew.driverId);
        // Only a resource retained for both legs is occupied during the wait.
        boolean retained=(outVehicle&&backVehicle)||(outDriver&&backDriver);
        if(retained?overlapsClosure(other,first,end):
            ((outVehicle||outDriver)&&overlapsClosure(other,first,arrival)||
             (backVehicle||backDriver)&&overlapsClosure(other,departure,end)))
          throw AppException.conflict("SCHEDULE_CONFLICT","Resolve overlapping vehicle or driver reservations first.");
      }
      for(CarBooking m:members)validatePassengerWindow(PassengerSchedulePolicy.identities(m),departure,end,excluded);
      if(req.outboundDepartureAt()!=null){
        for(CarBooking m:members)validatePassengerWindow(PassengerSchedulePolicy.identities(m),req.outboundDepartureAt(),arrival,excluded);
        TripTimeline out=finishTimes(anchor,req.outboundDepartureAt(),arrival,req.timelineVersion(),actor,now);
        TripTimeline back=finishTimes(returns.get(0),departure,end,null,actor,now);
        timelines.save(out);
        timelines.save(back);
      }
      CarDtos.TripExpenses tripExpenses=normalizeExpenses(req.expenses());
      CarBooking result=anchor;
      for(int i=0;i<members.size();i++){
        CarBooking m=members.get(i), leg=returns.get(i);
        leg.waitingSince=arrival;leg.startedAt=departure;leg.startedAutomatically=false;
        recordClosedLeg(leg,end,now,actor,memo);
        recordClosedLeg(m,arrival,now,actor,memo);
        if(tripExpenses!=null)m.expenses=tripExpenses;
        CarBooking back=persist(leg);
        CarBooking saved=persist(m);
        if(saved.id.equals(id))result=saved;
        log(saved,actor,"END_TRIP","Outbound departure: "+(req.outboundDepartureAt()==null?m.startedAt:req.outboundDepartureAt())+"; Outbound arrived: "+arrival+"; "+resourceSnapshot(saved));
        log(back,actor,"START_TRIP","Actual return departure: "+departure+(different?"; Confirmed different return crew: "+resourceSnapshot(back):""));
        log(back,actor,"END_TRIP","Actual return arrival: "+end+"; "+resourceSnapshot(back));
        logReturnParent(back,actor,"RETURN_TRIP_COMPLETED","Return completed together with outbound: "+end);
        notifications.notifyUser(saved.requesterId,NotificationType.CAR_COMPLETED,"Trip completed",
            "Both legs have been completed.","CAR_BOOKING",back.id,"/my-car-bookings");
      }
      return result;
    });
  }
  private static boolean overlapsClosure(CarBooking other,LocalDateTime from,LocalDateTime until){
    return other.status==CarBookingStatus.IN_PROGRESS||other.pickupAt==null||other.returnAt==null||
        other.pickupAt.isBefore(until)&&from.isBefore(other.returnAt)||
        DispatchVisibility.pending(other)&&Boolean.TRUE.equals(other.sameReturnResources)&&
        other.confirmedReturnPickupAt!=null&&other.confirmedReturnArrivalAt!=null&&
        other.confirmedReturnPickupAt.isBefore(until)&&from.isBefore(other.confirmedReturnArrivalAt);
  }
  private TripTimeline finishTimes(CarBooking leg,LocalDateTime start,LocalDateTime end,Long expected,User actor,LocalDateTime now){
    String key=tripKey(leg);
    TripTimeline data=timelines.findById(key).orElseGet(TripTimeline::new);
    if(!Objects.equals(expected,data.version))throw AppException.conflict("STALE_TIMELINE","Timeline changed. Refresh before confirming.");
    var route=physicalRoute(leg);
    if(route.size()!=2||!route.get(0).key().equals(pickupKey(leg))||!route.get(1).key().equals(dropoffKey(leg)))
      throw AppException.conflict("SEPARATE_RETURN","Record this itinerary separately.");
    data.id=key;data.route=route;
    data.moments=List.of(new TripTimelinePolicy.Moment(pickupKey(leg),null,start),new TripTimelinePolicy.Moment(dropoffKey(leg),end,null));
    data.updatedBy=actor.getId();data.updatedAt=now;data.lastReason="Driver confirmed both legs";
    return data;
  }
  private static void recordClosedLeg(CarBooking leg,LocalDateTime actual,LocalDateTime now,User actor,String memo){
    leg.status=CarBookingStatus.COMPLETED;leg.completedAt=actual;leg.completionRecordedAt=now;
    leg.completedById=actor.getId();leg.driverConfirmedCompletion=true;leg.completionNote=memo;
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
    if("EXTENSION".equals(b.runningJoinKind)){
      if(!allPredecessorsCompleted(b))throw AppException.conflict("CONTINUATION_NOT_READY","Complete the original passengers' leg before ending the extension.");
      for(String predecessor:b.continuationPredecessorIds){CarBooking prev=bookings.findById(predecessor).orElseThrow(()->AppException.conflict("CONTINUATION_NOT_READY","Original trip missing."));if(actual.isBefore(prev.completedAt))throw AppException.badRequest("INVALID_COMPLETION_TIME","Extension completion cannot precede the original trip completion.");}
    }
    for(CarBooking linked:activeBookings())if(overlappingLink(linked)&&Objects.equals(linked.continuationOfTripId,tripKey(b))&&linked.startedAt!=null&&actual.isBefore(linked.startedAt))throw AppException.badRequest("INVALID_COMPLETION_TIME","Original trip cannot end before the confirmed linked pickup.");
    String completionNote=note(req.note());if(completionNote.length()>500)throw AppException.badRequest("INVALID_FIELD","Completion note is too long.");
    CarDtos.TripExpenses tripExpenses=normalizeExpenses(req.expenses());
    for(CarBooking m:members){recordClosedLeg(m,actual,now,actor,completionNote);if(tripExpenses!=null)m.expenses=tripExpenses;CarBooking saved=persist(m);if(Objects.equals(saved.id,id))result=saved;
      log(saved,actor,"END_TRIP","Driver reported completion at "+actual+". Recorded at "+now+". "+resourceSnapshot(saved)+"; "+completionNote);
      logReturnParent(saved,actor,"RETURN_TRIP_COMPLETED",resourceSnapshot(saved)+"; Actual start: "+saved.startedAt+"; Actual end: "+actual);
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
    if(members.stream().anyMatch(DispatchVisibility::pending)&&!selected.equals(actual))throw AppException.conflict("DISPATCH_APPROVAL_REQUIRED","Withdraw the entire pending plan before changing its membership.");
    if(members.stream().anyMatch(m->selected.contains(m.id)&&hasReservedManualReturn(m)))throw AppException.conflict("RETURN_PLAN_LOCKED","Withdraw the reserved return first.");
    String previousTrip=tripKey(b);
    // Preserve the old trip key for any remaining passengers, even if the anchor leaves.
    for(CarBooking m:members)if(!selected.contains(m.id)&&(m.tripId==null||m.tripId.isBlank())){m.tripId=previousTrip;persist(m);}
    List<CarBooking> saved=new ArrayList<>();
    for(CarBooking m:members)if(selected.contains(m.id)){
      String oldVehicle=m.vehicleId,oldDriver=m.driverId;boolean wasDraft=Boolean.TRUE.equals(m.dispatchApprovalPending);
      if(returnLeg(m)&&Boolean.TRUE.equals(m.advanceScheduledReturn)&&m.recurringScheduleId==null){
        // Release the confirmed time but retain the dependency on the outbound and the preferred resources.
        m.preferredVehicleId=m.vehicleId;m.preferredDriverId=m.driverId;m.requestedPickupAt=null;m.requestedReturnAt=null;
        bookings.findById(m.parentRequestId).ifPresent(parent->{parent.sameReturnResources=null;parent.confirmedReturnPickupAt=null;parent.confirmedReturnArrivalAt=null;persist(parent);log(parent,actor,"RETURN_PLAN_WITHDRAWN","Return: "+m.id+"; "+resourceSnapshot(m));});
      }
      clearAssignment(m);clearProposal(m);
      if(m.recurringScheduleId!=null)m.manualAssignmentRequired=true;
      m.status=CarBookingStatus.APPROVED;CarBooking changed=persist(m);saved.add(changed);
      log(changed,actor,"REMOVED_FROM_TRIP","Previous trip: "+previousTrip+"; vehicle: "+oldVehicle+"; driver: "+oldDriver);
      if(wasDraft)continue; // draft was never confirmed to passengers
      notifications.notifyUser(changed.requesterId,NotificationType.CAR_ASSIGNED,"Vehicle assignment withdrawn","Admin will arrange another trip.","CAR_BOOKING",changed.id,"/my-car-bookings");
      mail.sendExcept(changed,"ASSIGNMENT_WITHDRAWN",changed.requesterEmail,"Vehicle assignment withdrawn","Your request is approved and waiting for another vehicle.","/my-car-bookings",actor);
    mail.passengerChange(changed,"Shared car assignment withdrawn","The previous vehicle assignment is no longer valid.",actor);
    }
    refreshRemainingRoute(previousTrip,selected,actor);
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
  public synchronized CarBooking cancel(String id,User actor){return cancelInside(id,actor,null,false);}
  public synchronized CarBooking cancel(String id,User actor,Long expected){return cancelInside(id,actor,expected,true);}
  private CarBooking cancelInside(String id,User actor,Long expected,boolean verifyVersion){
    return write(()->{
      CarBooking b=get(id);if(actor==null || !actor.isEnabled() || actor.getRole()==null || actor.getRole()==Role.VIEWER || (!Objects.equals(b.requesterId,actor.getId()) && !canManageCars(actor)))throw AppException.forbidden("Only requester, Car Booking Manager or Admin can cancel.");
      if(verifyVersion)checkVersion(b,expected);
      if(returnLeg(b))throw AppException.conflict("INVALID_STATUS","Return trips are arranged by the Car Booking Manager.");
      status(b,CarBookingStatus.PENDING_APPROVAL,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,CarBookingStatus.ASSIGNED);
      // Once a demand has passed approval (including approval-exempt requests),
      // only fleet operations may cancel it. Requesters cannot bypass this via API.
      if(b.status!=CarBookingStatus.PENDING_APPROVAL&&!canManageCars(actor))
        throw AppException.forbidden("Only the dispatch team can cancel an approved car request.");
      return cancelBooking(b,actor,false,b.status);
    });
  }
  private void refreshRemainingRoute(String key,Set<String> removed,User actor){
    List<CarBooking> remaining=activeBookings().stream().filter(m->Objects.equals(tripKey(m),key)&&!removed.contains(m.id)).toList();
    if(remaining.isEmpty())return;
    List<TripRoutePolicy.Stop> existing=remaining.get(0).tripRoute;
    if(existing==null||existing.size()<=2)return;
    List<TripRoutePolicy.Route> routes=remaining.stream().map(CarBookingService::routeOf).toList();
    List<TripRoutePolicy.Stop> next;
    try{next=TripRoutePolicy.prunePlan(routes,existing);}catch(IllegalArgumentException e){throw AppException.conflict("ROUTE_MISMATCH","Remaining route needs manual review: "+e.getMessage());}
    List<PlannedStopPolicy.Moment> pruned=null;
    if(remaining.get(0).plannedStops!=null){Map<String,PlannedStopPolicy.Moment> old=new HashMap<>();for(var moment:remaining.get(0).plannedStops)old.put(moment.key(),moment);List<PlannedStopPolicy.Moment> times=new ArrayList<>();for(int i=0;i<next.size();i++){var stop=next.get(i);var moment=old.get(stop.key());times.add(new PlannedStopPolicy.Moment(stop.key(),i==0?null:i==next.size()-1?endOf(remaining):moment.arrivalAt(),i==next.size()-1?null:i==0?startOf(remaining):moment.departureAt()));}pruned=validatePlannedStops(next,times,startOf(remaining),endOf(remaining));}
    for(CarBooking m:remaining)if(!Objects.equals(m.tripRoute,next)){m.tripRoute=next;m.plannedStops=pruned;if(m.status==CarBookingStatus.ASSIGNED&&remaining.stream().anyMatch(x->!returnLeg(x)))stageDispatch(m,actor);persist(m);}
  }
  private CarBooking cancelBooking(CarBooking b,User actor,boolean deleted,CarBookingStatus previous){
    String oldTrip=tripKey(b);boolean wasAssigned=previous==CarBookingStatus.ASSIGNED;
    if(b.startedAt!=null||((wasAssigned||b.tripId!=null)&&tripMembers(b,activeBookings()).stream().anyMatch(m->m.startedAt!=null||m.status==CarBookingStatus.IN_PROGRESS)))throw AppException.conflict("INVALID_STATUS","A trip that has started cannot be cancelled or deleted.");
    if(wasAssigned){List<CarBooking> remaining=tripMembers(b,activeBookings());if(remaining.stream().anyMatch(CarBookingService::submittedDispatch))for(CarBooking m:remaining)if(!Objects.equals(m.id,b.id)&&Boolean.TRUE.equals(m.dispatchApprovalPending)){stageDispatch(m,actor);persist(m);log(m,actor,"DISPATCH_RECALLED","Trip membership changed by cancellation.");}}
    if(DispatchVisibility.pending(b))clearAssignment(b);b.dispatchApprovalPending=false;b.dispatchDraft=false;b.status=CarBookingStatus.CANCELLED;b.cancelledAt=LocalDateTime.now(clock);clearProposal(b);b=persist(b);if(wasAssigned)refreshRemainingRoute(oldTrip,Set.of(b.id),actor);cancelAdvanceReturn(b,actor,"Outbound cancelled");
    String title=deleted?"Car request deleted by "+reviewerRole(actor):"Car request cancelled";
    String description=deleted?reviewerRole(actor)+" deleted this request. Reason: "+b.adminDeleteReason:"The car request has been cancelled.";
    log(b,actor,deleted?"ADMIN_DELETED":"CANCELLED",deleted?"Previous status: "+previous+"; Reason: "+b.adminDeleteReason:"");
    notifications.notifyUser(b.requesterId,NotificationType.CAR_CANCELLED,title,description,"CAR_BOOKING",b.id,"/my-car-bookings");
    notifications.notifyCarManagersExcept(null,NotificationType.CAR_CANCELLED,title,b.requesterName+" — "+description,"CAR_BOOKING",b.id,"/car-assignments");
    mail.sendExcept(b,"CANCELLED",b.requesterEmail,title,description,"/my-car-bookings",actor);
    mail.passengerChange(b,"Shared car request cancelled",description,actor);
    if(previous==CarBookingStatus.PENDING_APPROVAL&&!note(b.managerEmail).isEmpty())mail.sendExcept(b,"CANCELLED_MANAGER",b.managerEmail,title,description,"/manager-approvals",actor);
    if(previous!=CarBookingStatus.PENDING_APPROVAL)mail.alertAdminsExcept(b,"CANCELLED_ADMIN",title,description+" Other passengers on the shared trip are unaffected.",actor);publishApprovalChange();return b;
  }
  public record VehiclePhoto(String base64) {}
  public VehiclePhoto vehiclePhoto(String id,User actor){
    requireCarManager(actor);
    return new VehiclePhoto(vehicles.findById(id).orElseThrow(()->AppException.notFound("Vehicle not found.")).photoBase64);
  }
  public VehiclePhoto bookingVehiclePhoto(String bookingId,User actor){
    CarBooking booking=get(bookingId);if(!passengerCanTrack(booking,actor))ensureCanRead(booking,actor);
    if(booking.vehicleId==null || (DispatchVisibility.pending(booking)&&(!canManageCars(actor)||Objects.equals(booking.requesterId,actor.getId()))))return new VehiclePhoto(null);
    return new VehiclePhoto(vehicles.findById(booking.vehicleId).map(v->v.photoBase64).orElse(null));
  }
  public List<Vehicle> listVehicles(User actor){if(!(actor!=null&&actor.isEnabled()&&actor.isCanManageSchedules()))requireCarManager(actor);return vehicles.findAll().stream().sorted(Comparator.comparing(v->v.plateNumber)).toList();}
  public record DriverPhoto(String base64) {}
  public DriverPhoto driverPhoto(String id,User actor){
    requireCarManager(actor);
    return new DriverPhoto(drivers.findById(id).orElseThrow(()->AppException.notFound("Driver not found.")).photoBase64);
  }
  public List<Driver> listDrivers(User actor){if(!(actor!=null&&actor.isEnabled()&&actor.isCanManageSchedules()))requireCarManager(actor);return drivers.findAll().stream().sorted(Comparator.comparing(d->d.fullName)).toList();}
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
  public record DriverLeaveRequest(java.time.LocalDate fromDate, java.time.LocalDate toDate, String leaveType, String note) {}
  public synchronized Driver addDriverLeave(String driverId, DriverLeaveRequest req, User actor){
    return write(()->{
      requireCarManager(actor);
      if(req==null || req.fromDate()==null)throw AppException.badRequest("INVALID_LEAVE","Leave start date is required.");
      java.time.LocalDate from=req.fromDate();
      java.time.LocalDate to=req.toDate()==null?from:req.toDate();
      if(to.isBefore(from))throw AppException.badRequest("INVALID_LEAVE","Leave end date cannot be before start date.");
      String leaveType=note(req.leaveType()).isBlank()?"AL":note(req.leaveType());
      String memo=note(req.note());
      if(memo.length()>200)throw AppException.badRequest("INVALID_LEAVE","Leave note is too long.");
      Driver d=drivers.findById(driverId).orElseThrow(()->AppException.notFound("Driver not found."));
      boolean hasTrip=bookings.findByStatusInOrderByCreatedAtDesc(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)).stream()
          .filter(b->b.adminDeletedAt==null && Objects.equals(b.driverId,driverId) && b.pickupAt!=null)
          .anyMatch(b->{
            java.time.LocalDate bs=b.pickupAt.toLocalDate();
            java.time.LocalDate be=b.returnAt==null?bs:b.returnAt.toLocalDate();
            return !bs.isAfter(to) && !from.isAfter(be);
          });
      if(hasTrip)throw AppException.conflict("DRIVER_HAS_ACTIVE_TRIP","Driver already has an assigned or active trip during these dates. Reassign the trip first.");
      List<Driver.LeaveEntry> list=d.leaveDates==null?new ArrayList<>():new ArrayList<>(d.leaveDates);
      for(Driver.LeaveEntry existing:list){
        java.time.LocalDate ef=existing.fromDate(), et=existing.toDate()==null?ef:existing.toDate();
        if(!from.isAfter(et) && !ef.isAfter(to))throw AppException.conflict("LEAVE_OVERLAP","Leave dates overlap with an existing leave entry.");
      }
      list.add(new Driver.LeaveEntry(UUID.randomUUID().toString(),from,to,leaveType,memo));
      list.sort(Comparator.comparing(Driver.LeaveEntry::fromDate));
      d.leaveDates=list;
      return drivers.save(d);
    });
  }
  public synchronized Driver removeDriverLeave(String driverId, String leaveId, User actor){
    return write(()->{
      requireCarManager(actor);
      Driver d=drivers.findById(driverId).orElseThrow(()->AppException.notFound("Driver not found."));
      if(d.leaveDates==null || d.leaveDates.isEmpty())return d;
      List<Driver.LeaveEntry> next=d.leaveDates.stream().filter(x->!Objects.equals(x.id(),leaveId)).toList();
      d.leaveDates=next.isEmpty()?null:next;
      return drivers.save(d);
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
