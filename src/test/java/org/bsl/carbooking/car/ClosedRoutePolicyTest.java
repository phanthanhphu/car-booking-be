package org.bsl.carbooking.car;
import java.time.LocalDateTime;
import java.util.*;
import org.bsl.carbooking.car.TripRoutePolicy.Stop;
import org.bsl.carbooking.exception.AppException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClosedRoutePolicyTest {
  @Test void moveStopWithoutChangingOtherPassengerEndpointsOrTimes(){
    Stop a=new Stop("a","ST"),b=new Stop("b","HCM"),c=new Stop("c","BD"),d=new Stop("d","DN");
    var t=LocalDateTime.of(2030,1,20,9,0);
    var edits=Map.of("id:b",d);
    CarBooking leg=new CarBooking();leg.tripRoute=List.of(a,b,c);leg.pickupLocationId="b";leg.pickupLocation="HCM";
    leg.destinationId="c";leg.destination="BD";leg.plannedStops=List.of(new PlannedStopPolicy.Moment("id:b",null,t));
    ClosedRoutePolicy.apply(leg,edits);
    assertEquals("d",leg.pickupLocationId);assertEquals("DN",leg.pickupLocation);assertEquals("BD",leg.destination);
    assertEquals(List.of(a,d,c),leg.tripRoute);assertEquals("id:d",leg.plannedStops.get(0).key());
    var actual=ClosedRoutePolicy.remapTimes(List.of(new TripTimelinePolicy.Moment("id:b",t,t.plusMinutes(5))),edits);
    assertEquals("id:d",actual.get(0).key());assertEquals(t.plusMinutes(5),actual.get(0).departureAt());
    assertThrows(AppException.class,()->ClosedRoutePolicy.remap(List.of(a,b,c),Map.of("id:b",a)));
  }
}
