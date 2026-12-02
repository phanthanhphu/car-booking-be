package org.bsl.carbooking.car;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class SharedTripPolicyTest {
    private CarBooking booking(String schedule){CarBooking b=new CarBooking();b.recurringScheduleId=schedule;b.pickupAt=LocalDateTime.of(2026,12,7,7,30);b.returnAt=b.pickupAt.plusHours(3);b.status=CarBookingStatus.APPROVED;return b;}
    @Test void privateSingleAllowed(){assertTrue(SharedTripPolicy.sharingAllowed(List.of(booking("s")),id->false));}
    @Test void privateMemberBlockedEitherOrder(){var a=booking("s");var b=booking(null);assertFalse(SharedTripPolicy.sharingAllowed(List.of(a,b),id->false));assertFalse(SharedTripPolicy.sharingAllowed(List.of(b,a),id->false));}
    @Test void normalAndSharedAllowed(){assertTrue(SharedTripPolicy.sharingAllowed(List.of(booking("s"),booking(null)),id->true));}
    @Test void normalGroupUnaffected(){assertTrue(SharedTripPolicy.sharingAllowed(List.of(booking(null),booking(null)),id->false));}
    @Test void preserveRecurringWindow(){var a=booking("s");var b=booking(null);b.pickupAt=b.pickupAt.plusMinutes(30);assertTrue(SharedTripPolicy.preservesWindow(List.of(a,b),a.pickupAt,a.returnAt));assertFalse(SharedTripPolicy.preservesWindow(List.of(a,b),b.pickupAt,a.returnAt));assertFalse(SharedTripPolicy.preservesWindow(List.of(a,b),a.pickupAt,a.returnAt.plusMinutes(5)));}
    @Test void conflictingRecurringWindowsBlocked(){var a=booking("s");var b=booking("s2");b.pickupAt=b.pickupAt.plusMinutes(30);assertFalse(SharedTripPolicy.preservesWindow(List.of(a,b),a.pickupAt,a.returnAt));}
    @Test void waitingReturnFlexibleUntilAssigned(){var a=booking("s");a.parentRequestId="parent";var b=booking(null);assertTrue(SharedTripPolicy.preservesWindow(List.of(a,b),a.pickupAt.plusMinutes(10),a.returnAt));a.status=CarBookingStatus.ASSIGNED;assertFalse(SharedTripPolicy.preservesWindow(List.of(a,b),a.pickupAt.plusMinutes(10),a.returnAt));}
}
