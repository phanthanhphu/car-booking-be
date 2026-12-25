package org.bsl.carbooking.car;

import java.util.*;

/** Each passenger itinerary must occur in the physical trip in the requested order. */
public final class TripRoutePolicy {
  private TripRoutePolicy() {}
  public record Stop(String id,String name) {
    public String key(){return present(id)?"id:"+id.trim():"name:"+Objects.toString(name,"").trim().toLowerCase(Locale.ROOT);}
  }
  public record Route(String pickupId,String pickupName,String destinationId,String destinationName,List<Stop> waypoints) {
    public Route(String pickupId,String pickupName,String destinationId,String destinationName){this(pickupId,pickupName,destinationId,destinationName,List.of());}
    public List<Stop> stops(){List<Stop> stops=new ArrayList<>();stops.add(new Stop(pickupId,pickupName));if(waypoints!=null)stops.addAll(waypoints);stops.add(new Stop(destinationId,destinationName));return stops;}
  }
  /** Validate exact stop set and each request's pickup-before-destination ordering. No geographic or travel-time assumptions. */
  public static List<Stop> confirmedPlan(List<Route> routes,List<String> keys){
    Map<String,Stop> stops=new LinkedHashMap<>();
    for(Route r:routes)for(Stop stop:r.stops()){
      if(!present(stop.name()))throw new IllegalArgumentException("Missing location");
      Stop old=stops.putIfAbsent(stop.key(),stop);if(old!=null&&!sameLocation(old.id(),old.name(),stop.id(),stop.name()))throw new IllegalArgumentException("Conflicting location");
    }
    if(keys==null||keys.size()!=stops.size()||!new HashSet<>(keys).equals(stops.keySet()))throw new IllegalArgumentException("Confirm every route stop exactly once");
    for(Route r:routes){int prev=-1;for(Stop stop:r.stops()){int index=keys.indexOf(stop.key());if(index<=prev)throw new IllegalArgumentException("Every passenger must be picked up before their destinations in the requested order");prev=index;}}
    return keys.stream().map(stops::get).toList();
  }
  /** Removing riders may remove unused stops, but never changes the relative order of the remaining stops. */
  public static List<Stop> prunePlan(List<Route> routes,List<Stop> previous){
    Set<String> needed=new HashSet<>();for(Route r:routes)for(Stop stop:r.stops())needed.add(stop.key());
    return confirmedPlan(routes,previous.stream().map(Stop::key).filter(needed::contains).toList());
  }
  private static boolean present(String s){return s!=null&&!s.isBlank();}
  private static boolean sameLocation(String aId,String aName,String bId,String bName){
    if(!present(aName)||!present(bName)||!aName.trim().equalsIgnoreCase(bName.trim()))return false;
    return !present(aId)||!present(bId)||aId.trim().equals(bId.trim());
  }
  public static boolean sameRoute(Route a,Route b){
    return a!=null&&b!=null&&sameLocation(a.pickupId,a.pickupName,b.pickupId,b.pickupName)
      &&sameLocation(a.destinationId,a.destinationName,b.destinationId,b.destinationName)&&Objects.equals(a.waypoints==null?List.of():a.waypoints,b.waypoints==null?List.of():b.waypoints);
  }
  public static boolean allSame(List<Route> routes){
    // Pairwise validation prevents a legacy text-only record bridging conflicting IDs.
    for(int i=0;i<routes.size();i++)for(int j=i+1;j<routes.size();j++)
      if(!sameRoute(routes.get(i),routes.get(j)))return false;
    return true;
  }
}
