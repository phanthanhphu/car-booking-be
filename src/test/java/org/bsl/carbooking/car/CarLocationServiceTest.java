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
  private final CarBookingWriteGate gate=mock(CarBookingWriteGate.class);
  private final CarLocationService service=new CarLocationService(repo,gate);
  @org.junit.jupiter.api.BeforeEach void runGateInline(){when(gate.execute(any())).thenAnswer(invocation->((java.util.function.Supplier<?>)invocation.getArgument(0)).get());}
  private CarLocation place(String id,String name,boolean active,boolean pickup,boolean destination){var x=new CarLocation();x.id=id;x.name=name;x.address="Address";x.active=active;x.pickupAllowed=pickup;x.destinationAllowed=destination;return x;}
  @Test void userOnlySeesActiveLocations(){var u=new User();u.setRole(Role.USER);when(repo.findAll()).thenReturn(List.of(place("a","A",true,true,true),place("b","B",false,true,true)));assertEquals(1,service.list(false,u).size());assertThrows(AppException.class,()->service.list(true,u));}
  @Test void nonAdminCannotSave(){var u=new User();u.setRole(Role.USER);assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.save(null,new LocationRequest("Office","",true,true,true),u)).getCode());verify(repo,never()).save(any());}
  @Test void resolvesTrustedDirectorySnapshot(){var a=place("a","Office",true,true,false);var b=place("b","HCM",true,false,true);when(repo.findById("a")).thenReturn(Optional.of(a));when(repo.findById("b")).thenReturn(Optional.of(b));var time=LocalDateTime.of(2026,12,1,8,0);var r=service.resolveRequest(new LocationBookingRequest(time,time.plusHours(2),"a","b","Work","manager@example.com",4,java.util.stream.IntStream.range(0,Math.max(0,4)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList()));assertEquals("Office — Address",r.pickupLocation());assertEquals("HCM — Address",r.destination());assertEquals("a",r.pickupLocationId());}
  @Test void rejectsInactiveOrWrongType(){when(repo.findById("a")).thenReturn(Optional.of(place("a","Office",false,true,true)));when(repo.findById("b")).thenReturn(Optional.of(place("b","HCM",true,false,true)));assertEquals("LOCATION_UNAVAILABLE",assertThrows(AppException.class,()->service.resolve("a",true)).getCode());assertEquals("LOCATION_UNAVAILABLE",assertThrows(AppException.class,()->service.resolve("b",true)).getCode());}
  @Test void rejectsSameLocation(){when(repo.findById("a")).thenReturn(Optional.of(place("a","Office",true,true,true)));var t=LocalDateTime.of(2026,12,1,8,0);assertEquals("SAME_LOCATION",assertThrows(AppException.class,()->service.resolveRequest(new LocationBookingRequest(t,t.plusHours(2),"a","a","Work","manager@example.com",1,java.util.stream.IntStream.range(0,Math.max(0,1)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList()))).getCode());}

  @Test void carManagerCanListInactiveAndSaveLocation(){var u=new User();u.setRole(Role.CAR_MANAGER);when(repo.findAll()).thenReturn(List.of(place("a","A",false,true,true)));assertEquals(1,service.list(true,u).size());when(repo.save(any(CarLocation.class))).thenAnswer(i->i.getArgument(0));assertEquals("Office",service.save(null,new LocationRequest("Office","Address",true,true,true),u).name);}
  @Test void disabledCarManagerCannotManageLocation(){var u=new User();u.setRole(Role.CAR_MANAGER);u.setEnabled(false);assertThrows(AppException.class,()->service.list(true,u));assertThrows(AppException.class,()->service.save(null,new LocationRequest("Office","Address",true,true,true),u));verify(repo,never()).save(any());}
  @Test void automaticOrderUsesDirectoryRanksAndPreservesManualRequests(){
    var a=place("a","A",true,true,true);a.sortOrder=10;
    var b=place("b","B",true,true,true);b.sortOrder=20;
    var c=place("c","C",true,true,true);c.sortOrder=30;
    var d=place("d","D",true,true,true);d.sortOrder=40;
    for(var x:List.of(a,b,c,d))when(repo.findById(x.id)).thenReturn(Optional.of(x));
    var t=LocalDateTime.of(2026,12,1,8,0);
    var auto=service.resolveRequest(new LocationBookingRequest(t,null,"a","b","Work",null,1,false,null,null,List.of("d","c"),true));
    assertEquals("d",auto.destinationId());assertEquals(List.of("b","c"),auto.waypoints().stream().map(TripRoutePolicy.Stop::id).toList());
    var manual=service.resolveRequest(new LocationBookingRequest(t,null,"a","b","Work",null,1,false,null,null,List.of("d","c")));
    assertEquals("b",manual.destinationId());assertEquals(List.of("d","c"),manual.waypoints().stream().map(TripRoutePolicy.Stop::id).toList());
    var reverse=service.resolveRequest(new LocationBookingRequest(t,null,"d","c","Work",null,1,false,null,null,List.of("a","b"),true));
    assertEquals("a",reverse.destinationId());assertEquals(List.of("c","b"),reverse.waypoints().stream().map(TripRoutePolicy.Stop::id).toList());
  }
  @Test void otherStopsAreBookingOnlyAndPreserveKnownLocations(){
    var known=place("office","Office",true,true,true);when(repo.findById("office")).thenReturn(Optional.of(known));
    var t=LocalDateTime.of(2026,12,1,8,0);
    var r=service.resolveRequest(new LocationBookingRequest(t,null,"__other__:pickup","__other__:2","Work",null,1,false,null,null,List.of("office","__other__:1"),true,Map.of("__other__:pickup","Pickup address","__other__:1","First stop","__other__:2","Last stop")));
    assertEquals("Unverified location: Pickup address",r.pickupLocation());assertEquals("Unverified location: Last stop",r.destination());
    assertEquals(List.of("office","__other__:1"),r.waypoints().stream().map(TripRoutePolicy.Stop::id).toList());
    assertEquals("Office — Address",r.waypoints().get(0).name());verify(repo,never()).save(any());
  }
  @Test void otherStopsRequireMatchingNonblankNotes(){
    var t=LocalDateTime.of(2026,12,1,8,0);
    when(repo.findById("office")).thenReturn(Optional.of(place("office","Office",true,true,true)));
    for(var notes:List.of(Map.<String,String>of(),Map.of("__other__:1","  "),Map.of("office","Invalid")))
      assertEquals("INVALID_LOCATION_NOTE",assertThrows(AppException.class,()->service.resolveRequest(new LocationBookingRequest(t,null,"office","__other__:1","Work",null,1,false,null,null,List.of(),true,notes))).getCode());
  }
  @Test void addAppendsAndEditPreservesPositionEvenWithLegacyRank(){
    var u=new User();u.setRole(Role.CAR_MANAGER);
    var a=place("a","A",true,true,true);a.sortOrder=1;
    when(repo.findAll()).thenReturn(List.of(a));
    when(repo.save(any(CarLocation.class))).thenAnswer(i->i.getArgument(0));
    assertEquals(2,service.save(null,new LocationRequest("Office","Address",true,true,true,1),u).sortOrder);
    assertEquals(1,service.save("a",new LocationRequest("Renamed","Address",true,true,true,999),u).sortOrder);
  }
  @Test void repairsDuplicateMissingAndInvalidRanksAndIsIdempotent(){
    var a=place("a","A",true,true,true);a.sortOrder=1;
    var b=place("b","B",true,true,true);b.sortOrder=2;
    var c=place("c","C",false,true,true);c.sortOrder=2;
    var d=place("d","D",true,true,true);d.sortOrder=null;
    var e=place("e","E",true,true,true);e.sortOrder=0;
    when(repo.findAll()).thenReturn(List.of(c,e,d,b,a));
    when(repo.save(any(CarLocation.class))).thenAnswer(i->i.getArgument(0));
    service.normalizeOrder();
    assertEquals(List.of(1,2,3,4,5),List.of(a.sortOrder,b.sortOrder,c.sortOrder,d.sortOrder,e.sortOrder));
    verify(repo,times(3)).save(any());
    service.normalizeOrder();verify(repo,times(3)).save(any());
  }
  @Test void moveSwapsAdjacentRowsRejectsStaleAndEnforcesPermissions(){
    var u=new User();u.setRole(Role.CAR_MANAGER);
    var a=place("a","A",true,true,true);a.sortOrder=1;
    var b=place("b","B",true,true,true);b.sortOrder=2;
    var c=place("c","C",false,true,true);c.sortOrder=3;
    when(repo.findAll()).thenReturn(List.of(c,b,a));
    when(repo.save(any(CarLocation.class))).thenAnswer(i->i.getArgument(0));
    assertEquals(List.of("b","a","c"),service.move("a",new LocationMoveRequest("DOWN","b"),u).stream().map(x->x.id).toList());
    assertEquals(List.of(2,1,3),List.of(a.sortOrder,b.sortOrder,c.sortOrder));
    assertEquals("STALE_LOCATION_ORDER",assertThrows(AppException.class,()->service.move("a",new LocationMoveRequest("DOWN","b"),u)).getCode());
    assertEquals("STALE_LOCATION_ORDER",assertThrows(AppException.class,()->service.move("b",new LocationMoveRequest("UP","a"),u)).getCode());
    assertEquals("INVALID_LOCATION_MOVE",assertThrows(AppException.class,()->service.move("a",new LocationMoveRequest("SIDEWAYS","c"),u)).getCode());
    assertEquals(List.of("a","b","c"),service.move("a",new LocationMoveRequest("UP","b"),u).stream().map(x->x.id).toList());
    u.setRole(Role.USER);assertThrows(AppException.class,()->service.move("b",new LocationMoveRequest("UP","a"),u));
    verify(repo,times(4)).save(any());
  }
}
