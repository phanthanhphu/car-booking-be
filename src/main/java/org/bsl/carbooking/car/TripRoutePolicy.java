package org.bsl.carbooking.car;

import java.util.List;

/** A shared trip must have the same ordered origin and destination for every member. */
public final class TripRoutePolicy {
  private TripRoutePolicy() {}
  public record Route(String pickupId,String pickupName,String destinationId,String destinationName) {}
  private static boolean present(String s){return s!=null&&!s.isBlank();}
  private static boolean sameLocation(String aId,String aName,String bId,String bName){
    if(!present(aName)||!present(bName)||!aName.trim().equalsIgnoreCase(bName.trim()))return false;
    return !present(aId)||!present(bId)||aId.trim().equals(bId.trim());
  }
  public static boolean sameRoute(Route a,Route b){
    return a!=null&&b!=null&&sameLocation(a.pickupId,a.pickupName,b.pickupId,b.pickupName)
      &&sameLocation(a.destinationId,a.destinationName,b.destinationId,b.destinationName);
  }
  public static boolean allSame(List<Route> routes){
    // Pairwise validation prevents a legacy text-only record bridging conflicting IDs.
    for(int i=0;i<routes.size();i++)for(int j=i+1;j<routes.size();j++)
      if(!sameRoute(routes.get(i),routes.get(j)))return false;
    return true;
  }
}
