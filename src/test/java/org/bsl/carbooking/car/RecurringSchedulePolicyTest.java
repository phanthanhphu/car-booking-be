package org.bsl.carbooking.car;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class RecurringSchedulePolicyTest {
  private final LocalDateTime now=LocalDateTime.of(2026,11,30,8,0);
  private RecurringSchedule schedule(){RecurringSchedule s=new RecurringSchedule();s.id="s1";s.active=true;s.startDate=now.toLocalDate();s.departureTime=LocalTime.of(7,30);s.weekdays=EnumSet.of(DayOfWeek.MONDAY,DayOfWeek.FRIDAY);return s;}
  @Test void weeklyHorizonAndPast(){
    RecurringSchedule s=schedule();s.weekdays=EnumSet.of(DayOfWeek.FRIDAY);
    assertEquals(List.of(LocalDate.parse("2026-12-04")),RecurringSchedulePolicy.dueDates(s,now));
    assertEquals(List.of(LocalDate.parse("2026-12-04")),RecurringSchedulePolicy.dueDates(s,now.plusDays(3)));
    assertEquals(List.of(LocalDate.parse("2026-12-11")),RecurringSchedulePolicy.dueDates(s,now.plusDays(10)));
    assertEquals(List.of(LocalDate.parse("2027-12-03")),RecurringSchedulePolicy.dueDates(s,LocalDateTime.parse("2027-12-02T08:00")));
    assertTrue(RecurringSchedulePolicy.dueDates(s,now.plusDays(4)).isEmpty());
  }
  @Test void skipsAndEndDate(){RecurringSchedule s=schedule();s.skippedDates.add(LocalDate.parse("2026-12-04"));assertTrue(RecurringSchedulePolicy.dueDates(s,now.plusDays(3)).isEmpty());s.endDate=LocalDate.parse("2026-12-10");assertTrue(RecurringSchedulePolicy.dueDates(s,now.plusDays(10)).isEmpty());}
  @Test void remainingDaysOfCurrentWeekOnly(){RecurringSchedule s=schedule();s.weekdays=EnumSet.allOf(DayOfWeek.class);assertEquals(List.of(LocalDate.parse("2026-11-30"),LocalDate.parse("2026-12-01"),LocalDate.parse("2026-12-02"),LocalDate.parse("2026-12-03"),LocalDate.parse("2026-12-04"),LocalDate.parse("2026-12-05"),LocalDate.parse("2026-12-06")),RecurringSchedulePolicy.dueDates(s,now.minusHours(1)));assertEquals(List.of(LocalDate.parse("2026-12-01"),LocalDate.parse("2026-12-02"),LocalDate.parse("2026-12-03"),LocalDate.parse("2026-12-04"),LocalDate.parse("2026-12-05"),LocalDate.parse("2026-12-06")),RecurringSchedulePolicy.dueDates(s,now));}
  @Test void retryFailedUpcomingButNeverCompletedOrFlexibleReturn(){
    RecurringSchedule s=schedule();s.autoAssign=false;CarBooking b=new CarBooking();b.recurringScheduleId=s.id;b.status=CarBookingStatus.APPROVED;b.pickupAt=now.plusDays(4);b.scheduleAutoAssignmentAttempted=true;
    assertTrue(RecurringSchedulePolicy.autoAssignmentCandidate(s,b,now));
    b.pickupAt=now.plusDays(7);assertFalse(RecurringSchedulePolicy.autoAssignmentCandidate(s,b,now));
    b.pickupAt=now.plusDays(1);b.status=CarBookingStatus.COMPLETED;assertFalse(RecurringSchedulePolicy.autoAssignmentCandidate(s,b,now));
    b.status=CarBookingStatus.APPROVED;b.parentRequestId="parent";assertFalse(RecurringSchedulePolicy.autoAssignmentCandidate(s,b,now));
    b.requestedPickupAt=b.pickupAt;b.requestedReturnAt=b.pickupAt.plusHours(1);assertFalse(RecurringSchedulePolicy.autoAssignmentCandidate(s,b,now));
    b.advanceScheduledReturn=true;assertTrue(RecurringSchedulePolicy.autoAssignmentCandidate(s,b,now));
  }
  @Test void sundayNeverMaterializesNextMonday(){
    RecurringSchedule s=schedule();s.weekdays=EnumSet.of(DayOfWeek.MONDAY);assertTrue(RecurringSchedulePolicy.dueDates(s,now.plusDays(6)).isEmpty());
    assertEquals(List.of(LocalDate.parse("2026-12-07")),RecurringSchedulePolicy.dueDates(s,now.plusDays(7).minusHours(1)));
  }
  @Test void simplifiedRoundTripDoesNotReserveReturnBeforeEndTrip(){
    CarBooking parent=new CarBooking();parent.recurringScheduleId="s1";parent.roundTrip=true;parent.status=CarBookingStatus.ASSIGNED;
    parent.pickupAt=now.plusHours(1);parent.returnAt=now.plusHours(2);
    assertFalse(RecurringSchedulePolicy.fixedReturn(parent));assertFalse(RecurringSchedulePolicy.advanceReturnDue(parent,now));
  }
  @Test void deletedScheduleNeverGeneratesOrRetriesEvenIfActiveFlagIsTrue(){
    RecurringSchedule s=schedule();s.deletedAt=now;s.autoAssign=true;
    assertTrue(RecurringSchedulePolicy.dueDates(s,now.plusDays(3)).isEmpty());
    CarBooking b=new CarBooking();b.recurringScheduleId=s.id;b.status=CarBookingStatus.APPROVED;b.pickupAt=now.plusDays(1);
    assertFalse(RecurringSchedulePolicy.autoAssignmentCandidate(s,b,now));
  }
  @Test void pausedSchedule(){RecurringSchedule s=schedule();s.active=false;assertTrue(RecurringSchedulePolicy.dueDates(s,now).isEmpty());}
  @Test void occurrenceIdStable(){assertEquals("schedule-s1-2026-12-04",RecurringSchedulePolicy.occurrenceId("s1",LocalDate.parse("2026-12-04")));}
  @Test void mailOnlySuppressesMatchingRequester(){RecurringSchedule s=schedule();s.emailNotificationEnabled=false;CarBooking b=new CarBooking();b.recurringScheduleId=s.id;b.requesterEmail="boss@example.com";assertTrue(RecurringSchedulePolicy.suppressRequester(s,b," BOSS@example.com "));assertFalse(RecurringSchedulePolicy.suppressRequester(s,b,"admin@example.com"));s.emailNotificationEnabled=true;assertFalse(RecurringSchedulePolicy.suppressRequester(s,b,"boss@example.com"));s.active=false;assertFalse(RecurringSchedulePolicy.suppressRequester(s,b,"boss@example.com"));b.recurringScheduleId=null;assertFalse(RecurringSchedulePolicy.suppressRequester(s,b,"boss@example.com"));}
  @Test void missingScheduleFailsClosed(){CarBooking b=new CarBooking();b.recurringScheduleId="missing";b.requesterEmail="boss@example.com";assertTrue(RecurringSchedulePolicy.suppressRequester(null,b,b.requesterEmail));}
  @Test void driverMailAlwaysSuppressed(){assertTrue(RecurringSchedulePolicy.driverMail("DRIVER_ASSIGNED"));assertTrue(RecurringSchedulePolicy.driverMail("CAR_DRIVER_CANCELLED"));assertFalse(RecurringSchedulePolicy.driverMail("ASSIGNED"));}
  @Test void completedAndRunningTripsNeverChange(){CarBooking b=new CarBooking();b.recurringScheduleId="s1";b.pickupAt=now.plusDays(3);for(var state:List.of(CarBookingStatus.COMPLETED,CarBookingStatus.IN_PROGRESS,CarBookingStatus.CANCELLED,CarBookingStatus.REJECTED)){b.status=state;assertFalse(RecurringSchedulePolicy.changeableAssignment(b,now));assertFalse(RecurringSchedulePolicy.futureOccurrence(b,"s1",now));}}
  @Test void changeScopeStartsAtSelectedTrip(){CarBooking b=new CarBooking();b.recurringScheduleId="s1";b.status=CarBookingStatus.ASSIGNED;b.pickupAt=now.plusDays(3);assertTrue(RecurringSchedulePolicy.changeableAssignment(b,now));assertTrue(RecurringSchedulePolicy.futureOccurrence(b,"s1",b.pickupAt));assertFalse(RecurringSchedulePolicy.futureOccurrence(b,"s2",now));assertFalse(RecurringSchedulePolicy.futureOccurrence(b,"s1",b.pickupAt.plusMinutes(1)));b.startedAt=now;assertFalse(RecurringSchedulePolicy.changeableAssignment(b,now));}
  @Test void dueAndDeletedAssignmentsCannotBeChanged(){CarBooking b=new CarBooking();b.status=CarBookingStatus.ASSIGNED;b.pickupAt=now;assertFalse(RecurringSchedulePolicy.changeableAssignment(b,now));b.pickupAt=now.plusHours(1);b.adminDeletedAt=now;assertFalse(RecurringSchedulePolicy.changeableAssignment(b,now));}
  @Test void backToBackDoesNotOverlapButConcurrentDoes(){assertFalse(RecurringSchedulePolicy.overlaps(now,now.plusHours(1),now.plusHours(1),now.plusHours(2)));assertTrue(RecurringSchedulePolicy.overlaps(now,now.plusHours(2),now.plusHours(1),now.plusHours(3)));}
  @Test void separateReturnPreferencesAndLegacyFallback(){
    RecurringSchedule s=schedule();s.preferredVehicleId="v1";s.preferredDriverId="d1";
    assertEquals("v1",RecurringSchedulePolicy.preferredVehicle(s,true));assertEquals("d1",RecurringSchedulePolicy.preferredDriver(s,true));
    s.returnSameResources=false;s.returnPreferredVehicleId="v2";s.returnPreferredDriverId="d2";
    assertEquals("v1",RecurringSchedulePolicy.preferredVehicle(s,false));assertEquals("d2",RecurringSchedulePolicy.preferredDriver(s,true));assertEquals("v2",RecurringSchedulePolicy.preferredVehicle(s,true));
    s.returnPreferredVehicleId=null;assertNull(RecurringSchedulePolicy.preferredVehicle(s,true));
  }
  @Test void returnGetsOwnOneDayWindowAndDoesNotRequireOutboundCompletionForReservation(){
    CarBooking parent=new CarBooking();parent.recurringScheduleId="s1";parent.roundTrip=true;parent.status=CarBookingStatus.ASSIGNED;
    parent.pickupAt=now.plusHours(1);parent.returnAt=now.plusHours(2);parent.preferredReturnAt=now.plusDays(3);parent.plannedReturnDurationMinutes=120;
    assertFalse(RecurringSchedulePolicy.advanceReturnDue(parent,now));assertTrue(RecurringSchedulePolicy.advanceReturnDue(parent,now.plusDays(2)));
    parent.status=CarBookingStatus.CANCELLED;assertFalse(RecurringSchedulePolicy.advanceReturnDue(parent,now.plusDays(2)));
  }
  @Test void advanceReturnCannotStartUntilBothOutboundAndReturnTimeAreReady(){
    CarBooking parent=new CarBooking();parent.status=CarBookingStatus.IN_PROGRESS;
    CarBooking leg=new CarBooking();leg.advanceScheduledReturn=true;leg.parentRequestId="p";leg.pickupAt=now.plusHours(1);
    assertFalse(RecurringSchedulePolicy.advanceReturnMayStart(leg,parent,now.plusHours(2)));
    parent.status=CarBookingStatus.COMPLETED;parent.completedAt=now;
    assertFalse(RecurringSchedulePolicy.advanceReturnMayStart(leg,parent,now));assertTrue(RecurringSchedulePolicy.advanceReturnMayStart(leg,parent,now.plusHours(1)));
    parent.completedAt=now.plusHours(2);assertFalse(RecurringSchedulePolicy.advanceReturnMayStart(leg,parent,now.plusHours(3)));
    assertFalse(RecurringSchedulePolicy.advanceReturnMayStart(leg,null,now.plusHours(3)));
    assertFalse(RecurringSchedulePolicy.sameLeg(parent,leg));
  }
}
