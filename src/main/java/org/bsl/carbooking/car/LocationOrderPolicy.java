package org.bsl.carbooking.car;
import java.util.*;
/** A rank is a configured corridor position, not a geographic distance. */
public final class LocationOrderPolicy {
  private LocationOrderPolicy() {}
  public record RankedStop(String id,Integer order) {}
  public static boolean validOrder(Integer order){return order!=null&&order>=1&&order<=999999;}
  public static List<String> order(RankedStop pickup,List<RankedStop> destinations){
    List<String> original=destinations.stream().map(RankedStop::id).toList();
    if(destinations.size()<2||!validOrder(pickup.order()))return original;
    Set<Integer> seen=new HashSet<>();seen.add(pickup.order());
    for(var stop:destinations)if(!validOrder(stop.order())||!seen.add(stop.order()))return original;
    boolean forward=destinations.stream().allMatch(s->s.order()>pickup.order());
    boolean backward=destinations.stream().allMatch(s->s.order()<pickup.order());
    if(!forward&&!backward)return original;
    Comparator<RankedStop> comparator=Comparator.comparing(RankedStop::order);
    return destinations.stream().sorted(forward?comparator:comparator.reversed()).map(RankedStop::id).toList();
  }
}
