package org.bsl.carbooking.car;
import java.time.LocalDateTime;
import java.util.*;
/** Planned stop times are distinct from actual timeline moments and the resource reservation window. */
public final class PlannedStopPolicy {
  private PlannedStopPolicy() {}
  public record Moment(String key, LocalDateTime arrivalAt, LocalDateTime departureAt) {}
  public static List<Moment> validate(List<TripRoutePolicy.Stop> route,List<Moment> moments,LocalDateTime start,LocalDateTime end){
    if(moments==null)return null; // legacy clients and existing bookings retain the endpoint-only model
    if(route==null||route.size()<2||moments.size()!=route.size()||start==null||end==null||!end.isAfter(start))throw new IllegalArgumentException("Confirm the time of every stop.");
    LocalDateTime previous=null;
    for(int i=0;i<route.size();i++){
      Moment m=moments.get(i);boolean first=i==0,last=i==route.size()-1;
      if(m==null||!Objects.equals(m.key(),route.get(i).key())||(first?m.arrivalAt()!=null:m.arrivalAt()==null)||(last?m.departureAt()!=null:m.departureAt()==null))throw new IllegalArgumentException("Each stop must have its required arrival and departure times in route order.");
      if(first&&!start.equals(m.departureAt())||last&&!end.equals(m.arrivalAt()))throw new IllegalArgumentException("Stop times must match the confirmed trip window.");
      if(!first&&(previous==null||!m.arrivalAt().isAfter(previous)))throw new IllegalArgumentException("Arrival at the next stop must be after the previous departure.");
      if(!first&&!last&&m.departureAt().isBefore(m.arrivalAt()))throw new IllegalArgumentException("Departure cannot be before arrival at a stop.");
      previous=last?m.arrivalAt():m.departureAt();
    }
    return List.copyOf(moments);
  }
  public static LocalDateTime time(List<Moment> moments,String key,boolean arrival,LocalDateTime fallback){
    if(moments!=null)for(Moment m:moments)if(Objects.equals(m.key(),key)){LocalDateTime t=arrival?m.arrivalAt():m.departureAt();if(t!=null)return t;}
    return fallback;
  }
  public static List<Moment> withWindow(List<TripRoutePolicy.Stop> route,List<Moment> old,LocalDateTime start,LocalDateTime end){
    if(old==null)return null; List<Moment> next=new ArrayList<>();
    for(int i=0;i<old.size();i++){Moment m=old.get(i);next.add(new Moment(m.key(),i==old.size()-1?end:m.arrivalAt(),i==0?start:m.departureAt()));}
    return validate(route,next,start,end);
  }
  public static String describe(List<TripRoutePolicy.Stop> route,List<Moment> moments){
    if(route==null||moments==null||route.size()!=moments.size())return "";List<String> lines=new ArrayList<>();
    for(int i=0;i<route.size();i++){Moment m=moments.get(i);lines.add(route.get(i).name()+(m.arrivalAt()==null?"":" | Arrival: "+m.arrivalAt())+(m.departureAt()==null?"":" | Departure: "+m.departureAt()));}
    return String.join("; ",lines);
  }
}
