package org.bsl.carbooking.car;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TripTimelinePolicyTest {
  private static List<TripRoutePolicy.Stop> route(String... ids){return Arrays.stream(ids).map(x->new TripRoutePolicy.Stop(x,x)).toList();}
  private static List<String> keys(List<TripRoutePolicy.Stop> r){return r.stream().map(TripRoutePolicy.Stop::key).toList();}
  private static LocalDateTime time(String t){return LocalDateTime.parse("2026-12-16T"+t+":00");}
  private static final Map<String,Integer> R=Map.of("id:1",1,"id:2",2,"id:3",3,"id:4",4);
  @Test void combinesMidpoint(){assertEquals(keys(route("1","2","3")),keys(TripTimelinePolicy.combine(route("1","3"),route("2","3"),R)));}
  @Test void combinesReverse(){assertEquals(keys(route("4","3","1")),keys(TripTimelinePolicy.combine(route("4","1"),route("3","1"),R)));}
  @Test void combinesOnward(){assertEquals(keys(route("1","2","3")),keys(TripTimelinePolicy.combine(route("1","2"),route("2","3"),Map.of())));}
  @Test void rejectsReversal(){assertThrows(IllegalArgumentException.class,()->TripTimelinePolicy.combine(route("1","3"),route("3","1"),R));}
  @Test void validatesChronologyAndFuture(){var keys=List.of("a","b","c");var good=List.of(new TripTimelinePolicy.Moment("a",null,time("10:00")),new TripTimelinePolicy.Moment("b",time("14:30"),time("14:45")),new TripTimelinePolicy.Moment("c",time("15:00"),null));assertDoesNotThrow(()->TripTimelinePolicy.validate(keys,good,time("16:00")));assertThrows(IllegalArgumentException.class,()->TripTimelinePolicy.validate(keys,good,time("14:00")));var bad=List.of(good.get(0),new TripTimelinePolicy.Moment("b",time("14:30"),time("14:00")),good.get(2));assertThrows(IllegalArgumentException.class,()->TripTimelinePolicy.validate(keys,bad,time("16:00")));assertThrows(IllegalArgumentException.class,()->TripTimelinePolicy.validate(List.of("a","c","b"),good,time("16:00")));}
}
