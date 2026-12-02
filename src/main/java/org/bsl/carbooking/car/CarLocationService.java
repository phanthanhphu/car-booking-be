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
  public CarLocationService(CarLocationRepository locations){this.locations=locations;}
  private void admin(User u){if(u==null || !u.isEnabled() || u.getRole()==null || !u.getRole().canManageCars())throw AppException.forbidden("Car Booking Manager or Admin permission required.");}
  public List<CarLocation> list(boolean all,User u){if(all)admin(u);return locations.findAll().stream().filter(x->all||x.active).sorted(Comparator.comparing(x->x.name,String.CASE_INSENSITIVE_ORDER)).toList();}
  private CarLocation get(String id){return locations.findById(id).orElseThrow(()->AppException.notFound("Location not found."));}
  private String clean(String s){return s==null?"":s.trim().replaceAll("\\s+"," ");}
  public synchronized CarLocation save(String id,LocationRequest req,User u){
    admin(u); CarLocation x=id==null?new CarLocation():get(id);
    if(!req.pickupAllowed()&&!req.destinationAllowed())throw AppException.badRequest("INVALID_LOCATION_TYPE","Select at least one location type.");
    x.name=clean(req.name());x.address=clean(req.address());
    if(x.name.isBlank()||x.name.length()>120||x.address.isBlank()||x.address.length()>300)throw AppException.badRequest("INVALID_LOCATION","Name (max 120) and address (max 300) are required.");
    x.normalizedKey=(x.name+"\n"+x.address).toLowerCase(Locale.ROOT);
    x.active=req.active();x.pickupAllowed=req.pickupAllowed();x.destinationAllowed=req.destinationAllowed();
    try{return locations.save(x);}catch(DuplicateKeyException e){throw AppException.conflict("LOCATION_EXISTS","This location already exists.");}catch(OptimisticLockingFailureException e){throw AppException.conflict("STALE_LOCATION","Location changed. Refresh and try again.");}
  }
  public CarLocation resolve(String id,boolean pickup){
    CarLocation x=get(id);if(!x.active || !(pickup?x.pickupAllowed:x.destinationAllowed))throw AppException.badRequest("LOCATION_UNAVAILABLE","Selected "+(pickup?"pickup":"destination")+" is no longer available. Refresh the location list.");return x;
  }
  public synchronized CreateRequest resolveRequest(LocationBookingRequest r){
    CarLocation from=resolve(r.pickupLocationId(),true),to=resolve(r.destinationId(),false);
    if(Objects.equals(from.id,to.id))throw AppException.badRequest("SAME_LOCATION","Pickup and destination must be different.");
    return new CreateRequest(r.pickupAt(),r.returnAt(),from.label(),to.label(),r.purpose(),r.managerEmail(),r.passengers(),from.id,to.id,r.roundTrip(),r.preferredReturnAt(),r.passengerDetails());
  }
}
