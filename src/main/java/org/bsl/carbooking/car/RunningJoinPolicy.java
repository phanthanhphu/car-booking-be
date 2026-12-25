package org.bsl.carbooking.car;

import java.util.*;
import java.time.LocalDateTime;

/** A configured linear corridor is not proof of the vehicle's physical position. */
public final class RunningJoinPolicy {
  private RunningJoinPolicy() {}
  public enum Kind { ONWARD, OVERLAP, EXTENSION }
  public static Kind classify(List<String> running, List<String> next, Map<String,Integer> ranks){
    if(running==null||next==null||running.size()<2||next.size()<2)return null;
    if(new HashSet<>(running).size()!=running.size()||new HashSet<>(next).size()!=next.size())return null;
    boolean endpoint=Objects.equals(running.get(running.size()-1),next.get(0));
    Set<String> union=new HashSet<>(running);union.addAll(next);
    Set<Integer> seen=new HashSet<>();
    boolean ranked=union.stream().allMatch(k->{Integer r=ranks.get(k);return r!=null&&r>0&&r<=999999&&seen.add(r);});
    if(!ranked)return endpoint&&next.subList(1,next.size()).stream().noneMatch(running::contains)?Kind.ONWARD:null;
    int direction=direction(running,ranks), nextDirection=direction(next,ranks);
    if(direction==0||nextDirection==0)return null;
    if(endpoint)return Kind.ONWARD; // including a separate reverse leg after actual completion
    if(direction!=nextDirection)return null;
    int start=ranks.get(running.get(0))*direction, last=ranks.get(running.get(running.size()-1))*direction;
    int pickup=ranks.get(next.get(0))*direction, end=ranks.get(next.get(next.size()-1))*direction;
    if(pickup<start||pickup>=last)return null;
    return end>last?Kind.EXTENSION:Kind.OVERLAP;
  }
  private static int direction(List<String> stops,Map<String,Integer> ranks){
    int d=Integer.compare(ranks.get(stops.get(1)),ranks.get(stops.get(0)));
    if(d==0)return 0;
    for(int i=1;i<stops.size();i++)if(Integer.compare(ranks.get(stops.get(i)),ranks.get(stops.get(i-1)))!=d)return 0;
    return d;
  }
  public static boolean validWindow(Kind kind,LocalDateTime parentStart,LocalDateTime parentEnd,LocalDateTime pickup,LocalDateTime end,LocalDateTime now){
    if(kind==null||parentStart==null||parentEnd==null||pickup==null||end==null||now==null||!parentEnd.isAfter(parentStart)||!pickup.isAfter(now)||!end.isAfter(pickup))return false;
    if(kind==Kind.ONWARD)return !pickup.isBefore(parentEnd);
    return !pickup.isBefore(parentStart)&&pickup.isBefore(parentEnd)&&(kind==Kind.EXTENSION?end.isAfter(parentEnd):!end.isAfter(parentEnd));
  }
  public static boolean isSubsequence(List<String> parent,List<String> child){int last=-1;for(String stop:child){int i=parent.indexOf(stop);if(i<=last)return false;last=i;}return child.size()>=2;}
}
