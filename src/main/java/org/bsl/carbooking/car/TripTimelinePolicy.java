package org.bsl.carbooking.car;

import java.time.LocalDateTime;
import java.util.*;

/** Physical stop order and actual timestamps; independent of planned times and booking status. */
public final class TripTimelinePolicy {
    private TripTimelinePolicy() {}
    public record Moment(String key, LocalDateTime arrivalAt, LocalDateTime departureAt) {}
    public static List<TripRoutePolicy.Stop> combine(List<TripRoutePolicy.Stop> base, List<TripRoutePolicy.Stop> extra, Map<String,Integer> ranks) {
        List<String> a=base.stream().map(TripRoutePolicy.Stop::key).toList(), b=extra.stream().map(TripRoutePolicy.Stop::key).toList();
        if(a.size()<2||b.size()<2||new HashSet<>(a).size()!=a.size()||new HashSet<>(b).size()!=b.size())throw new IllegalArgumentException("Ambiguous repeated stops; record the legs separately.");
        if(RunningJoinPolicy.isSubsequence(a,b))return List.copyOf(base);
        if(a.get(a.size()-1).equals(b.get(0))&&b.subList(1,b.size()).stream().noneMatch(a::contains)){
            List<TripRoutePolicy.Stop> out=new ArrayList<>(base);out.addAll(extra.subList(1,extra.size()));return out;
        }
        Map<String,TripRoutePolicy.Stop> all=new LinkedHashMap<>();base.forEach(s->all.put(s.key(),s));extra.forEach(s->all.putIfAbsent(s.key(),s));
        if(!all.keySet().stream().allMatch(ranks::containsKey)||all.keySet().stream().map(ranks::get).distinct().count()!=all.size())throw new IllegalArgumentException("Confirm location order before recording this combined route.");
        int direction=Integer.compare(ranks.get(a.get(1)),ranks.get(a.get(0)));
        List<TripRoutePolicy.Stop> out=all.values().stream().sorted(Comparator.comparingInt(s->direction*ranks.get(s.key()))).toList();
        List<String> keys=out.stream().map(TripRoutePolicy.Stop::key).toList();
        if(!RunningJoinPolicy.isSubsequence(keys,a)||!RunningJoinPolicy.isSubsequence(keys,b))throw new IllegalArgumentException("Route ordering is inconsistent; record the legs separately.");
        return out;
    }
    public static void validate(List<String> keys,List<Moment> moments,LocalDateTime now){
        if(moments==null||moments.size()!=keys.size()||!moments.stream().map(m->m==null?null:m.key()).toList().equals(keys))throw new IllegalArgumentException("Stop list changed. Refresh the timeline.");
        LocalDateTime previous=null;
        for(int i=0;i<moments.size();i++){
            Moment m=moments.get(i);
            if(i==0&&m.arrivalAt()!=null||i==moments.size()-1&&m.departureAt()!=null)throw new IllegalArgumentException("Only departure is recorded at the first stop and arrival at the final stop.");
            for(LocalDateTime time:new LocalDateTime[]{m.arrivalAt(),m.departureAt()})if(time!=null){
                if(time.isAfter(now))throw new IllegalArgumentException("Actual time cannot be in the future.");
                if(previous!=null&&time.isBefore(previous))throw new IllegalArgumentException("Actual times must follow the stop order.");
                previous=time;
            }
        }
    }
}
