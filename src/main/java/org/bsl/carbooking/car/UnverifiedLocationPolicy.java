package org.bsl.carbooking.car;
import java.util.*;
/** Reserved booking-only tokens; never persisted in the location directory. */
public final class UnverifiedLocationPolicy {
  private UnverifiedLocationPolicy() {}
  public static final String PREFIX="Unverified location: ";
  public static boolean other(String id){return id!=null&&id.matches("__other__:(pickup|[0-9]{1,12})");}
  public static boolean validNote(String value){return value!=null&&!value.trim().isEmpty()&&value.trim().length()<=450;}
  public static boolean contains(String pickup,String destination,List<TripRoutePolicy.Stop> via){return other(pickup)||other(destination)||(via!=null&&via.stream().anyMatch(s->other(s.id())));}
  public static Set<String> noteKeys(String pickup,List<String> destinations){Set<String> keys=new HashSet<>();if(other(pickup))keys.add(pickup);for(String id:destinations)if(other(id))keys.add(id);return keys;}
}
