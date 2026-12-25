package org.bsl.carbooking.car;

import java.util.List;

/** Only a reserved/active vehicle leg can block a traveller's schedule. */
final class PassengerReservationPolicy {
  private PassengerReservationPolicy() {}
  static final List<CarBookingStatus> BUSY = List.of(CarBookingStatus.ASSIGNED, CarBookingStatus.IN_PROGRESS);
  static boolean blocks(CarBookingStatus status) { return status != null && BUSY.contains(status); }
}
