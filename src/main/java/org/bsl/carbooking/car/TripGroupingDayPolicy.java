package org.bsl.carbooking.car;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/** Pure calendar-day policy shared by assignment and join. Flexible waiting returns ignore their original preferred day; fixed recurring and assigned legs retain their day. */
public final class TripGroupingDayPolicy {
  private TripGroupingDayPolicy() {}
  public record Leg(LocalDate day, boolean flexibleReturn, boolean returnLeg, LocalDateTime arrivedAt) {}
  public static boolean sameDay(List<Leg> legs) {
    return legs.stream().allMatch(l -> l.day()!=null || l.flexibleReturn()) &&
      legs.stream().filter(l -> !l.flexibleReturn()).map(Leg::day).filter(Objects::nonNull).distinct().count()<=1;
  }
  private static boolean afterArrival(Leg leg, LocalDateTime departure) {
    return leg.arrivedAt()==null || !departure.isBefore(leg.arrivedAt());
  }
  public static boolean assignmentAllowed(List<Leg> legs, LocalDateTime departure) {
    return departure!=null && !legs.isEmpty() && sameDay(legs) && legs.stream().allMatch(l -> afterArrival(l,departure) &&
      (l.flexibleReturn() || l.day()==null || (legs.stream().noneMatch(Leg::returnLeg)) || l.day().equals(departure.toLocalDate())));
  }
  public static boolean joinAllowed(List<Leg> legs, LocalDateTime targetDeparture, LocalDateTime departure) {
    return departure!=null && targetDeparture!=null && departure.toLocalDate().equals(targetDeparture.toLocalDate()) &&
      !legs.isEmpty() && sameDay(legs) && legs.stream().allMatch(l -> afterArrival(l,departure) && (l.flexibleReturn() || l.day()==null || l.day().equals(departure.toLocalDate())));
  }
}
