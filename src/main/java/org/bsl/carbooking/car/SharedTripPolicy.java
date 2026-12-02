package org.bsl.carbooking.car;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/** Sharing is independent of email, approval and schedule activation. */
final class SharedTripPolicy {
    private SharedTripPolicy() {}
    static boolean sharingAllowed(List<CarBooking> members, Predicate<String> scheduleAllowsSharing) {
        return members.size() <= 1 || members.stream().allMatch(b ->
            b.recurringScheduleId == null || scheduleAllowsSharing.test(b.recurringScheduleId));
    }
    // A waiting return leg has no confirmed times yet. Its internal estimate is not a reservation.
    static boolean hasFixedWindow(CarBooking b) {
        return b.recurringScheduleId != null && (b.parentRequestId == null || b.status == CarBookingStatus.ASSIGNED || (b.requestedPickupAt!=null && b.requestedReturnAt!=null));
    }
    static boolean preservesWindow(List<CarBooking> members, LocalDateTime pickup, LocalDateTime end) {
        return members.size() <= 1 || members.stream().filter(SharedTripPolicy::hasFixedWindow)
            .allMatch(b -> Objects.equals(b.pickupAt,pickup) && Objects.equals(b.returnAt,end));
    }
}
