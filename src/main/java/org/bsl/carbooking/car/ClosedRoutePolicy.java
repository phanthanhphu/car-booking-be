package org.bsl.carbooking.car;
import java.util.*;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.car.TripRoutePolicy.Stop;

/** Correct stop identities without changing stop order or reassigning a time to another stop. */
final class ClosedRoutePolicy {
  private ClosedRoutePolicy(){}
  static List<Stop> remap(List<Stop> stops,Map<String,Stop> edits){
    var mapped=stops.stream().map(s->edits.getOrDefault(s.key(),s)).toList();
    if(mapped.stream().map(Stop::key).distinct().count()!=mapped.size())
      throw AppException.badRequest("DUPLICATE_STOP","Choose distinct stops.");
    return mapped;
  }
  private static String key(String key,Map<String,Stop> edits){
    return edits.containsKey(key)?edits.get(key).key():key;
  }
  static List<TripTimelinePolicy.Moment> remapTimes(List<TripTimelinePolicy.Moment> times,Map<String,Stop> edits){
    return times.stream().map(t->new TripTimelinePolicy.Moment(key(t.key(),edits),t.arrivalAt(),t.departureAt())).toList();
  }
  static String describeRoute(List<Stop> route){
    return String.join(" → ",route.stream().map(s->s.name()+(s.id()==null?"":" ("+s.id()+")")).toList());
  }
  static String describeTimes(List<Stop> route,List<TripTimelinePolicy.Moment> moments){
    List<String> text=new ArrayList<>();
    for(int i=0;i<moments.size();i++){
      var t=moments.get(i);
      text.add(route.get(i).name()+(t.arrivalAt()!=null?" đến "+t.arrivalAt():"")+
          (t.departureAt()!=null?" đi "+t.departureAt():""));
    }
    return String.join(" → ",text);
  }
  static void apply(CarBooking b,Map<String,Stop> edits){
    if(edits.isEmpty())return;
    Stop p=edits.get(new Stop(b.pickupLocationId,b.pickupLocation).key());
    Stop d=edits.get(new Stop(b.destinationId,b.destination).key());
    if(p!=null){b.pickupLocationId=p.id();b.pickupLocation=p.name();}
    if(d!=null){b.destinationId=d.id();b.destination=d.name();}
    if(b.waypoints!=null)b.waypoints=remap(b.waypoints,edits);
    if(b.tripRoute!=null)b.tripRoute=remap(b.tripRoute,edits);
    if(b.plannedStops!=null)b.plannedStops=b.plannedStops.stream()
      .map(t->new PlannedStopPolicy.Moment(key(t.key(),edits),t.arrivalAt(),t.departureAt())).toList();
  }
}
