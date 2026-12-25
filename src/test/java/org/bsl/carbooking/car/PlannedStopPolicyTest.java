package org.bsl.carbooking.car;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class PlannedStopPolicyTest {
  private LocalDateTime t(int h,int m){return LocalDateTime.of(2026,12,16,h,m);}
  private final List<TripRoutePolicy.Stop> route=List.of(new TripRoutePolicy.Stop(null,"ST"),new TripRoutePolicy.Stop(null,"HCM"),new TripRoutePolicy.Stop(null,"Q7"));
  private final List<PlannedStopPolicy.Moment> plan=List.of(new PlannedStopPolicy.Moment("name:st",null,t(9,30)),new PlannedStopPolicy.Moment("name:hcm",t(10,0),t(10,15)),new PlannedStopPolicy.Moment("name:q7",t(12,0),null));
  @Test void validAndLegacy(){assertEquals(plan,PlannedStopPolicy.validate(route,plan,t(9,30),t(12,0)));assertNull(PlannedStopPolicy.validate(route,null,t(9,30),t(12,0)));assertEquals(t(10,15),PlannedStopPolicy.time(plan,"name:hcm",false,null));}
  @Test void rejectInconsistentRouteOrTimes(){assertThrows(IllegalArgumentException.class,()->PlannedStopPolicy.validate(route,List.of(plan.get(0),plan.get(2),plan.get(1)),t(9,30),t(12,0)));assertThrows(IllegalArgumentException.class,()->PlannedStopPolicy.validate(route,List.of(plan.get(0),new PlannedStopPolicy.Moment("name:hcm",t(10,0),t(9,45)),plan.get(2)),t(9,30),t(12,0)));assertThrows(IllegalArgumentException.class,()->PlannedStopPolicy.validate(route,plan,t(9,0),t(12,0)));}
  @Test void windowChangeKeepsIntermediateTimes(){assertEquals(plan.get(1),PlannedStopPolicy.withWindow(route,plan,t(9,0),t(12,30)).get(1));assertThrows(IllegalArgumentException.class,()->PlannedStopPolicy.withWindow(route,plan,t(10,0),t(12,0)));}
}
