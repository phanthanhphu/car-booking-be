package org.bsl.carbooking.car;
import java.time.LocalDateTime;
import java.util.*;
import org.bsl.carbooking.car.CarDtos.*;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.Role;
import org.bsl.carbooking.model.User;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class CarLocationServiceTest {
  private final CarLocationRepository repo=mock(CarLocationRepository.class);
  private final CarLocationService service=new CarLocationService(repo);
  private CarLocation place(String id,String name,boolean active,boolean pickup,boolean destination){var x=new CarLocation();x.id=id;x.name=name;x.address="Address";x.active=active;x.pickupAllowed=pickup;x.destinationAllowed=destination;return x;}
  @Test void userOnlySeesActiveLocations(){var u=new User();u.setRole(Role.USER);when(repo.findAll()).thenReturn(List.of(place("a","A",true,true,true),place("b","B",false,true,true)));assertEquals(1,service.list(false,u).size());assertThrows(AppException.class,()->service.list(true,u));}
  @Test void nonAdminCannotSave(){var u=new User();u.setRole(Role.USER);assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.save(null,new LocationRequest("Office","",true,true,true),u)).getCode());verify(repo,never()).save(any());}
  @Test void resolvesTrustedDirectorySnapshot(){var a=place("a","Office",true,true,false);var b=place("b","HCM",true,false,true);when(repo.findById("a")).thenReturn(Optional.of(a));when(repo.findById("b")).thenReturn(Optional.of(b));var time=LocalDateTime.of(2026,12,1,8,0);var r=service.resolveRequest(new LocationBookingRequest(time,time.plusHours(2),"a","b","Work","manager@example.com",4,java.util.stream.IntStream.range(0,Math.max(0,4)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList()));assertEquals("Office — Address",r.pickupLocation());assertEquals("HCM — Address",r.destination());assertEquals("a",r.pickupLocationId());}
  @Test void rejectsInactiveOrWrongType(){when(repo.findById("a")).thenReturn(Optional.of(place("a","Office",false,true,true)));when(repo.findById("b")).thenReturn(Optional.of(place("b","HCM",true,false,true)));assertEquals("LOCATION_UNAVAILABLE",assertThrows(AppException.class,()->service.resolve("a",true)).getCode());assertEquals("LOCATION_UNAVAILABLE",assertThrows(AppException.class,()->service.resolve("b",true)).getCode());}
  @Test void rejectsSameLocation(){when(repo.findById("a")).thenReturn(Optional.of(place("a","Office",true,true,true)));var t=LocalDateTime.of(2026,12,1,8,0);assertEquals("SAME_LOCATION",assertThrows(AppException.class,()->service.resolveRequest(new LocationBookingRequest(t,t.plusHours(2),"a","a","Work","manager@example.com",1,java.util.stream.IntStream.range(0,Math.max(0,1)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList()))).getCode());}

  @Test void carManagerCanListInactiveAndSaveLocation(){var u=new User();u.setRole(Role.CAR_MANAGER);when(repo.findAll()).thenReturn(List.of(place("a","A",false,true,true)));assertEquals(1,service.list(true,u).size());when(repo.save(any(CarLocation.class))).thenAnswer(i->i.getArgument(0));assertEquals("Office",service.save(null,new LocationRequest("Office","Address",true,true,true),u).name);}
  @Test void disabledCarManagerCannotManageLocation(){var u=new User();u.setRole(Role.CAR_MANAGER);u.setEnabled(false);assertThrows(AppException.class,()->service.list(true,u));assertThrows(AppException.class,()->service.save(null,new LocationRequest("Office","Address",true,true,true),u));verify(repo,never()).save(any());}
}
