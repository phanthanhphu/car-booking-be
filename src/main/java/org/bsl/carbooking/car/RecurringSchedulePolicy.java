package org.bsl.carbooking.car;
import java.time.*;
import java.util.*;
/** Calendar dates are in the existing application Clock's configured zone. */
public final class RecurringSchedulePolicy {
    private RecurringSchedulePolicy() {}
    // Only legacy bookings with fixed return dates retain the old one-day window.
    private static final int LEGACY_RETURN_HORIZON_DAYS=1;
    public static LocalDate weekEnd(LocalDate date){return date.plusDays(7-date.getDayOfWeek().getValue());}
    public static String occurrenceId(String scheduleId, LocalDate date){return "schedule-"+scheduleId+"-"+date;}
    public static List<LocalDate> dueDates(RecurringSchedule s,LocalDateTime now){
        List<LocalDate> dates=new ArrayList<>();
        if(!s.active||s.deletedAt!=null)return dates;
        for(LocalDate d=now.toLocalDate();!d.isAfter(weekEnd(now.toLocalDate()));d=d.plusDays(1)){
            if((s.startDate!=null&&d.isBefore(s.startDate))||(s.endDate!=null&&d.isAfter(s.endDate))||!s.weekdays.contains(d.getDayOfWeek())||(s.skippedDates!=null&&s.skippedDates.contains(d)))continue;
            if(d.atTime(s.departureTime).isAfter(now))dates.add(d);
        }
        return dates;
    }
    public static String preferredVehicle(RecurringSchedule s,boolean returning){
        return returning&&Boolean.FALSE.equals(s.returnSameResources)?s.returnPreferredVehicleId:s.preferredVehicleId;
    }
    public static String preferredDriver(RecurringSchedule s,boolean returning){
        return returning&&Boolean.FALSE.equals(s.returnSameResources)?s.returnPreferredDriverId:s.preferredDriverId;
    }
    public static boolean sameLeg(CarBooking a,CarBooking b){return (a.parentRequestId==null)==(b.parentRequestId==null);}
    public static boolean fixedReturn(CarBooking parent){return parent.recurringScheduleId!=null&&parent.parentRequestId==null&&Boolean.TRUE.equals(parent.roundTrip)&&parent.preferredReturnAt!=null&&parent.plannedReturnDurationMinutes!=null&&parent.plannedReturnDurationMinutes>0;}
    public static boolean advanceReturnDue(CarBooking parent,LocalDateTime now){
        return fixedReturn(parent)&&parent.adminDeletedAt==null&&List.of(CarBookingStatus.APPROVED,CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS,CarBookingStatus.COMPLETED).contains(parent.status)
            &&withinAssignmentWindow(parent.preferredReturnAt,now)&&expectedOutboundEnd(parent)!=null&&!parent.preferredReturnAt.isBefore(expectedOutboundEnd(parent));
    }
    private static LocalDateTime expectedOutboundEnd(CarBooking parent){return parent.status==CarBookingStatus.COMPLETED?parent.completedAt:parent.returnAt;}
    public static boolean advanceReturnMayStart(CarBooking leg,CarBooking parent,LocalDateTime now){
        if(!Boolean.TRUE.equals(leg.advanceScheduledReturn))return true;
        return parent!=null&&parent.status==CarBookingStatus.COMPLETED&&parent.completedAt!=null&&leg.pickupAt!=null&&!leg.pickupAt.isBefore(parent.completedAt)&&!leg.pickupAt.isAfter(now);
    }
    /** Only the upcoming travel day (and today's not-yet-departed trips) is materialized. */
    public static boolean withinAssignmentWindow(LocalDateTime pickup,LocalDateTime now){
        return pickup!=null&&pickup.isAfter(now)&&!pickup.toLocalDate().isAfter(now.toLocalDate().plusDays(LEGACY_RETURN_HORIZON_DAYS));
    }
    public static boolean autoAssignmentCandidate(RecurringSchedule s,CarBooking b,LocalDateTime now){
        return s!=null&&s.active&&s.deletedAt==null&&Objects.equals(s.id,b.recurringScheduleId)
            &&b.status==CarBookingStatus.APPROVED&&b.adminDeletedAt==null&&b.startedAt==null&&!Boolean.TRUE.equals(b.manualAssignmentRequired)
            &&b.pickupAt!=null&&b.pickupAt.isAfter(now)
            &&(b.parentRequestId==null?!b.pickupAt.toLocalDate().isAfter(weekEnd(now.toLocalDate())):
                Boolean.TRUE.equals(b.advanceScheduledReturn)&&withinAssignmentWindow(b.pickupAt,now)&&b.requestedPickupAt!=null&&b.requestedReturnAt!=null)
            &&(b.parentRequestId!=null||s.skippedDates==null||!s.skippedDates.contains(b.pickupAt.toLocalDate()));
    }
    /** A resource swap may never mutate completed, cancelled, running or already-due trips. */
    public static boolean changeableAssignment(CarBooking b,LocalDateTime now){
        return b.status==CarBookingStatus.ASSIGNED&&b.startedAt==null&&b.adminDeletedAt==null&&b.pickupAt!=null&&b.pickupAt.isAfter(now);
    }
    public static boolean futureOccurrence(CarBooking b,String scheduleId,LocalDateTime from){
        return Objects.equals(b.recurringScheduleId,scheduleId)&&b.pickupAt!=null&&!b.pickupAt.isBefore(from)&&b.adminDeletedAt==null&&b.startedAt==null&&
            List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.APPROVED,CarBookingStatus.PENDING_APPROVAL,CarBookingStatus.PENDING_ASSIGNMENT).contains(b.status);
    }
    public static boolean overlaps(LocalDateTime aStart,LocalDateTime aEnd,LocalDateTime bStart,LocalDateTime bEnd){return aStart.isBefore(bEnd)&&bStart.isBefore(aEnd);}
    public static boolean suppressRequester(RecurringSchedule s,CarBooking b,String recipient){
        return b.recurringScheduleId!=null && (s==null||!s.emailNotificationEnabled) && recipient!=null && b.requesterEmail!=null && recipient.trim().equalsIgnoreCase(b.requesterEmail.trim());
    }
    public static boolean driverMail(String event){return event!=null&&(event.startsWith("DRIVER_")||event.startsWith("CAR_DRIVER_"));}
}
