package org.bsl.carbooking.car;

import java.time.*;
import java.util.*;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.repository.UserRepository;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.validation.constraints.*;

@Service
public class RecurringScheduleService {
    private static final Logger LOG=LoggerFactory.getLogger(RecurringScheduleService.class);
    public record Request(String requesterId,@NotBlank String pickupLocationId,@NotBlank String destinationId,
        @NotBlank @Size(max=500) String purpose,@Min(1) @Max(100) int passengers,@Min(1) @Max(1440) int durationMinutes,
        @NotNull LocalDate startDate,LocalDate endDate,@NotNull LocalTime departureTime,@NotEmpty Set<@NotNull DayOfWeek> weekdays,
        @Size(max=366) Set<@NotNull LocalDate> skippedDates,boolean roundTrip,boolean preApproved,@Email String managerEmail,
        String preferredVehicleId,String preferredDriverId,@NotNull Boolean active,@NotNull Boolean emailNotificationEnabled,Boolean allowSharedTrip,Long version, @Size(max=200) String requesterUsername, @Email String requesterEmail, Boolean autoAssign, Integer returnDayOffset, java.time.LocalTime returnDepartureTime, Integer returnDurationMinutes, Boolean returnSameResources, String returnPreferredVehicleId, String returnPreferredDriverId) {}
    public record Person(String id,String name,String email,String department) {}
    public record Toggle(@NotNull Boolean enabled,Long version) {}
    public record ResourceChange(@NotBlank String bookingId,String vehicleId,String driverId,@NotBlank @Size(max=500) String reason,boolean future,Long bookingVersion,Long scheduleVersion) {}
    public record ResourceChangeResult(int tripsChanged,int waitingUpdated,RecurringSchedule schedule) {}
    public List<CarAuditEvent> history(String id,User actor){authorize(actor);get(id);return audit.findByBookingIdOrderByCreatedAtDesc("schedule:"+id);}
    public ResourceChangeResult change(String id,ResourceChange r,User actor){authorize(actor);return bookings.changeScheduleResources(id,r,actor);}
    private void log(RecurringSchedule s,User actor,String action,String details){CarAuditEvent e=new CarAuditEvent("schedule:"+s.id,action,actor.getId(),actor.getFullName(),details);e.createdAt=LocalDateTime.now(clock);audit.save(e);}
    private String summary(RecurringSchedule s){return "Requester: "+s.requesterName+"; route: "+s.pickupLocationId+" -> "+s.destinationId+"; days: "+s.weekdays+"; departure: "+s.departureTime+"; duration: "+s.durationMinutes+"; vehicle: "+s.preferredVehicleId+"; driver: "+s.preferredDriverId+"; email: "+s.emailNotificationEnabled+"; active: "+s.active+"; auto: "+s.autoAssign+"; return: "+s.returnDayOffset+" "+s.returnDepartureTime+"; return vehicle: "+RecurringSchedulePolicy.preferredVehicle(s,true)+"; return driver: "+RecurringSchedulePolicy.preferredDriver(s,true); }
    private final RecurringScheduleRepository schedules;
    private final UserRepository users;
    private final CarLocationService locations;
    private final CarBookingService bookings;
    private final CarBookingRepository bookingRows;
    private final VehicleRepository vehicles;
    private final DriverRepository drivers;
    private final CarBookingWriteGate gate;
    private final Clock clock;
    private final CarAuditRepository audit;
    public RecurringScheduleService(RecurringScheduleRepository s,UserRepository u,CarLocationService l,CarBookingService b,VehicleRepository v,DriverRepository d,CarBookingWriteGate g,Clock c,CarBookingRepository bookingRows,CarAuditRepository audit){this.audit=audit;this.bookingRows=bookingRows;schedules=s;users=u;locations=l;bookings=b;vehicles=v;drivers=d;gate=g;clock=c;}
    private void authorize(User u){if(u==null||!u.isEnabled()||u.getRole()==null||!(u.getRole()==Role.ADMIN||u.isCanManageSchedules()))throw AppException.forbidden("Schedule management permission required.");}
    private User requester(String id){return users.findById(id).filter(u->u.isEnabled()&&u.getRole()!=null&&u.getRole()!=Role.VIEWER).orElseThrow(()->AppException.badRequest("INVALID_REQUESTER","Select an active requester account."));}
    private RecurringSchedule get(String id){return schedules.findById(id).orElseThrow(()->AppException.notFound("Schedule not found."));}
    private void requireNotDeleted(RecurringSchedule s){if(s.deletedAt!=null)throw AppException.conflict("SCHEDULE_DELETED","This recurring schedule has been deleted.");}
    private void version(RecurringSchedule s,Long version){if(!Objects.equals(s.version,version))throw AppException.conflict("STALE_SCHEDULE","Schedule changed. Refresh and try again.");}
    private RecurringSchedule persist(RecurringSchedule s){try{return schedules.save(s);}catch(OptimisticLockingFailureException e){throw AppException.conflict("STALE_SCHEDULE","Schedule changed. Refresh and try again.");}}
    public List<RecurringSchedule> list(User actor){authorize(actor);return schedules.findAll().stream().sorted(Comparator.comparing(s->s.requesterName,String.CASE_INSENSITIVE_ORDER)).toList();}
    public List<CarBooking> occurrences(String id,User actor){authorize(actor);get(id);return bookingRows.findByRecurringScheduleIdOrderByPickupAtDesc(id);}
    public List<Person> people(User actor){authorize(actor);return users.findByEnabledTrue().stream().filter(u->u.getRole()!=null&&u.getRole()!=Role.VIEWER).map(u->new Person(u.getId(),u.getFullName(),u.getEmail(),u.getDepartment())).toList();}
    public synchronized RecurringSchedule save(String id,Request r,User actor){authorize(actor);RecurringSchedule result=gate.execute(()->{
        RecurringSchedule s=id==null?new RecurringSchedule():get(id);
        String previous=id==null?"":summary(s);
        if(id!=null){requireNotDeleted(s);version(s,r.version());}
        User owner=null;
        if(id!=null){
            if(!s.externalRequester)owner=requester(s.requesterId);
        }else{
            String username=blankToNull(r.requesterUsername());
            if(blankToNull(r.requesterId())!=null)owner=requester(r.requesterId());
            else if(username!=null){User match=users.findByUsernameIgnoreCase(username).orElse(null);if(match!=null)owner=requester(match.getId());}
            if(owner==null&&username==null)throw AppException.badRequest("INVALID_REQUESTER","Enter a username or passenger name.");
            s.id=UUID.randomUUID().toString();s.createdById=actor.getId();s.externalRequester=owner==null;
            s.requesterId=owner==null?"external-schedule:"+s.id:owner.getId();
            s.requesterUsername=owner==null?username:owner.getUsername();s.requesterName=owner==null?username:owner.getFullName();
        }
        if(id!=null&&r.requesterId()!=null&&!r.requesterId().isBlank()&&!Objects.equals(s.requesterId,r.requesterId()))throw AppException.badRequest("INVALID_REQUESTER","Create a new schedule to change the requester.");
        
        String recipient=owner==null?blankToNull(r.requesterEmail()):owner.getEmail();
        if(Boolean.TRUE.equals(r.emailNotificationEnabled())&&(recipient==null||!recipient.matches("(?i)^[^\\s@<>]+@[^\\s@<>]+\\.[^\\s@<>]+$")))throw AppException.badRequest("INVALID_EMAIL","Enter a valid email or disable email notifications.");
        if(r.startDate()==null||r.departureTime()==null||r.weekdays()==null||r.weekdays().isEmpty()||r.weekdays().stream().anyMatch(Objects::isNull)||r.durationMinutes()<1||r.durationMinutes()>1440||r.passengers()<1||r.passengers()>100||r.active()==null||r.emailNotificationEnabled()==null||r.purpose()==null||r.purpose().isBlank()||r.purpose().length()>500)throw AppException.badRequest("INVALID_SCHEDULE","Complete all required schedule fields.");
        if(r.endDate()!=null&&r.endDate().isBefore(r.startDate()))throw AppException.badRequest("INVALID_TIME","End date cannot be before start date.");
        locations.resolve(r.pickupLocationId(),true);locations.resolve(r.destinationId(),false);
        if(Objects.equals(r.pickupLocationId(),r.destinationId()))throw AppException.badRequest("SAME_LOCATION","Pickup and destination must be different.");
        // A standing schedule is authorized by the fleet manager creating it, not by weekly approval.
        if(owner!=null&&Objects.equals(owner.getId(),actor.getId())&&bookings.requestPolicy(owner).managerEmailRequired())throw AppException.forbidden("Another fleet manager must create your own schedule.");
        String vehicleId=blankToNull(r.preferredVehicleId()),driverId=blankToNull(r.preferredDriverId());
        if(vehicleId==null||driverId==null)throw AppException.badRequest("MISSING_PREFERRED_RESOURCES","Select a vehicle and driver for the recurring schedule.");
        if(vehicleId!=null&&vehicles.findById(vehicleId).filter(v->v.active&&v.seats>=r.passengers()).isEmpty())throw AppException.badRequest("INVALID_VEHICLE","Preferred vehicle is unavailable or has insufficient seats.");
        if(driverId!=null&&drivers.findById(driverId).filter(d->d.active).isEmpty())throw AppException.badRequest("INVALID_DRIVER","Preferred driver is unavailable.");
        if(owner!=null){s.requesterName=owner.getFullName();s.requesterUsername=owner.getUsername();}s.requesterEmail=recipient;s.managerEmail=null;
        // New and edited templates always use the existing flexible Case 2 return flow.
        s.returnDayOffset=null;s.returnDepartureTime=null;s.returnDurationMinutes=null;
        s.returnSameResources=null;s.returnPreferredVehicleId=null;s.returnPreferredDriverId=null;
        s.autoAssign=true;
        s.pickupLocationId=r.pickupLocationId();s.destinationId=r.destinationId();s.purpose=r.purpose().trim();s.passengers=r.passengers();s.durationMinutes=r.durationMinutes();s.startDate=r.startDate();s.endDate=r.endDate();s.departureTime=r.departureTime();s.weekdays=new HashSet<>(r.weekdays());s.skippedDates=r.skippedDates()==null?new HashSet<>():new HashSet<>(r.skippedDates());
        s.roundTrip=r.roundTrip();s.preApproved=true;s.approvedById=actor.getId();s.preferredVehicleId=vehicleId;s.preferredDriverId=driverId;s.active=r.active();s.emailNotificationEnabled=r.emailNotificationEnabled();s.allowSharedTrip=true;s.updatedById=actor.getId();s.updatedAt=LocalDateTime.now(clock);RecurringSchedule saved=persist(s);log(saved,actor,id==null?"SCHEDULE_CREATED":"SCHEDULE_UPDATED",(id==null?"":"Before: "+previous+"; After: ")+summary(saved));return saved;
    });
        // Persist the template first; generation uses the existing booking write gate.
        // A transient failure must not report the saved schedule as unsaved.
        try{if(result.active)generate(result.id);}catch(RuntimeException e){LOG.warn("Schedule {} saved; generation will retry",result.id,e);}
        return result;
    }
    private String blankToNull(String s){return s==null||s.isBlank()?null:s.trim();}
    public synchronized RecurringSchedule toggle(String id,Toggle r,boolean email,User actor){authorize(actor);return gate.execute(()->{RecurringSchedule s=get(id);requireNotDeleted(s);version(s,r.version());if(r.enabled()==null)throw AppException.badRequest("REQUIRED_FIELD","Enabled is required.");String previous=summary(s);if(email){if(r.enabled()&&(s.requesterEmail==null||s.requesterEmail.isBlank()))throw AppException.badRequest("INVALID_EMAIL","Add a recipient email before enabling notifications.");s.emailNotificationEnabled=r.enabled();}else s.active=r.enabled();s.updatedById=actor.getId();s.updatedAt=LocalDateTime.now(clock);RecurringSchedule saved=persist(s);log(saved,actor,email?"SCHEDULE_EMAIL_CHANGED":"SCHEDULE_ACTIVE_CHANGED","Before: "+previous+"; After: "+summary(saved));return saved;});}
    /** Soft deletion preserves the schedule reference, mail settings and all generated bookings. */
    public synchronized RecurringSchedule delete(String id,Long expectedVersion,User actor){
        authorize(actor);return gate.execute(()->{
            RecurringSchedule s=get(id);if(s.deletedAt!=null)return s;
            version(s,expectedVersion);String previous=summary(s);
            s.active=false;s.deletedAt=LocalDateTime.now(clock);s.deletedById=actor.getId();
            s.updatedAt=s.deletedAt;s.updatedById=actor.getId();
            RecurringSchedule saved=persist(s);
            log(saved,actor,"SCHEDULE_DELETED","Before: "+previous+"; Schedule deleted; existing bookings preserved.");
            return saved;
        });
    }
    // A fresh read inside the booking write gate rechecks every date and active flag.
    public synchronized void generate(String id){
        RecurringSchedule s=get(id);
        for(LocalDate date:RecurringSchedulePolicy.dueDates(s,LocalDateTime.now(clock))){
            try{bookings.createScheduledOccurrence(id,date,schedules,locations);}
            catch(AppException e){
                if(!"REQUESTER_TIME_CONFLICT".equals(e.getCode()))throw e;
                LOG.warn("Schedule {} occurrence {} skipped: requester already has an overlapping booking",id,date);
            }
        }
        for(CarBooking b:bookingRows.findByRecurringScheduleIdOrderByPickupAtDesc(id))if(RecurringSchedulePolicy.advanceReturnDue(b,LocalDateTime.now(clock)))bookings.prepareScheduledReturn(b.id);
        for(CarBooking b:bookingRows.findByRecurringScheduleIdOrderByPickupAtDesc(id).stream().filter(b->b.pickupAt!=null).sorted(Comparator.comparing(b->b.pickupAt)).toList())if(RecurringSchedulePolicy.autoAssignmentCandidate(s,b,LocalDateTime.now(clock)))bookings.tryScheduledAssignment(b.id);
    }
    public List<String> activeIds(){return schedules.findByActiveTrue().stream().filter(s->s.deletedAt==null).map(s->s.id).toList();}
}
