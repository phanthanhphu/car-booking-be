package org.bsl.carbooking.car;
import java.util.*;
import org.bsl.carbooking.car.CarDtos.*;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.User;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
@Service
public class CarLocationService {
  private final CarLocationRepository locations;
  private final CarBookingWriteGate gate;
  public CarLocationService(CarLocationRepository locations,CarBookingWriteGate gate){this.locations=locations;this.gate=gate;}
  private void admin(User u){if(u==null || !u.isEnabled() || u.getRole()==null || !u.getRole().canManageCars())throw AppException.forbidden("Car Booking Manager or Admin permission required.");}
  private static LocationDirectoryOrder.Entry entry(CarLocation x){return new LocationDirectoryOrder.Entry(x.id,x.name,x.sortOrder);}
  private List<CarLocation> orderedLocations(){return new ArrayList<>(locations.findAll().stream().sorted(Comparator.comparing(CarLocationService::entry,LocationDirectoryOrder.ORDER)).toList());}
  public synchronized List<CarLocation> list(boolean all,User u){if(all&&!(u!=null&&u.isEnabled()&&u.isCanManageSchedules()))admin(u);return orderedLocations().stream().filter(x->all||x.active).toList();}
  private CarLocation get(String id){return locations.findById(id).orElseThrow(()->AppException.notFound("Location not found."));}
  private String clean(String s){return s==null?"":s.trim().replaceAll("\\s+"," ");}
  private CarLocation persist(CarLocation x){
    try{return locations.save(x);}catch(DuplicateKeyException e){throw AppException.conflict("LOCATION_EXISTS","This location already exists.");}catch(OptimisticLockingFailureException e){throw AppException.conflict("STALE_LOCATION","Location changed. Refresh and try again.");}
  }
  // Called only within the write gate and the service monitor. Update only changed ranks.
  private void normalize(List<CarLocation> ordered){
    if(ordered.size()>999999)throw AppException.badRequest("INVALID_LOCATION_ORDER","Too many locations.");
    for(int i=0;i<ordered.size();i++){
      var x=ordered.get(i);int rank=i+1;
      if(!Objects.equals(x.sortOrder,rank)){x.sortOrder=rank;ordered.set(i,persist(x));}
    }
  }
  /** Startup repair of legacy missing/duplicate ranks. No booking records are modified. */
  public void normalizeOrder(){gate.execute(()->{synchronized(this){normalize(orderedLocations());return null;}});}
  public CarLocation save(String id,LocationRequest req,User u){
    admin(u);
    return gate.execute(()->{synchronized(this){
      if(!req.pickupAllowed()&&!req.destinationAllowed())throw AppException.badRequest("INVALID_LOCATION_TYPE","Select at least one location type.");
      String name=clean(req.name()),address=clean(req.address()),province=clean(req.province());
      if(name.isBlank()||name.length()>120||address.isBlank()||address.length()>300||province.length()>80)throw AppException.badRequest("INVALID_LOCATION","Name (max 120), address (max 300) and province (max 80) are required.");
      if(req.zone()!=null&&(req.zone()<0||req.zone()>3))throw AppException.badRequest("INVALID_ZONE","Zone must be between 0 and 3.");
      var ordered=orderedLocations();
      if(id==null&&ordered.size()>=999999)throw AppException.badRequest("INVALID_LOCATION_ORDER","Too many locations.");
      normalize(ordered);
      CarLocation x=id==null?new CarLocation():ordered.stream().filter(row->Objects.equals(row.id,id)).findFirst().orElseThrow(()->AppException.notFound("Location not found."));
      x.name=name;x.address=address;x.province=province.isBlank()?null:province;x.zone=req.zone();
      x.normalizedKey=(x.name+"\n"+x.address).toLowerCase(Locale.ROOT);
      // The server owns rank. Ignore sortOrder from old clients; editing never changes position.
      if(id==null)x.sortOrder=ordered.size()+1;
      x.active=req.active();x.pickupAllowed=req.pickupAllowed();x.destinationAllowed=req.destinationAllowed();
      return persist(x);
    }});
  }
  public List<CarLocation> move(String id,LocationMoveRequest req,User u){
    admin(u);
    if(req==null||req.direction()==null||req.neighborId()==null||req.neighborId().isBlank())throw AppException.badRequest("INVALID_LOCATION_MOVE","Select a valid location move.");
    int direction=switch(req.direction()){case "UP"->-1;case "DOWN"->1;default->throw AppException.badRequest("INVALID_LOCATION_MOVE","Select a valid location move.");};
    return gate.execute(()->{synchronized(this){
      var ordered=orderedLocations();
      var target=ordered.stream().filter(x->Objects.equals(x.id,id)).findFirst().orElseThrow(()->AppException.notFound("Location not found."));
      var neighbor=ordered.stream().filter(x->Objects.equals(x.id,req.neighborId())).findFirst().orElse(null);
      if(!LocationDirectoryOrder.move(ordered,target,neighbor,direction))throw AppException.conflict("STALE_LOCATION_ORDER","Location order changed. Refresh and try again.");
      normalize(ordered);
      return List.copyOf(ordered);
    }});
  }
  public CarLocation resolve(String id,boolean pickup){
    CarLocation x=get(id);if(!x.active || !(pickup?x.pickupAllowed:x.destinationAllowed))throw AppException.badRequest("LOCATION_UNAVAILABLE","Selected "+(pickup?"pickup":"destination")+" is no longer available. Refresh the location list.");return x;
  }
  private CarLocation bookingLocation(String id,boolean pickup,Map<String,String> notes){
    if(!UnverifiedLocationPolicy.other(id))return resolve(id,pickup);
    if(pickup!=id.equals("__other__:pickup")||!UnverifiedLocationPolicy.validNote(notes.get(id)))throw AppException.badRequest("INVALID_LOCATION_NOTE","Enter a location note for each Other location (max 450 characters).");
    CarLocation x=new CarLocation();x.id=id;x.name=UnverifiedLocationPolicy.PREFIX+notes.get(id).trim();return x;
  }
  public synchronized CreateRequest resolveRequest(LocationBookingRequest r){
    Map<String,String> notes=r.locationNotes()==null?Map.of():r.locationNotes();
    List<String> routeIds=new ArrayList<>();if(r.waypointIds()!=null)routeIds.addAll(r.waypointIds());routeIds.add(r.destinationId());
    if(!notes.keySet().equals(UnverifiedLocationPolicy.noteKeys(r.pickupLocationId(),routeIds)))throw AppException.badRequest("INVALID_LOCATION_NOTE","Location notes must match Other route stops.");
    CarLocation from=bookingLocation(r.pickupLocationId(),true,notes),to=bookingLocation(r.destinationId(),false,notes);
    if(Objects.equals(from.id,to.id))throw AppException.badRequest("SAME_LOCATION","Pickup and destination must be different.");
    List<CarLocation> destinations=new ArrayList<>();Set<String> visited=new HashSet<>(List.of(from.id,to.id));
    if(r.waypointIds()!=null)for(String id:r.waypointIds()){if(!visited.add(id))throw AppException.badRequest("DUPLICATE_STOP","Each route stop must be distinct.");destinations.add(bookingLocation(id,false,notes));}
    destinations.add(to);
    if(notes.isEmpty()&&Boolean.TRUE.equals(r.autoSortRoute())){
      var ordered=LocationOrderPolicy.order(new LocationOrderPolicy.RankedStop(from.id,from.sortOrder),destinations.stream().map(x->new LocationOrderPolicy.RankedStop(x.id,x.sortOrder)).toList());
      // Recompute from the trusted directory; never accept client-supplied ranks.
      var byId=new HashMap<String,CarLocation>();destinations.forEach(x->byId.put(x.id,x));
      destinations=new ArrayList<>(ordered.stream().map(byId::get).toList());
    }
    to=destinations.remove(destinations.size()-1);
    List<TripRoutePolicy.Stop> via=destinations.stream().map(x->new TripRoutePolicy.Stop(x.id,x.label())).toList();
    return new CreateRequest(r.pickupAt(),r.returnAt(),from.label(),to.label(),r.purpose(),r.managerEmail(),r.passengers(),from.id,to.id,r.roundTrip(),r.preferredReturnAt(),r.passengerDetails(),via);
  }
}
