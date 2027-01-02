package org.bsl.carbooking.car;

import org.bsl.carbooking.car.CarDtos.*;
import org.bsl.carbooking.employee.*;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.Role;
import org.bsl.carbooking.mail.MailConfigService;
import org.bsl.carbooking.model.User;
import org.bsl.carbooking.repository.UserRepository;
import org.bsl.carbooking.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CarBookingServiceTest {
  private final CarBookingRepository bookings=mock(CarBookingRepository.class);
  private final CarAuditRepository audit=mock(CarAuditRepository.class);
  private final VehicleRepository vehicles=mock(VehicleRepository.class);
  private final DriverRepository drivers=mock(DriverRepository.class);
  private final UserRepository users=mock(UserRepository.class);
  private final MailConfigService mailConfig=mock(MailConfigService.class);
  private final CarMailService mail=mock(CarMailService.class);
  private final NotificationService notifications=mock(NotificationService.class);
  private final Clock clock=Clock.fixed(Instant.parse("2026-11-20T06:00:00Z"),ZoneId.of("Asia/Ho_Chi_Minh"));
  private CarBookingService service;
  @BeforeEach void init(){service=new CarBookingService(bookings,audit,vehicles,drivers,users,mail,clock,notifications,mailConfig);when(mailConfig.bookingRecipients()).thenReturn(List.of());}
  private User user(String id,String email,Role role){User u=new User();u.setId(id);u.setEmail(email);u.setFullName(id);u.setRole(role);u.setEnabled(true);return u;}
  private CarBooking booking(){CarBooking b=new CarBooking();b.id="b1";b.requesterId="r1";b.requesterEmail="r@youngonevn.com";b.requesterName="Requester";b.managerEmail="manager@youngonevn.com";b.pickupAt=LocalDateTime.of(2026,11,22,9,0);b.returnAt=LocalDateTime.of(2026,11,22,11,0);b.status=CarBookingStatus.PENDING_APPROVAL;b.passengers=2;return b;}
  private CarBooking removableBooking(){
    CarBooking b=booking();b.version=3L;b.status=CarBookingStatus.ASSIGNED;b.tripId="trip";b.vehicleId="v1";b.driverId="d1";b.approvedById="manager";
    b.passengerDetails=List.of(new PassengerDetail("Requester","IT","1",b.requesterEmail),new PassengerDetail("Guest","HR","2","guest@youngonevn.com"));return b;
  }
  @Test void removePassengerPreservesAssignmentAndRequesterOwnership(){
    var b=removableBooking();when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    var removed=b.passengerDetails.get(0);var saved=service.removePassenger(b.id,new RemovePassengerRequest(0,"Booked for guest only",3L),user("fleet","fleet@youngonevn.com",Role.CAR_MANAGER));
    assertEquals(1,saved.passengers);assertEquals("Guest",saved.passengerDetails.get(0).fullName());assertEquals("r1",saved.requesterId);assertEquals("trip",saved.tripId);assertEquals("v1",saved.vehicleId);assertEquals("d1",saved.driverId);assertEquals("manager",saved.approvedById);assertEquals(CarBookingStatus.ASSIGNED,saved.status);verify(mail).passengerRemoved(eq(saved),eq(removed),eq("Booked for guest only"),any(User.class));
  }
  @Test void passengerRemovalRejectsUnauthorizedStaleClosedAndLastPassenger(){
    var b=removableBooking();when(bookings.findById(b.id)).thenReturn(Optional.of(b));var admin=user("admin","a@youngonevn.com",Role.ADMIN);
    for(var role:List.of(Role.USER,Role.ROOM_MANAGER,Role.VIEWER))assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.removePassenger(b.id,new RemovePassengerRequest(1,"reason",3L),user("guest","guest@youngonevn.com",role))).getCode());
    assertEquals("STALE_BOOKING",assertThrows(AppException.class,()->service.removePassenger(b.id,new RemovePassengerRequest(1,"reason",2L),admin)).getCode());
    b.status=CarBookingStatus.IN_PROGRESS;assertEquals("INVALID_STATUS",assertThrows(AppException.class,()->service.removePassenger(b.id,new RemovePassengerRequest(1,"reason",3L),admin)).getCode());
    b.status=CarBookingStatus.ASSIGNED;b.passengers=1;b.passengerDetails=List.of(b.passengerDetails.get(0));assertEquals("LAST_PASSENGER",assertThrows(AppException.class,()->service.removePassenger(b.id,new RemovePassengerRequest(0,"reason",3L),admin)).getCode());verify(bookings,never()).save(any());
  }
  @Test void outboundRemovalUpdatesUnstartedReturnAndRevokesPassengerTracking(){
    var b=removableBooking();b.roundTrip=true;var child=removableBooking();child.id="return-"+b.id;child.parentRequestId=b.id;child.roundTrip=true;
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.findById(child.id)).thenReturn(Optional.of(child));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    var guest=user("guest","guest@youngonevn.com",Role.USER);when(bookings.findSharedByPassengerEmail("guest@youngonevn.com")).thenReturn(List.of(b,child));assertEquals(2,service.shared(guest).size());
    service.removePassenger(b.id,new RemovePassengerRequest(1,"Guest cannot travel",3L),user("admin","a@youngonevn.com",Role.ADMIN));
    assertEquals(1,b.passengers);assertEquals(1,child.passengers);assertEquals(b.passengerDetails,child.passengerDetails);assertTrue(service.shared(guest).isEmpty());verify(bookings,times(2)).save(any());
  }
  @Test void returnRemovalDoesNotRewriteCompletedOutbound(){
    var b=removableBooking();b.status=CarBookingStatus.COMPLETED;var child=removableBooking();child.id="return-"+b.id;child.parentRequestId=b.id;child.roundTrip=true;
    when(bookings.findById(child.id)).thenReturn(Optional.of(child));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    service.removePassenger(child.id,new RemovePassengerRequest(1,"Separate return",3L),user("admin","a@youngonevn.com",Role.ADMIN));assertEquals(2,b.passengers);assertEquals(1,child.passengers);verify(bookings).save(child);verify(bookings,never()).save(b);
  }
  @Test void sharedPassengerCanTrackButCannotMutateOrReadPrivateData(){
    CarBooking b=booking();b.passengerDetails=List.of(new PassengerDetail("Guest","","001","guest@youngonevn.com"));
    b.managerNote="private";b.assignmentNote="private";b.purpose="private";
    User guest=user("guest","GUEST@youngonevn.com",Role.USER);User other=user("other","other@youngonevn.com",Role.USER);
    when(bookings.findSharedByPassengerEmail("guest@youngonevn.com")).thenReturn(List.of(b));when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    var shared=service.shared(guest);assertEquals(1,shared.size());assertEquals(b.id,shared.get(0).id);assertNull(shared.get(0).managerNote);assertNull(shared.get(0).passengerDetails);assertNull(shared.get(0).requesterEmail);
    assertTrue(service.shared(other).isEmpty());assertThrows(AppException.class,()->service.read(b.id,guest));assertThrows(AppException.class,()->service.history(b.id,guest));
    assertThrows(AppException.class,()->service.cancel(b.id,guest));assertThrows(AppException.class,()->service.acceptProposal(b.id,guest));assertThrows(AppException.class,()->service.declineProposal(b.id,guest));assertThrows(AppException.class,()->service.edit(b.id,null,null,guest));
    b.passengerDetails=List.of();assertTrue(service.shared(guest).isEmpty());
  }
  @Test void oneSeatBookingForAnotherEmployeeKeepsRequesterOwnership(){
    User owner=user("owner","owner@youngonevn.com",Role.USER);when(mailConfig.bookingRecipients()).thenReturn(List.of(owner.getEmail()));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    var time=LocalDateTime.now(clock).plusDays(1);
    var b=service.create(new CreateRequest(time,time.plusHours(1),"Office","Factory","Meeting",null,1,List.of(new PassengerDetail("Actual guest","","0009"," GUEST@youngonevn.com "))),owner);
    assertEquals(owner.getId(),b.requesterId);assertEquals(1,b.passengers);assertEquals("Actual guest",b.passengerDetails.get(0).fullName());assertEquals("0009",b.passengerDetails.get(0).employeeId());assertEquals("guest@youngonevn.com",b.passengerDetails.get(0).email());
  }
  @Test void driverPhotoCanBeCreatedPreservedReplacedAndRemoved() throws Exception {
    var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    when(drivers.save(any(Driver.class))).thenAnswer(inv->inv.getArgument(0));
    var photo=VehiclePhotoValidatorTest.image("jpg",120,160);
    var d=service.saveDriver(null,new DriverRequest("Driver","E1","","","",true,photo),admin);
    assertNotNull(d.photoBase64);d.id="d1";
    when(drivers.findById(d.id)).thenReturn(Optional.of(d));
    var saved=d.photoBase64;
    service.saveDriver(d.id,new DriverRequest("New name","E1","","","",true),admin);
    assertEquals(saved,d.photoBase64);
    assertEquals(saved,service.driverPhoto(d.id,admin).base64());
    var replacement=VehiclePhotoValidatorTest.image("jpg",80,80);
    service.saveDriver(d.id,new DriverRequest("New name","E1","","","",true,replacement),admin);
    assertNotEquals(saved,d.photoBase64);
    service.saveDriver(d.id,new DriverRequest("New name","E1","","","",true,""),admin);
    assertNull(service.driverPhoto(d.id,admin).base64());
  }
  @Test void invalidDriverPhotoIsNotSaved(){
    var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    var e=assertThrows(AppException.class,()->service.saveDriver(null,new DriverRequest("Driver","E1","","","",true,"not-base64!"),admin));
    assertEquals("INVALID_DRIVER_PHOTO",e.getCode());verify(drivers,never()).save(any());
  }
  @Test void driverPhotoUsesExistingManagerAuthorization(){
    for(var role:List.of(Role.USER,Role.VIEWER,Role.ROOM_MANAGER)){
      var actor=user("u","u@youngonevn.com",role);
      assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.driverPhoto("d1",actor)).getCode());
    }
    verify(drivers,never()).findById(anyString());
  }
  @Test void onlyDesignatedManagerCanApprove(){
    CarBooking b=booking();when(bookings.findById("b1")).thenReturn(Optional.of(b));
    AppException err=assertThrows(AppException.class,()->service.approve("b1",user("other","other@youngonevn.com",Role.ROOM_MANAGER)));
    assertEquals("FORBIDDEN",err.getCode());verify(bookings,never()).save(any());
  }
  @Test void requesterCannotApproveOwnRequest(){
    CarBooking b=booking();when(bookings.findById("b1")).thenReturn(Optional.of(b));
    assertThrows(AppException.class,()->service.approve("b1",user("r1","r@youngonevn.com",Role.USER)));
  }
  @Test void adminInboxIncludesRequestsAddressedToOtherManagers(){
    CarBooking b=booking();b.managerId="manager";
    when(bookings.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(b));
    assertEquals(List.of(b),service.managerInbox(user("admin","admin@youngonevn.com",Role.ADMIN)));
    verify(bookings,never()).findForManager(anyString(),anyString());
  }
  @Test void managerInboxRemainsScoped(){
    CarBooking b=booking();b.managerId="manager";
    when(bookings.findForManager(eq("manager"),anyString())).thenReturn(List.of(b));
    assertEquals(List.of(b),service.managerInbox(user("manager","manager@youngonevn.com",Role.ROOM_MANAGER)));
    verify(bookings,never()).findAllByOrderByCreatedAtDesc();
  }
  @Test void adminCanApproveForAnotherManager(){
    CarBooking b=booking();b.managerId="manager";
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    CarBooking result=service.approve(b.id,user("admin","admin@youngonevn.com",Role.ADMIN));
    assertEquals(CarBookingStatus.APPROVED,result.status);
    assertEquals("admin",result.approvedById);assertEquals("manager",result.managerId);
    verify(audit).save(any(CarAuditEvent.class));
    verify(mail,times(1)).send(eq(b),eq("APPROVED"),eq(b.requesterEmail),anyString(),anyString(),anyString());
    verify(mail).alertAdminsExcept(eq(b),eq("READY_TO_ASSIGN"),anyString(),anyString(),any(User.class));
    assertThrows(AppException.class,()->service.approve(b.id,user("admin","admin@youngonevn.com",Role.ADMIN)));
    verify(bookings,times(1)).save(any(CarBooking.class));
  }
  @Test void adminCanRejectForAnotherManager(){
    CarBooking b=booking();b.managerId="manager";
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    CarBooking result=service.reject(b.id,"Not required",user("admin","admin@youngonevn.com",Role.ADMIN));
    assertEquals(CarBookingStatus.REJECTED,result.status);assertEquals("Not required",result.managerNote);
    verify(audit).save(any(CarAuditEvent.class));
    verify(mail,never()).alertAdmins(eq(b),eq("REJECTED_ADMIN"),anyString(),anyString());
    verify(mail).send(eq(b),eq("REJECTED"),eq(b.requesterEmail),anyString(),eq("Not required"),anyString());
  }
  @Test void wrongManagerCannotRejectEvenIfEmailMatchesNonLegacyRecord(){
    CarBooking b=booking();b.managerId="original-manager";when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    assertThrows(AppException.class,()->service.reject(b.id,"No",user("other",b.managerEmail,Role.ROOM_MANAGER)));
    verify(bookings,never()).save(any());
  }
  @Test void adminCannotReviewOwnRequest(){
    CarBooking b=booking();when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    User admin=user(b.requesterId,b.requesterEmail,Role.ADMIN);
    assertThrows(AppException.class,()->service.approve(b.id,admin));
    assertThrows(AppException.class,()->service.reject(b.id,"No",admin));
    verify(bookings,never()).save(any());
  }
  @Test void disabledAdminCannotReviewOrList(){
    CarBooking b=booking();when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    User admin=user("admin","admin@youngonevn.com",Role.ADMIN);admin.setEnabled(false);
    assertTrue(service.managerInbox(admin).isEmpty());
    assertThrows(AppException.class,()->service.approve(b.id,admin));
    verify(bookings,never()).save(any());
  }
  @Test void legacyBlankManagerIdUsesCaseInsensitiveTrimmedEmail(){
    CarBooking b=booking();b.managerId="";b.managerEmail=" Manager@youngonevn.com ";
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    assertEquals(CarBookingStatus.APPROVED,service.approve(b.id,user("manager","manager@youngonevn.com",Role.ROOM_MANAGER)).status);
  }
  @Test void roundTripRequiresInitialManagerApprovalAndNotifiesRequesterExactlyOnce(){
    var requester=user("r1","r@youngonevn.com",Role.USER);var manager=user("manager","manager@youngonevn.com",Role.ROOM_MANAGER);
    when(users.findByEmailIgnoreCase(manager.getEmail())).thenReturn(Optional.of(manager));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->{CarBooking b=inv.getArgument(0);if(b.id==null)b.id="round";return b;});
    var pickup=LocalDateTime.now(clock).plusDays(1);
    var passengers=List.of(new PassengerDetail("Requester","IT",null,requester.getEmail()));
    var missing=new CreateRequest(pickup,null,"Office","Factory","Meeting",null,1,null,null,true,null,passengers);
    assertThrows(AppException.class,()->service.create(missing,requester));
    var req=new CreateRequest(pickup,null,"Office","Factory","Meeting",manager.getEmail(),1,null,null,true,null,passengers);
    var b=service.create(req,requester);assertEquals(CarBookingStatus.PENDING_APPROVAL,b.status);assertEquals(manager.getEmail(),b.managerEmail);
    verify(mail).send(eq(b),eq("MANAGER_REVIEW"),eq(manager.getEmail()),anyString(),anyString(),anyString());
    verify(mail).send(eq(b),eq("SUBMITTED"),eq(requester.getEmail()),anyString(),anyString(),anyString());
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    service.approve(b.id,manager);assertEquals(CarBookingStatus.APPROVED,b.status);assertEquals(manager.getId(),b.approvedById);
    assertThrows(AppException.class,()->service.approve(b.id,manager));
    verify(mail,times(1)).send(eq(b),eq("APPROVED"),eq(requester.getEmail()),anyString(),anyString(),anyString());
    verify(mail,times(1)).alertAdminsExcept(eq(b),eq("READY_TO_ASSIGN"),anyString(),anyString(),eq(manager));
  }
  @Test void rejectsOverlappingDriverAssignment(){
    CarBooking b=booking();b.status=CarBookingStatus.APPROVED;
    CarBooking busy=booking();busy.id="old";busy.status=CarBookingStatus.ASSIGNED;busy.driverId="d1";
    Vehicle v=new Vehicle();v.id="v2";v.active=true;v.seats=4;v.plateNumber="51A-00000";
    Driver d=new Driver();d.id="d1";d.active=true;d.fullName="Driver";
    when(bookings.findById("b1")).thenReturn(Optional.of(b));
    when(vehicles.findById("v2")).thenReturn(Optional.of(v));when(drivers.findById("d1")).thenReturn(Optional.of(d));
    when(bookings.findByStatusInOrderByCreatedAtDesc(eq(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)))).thenReturn(List.of(busy,b));
    AppException err=assertThrows(AppException.class,()->service.assign("b1",new AssignRequest("v2","d1",""),user("admin","admin@youngonevn.com",Role.ADMIN)));
    assertEquals("SCHEDULE_CONFLICT",err.getCode());verify(bookings,never()).save(any());
  }
  @Test void successfulManagerApprovalTransitionsAndQueuesEmail(){
    CarBooking b=booking();User manager=user("manager","manager@youngonevn.com",Role.ROOM_MANAGER);
    when(bookings.findById("b1")).thenReturn(Optional.of(b));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    CarBooking result=service.approve("b1",manager);
    assertEquals(CarBookingStatus.APPROVED,result.status);
    assertNotNull(result.approvedAt);
    verify(mail,times(1)).send(eq(b),eq("APPROVED"),eq(b.requesterEmail),anyString(),anyString(),anyString());
    verify(mail).alertAdminsExcept(eq(b),eq("READY_TO_ASSIGN"),anyString(),anyString(),any(User.class));
  }
  private CarBooking sharedBooking(String id,int passengers,CarBookingStatus status){
    CarBooking b=booking();b.id=id;b.requesterId="requester-"+id;b.passengers=passengers;b.status=status;b.pickupLocation="Office";b.destination="HCM";return b;
  }
  private Vehicle resource(int seats){Vehicle v=new Vehicle();v.id="v1";v.seats=seats;v.active=true;v.plateNumber="51A-00000";v.name="Car";return v;}
  private void setupTrip(CarBooking a,CarBooking b,Vehicle v){
    Driver d=new Driver();d.id="d1";d.active=true;d.fullName="Driver";
    when(bookings.findById(a.id)).thenReturn(Optional.of(a));when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    when(bookings.findByStatusInOrderByCreatedAtDesc(eq(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)))).thenReturn(List.of(a,b));when(vehicles.findById(v.id)).thenReturn(Optional.of(v));when(drivers.findById(d.id)).thenReturn(Optional.of(d));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
  }
  @Test void batchRejectsNinePassengersInSixSeats(){
    var a=sharedBooking("a",4,CarBookingStatus.APPROVED);var b=sharedBooking("b",5,CarBookingStatus.APPROVED);setupTrip(a,b,resource(6));
    var err=assertThrows(AppException.class,()->service.assignTrip(new BatchAssignRequest(List.of("a","b"),"v1","d1",""),user("admin","admin@youngonevn.com",Role.ADMIN)));
    assertEquals("CAPACITY",err.getCode());verify(bookings,never()).save(any());assertEquals(CarBookingStatus.APPROVED,a.status);assertEquals(CarBookingStatus.APPROVED,b.status);
  }
  @Test void batchAcceptsNinePassengersInSixteenSeats(){
    var a=sharedBooking("a",4,CarBookingStatus.APPROVED);var b=sharedBooking("b",5,CarBookingStatus.APPROVED);setupTrip(a,b,resource(16));
    var result=service.assignTrip(new BatchAssignRequest(List.of("a","b"),"v1","d1",""),user("admin","admin@youngonevn.com",Role.ADMIN));
    assertEquals(2,result.size());assertEquals(a.tripId,b.tripId);assertEquals(CarBookingStatus.ASSIGNED,b.status);verify(bookings,times(2)).save(any());
  }
  @Test void joinChecksExistingPassengersAndDoesNotMutateOnFailure(){
    var a=sharedBooking("a",4,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",5,CarBookingStatus.APPROVED);setupTrip(a,b,resource(6));
    var err=assertThrows(AppException.class,()->service.joinTrip("b",new JoinTripRequest("a"),user("admin","admin@youngonevn.com",Role.ADMIN)));
    assertEquals("CAPACITY",err.getCode());verify(bookings,never()).save(any());assertEquals(CarBookingStatus.APPROVED,b.status);
  }
  @Test void joinSixteenSeatTripAndStartBothRequests(){
    var a=sharedBooking("a",4,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",5,CarBookingStatus.APPROVED);setupTrip(a,b,resource(16));var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    service.joinTrip("b",new JoinTripRequest("a"),admin);assertEquals("a",b.tripId);assertEquals(CarBookingStatus.ASSIGNED,b.status);
    service.start("a",admin);assertEquals(CarBookingStatus.IN_PROGRESS,a.status);assertEquals(CarBookingStatus.IN_PROGRESS,b.status);
    service.finish("b",new FinishTripRequest(LocalDateTime.now(clock),true,"Driver called"),admin);assertEquals(CarBookingStatus.COMPLETED,a.status);assertEquals(CarBookingStatus.COMPLETED,b.status);
  }
  @Test void changeVehicleThenJoinLargerTrip(){
    var a=sharedBooking("a",4,CarBookingStatus.ASSIGNED);a.vehicleId="old";a.driverId="d1";
    var b=sharedBooking("b",5,CarBookingStatus.APPROVED);setupTrip(a,b,resource(16));var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    service.changeTripVehicle("a",new ChangeTripVehicleRequest("v1"),admin);service.joinTrip("b",new JoinTripRequest("a"),admin);
    assertEquals("v1",a.vehicleId);assertEquals("v1",b.vehicleId);assertEquals(a.tripId,b.tripId);
  }
  @Test void joinRequiresReviewForDifferentSchedule(){
    var a=sharedBooking("a",4,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",5,CarBookingStatus.APPROVED);b.returnAt=b.returnAt.plusHours(1);setupTrip(a,b,resource(16));
    var err=assertThrows(AppException.class,()->service.joinTrip("b",new JoinTripRequest("a"),user("admin","admin@youngonevn.com",Role.ADMIN)));
    assertEquals("ROUTE_REVIEW_REQUIRED",err.getCode());verify(bookings,never()).save(any());
  }
  @Test void reviewedDifferentRoutesCannotShareTrip(){
    var a=sharedBooking("a",4,CarBookingStatus.APPROVED);var b=sharedBooking("b",5,CarBookingStatus.APPROVED);b.destination="Factory B";setupTrip(a,b,resource(16));
    for(Role role:List.of(Role.ADMIN,Role.CAR_MANAGER))for(boolean reviewed:List.of(false,true)){
      assertEquals("ROUTE_MISMATCH",assertThrows(AppException.class,()->service.assignTrip(new BatchAssignRequest(List.of("a","b"),"v1","d1","",reviewed),user("operator","op@youngonevn.com",role))).getCode());
    }
    verify(bookings,never()).save(any());assertEquals(CarBookingStatus.APPROVED,b.status);
  }
  @Test void reviewedJoinWithDifferentPickupCannotShareTrip(){
    var a=sharedBooking("a",4,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",5,CarBookingStatus.APPROVED);b.pickupLocation="Factory B";setupTrip(a,b,resource(16));
    for(Role role:List.of(Role.ADMIN,Role.CAR_MANAGER))for(boolean reviewed:List.of(false,true)){
      assertEquals("ROUTE_MISMATCH",assertThrows(AppException.class,()->service.joinTrip("b",new JoinTripRequest("a",reviewed),user("operator","op@youngonevn.com",role))).getCode());
    }
    verify(bookings,never()).save(any());assertEquals(CarBookingStatus.APPROVED,b.status);
  }
  @Test void rejectsConflictInGapBetweenSharedRequests(){
    var a=sharedBooking("a",4,CarBookingStatus.APPROVED);var b=sharedBooking("b",5,CarBookingStatus.APPROVED);b.pickupAt=a.returnAt.plusHours(2);b.returnAt=b.pickupAt.plusHours(1);setupTrip(a,b,resource(16));
    var other=sharedBooking("other",1,CarBookingStatus.ASSIGNED);other.pickupAt=a.returnAt.plusMinutes(15);other.returnAt=b.pickupAt.minusMinutes(15);other.vehicleId="v1";
    when(bookings.findByStatusInOrderByCreatedAtDesc(eq(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)))).thenReturn(List.of(a,b,other));var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    assertEquals("SCHEDULE_CONFLICT",assertThrows(AppException.class,()->service.assignTrip(new BatchAssignRequest(List.of("a","b"),"v1","d1","",true),admin)).getCode());verify(bookings,never()).save(any());
  }
  @Test void reviewedJoinReservesExpandedTimeAndChecksConflicts(){
    var a=sharedBooking("a",4,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";var b=sharedBooking("b",5,CarBookingStatus.APPROVED);b.returnAt=a.returnAt.plusHours(2);setupTrip(a,b,resource(16));
    var other=sharedBooking("other",1,CarBookingStatus.ASSIGNED);other.pickupAt=a.returnAt.plusMinutes(15);other.returnAt=b.returnAt;other.driverId="d1";when(bookings.findByStatusInOrderByCreatedAtDesc(eq(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)))).thenReturn(List.of(a,b,other));
    assertEquals("SCHEDULE_CONFLICT",assertThrows(AppException.class,()->service.joinTrip("b",new JoinTripRequest("a",true,a.pickupAt,b.returnAt,List.of(b.id)),user("admin","admin@youngonevn.com",Role.ADMIN))).getCode());verify(bookings,never()).save(any());
  }
  @Test void historyRejectsInvalidPageAndNonAdmin(){
    var admin=user("a","a@youngonevn.com",Role.ADMIN);
    assertThrows(AppException.class,()->service.adminHistory(-1,10,"ALL","",admin));
    assertThrows(AppException.class,()->service.adminHistory(0,1000,"ALL","",admin));
    assertThrows(AppException.class,()->service.adminHistory(0,10,"ASSIGNED","",admin));
    assertThrows(AppException.class,()->service.adminHistory(0,10,"ALL","",user("u","u@youngonevn.com",Role.USER)));
    verifyNoInteractions(bookings);
  }
  @Test void historyUsesRepositoryPaginationAndTotal(){
    var admin=user("a","a@youngonevn.com",Role.ADMIN);
    var closed=sharedBooking("closed",2,CarBookingStatus.COMPLETED);
    var page=org.springframework.data.domain.PageRequest.of(1,10);
    when(bookings.findByStatusIn(eq(List.of(CarBookingStatus.COMPLETED)),any(org.springframework.data.domain.Pageable.class)))
      .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(closed),page,11));
    var result=service.adminHistory(1,10,"COMPLETED","",admin);
    assertEquals(11,result.totalElements());assertEquals(List.of(closed),result.rows());
    verify(bookings).findByStatusIn(eq(List.of(CarBookingStatus.COMPLETED)),argThat(p->p.getPageNumber()==1&&p.getPageSize()==10&&
          p.getSort().equals(org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC,"lastActionAt","createdAt","id"))));
  }
  @Test void dispatchCreatedOrderIsAppliedBeforePaging(){
    User admin=user("a","a@youngonevn.com",Role.ADMIN);
    when(bookings.findByStatusIn(eq(List.of(CarBookingStatus.PENDING_APPROVAL)),any(org.springframework.data.domain.Pageable.class)))
        .thenReturn(org.springframework.data.domain.Page.empty());
    service.adminRequests(0,10,"PENDING_APPROVAL","",admin,"created");
    verify(bookings).findByStatusIn(eq(List.of(CarBookingStatus.PENDING_APPROVAL)),argThat(p->
        p.getSort().equals(org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC,"createdAt","id"))));
    assertThrows(AppException.class,()->service.adminRequests(0,10,"ALL","",admin,"unknown"));
  }
  @Test void historySearchEscapesRegexAndDispatchExcludesClosed(){
    var admin=user("a","a@youngonevn.com",Role.ADMIN);
    when(bookings.searchByStatus(anyList(),eq(java.util.regex.Pattern.quote(".*")),any(org.springframework.data.domain.Pageable.class)))
      .thenReturn(org.springframework.data.domain.Page.empty());
    assertEquals(0,service.adminHistory(0,10,"ALL",".*",admin).totalElements());
    when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of());
    when(bookings.countByStatusIn(anyList())).thenReturn(1000L);
    assertEquals(1000,service.dispatchData(admin).closedCount());
    verify(bookings).findByStatusInOrderByCreatedAtDesc(eq(List.of(CarBookingStatus.APPROVED,CarBookingStatus.PENDING_ASSIGNMENT,CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)));
  }

  @Test void pendingManagerCannotBeAssignedEvenByAdmin(){
    var b=booking();when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    assertEquals("INVALID_STATUS",assertThrows(AppException.class,()->service.assign(b.id,new AssignRequest("v","d",""),user("admin","a@youngonevn.com",Role.ADMIN))).getCode());
    verify(bookings,never()).save(any());
  }
  @Test void waitingProposalCannotBeAssignedOrJoined(){
    var a=sharedBooking("a",1,CarBookingStatus.ASSIGNED);var b=sharedBooking("b",1,CarBookingStatus.PENDING_ASSIGNMENT);b.proposedPickupAt=b.pickupAt.plusHours(1);b.proposedReturnAt=b.returnAt.plusHours(1);setupTrip(a,b,resource(16));var admin=user("admin","a@youngonevn.com",Role.ADMIN);
    assertEquals("AWAITING_USER_CONFIRMATION",assertThrows(AppException.class,()->service.assign(b.id,new AssignRequest("v1","d1",""),admin)).getCode());
    assertEquals("AWAITING_USER_CONFIRMATION",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id),admin)).getCode());verify(bookings,never()).save(any());
  }
  @Test void expiredResponseDeadlineBlocksAcceptance(){
    var b=booking();b.status=CarBookingStatus.PENDING_ASSIGNMENT;b.proposedPickupAt=b.pickupAt.plusHours(1);b.proposedReturnAt=b.returnAt.plusHours(1);b.responseDeadline=LocalDateTime.now(clock).minusSeconds(1);when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    assertEquals("PROPOSAL_EXPIRED",assertThrows(AppException.class,()->service.acceptProposal(b.id,user(b.requesterId,"r@youngonevn.com",Role.USER))).getCode());verify(bookings,never()).save(any());
  }
  @Test void startBlocksVehicleStillInProgressEvenOutsidePlannedWindow(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",1,CarBookingStatus.IN_PROGRESS);b.vehicleId="v1";b.driverId="other";b.pickupAt=a.pickupAt.minusDays(1);b.returnAt=a.pickupAt.minusHours(1);setupTrip(a,b,resource(16));
    assertEquals("RESOURCE_IN_USE",assertThrows(AppException.class,()->service.start(a.id,user("admin","a@youngonevn.com",Role.ADMIN))).getCode());verify(bookings,never()).save(any());
  }
  @Test void cannotFinishUnstartedTrip(){
    var b=sharedBooking("a",1,CarBookingStatus.ASSIGNED);when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    assertEquals("INVALID_STATUS",assertThrows(AppException.class,()->service.finish(b.id,new FinishTripRequest(LocalDateTime.now(clock),true,""),user("admin","a@youngonevn.com",Role.ADMIN))).getCode());verify(bookings,never()).save(any());
  }
  @Test void creationUsesEnteredManagerWithoutProfileConfigurationAndAlertsAdmins(){
    var r=user("r1","r@youngonevn.com",Role.USER);var manager=user("manager","manager@youngonevn.com",Role.ROOM_MANAGER);
    when(users.findByEmailIgnoreCase(manager.getEmail())).thenReturn(Optional.of(manager));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->{CarBooking b=inv.getArgument(0);b.id="new";return b;});
    var time=LocalDateTime.now(clock).plusDays(1);var req=new CreateRequest(time,time.plusHours(1),"Office","HCM","Meeting"," MANAGER@youngonevn.com ",3,java.util.stream.IntStream.range(0,Math.max(0,3)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList());
    var b=service.create(req,r);assertEquals(manager.getId(),b.managerId);assertEquals(manager.getEmail(),b.managerEmail);assertEquals(CarBookingStatus.PENDING_APPROVAL,b.status);
    verify(mail).send(eq(b),eq("MANAGER_REVIEW"),eq(manager.getEmail()),anyString(),anyString(),anyString());
    verify(mail,never()).alertAdmins(eq(b),eq("REQUEST_CREATED_ADMIN"),anyString(),anyString());
    verify(users,never()).findById(anyString());
  }
  @Test void enteredManagerMayDifferFromLegacyProfileManager(){
    var r=user("r1","r@youngonevn.com",Role.USER);r.setReportingManagerId("legacy-manager");var manager=user("new-manager","manager@youngonevn.com",Role.ROOM_MANAGER);
    when(users.findByEmailIgnoreCase(manager.getEmail())).thenReturn(Optional.of(manager));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->{CarBooking b=inv.getArgument(0);b.id="new";return b;});
    var time=LocalDateTime.now(clock).plusDays(1);
    assertEquals(manager.getId(),service.create(new CreateRequest(time,time.plusHours(1),"Office","HCM","Meeting",manager.getEmail(),3,java.util.stream.IntStream.range(0,Math.max(0,3)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList()),r).managerId);
    assertEquals("legacy-manager",r.getReportingManagerId());
  }
  @Test void invalidEnteredManagersCannotCreateBookings(){
    var r=user("r1","r@youngonevn.com",Role.USER);
    var time=LocalDateTime.now(clock).plusDays(1);
    for(var entry:Map.of("r@youngonevn.com","SELF_APPROVAL","manager@example.com","INVALID_EMAIL","bad-email","INVALID_EMAIL","a@youngonevn.com.evil.org","INVALID_EMAIL").entrySet()){
      var req=new CreateRequest(time,time.plusHours(1),"Office","HCM","Meeting",entry.getKey(),3,java.util.stream.IntStream.range(0,Math.max(0,3)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList());
      assertEquals(entry.getValue(),assertThrows(AppException.class,()->service.create(req,r)).getCode());
    }
    verify(bookings,never()).save(any());verifyNoInteractions(mail,notifications);
  }
  @Test void companyEmailWithoutAccountCanCreatePendingRequest(){
    var r=user("r1","r@youngonevn.com",Role.USER);
    when(users.findByEmailIgnoreCase("missing@youngonevn.com")).thenReturn(Optional.empty());
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->{CarBooking b=inv.getArgument(0);b.id="new";return b;});
    var time=LocalDateTime.now(clock).plusDays(1);
    var b=service.create(new CreateRequest(time,time.plusHours(1),"Office","HCM","Meeting","missing@youngonevn.com",3,java.util.stream.IntStream.range(0,Math.max(0,3)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList()),r);
    assertNull(b.managerId);assertEquals("missing@youngonevn.com",b.managerEmail);assertEquals(CarBookingStatus.PENDING_APPROVAL,b.status);
    verify(mail).send(eq(b),eq("MANAGER_REVIEW"),eq(b.managerEmail),anyString(),anyString(),anyString());
    verify(mail,never()).alertAdmins(eq(b),eq("REQUEST_CREATED_ADMIN"),anyString(),anyString());
  }
  @Test void monitoringIsAdminOnlyAndUsesRepositoryPage(){
    var admin=user("a","a@youngonevn.com",Role.ADMIN);var b=booking();var p=org.springframework.data.domain.PageRequest.of(0,10);
    when(bookings.findByStatusIn(eq(List.of(CarBookingStatus.PENDING_APPROVAL)),any(org.springframework.data.domain.Pageable.class))).thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(b),p,1));
    assertEquals(List.of(b),service.adminRequests(0,10,"PENDING_APPROVAL","",admin).rows());assertThrows(AppException.class,()->service.adminRequests(0,10,"ALL","",user("r","r@youngonevn.com",Role.USER)));
  }

  @Test void changeTripDriverUpdatesAllRequests(){
    var a=sharedBooking("a",4,CarBookingStatus.ASSIGNED);var b=sharedBooking("b",5,CarBookingStatus.ASSIGNED);a.tripId=b.tripId="t";a.vehicleId=b.vehicleId="v1";a.driverId=b.driverId="d1";setupTrip(a,b,resource(16));
    Driver replacement=new Driver();replacement.id="newdriver";replacement.active=true;replacement.fullName="Replacement";when(drivers.findById(replacement.id)).thenReturn(Optional.of(replacement));
    service.changeTripResources("a",new ChangeTripResourcesRequest("v1",replacement.id),user("admin","a@youngonevn.com",Role.ADMIN));
    assertEquals(replacement.id,a.driverId);assertEquals(replacement.id,b.driverId);assertEquals("t",b.tripId);
  }
  @Test void rejectNotifiesAdmin(){
    var b=booking();when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    service.reject(b.id,"Not needed",user("manager","manager@youngonevn.com",Role.ROOM_MANAGER));verify(mail,never()).alertAdmins(eq(b),eq("REJECTED_ADMIN"),anyString(),anyString());
  }
  @Test void completionRequiresDriverConfirmationAndValidTime(){
    var a=sharedBooking("a",4,CarBookingStatus.IN_PROGRESS);var b=sharedBooking("b",5,CarBookingStatus.IN_PROGRESS);a.tripId=b.tripId="trip";a.startedAt=b.startedAt=LocalDateTime.now(clock).minusHours(1);setupTrip(a,b,resource(16));var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    assertEquals("DRIVER_CONFIRMATION_REQUIRED",assertThrows(AppException.class,()->service.finish(a.id,new FinishTripRequest(LocalDateTime.now(clock),false,""),admin)).getCode());
    assertEquals("INVALID_COMPLETION_TIME",assertThrows(AppException.class,()->service.finish(a.id,new FinishTripRequest(LocalDateTime.now(clock).plusMinutes(1),true,""),admin)).getCode());
    assertEquals("INVALID_COMPLETION_TIME",assertThrows(AppException.class,()->service.finish(a.id,new FinishTripRequest(a.startedAt.minusSeconds(1),true,""),admin)).getCode());
    verify(bookings,never()).save(any());
    LocalDateTime actual=LocalDateTime.now(clock).minusMinutes(5);service.finish(a.id,new FinishTripRequest(actual,true,"Driver called"),admin);
    assertEquals(CarBookingStatus.COMPLETED,b.status);assertEquals(actual,b.completedAt);assertEquals("admin",b.completedById);assertEquals(LocalDateTime.now(clock),b.completionRecordedAt);
  }
  @Test void detachKeepsOtherPassengersAssigned(){
    var a=sharedBooking("a",4,CarBookingStatus.ASSIGNED);var b=sharedBooking("b",5,CarBookingStatus.ASSIGNED);a.tripId=b.tripId="trip";a.vehicleId=b.vehicleId="v1";a.driverId=b.driverId="d1";setupTrip(a,b,resource(16));
    service.removeFromTrip(a.id,user("admin","admin@youngonevn.com",Role.ADMIN));assertEquals(CarBookingStatus.APPROVED,a.status);assertNull(a.tripId);assertNull(a.vehicleId);assertEquals(CarBookingStatus.ASSIGNED,b.status);assertEquals("trip",b.tripId);
  }
  @Test void enabledRecipientSkipsManagerAndGoesDirectlyToAssignment(){
    var r=user("r1"," R@EXAMPLE.COM ",Role.USER);
    when(mailConfig.bookingRecipients()).thenReturn(List.of("r@youngonevn.com"));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->{CarBooking b=inv.getArgument(0);b.id="new";return b;});
    var time=LocalDateTime.now(clock).plusDays(1);
    assertFalse(service.requestPolicy(r).managerEmailRequired());
    var b=service.create(new CreateRequest(time,time.plusHours(1),"Office","HCM","Meeting",null,2,java.util.stream.IntStream.range(0,Math.max(0,2)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList()),r);
    assertEquals(CarBookingStatus.APPROVED,b.status);assertEquals(Boolean.TRUE,b.managerApprovalExempt);
    assertNull(b.managerId);assertNull(b.managerEmail);assertNull(b.approvedById);assertNotNull(b.approvedAt);
    verifyNoInteractions(users);
    verify(mail,never()).send(any(),eq("MANAGER_REVIEW"),any(),any(),any(),any());
    verify(mail).alertAdminsExcept(eq(b),eq("READY_TO_ASSIGN"),anyString(),anyString(),any(User.class));
    verify(audit,times(2)).save(any(CarAuditEvent.class));
  }
  @Test void removalOrDisabledRecipientRequiresManagerAgain(){
    var r=user("r1","r@youngonevn.com",Role.ROOM_MANAGER);var time=LocalDateTime.now(clock).plusDays(1);
    when(mailConfig.bookingRecipients()).thenReturn(List.of("r@youngonevn.com"),List.of());
    assertFalse(service.requestPolicy(r).managerEmailRequired());
    assertEquals("REQUIRED_FIELD",assertThrows(AppException.class,()->service.create(new CreateRequest(time,time.plusHours(1),"Office","HCM","Meeting",null,2,java.util.stream.IntStream.range(0,Math.max(0,2)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList()),r)).getCode());
    verify(bookings,never()).save(any());
  }
  @Test void unrelatedEmailAndAdminNotListedStillRequireManager(){
    when(mailConfig.bookingRecipients()).thenReturn(List.of("other@youngonevn.com"));
    assertTrue(service.requestPolicy(user("r","r@youngonevn.com",Role.USER)).managerEmailRequired());
    assertTrue(service.requestPolicy(user("a","a@youngonevn.com",Role.ADMIN)).managerEmailRequired());
  }
  @Test void listedViewerOrDisabledAccountCannotCreate(){
    when(mailConfig.bookingRecipients()).thenReturn(List.of("r@youngonevn.com"));
    assertThrows(AppException.class,()->service.requestPolicy(user("r","r@youngonevn.com",Role.VIEWER)));
    var disabled=user("r","r@youngonevn.com",Role.USER);disabled.setEnabled(false);
    assertThrows(AppException.class,()->service.requestPolicy(disabled));
  }
  private CreateRequest editPayload(){var t=LocalDateTime.now(clock).plusDays(3);return new CreateRequest(t,t.plusHours(2),"Office","Factory","Meeting updated","manager@youngonevn.com",3,java.util.stream.IntStream.range(0,Math.max(0,3)).mapToObj(passengerIndex->new CarDtos.PassengerDetail("Passenger "+passengerIndex,"Test department")).toList());}
  private void editableMocks(CarBooking b){when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));when(users.findByEmailIgnoreCase("manager@youngonevn.com")).thenReturn(Optional.of(user("manager","manager@youngonevn.com",Role.ROOM_MANAGER)));}
  @Test void ownerEditResetsApprovalAndOldProposal(){
    var b=booking();b.status=CarBookingStatus.PENDING_ASSIGNMENT;b.approvedById="manager";b.approvedAt=b.pickupAt;b.proposedPickupAt=b.pickupAt.plusHours(1);b.responseDeadline=b.pickupAt; b.version=2L;editableMocks(b);
    var result=service.edit(b.id,editPayload(),2L,user("r1","r@youngonevn.com",Role.USER));
    assertEquals(CarBookingStatus.PENDING_APPROVAL,result.status);assertNull(result.approvedAt);assertNull(result.approvedById);assertNull(result.proposedPickupAt);assertNull(result.responseDeadline);assertEquals(3,result.passengers);assertEquals("Meeting updated",result.purpose);
  }
  @Test void ownerEditRechecksRecipientExemption(){
    var b=booking();editableMocks(b);when(mailConfig.bookingRecipients()).thenReturn(List.of("r@youngonevn.com"));
    var result=service.edit(b.id,editPayload(),null,user("r1","r@youngonevn.com",Role.USER));assertEquals(CarBookingStatus.APPROVED,result.status);assertTrue(result.managerApprovalExempt);assertNull(result.managerId);
  }
  @Test void unauthorizedAndStaleEditsCannotWrite(){
    var b=booking();b.version=3L;editableMocks(b);
    assertThrows(AppException.class,()->service.edit(b.id,editPayload(),3L,user("other","o@youngonevn.com",Role.USER)));
    assertEquals("STALE_BOOKING",assertThrows(AppException.class,()->service.edit(b.id,editPayload(),2L,user("r1","r@youngonevn.com",Role.USER))).getCode());verify(bookings,never()).save(any());
  }
  @Test void ownerCannotEditRunningTrip(){var b=booking();b.status=CarBookingStatus.IN_PROGRESS;editableMocks(b);assertEquals("INVALID_STATUS",assertThrows(AppException.class,()->service.edit(b.id,editPayload(),null,user("r1","r@youngonevn.com",Role.USER))).getCode());verify(bookings,never()).save(any());}
  @Test void editAssignedRequestLeavesOtherMembersAssigned(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);var b=sharedBooking("b",3,CarBookingStatus.ASSIGNED);a.requesterId="r1";a.tripId=b.tripId="trip";a.vehicleId=b.vehicleId="v1";a.driverId=b.driverId="d1";setupTrip(a,b,resource(7));editableMocks(a);
    service.edit(a.id,editPayload(),null,user("r1","r@youngonevn.com",Role.USER));assertEquals(CarBookingStatus.PENDING_APPROVAL,a.status);assertNull(a.vehicleId);assertNull(a.tripId);assertEquals(CarBookingStatus.ASSIGNED,b.status);assertEquals("trip",b.tripId);assertEquals("v1",b.vehicleId);
  }
  @Test void adminRescheduleKeepsApprovalAndNotifiesRequester(){
    var b=booking();b.status=CarBookingStatus.APPROVED;b.approvedById="manager";editableMocks(b);var req=editPayload();
    service.reschedule(b.id,new RescheduleRequest(req.pickupAt(),req.returnAt(),"New meeting time",null),user("admin","admin@youngonevn.com",Role.ADMIN));assertEquals(req.pickupAt(),b.pickupAt);assertEquals(CarBookingStatus.APPROVED,b.status);assertEquals("manager",b.approvedById);verify(notifications).notifyUser(eq(b.requesterId),eq(org.bsl.carbooking.model.NotificationType.CAR_REQUESTED),anyString(),anyString(),eq("CAR_BOOKING"),eq(b.id),eq("/my-car-bookings"));
  }
  @Test void adminRescheduleRejectsResourceConflictBeforeWrite(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);var b=sharedBooking("b",3,CarBookingStatus.ASSIGNED);a.tripId="a-trip";b.tripId="b-trip";a.vehicleId=b.vehicleId="v1";a.driverId=b.driverId="d1";setupTrip(a,b,resource(7));var old=a.pickupAt;
    assertEquals("SCHEDULE_CONFLICT",assertThrows(AppException.class,()->service.reschedule(a.id,new RescheduleRequest(b.pickupAt,b.returnAt,"Conflict",null),user("admin","admin@youngonevn.com",Role.ADMIN))).getCode());assertEquals(old,a.pickupAt);verify(bookings,never()).save(any());
  }
  @Test void nonAdminCannotRescheduleOtherRequests(){var b=booking();editableMocks(b);var req=editPayload();assertThrows(AppException.class,()->service.reschedule(b.id,new RescheduleRequest(req.pickupAt(),req.returnAt(),"Change",null),user("manager","manager@youngonevn.com",Role.ROOM_MANAGER)));verify(bookings,never()).save(any());}
  @Test void staleApprovalDecisionCannotApproveEditedRequest(){var b=booking();b.version=3L;editableMocks(b);assertEquals("STALE_BOOKING",assertThrows(AppException.class,()->service.approve(b.id,user("admin","admin@youngonevn.com",Role.ADMIN),2L)).getCode());verify(bookings,never()).save(any());}
  @Test void adminDeletesPendingRequestWithoutPhysicalRemoval(){
    CarBooking b=booking();b.version=3L;when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.save(any(CarBooking.class))).thenAnswer(i->i.getArgument(0));
    CarBooking result=service.deleteRequest(b.id,new DeleteBookingRequest("Duplicate request",3L),user("admin","a@youngonevn.com",Role.ADMIN));
    assertEquals(CarBookingStatus.CANCELLED,result.status);assertEquals("admin",result.adminDeletedById);assertEquals("Duplicate request",result.adminDeleteReason);assertNotNull(result.adminDeletedAt);verify(audit).save(any(CarAuditEvent.class));verify(bookings,never()).deleteById(anyString());
  }
  @Test void nonAdminCannotDeleteEvenOwnRequest(){
    assertThrows(AppException.class,()->service.deleteRequest("b1",new DeleteBookingRequest("reason",null),user("r1","r@youngonevn.com",Role.USER)));verify(bookings,never()).save(any());
  }
  @Test void disabledAdminCannotDelete(){
    User admin=user("a","a@youngonevn.com",Role.ADMIN);admin.setEnabled(false);assertThrows(AppException.class,()->service.deleteRequest("b1",new DeleteBookingRequest("reason",null),admin));verify(bookings,never()).save(any());
  }
  @Test void staleVersionCannotDelete(){
    CarBooking b=booking();b.version=2L;when(bookings.findById(b.id)).thenReturn(Optional.of(b));assertThrows(AppException.class,()->service.deleteRequest(b.id,new DeleteBookingRequest("reason",1L),user("a","a@youngonevn.com",Role.ADMIN)));verify(bookings,never()).save(any());
  }
  @Test void runningAndCompletedCannotBeDeleted(){
    CarBooking b=booking();when(bookings.findById(b.id)).thenReturn(Optional.of(b));User a=user("a","a@youngonevn.com",Role.ADMIN);
    for(CarBookingStatus state:List.of(CarBookingStatus.IN_PROGRESS,CarBookingStatus.COMPLETED)){b.status=state;assertThrows(AppException.class,()->service.deleteRequest(b.id,new DeleteBookingRequest("reason",null),a));}verify(bookings,never()).save(any());
  }
  @Test void deletingAssignedRequestKeepsOtherTripMembers(){
    CarBooking b=booking();b.status=CarBookingStatus.ASSIGNED;b.tripId="trip";CarBooking other=booking();other.id="b2";other.tripId="trip";other.status=CarBookingStatus.ASSIGNED;
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(b,other));when(bookings.save(any(CarBooking.class))).thenAnswer(i->i.getArgument(0));
    service.deleteRequest(b.id,new DeleteBookingRequest("reason",null),user("a","a@youngonevn.com",Role.ADMIN));assertEquals(CarBookingStatus.CANCELLED,b.status);assertEquals(CarBookingStatus.ASSIGNED,other.status);verify(bookings,never()).save(other);
  }
  @Test void closedRequestPreservesOriginalOutcomeAndCannotDeleteTwice(){
    CarBooking b=booking();b.status=CarBookingStatus.REJECTED;when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.save(any(CarBooking.class))).thenAnswer(i->i.getArgument(0));User a=user("a","a@youngonevn.com",Role.ADMIN);
    service.deleteRequest(b.id,new DeleteBookingRequest("reason",null),a);assertEquals(CarBookingStatus.REJECTED,b.status);assertNotNull(b.adminDeletedAt);assertThrows(AppException.class,()->service.deleteRequest(b.id,new DeleteBookingRequest("reason",null),a));verify(bookings,times(1)).save(b);
  }
  @Test void blankDeleteReasonDoesNotPersist(){
    CarBooking b=booking();when(bookings.findById(b.id)).thenReturn(Optional.of(b));assertThrows(AppException.class,()->service.deleteRequest(b.id,new DeleteBookingRequest("  ",null),user("a","a@youngonevn.com",Role.ADMIN)));verify(bookings,never()).save(any());
  }

  @Test void carManagerSeesAllRequestsAndCanApproveForOthers(){
    var b=booking();b.managerId="manager";editableMocks(b);when(bookings.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(b));
    var dispatcher=user("dispatcher","dispatcher@youngonevn.com",Role.CAR_MANAGER);
    assertEquals(List.of(b),service.managerInbox(dispatcher));assertEquals(List.of(b),service.adminList(dispatcher));
    assertEquals(CarBookingStatus.APPROVED,service.approve(b.id,dispatcher).status);assertEquals(dispatcher.getId(),b.approvedById);
    verify(notifications).notifyCarManagersExcept(isNull(),eq(org.bsl.carbooking.model.NotificationType.CAR_APPROVED),anyString(),anyString(),eq("CAR_BOOKING"),eq(b.id),eq("/car-assignments"));
  }
  @Test void carManagerCanRejectButCannotReviewOwnRequest(){
    var b=booking();editableMocks(b);var dispatcher=user("dispatcher","dispatcher@youngonevn.com",Role.CAR_MANAGER);
    b.requesterId=dispatcher.getId();assertThrows(AppException.class,()->service.reject(b.id,"reason",dispatcher));assertThrows(AppException.class,()->service.approve(b.id,dispatcher));
    b.requesterId="r1";assertEquals(CarBookingStatus.REJECTED,service.reject(b.id,"reason",dispatcher).status);
  }
  @Test void carManagerCanAssignSharedTrip(){
    var a=sharedBooking("a",4,CarBookingStatus.APPROVED);var b=sharedBooking("b",5,CarBookingStatus.APPROVED);setupTrip(a,b,resource(16));
    var result=service.assignTrip(new BatchAssignRequest(List.of("a","b"),"v1","d1",""),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER));
    assertEquals(2,result.size());assertEquals(CarBookingStatus.ASSIGNED,b.status);
  }
  @Test void carManagerCanRescheduleAndDelete(){
    var b=booking();b.status=CarBookingStatus.APPROVED;editableMocks(b);var dispatcher=user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER);var req=editPayload();
    service.reschedule(b.id,new RescheduleRequest(req.pickupAt(),req.returnAt(),"New meeting",null),dispatcher);
    assertEquals(req.pickupAt(),b.pickupAt);service.deleteRequest(b.id,new DeleteBookingRequest("Duplicate",b.version),dispatcher);
    assertNotNull(b.adminDeletedAt);assertEquals(dispatcher.getId(),b.adminDeletedById);
  }
  @Test void disabledCarManagerCannotAccessFleetOrReview(){
    var dispatcher=user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER);dispatcher.setEnabled(false);var b=booking();editableMocks(b);
    assertThrows(AppException.class,()->service.adminList(dispatcher));assertThrows(AppException.class,()->service.listVehicles(dispatcher));
    assertThrows(AppException.class,()->service.approve(b.id,dispatcher));assertThrows(AppException.class,()->service.deleteRequest(b.id,new DeleteBookingRequest("reason",null),dispatcher));
    verify(bookings,never()).save(any());
  }
  @Test void roleCarManagerDoesNotAutomaticallyExemptOwnRequest(){
    var dispatcher=user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER);assertTrue(service.requestPolicy(dispatcher).managerEmailRequired());
    when(mailConfig.bookingRecipients()).thenReturn(List.of("d@youngonevn.com"));assertFalse(service.requestPolicy(dispatcher).managerEmailRequired());
  }
  @Test void confirmedDepartureAppliesToAllRequestsAndPreservesReturnAndActualStart(){
    var a=sharedBooking("a",2,CarBookingStatus.APPROVED);var b=sharedBooking("b",3,CarBookingStatus.APPROVED);
    b.returnAt=b.returnAt.plusHours(1);setupTrip(a,b,resource(7));var departure=a.pickupAt.plusMinutes(30);var endA=a.returnAt;var endB=b.returnAt;
    var result=service.assignTrip(new BatchAssignRequest(List.of("a","b"),"v1","d1","",true,departure),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER));
    assertEquals(2,result.size());assertEquals(departure,a.pickupAt);assertEquals(departure,b.pickupAt);assertEquals(endA,a.returnAt);assertEquals(endB,b.returnAt);assertNull(a.startedAt);assertNull(b.startedAt);
    verify(mail).sendExcept(eq(a),eq("ASSIGNED"),eq(a.requesterEmail),anyString(),contains("Confirmed departure: "+departure),anyString(),any(User.class));
  }
  @Test void confirmedDepartureCannotBeAfterAnyReturn(){
    var a=sharedBooking("a",2,CarBookingStatus.APPROVED);var b=sharedBooking("b",2,CarBookingStatus.APPROVED);b.returnAt=b.returnAt.plusHours(1);setupTrip(a,b,resource(7));var original=a.pickupAt;
    assertEquals("INVALID_TIME",assertThrows(AppException.class,()->service.assignTrip(new BatchAssignRequest(List.of("a","b"),"v1","d1","",true,a.returnAt),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER))).getCode());
    assertEquals(original,a.pickupAt);verify(bookings,never()).save(any());
  }
  @Test void confirmedDepartureCannotBeInPast(){
    var a=sharedBooking("a",2,CarBookingStatus.APPROVED);var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));
    assertEquals("INVALID_TIME",assertThrows(AppException.class,()->service.assignTrip(new BatchAssignRequest(List.of("a","b"),"v1","d1","",false,LocalDateTime.now(clock).minusMinutes(2)),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER))).getCode());verify(bookings,never()).save(any());
  }
  @Test void changedDepartureChecksResourceConflictBeforeMutation(){
    var a=sharedBooking("a",2,CarBookingStatus.APPROVED);var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));var original=a.pickupAt;
    var other=sharedBooking("other",1,CarBookingStatus.ASSIGNED);other.vehicleId="v1";other.pickupAt=original.minusHours(1);other.returnAt=original;
    when(bookings.findByStatusInOrderByCreatedAtDesc(eq(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)))).thenReturn(List.of(other));
    assertEquals("SCHEDULE_CONFLICT",assertThrows(AppException.class,()->service.assignTrip(new BatchAssignRequest(List.of("a","b"),"v1","d1","",false,original.minusMinutes(30)),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER))).getCode());assertEquals(original,a.pickupAt);verify(bookings,never()).save(any());
  }
  @Test void singleAssignmentAlsoAcceptsConfirmedDeparture(){
    var a=sharedBooking("a",2,CarBookingStatus.APPROVED);var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));var departure=a.pickupAt.plusMinutes(15);
    assertEquals(departure,service.assign(a.id,new AssignRequest("v1","d1","",departure),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER)).pickupAt);
  }
  @Test void joinUsesExistingDepartureWithoutMovingExistingRequest(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";var b=sharedBooking("b",2,CarBookingStatus.APPROVED);b.pickupAt=b.pickupAt.minusMinutes(30);setupTrip(a,b,resource(7));var departure=a.pickupAt;
    service.joinTrip(b.id,new JoinTripRequest(a.id,true),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER));assertEquals(departure,a.pickupAt);assertEquals(departure,b.pickupAt);
  }
  @Test void confirmedScheduleMovesAllMembersToAnotherDayAndRecordsOldTimes(){
    var a=sharedBooking("a",2,CarBookingStatus.APPROVED);var b=sharedBooking("b",3,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));
    var original=a.pickupAt;var originalReturn=a.returnAt;var start=original.plusDays(1);var end=start.plusHours(2);
    var result=service.assignTrip(new BatchAssignRequest(List.of(a.id,b.id),"v1","d1","",false,start,end),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER));
    assertEquals(2,result.size());for(var member:result){assertEquals(start,member.pickupAt);assertEquals(end,member.returnAt);assertNull(member.startedAt);}
    verify(mail).sendExcept(eq(a),eq("ASSIGNED"),eq(a.requesterEmail),anyString(),contains("Estimated arrival: "+end),anyString(),any(User.class));
    verify(audit,atLeastOnce()).save(argThat(e->e.details.contains("Previous pickup: "+original)&&e.details.contains("Previous return: "+originalReturn)));
  }
  @Test void explicitScheduleCanReviveExpiredApprovedRequest(){
    var a=sharedBooking("a",2,CarBookingStatus.APPROVED);var b=sharedBooking("b",2,CarBookingStatus.APPROVED);a.pickupAt=LocalDateTime.now(clock).minusDays(1);a.returnAt=a.pickupAt.plusHours(1);setupTrip(a,b,resource(7));
    var start=LocalDateTime.now(clock).plusDays(1);var end=start.plusHours(1);
    assertEquals(end,service.assign(a.id,new AssignRequest("v1","d1","",start,end),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER)).returnAt);
  }
  @Test void newReturnConflictRejectedBeforeAnyMutation(){
    var a=sharedBooking("a",2,CarBookingStatus.APPROVED);var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));var original=a.pickupAt;var originalReturn=a.returnAt;
    var start=original.plusDays(1);var end=start.plusHours(3);var other=sharedBooking("other",1,CarBookingStatus.ASSIGNED);other.driverId="d1";other.pickupAt=start.plusHours(2);other.returnAt=end.plusHours(1);
    when(bookings.findByStatusInOrderByCreatedAtDesc(eq(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)))).thenReturn(List.of(other));
    assertEquals("SCHEDULE_CONFLICT",assertThrows(AppException.class,()->service.assignTrip(new BatchAssignRequest(List.of(a.id,b.id),"v1","d1","",false,start,end),user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER))).getCode());assertEquals(original,a.pickupAt);assertEquals(originalReturn,a.returnAt);verify(bookings,never()).save(any());
  }
  @Test void confirmedReturnMustFollowDepartureAndCannotBeSuppliedAlone(){
    var a=sharedBooking("a",2,CarBookingStatus.APPROVED);var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));var start=a.pickupAt.plusDays(1);var dispatcher=user("dispatcher","d@youngonevn.com",Role.CAR_MANAGER);
    assertEquals("INVALID_TIME",assertThrows(AppException.class,()->service.assign(a.id,new AssignRequest("v1","d1","",start,start),dispatcher)).getCode());
    assertEquals("INVALID_TIME",assertThrows(AppException.class,()->service.assign(a.id,new AssignRequest("v1","d1","",null,start),dispatcher)).getCode());verify(bookings,never()).save(any());
  }

  private CarBooking dueAssigned(String id,LocalDateTime start,LocalDateTime end){
    CarBooking b=sharedBooking(id,2,CarBookingStatus.ASSIGNED);b.vehicleId="v1";b.driverId="d1";b.pickupAt=start;b.returnAt=end;return b;
  }
  @Test void autoStartStartsAllMembersExactlyOnceAtDeparture(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now,now.plusHours(1));var b=dueAssigned("b",now,now.plusHours(1));a.tripId=b.tripId="trip";setupTrip(a,b,resource(6));
    assertTrue(service.autoStartDue(a.id));assertFalse(service.autoStartDue(b.id));assertFalse(service.autoStartDue(a.id));
    for(var m:List.of(a,b)){assertEquals(CarBookingStatus.IN_PROGRESS,m.status);assertEquals(now,m.startedAt);assertEquals(Boolean.TRUE,m.startedAutomatically);assertNull(m.completedAt);}
    verify(bookings,times(2)).save(any());verify(audit,times(2)).save(argThat(e->"TRIP_AUTO_STARTED".equals(e.action)&&"SYSTEM".equals(e.actorId)));
  }
  @Test void autoStartNeverStartsEarlyOrUnassigned(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now.plusSeconds(1),now.plusHours(1));var b=sharedBooking("b",1,CarBookingStatus.APPROVED);setupTrip(a,b,resource(6));
    assertFalse(service.autoStartDue(a.id));assertFalse(service.autoStartDue(b.id));verify(bookings,never()).save(any());
  }
  @Test void catchUpAfterReturnRequiresManualReview(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now.minusHours(2),now.minusHours(1));var b=sharedBooking("b",1,CarBookingStatus.CANCELLED);setupTrip(a,b,resource(6));
    assertFalse(service.autoStartDue(a.id));assertEquals(CarBookingStatus.ASSIGNED,a.status);assertNull(a.completedAt);
    verify(bookings,never()).save(any());
  }
  @Test void autoStartWaitsForOccupiedVehicleOrDriver(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now.minusMinutes(1),now.plusHours(1));var b=dueAssigned("b",now.minusHours(2),now.minusHours(1));b.status=CarBookingStatus.IN_PROGRESS;setupTrip(a,b,resource(6));
    assertFalse(service.autoStartDue(a.id));b.status=CarBookingStatus.COMPLETED;
    assertTrue(service.autoStartDue(a.id));assertEquals(CarBookingStatus.IN_PROGRESS,a.status);
  }
  @Test void autoStartSkipsInvalidResources(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now,now.plusHours(1));var b=sharedBooking("b",1,CarBookingStatus.CANCELLED);Vehicle v=resource(6);v.active=false;setupTrip(a,b,v);
    assertFalse(service.autoStartDue(a.id));verify(bookings,never()).save(any());
  }
  @Test void onlyEnabledFleetOperatorsMayFinishEvenAutomaticallyStartedTrip(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now.minusHours(1),now.plusMinutes(5));var b=sharedBooking("b",1,CarBookingStatus.CANCELLED);setupTrip(a,b,resource(6));assertTrue(service.autoStartDue(a.id));
    var req=new FinishTripRequest(now,true,"Driver called");
    for(var role:List.of(Role.USER,Role.ROOM_MANAGER,Role.VIEWER))assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.finish(a.id,req,user("admin","admin@youngonevn.com",role))).getCode());
    for(var role:List.of(Role.ADMIN,Role.CAR_MANAGER)){User inactive=user("disabled","disabled@youngonevn.com",role);inactive.setEnabled(false);assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.finish(a.id,req,inactive)).getCode());}
    assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.finish(a.id,req,null)).getCode());
    assertEquals(CarBookingStatus.IN_PROGRESS,a.status);
    User admin=user("operator-01","ops@youngonevn.com",Role.ADMIN);assertEquals(CarBookingStatus.COMPLETED,service.finish(a.id,req,admin).status);assertEquals(admin.getId(),a.completedById);
  }
  @Test void dispatcherCanFinishSharedTripButCannotResetTestData(){
    var now=LocalDateTime.now(clock);var a=sharedBooking("a",1,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);setupTrip(a,b,resource(16));
    var dispatcher=user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER);
    service.joinTrip("b",new JoinTripRequest("a"),dispatcher);service.start("a",dispatcher);
    assertEquals("DRIVER_CONFIRMATION_REQUIRED",assertThrows(AppException.class,()->service.finish(a.id,new FinishTripRequest(now,false,""),dispatcher)).getCode());
    assertEquals(CarBookingStatus.IN_PROGRESS,a.status);
    assertEquals(CarBookingStatus.COMPLETED,service.finish(a.id,new FinishTripRequest(now,true,"Driver confirmed"),dispatcher).status);
    assertEquals(CarBookingStatus.COMPLETED,b.status);assertEquals(dispatcher.getId(),a.completedById);assertEquals(dispatcher.getId(),b.completedById);
    service.configureTestReset(true);
    assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.clearTestBookingData("CLEAR ALL",dispatcher)).getCode());
  }
  @Test void schedulerSelectsDueAssignedCandidatesInDepartureOrder(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now.minusMinutes(1),now.plusHours(1));var b=dueAssigned("b",now,now.plusHours(1));
    when(bookings.findByStatusAndPickupAtLessThanEqualOrderByPickupAtAscIdAsc(CarBookingStatus.ASSIGNED,now)).thenReturn(List.of(a,b));
    assertEquals(List.of("a","b"),service.dueDepartureIds());
  }
  @Test void schedulerContinuesAfterIndividualFailure(){
    CarBookingService mockService=mock(CarBookingService.class);when(mockService.dueDepartureIds()).thenReturn(List.of("a","b"));when(mockService.autoStartDue("a")).thenThrow(new IllegalStateException("temporary"));
    new CarTripAutoStartJob(mockService).startDueTrips();verify(mockService).autoStartDue("b");verifyNoMoreInteractionsAfterScheduler(mockService);
  }
  private void verifyNoMoreInteractionsAfterScheduler(CarBookingService mockService){verify(mockService).dueDepartureIds();verify(mockService).autoStartDue("a");verifyNoMoreInteractions(mockService);}

  @Test void runningVehicleAllowsFutureReservationAfterPlannedReturn(){
    var now=LocalDateTime.now(clock);var a=sharedBooking("new",2,CarBookingStatus.APPROVED);a.pickupAt=now.plusWeeks(3);a.returnAt=a.pickupAt.plusDays(2);
    var b=dueAssigned("old",now.minusDays(4),now.minusDays(1));b.status=CarBookingStatus.IN_PROGRESS;b.driverId="other-driver";setupTrip(a,b,resource(6));
    assertEquals(CarBookingStatus.ASSIGNED,service.assign(a.id,new AssignRequest("v1","d1",""),user("operator","ops@youngonevn.com",Role.CAR_MANAGER)).status);
  }
  @Test void runningDriverAllowsFutureReservationWithDifferentVehicle(){
    var now=LocalDateTime.now(clock);var a=sharedBooking("new",2,CarBookingStatus.APPROVED);var b=dueAssigned("old",now.minusDays(2),now.plusDays(1));b.status=CarBookingStatus.IN_PROGRESS;b.vehicleId="other-car";setupTrip(a,b,resource(6));
    assertEquals(CarBookingStatus.ASSIGNED,service.assign(a.id,new AssignRequest("v1","d1",""),user("operator","ops@youngonevn.com",Role.CAR_MANAGER)).status);
  }
  @Test void dueAssignedTripAllowsNonoverlappingFutureReservationBeforeAutomaticStart(){
    var now=LocalDateTime.now(clock);var a=sharedBooking("new",2,CarBookingStatus.APPROVED);var b=dueAssigned("old",now,now.plusHours(1));setupTrip(a,b,resource(6));
    assertEquals(CarBookingStatus.ASSIGNED,service.assign(a.id,new AssignRequest("v1","d1",""),user("operator","ops@youngonevn.com",Role.ADMIN)).status);
  }
  @Test void completedTripReleasesResourcesButFutureReservationStillChecked(){
    var now=LocalDateTime.now(clock);var a=sharedBooking("new",2,CarBookingStatus.APPROVED);var b=dueAssigned("old",now.minusDays(2),now.minusDays(1));b.status=CarBookingStatus.COMPLETED;setupTrip(a,b,resource(6));
    assertEquals(CarBookingStatus.ASSIGNED,service.assign(a.id,new AssignRequest("v1","d1",""),user("operator","ops@youngonevn.com",Role.CAR_MANAGER)).status);
  }
  @Test void nonOverlappingFutureReservationRemainsAllowed(){
    var now=LocalDateTime.now(clock);var a=sharedBooking("new",2,CarBookingStatus.APPROVED);var b=dueAssigned("old",now.plusHours(1),now.plusHours(2));setupTrip(a,b,resource(6));
    assertEquals(CarBookingStatus.ASSIGNED,service.assign(a.id,new AssignRequest("v1","d1",""),user("operator","ops@youngonevn.com",Role.CAR_MANAGER)).status);
  }
  @Test void joiningFutureTripAllowsNonoverlappingReservation(){
    var now=LocalDateTime.now(clock);var a=sharedBooking("new",2,CarBookingStatus.APPROVED);var target=dueAssigned("target",a.pickupAt,a.returnAt);setupTrip(a,target,resource(6));
    var b=dueAssigned("old",now.minusDays(2),now.minusDays(1));b.status=CarBookingStatus.IN_PROGRESS;
    when(bookings.findByStatusInOrderByCreatedAtDesc(eq(List.of(CarBookingStatus.ASSIGNED,CarBookingStatus.IN_PROGRESS)))).thenReturn(List.of(target,b));
    service.joinTrip(a.id,new JoinTripRequest(target.id,true),user("operator","ops@youngonevn.com",Role.ADMIN));assertEquals(CarBookingStatus.ASSIGNED,a.status);assertEquals(target.tripId,a.tripId);
  }
  @Test void changingResourcesAllowsNonoverlappingFutureReservation(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("target",now.plusDays(3),now.plusDays(4));a.vehicleId="old-car";a.driverId="old-driver";
    var b=dueAssigned("old",now.minusDays(2),now.minusDays(1));b.status=CarBookingStatus.IN_PROGRESS;setupTrip(a,b,resource(6));
    service.changeTripResources(a.id,new ChangeTripResourcesRequest("v1","d1"),user("operator","ops@youngonevn.com",Role.CAR_MANAGER));assertEquals("v1",a.vehicleId);assertEquals("d1",a.driverId);
  }

  @Test void smartJoinSynchronizesAllTimesAndRetainsRequestedTimes(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",3,CarBookingStatus.APPROVED);b.pickupAt=b.pickupAt.plusMinutes(30);b.returnAt=b.returnAt.plusHours(1);setupTrip(a,b,resource(6));
    var oldA=a.pickupAt;var oldB=b.pickupAt;var start=oldA.plusMinutes(15);var end=b.returnAt;
    service.joinTrip(b.id,new JoinTripRequest(a.id,true,start,end,List.of(b.id)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER));
    assertEquals(a.tripId,b.tripId);assertEquals(start,a.pickupAt);assertEquals(start,b.pickupAt);assertEquals(end,a.returnAt);assertEquals(end,b.returnAt);assertEquals(oldA,a.requestedPickupAt);assertEquals(oldB,b.requestedPickupAt);
  }
  @Test void smartJoinRejectsDifferentRequestedDay(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";var b=sharedBooking("b",2,CarBookingStatus.APPROVED);b.pickupAt=b.pickupAt.plusDays(1);b.returnAt=b.returnAt.plusDays(1);setupTrip(a,b,resource(6));
    assertEquals("TRIP_DAY_MISMATCH",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id,true),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER))).getCode());verify(bookings,never()).save(any());
  }
  @Test void smartJoinRejectsAlreadyStartedTrip(){
    var a=sharedBooking("a",2,CarBookingStatus.IN_PROGRESS);a.vehicleId="v1";a.driverId="d1";var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(6));
    assertEquals("INVALID_STATUS",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id,true),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER))).getCode());verify(bookings,never()).save(any());
  }
  @Test void smartJoinAllowsDueButNotYetStarted(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now.minusMinutes(2),now.plusHours(1));a.pickupLocation="Office";a.destination="HCM";
    var b=sharedBooking("b",2,CarBookingStatus.APPROVED);b.pickupAt=now.plusMinutes(10);b.returnAt=now.plusHours(2);setupTrip(a,b,resource(6));
    service.joinTrip(b.id,new JoinTripRequest(a.id,true,a.pickupAt,b.returnAt,List.of(b.id)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER));assertEquals(CarBookingStatus.ASSIGNED,b.status);assertEquals(a.tripId,b.tripId);
  }
  @Test void smartJoinRejectsBatchOverCapacityBeforeSaving(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";var b=sharedBooking("b",3,CarBookingStatus.APPROVED);var c=sharedBooking("c",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(6));when(bookings.findById(c.id)).thenReturn(Optional.of(c));
    assertEquals("CAPACITY",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id,true,a.pickupAt,a.returnAt,List.of(b.id,c.id)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER))).getCode());verify(bookings,never()).save(any());
  }
  @Test void roundTripEndCreatesExactlyOneReverseLegAndReleasesOutbound(){
    CarBooking parent=booking();parent.roundTrip=true;parent.approvedById="manager";parent.managerId="manager";parent.approvedAt=LocalDateTime.now(clock).minusDays(1);parent.status=CarBookingStatus.IN_PROGRESS;parent.pickupLocation="BSL";parent.destination="Q7";parent.pickupLocationId="bsl";parent.destinationId="q7";parent.startedAt=LocalDateTime.now(clock).minusHours(1);
    Map<String,CarBooking> records=new HashMap<>();records.put(parent.id,parent);
    when(bookings.findById(anyString())).thenAnswer(inv->Optional.ofNullable(records.get(inv.getArgument(0))));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->{CarBooking x=inv.getArgument(0);records.put(x.id,x);return x;});
    when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(parent));
    service.finish(parent.id,new FinishTripRequest(null,true,""),user("operator","op@youngonevn.com",Role.ADMIN));
    CarBooking leg=records.get("return-"+parent.id);assertNotNull(leg);assertEquals(parent.id,leg.parentRequestId);assertEquals(CarBookingStatus.COMPLETED,parent.status);assertEquals(CarBookingStatus.APPROVED,leg.status);assertEquals("Q7",leg.pickupLocation);assertEquals("BSL",leg.destination);assertEquals("q7",leg.pickupLocationId);assertNull(leg.vehicleId);assertNull(leg.driverId);assertEquals(parent.passengers,leg.passengers);
    assertEquals(parent.approvedById,leg.approvedById);assertEquals(parent.approvedAt,leg.approvedAt);assertEquals(parent.managerEmail,leg.managerEmail);
    service.recoverReturnLeg(parent.id);assertEquals(2,records.size());verify(bookings,times(2)).save(any(CarBooking.class));
    verify(mail,never()).send(any(),eq("MANAGER_REVIEW"),any(),any(),any(),any());
    verify(mail,never()).send(any(),eq("APPROVED"),any(),any(),any(),any());
  }
  @Test void oneWayEndDoesNotCreateReturnLeg(){
    CarBooking parent=booking();parent.roundTrip=false;parent.status=CarBookingStatus.IN_PROGRESS;parent.startedAt=LocalDateTime.now(clock).minusHours(1);
    when(bookings.findById(parent.id)).thenReturn(Optional.of(parent));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(parent));
    service.finish(parent.id,new FinishTripRequest(null,true,""),user("operator","op@youngonevn.com",Role.ADMIN));verify(bookings,times(1)).save(any(CarBooking.class));assertEquals(CarBookingStatus.COMPLETED,parent.status);
  }
  @Test void finishingReturnDoesNotCreateAnotherLeg(){
    CarBooking leg=booking();leg.id="return-b1";leg.parentRequestId="b1";leg.roundTrip=true;leg.status=CarBookingStatus.IN_PROGRESS;leg.startedAt=LocalDateTime.now(clock).minusHours(1);
    when(bookings.findById(leg.id)).thenReturn(Optional.of(leg));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(leg));
    service.finish(leg.id,new FinishTripRequest(null,true,""),user("operator","op@youngonevn.com",Role.ADMIN));verify(bookings,times(1)).save(any(CarBooking.class));assertEquals(CarBookingStatus.COMPLETED,leg.status);
  }
  @Test void selfReturnRequiresDispatchPermissionAndClosesWaitingLeg(){
    CarBooking leg=booking();leg.parentRequestId="parent";leg.status=CarBookingStatus.APPROVED;when(bookings.findById(leg.id)).thenReturn(Optional.of(leg));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    DeleteBookingRequest req=new DeleteBookingRequest("Passenger arranged return",leg.version);
    assertThrows(AppException.class,()->service.selfReturn(leg.id,req,user("r1","r@youngonevn.com",Role.USER)));
    CarBooking saved=service.selfReturn(leg.id,req,user("dispatch","dispatch@youngonevn.com",Role.CAR_MANAGER));assertNotNull(saved.selfReturnAt);assertEquals(CarBookingStatus.CANCELLED,saved.status);
  }
  @Test void dispatchConfirmsNewCommonTimeForReturnAndOutbound(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);b.parentRequestId="parent";b.waitingSince=a.pickupAt.minusDays(1);b.preferredReturnAt=a.pickupAt.plusMinutes(30);var old=b.preferredReturnAt;
    setupTrip(a,b,resource(6));
    Map<String,Long> versions=new HashMap<>();versions.put(a.id,a.version);versions.put(b.id,b.version);
    var common=a.pickupAt.plusMinutes(15);
    service.joinTrip(b.id,new JoinTripRequest(a.id,true,common,a.returnAt.plusMinutes(15),List.of(b.id),false,null,true,versions),user("dispatch","dispatch@youngonevn.com",Role.CAR_MANAGER));
    assertEquals(common,a.pickupAt);assertEquals(a.tripId,b.tripId);assertEquals(old,b.preferredReturnAt);assertEquals(a.pickupAt,b.pickupAt);
    assertTrue(a.dispatchDraft);assertTrue(b.dispatchDraft);assertTrue(a.dispatchApprovalPending);assertTrue(b.dispatchApprovalPending);
  }
  @Test void joinWaitingReturnWithStalePreferenceStagesWholeMixedPlan(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);b.parentRequestId="parent";b.waitingSince=a.pickupAt.minusDays(1);b.preferredReturnAt=a.pickupAt.minusDays(2);var old=b.preferredReturnAt;
    setupTrip(a,b,resource(6));
    Map<String,Long> versions=new HashMap<>();versions.put(a.id,a.version);versions.put(b.id,b.version);
    service.joinTrip(b.id,new JoinTripRequest(a.id,true,a.pickupAt,a.returnAt,List.of(b.id),true,null,false,versions),user("dispatch","dispatch@youngonevn.com",Role.CAR_MANAGER));
    assertEquals(a.tripId,b.tripId);assertEquals(old,b.preferredReturnAt);assertEquals(a.pickupAt,b.pickupAt);
    assertTrue(a.dispatchDraft);assertTrue(b.dispatchDraft);assertTrue(a.dispatchApprovalPending);assertTrue(b.dispatchApprovalPending);
  }
  @Test void batchMixedOutboundAndWaitingReturnStagesBothMembers(){
    var a=sharedBooking("a",1,CarBookingStatus.APPROVED);a.roundTrip=false;
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);b.parentRequestId="parent";b.roundTrip=true;b.waitingSince=a.pickupAt.minusDays(1);b.preferredReturnAt=a.pickupAt.minusDays(2);var old=b.preferredReturnAt;
    setupTrip(a,b,resource(6));
    service.assignTrip(new BatchAssignRequest(List.of(a.id,b.id),"v1","d1","QA",true,a.pickupAt,a.returnAt),user("dispatch","dispatch@youngonevn.com",Role.CAR_DISPATCHER));
    assertEquals(a.tripId,b.tripId);assertEquals(old,b.preferredReturnAt);assertTrue(a.dispatchApprovalPending);assertTrue(b.dispatchApprovalPending);assertTrue(a.dispatchDraft);assertTrue(b.dispatchDraft);
  }
  @Test void batchWaitingReturnsCanOverrideStalePreferredDates(){
    var a=sharedBooking("a",1,CarBookingStatus.APPROVED);a.parentRequestId="parent-a";a.roundTrip=true;a.waitingSince=a.pickupAt.minusDays(1);a.preferredReturnAt=a.pickupAt.minusDays(2);
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);b.parentRequestId="parent-b";b.roundTrip=true;b.waitingSince=a.waitingSince;b.preferredReturnAt=null;var old=a.preferredReturnAt;
    setupTrip(a,b,resource(6));var start=a.pickupAt;var end=a.returnAt;
    service.assignTrip(new BatchAssignRequest(List.of(a.id,b.id),"v1","d1","QA",true,start,end),user("dispatch","dispatch@youngonevn.com",Role.CAR_DISPATCHER));
    assertEquals(a.tripId,b.tripId);assertEquals(start,b.pickupAt);assertEquals(old,a.preferredReturnAt);assertFalse(Boolean.TRUE.equals(a.dispatchApprovalPending));assertFalse(Boolean.TRUE.equals(b.dispatchApprovalPending));
  }
  @Test void joinRejectsMovedTargetOnDifferentDay(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";a.requestedPickupAt=a.pickupAt;a.pickupAt=a.pickupAt.plusDays(1);a.returnAt=a.returnAt.plusDays(1);
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);setupTrip(a,b,resource(6));
    assertEquals("TRIP_DAY_MISMATCH",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id,true,a.pickupAt,a.returnAt,List.of(b.id)),user("dispatch","dispatch@youngonevn.com",Role.CAR_MANAGER))).getCode());verify(bookings,never()).save(any());
  }
  @Test void defaultLegacyJoinKeepsTargetArrival(){
    var a=sharedBooking("a",2,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";var end=a.returnAt;
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);b.returnAt=b.returnAt.plusHours(3);setupTrip(a,b,resource(6));
    service.joinTrip(b.id,new JoinTripRequest(a.id,true),user("dispatch","dispatch@youngonevn.com",Role.CAR_MANAGER));assertEquals(end,a.returnAt);assertEquals(end,b.returnAt);
  }
  @Test void rescheduleWaitingReturnUpdatesPreferredPickup(){
    var b=booking();b.parentRequestId="parent";b.status=CarBookingStatus.APPROVED;b.preferredReturnAt=b.pickupAt;editableMocks(b);var start=b.pickupAt.plusDays(1);
    service.reschedule(b.id,new RescheduleRequest(start,start.plusHours(1),"Return schedule",b.version),user("dispatch","dispatch@youngonevn.com",Role.CAR_MANAGER));assertEquals(start,b.preferredReturnAt);assertEquals(start,b.requestedPickupAt);
  }

  @Test void resetDisabledByDefaultEvenForAdmin(){
    CarBookingWriteGate gate=mock(CarBookingWriteGate.class);service.configureWriteGate(gate);
    assertThrows(AppException.class,()->service.clearTestBookingData("CLEAR ALL",user("a","a@youngonevn.com",Role.ADMIN)));
    verifyNoInteractions(gate);
  }
  @Test void testResetRejectsOtherRolesAndDisabledAdmin(){
    CarBookingWriteGate gate=mock(CarBookingWriteGate.class);service.configureWriteGate(gate);service.configureTestReset(true);
    for(Role role:Role.values())if(role!=Role.ADMIN)assertThrows(AppException.class,()->service.clearTestBookingData("CLEAR ALL",user("admin","a@youngonevn.com",role)));
    User disabled=user("a","a@youngonevn.com",Role.ADMIN);disabled.setEnabled(false);
    assertThrows(AppException.class,()->service.clearTestBookingData("CLEAR ALL",disabled));verifyNoInteractions(gate);
  }
  @Test void testResetRequiresExactConfirmation(){
    CarBookingWriteGate gate=mock(CarBookingWriteGate.class);service.configureWriteGate(gate);service.configureTestReset(true);User actor=user("employee01","a@youngonevn.com",Role.ADMIN);
    for(String value:Arrays.asList(null,"","clear all","CLEAR ALL "))assertThrows(AppException.class,()->service.clearTestBookingData(value,actor));verifyNoInteractions(gate);
  }
  @Test void testResetRunsUnderWriteGateAndReturnsCounts(){
    CarBookingWriteGate gate=mock(CarBookingWriteGate.class);service.configureWriteGate(gate);service.configureTestReset(true);
    when(gate.execute(any())).thenAnswer(inv->((java.util.function.Supplier<?>)inv.getArgument(0)).get());
    var result=new CarBookingService.TestResetResult(5,12,8,3);when(gate.clearTestBookingData()).thenReturn(result);
    assertEquals(result,service.clearTestBookingData("CLEAR ALL",user("employee01","a@youngonevn.com",Role.ADMIN)));
    verify(gate).execute(any());verify(gate).clearTestBookingData();verifyNoInteractions(vehicles,drivers,users);
  }
  @Test void testResetCapabilityRequiresAdminAndFlag(){
    User admin=user("a","a@youngonevn.com",Role.ADMIN),manager=user("m","m@youngonevn.com",Role.CAR_MANAGER);
    assertFalse(service.dispatchData(admin).testResetEnabled());service.configureTestReset(true);
    assertTrue(service.dispatchData(admin).testResetEnabled());assertFalse(service.dispatchData(manager).testResetEnabled());
  }
  private RecurringSchedule sharingSchedule(CarBooking booking, boolean allowed){
    RecurringScheduleRepository schedules=mock(RecurringScheduleRepository.class);
    RecurringSchedule schedule=new RecurringSchedule();schedule.id="schedule1";schedule.allowSharedTrip=allowed;
    booking.recurringScheduleId=schedule.id;when(schedules.findById(schedule.id)).thenReturn(Optional.of(schedule));
    service.configureRecurringSchedules(schedules);return schedule;
  }
  @Test void privateRecurringCannotBeGroupedButCanBeAssignedAlone(){
    var a=sharedBooking("a",1,CarBookingStatus.APPROVED);var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));sharingSchedule(a,false);
    var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    assertEquals("PRIVATE_TRIP",assertThrows(AppException.class,()->service.assignTrip(new BatchAssignRequest(List.of(a.id,b.id),"v1","d1","",true,a.pickupAt,a.returnAt),admin)).getCode());
    verify(bookings,never()).save(any());
    assertEquals(1,service.assignTrip(new BatchAssignRequest(List.of(a.id),"v1","d1","",false,a.pickupAt,a.returnAt),admin).size());
  }
  @Test void shareToggleBlocksJoinImmediatelyForAlreadyGeneratedBooking(){
    var a=sharedBooking("a",1,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));var schedule=sharingSchedule(a,true);schedule.allowSharedTrip=false;
    var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    assertEquals("PRIVATE_TRIP",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id),admin)).getCode());
    verify(bookings,never()).save(any());schedule.allowSharedTrip=true;
    service.joinTrip(b.id,new JoinTripRequest(a.id,true,a.pickupAt,a.returnAt,List.of(b.id)),admin);assertEquals(a.tripId,b.tripId);
  }
  @Test void privateIncomingRecurringCannotJoinNormalTrip(){
    var a=sharedBooking("a",1,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));sharingSchedule(b,false);
    assertEquals("PRIVATE_TRIP",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id),user("admin","admin@youngonevn.com",Role.ADMIN))).getCode());
    verify(bookings,never()).save(any());
  }
  @Test void recurringGroupUsesProtectedTimesNotEmployeeTimes(){
    var a=sharedBooking("a",1,CarBookingStatus.APPROVED);var b=sharedBooking("b",2,CarBookingStatus.APPROVED);b.pickupAt=b.pickupAt.plusMinutes(30);setupTrip(a,b,resource(7));sharingSchedule(a,true);
    var admin=user("admin","admin@youngonevn.com",Role.ADMIN);var start=a.pickupAt;var end=a.returnAt;
    assertEquals("RECURRING_TIME_LOCKED",assertThrows(AppException.class,()->service.assignTrip(new BatchAssignRequest(List.of(a.id,b.id),"v1","d1","",true,b.pickupAt,end),admin)).getCode());
    verify(bookings,never()).save(any());
    service.assignTrip(new BatchAssignRequest(List.of(a.id,b.id),"v1","d1","",true,start,end),admin);
    assertEquals(start,b.pickupAt);assertEquals(end,b.returnAt);assertEquals(a.tripId,b.tripId);
  }
  @Test void joiningRecurringTripCannotMoveDepartureOrArrival(){
    var a=sharedBooking("a",1,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(7));sharingSchedule(a,true);
    var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    assertEquals("RECURRING_TIME_LOCKED",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id,true,a.pickupAt,a.returnAt.plusMinutes(30),List.of(b.id)),admin)).getCode());
    verify(bookings,never()).save(any());
  }
  @Test void recurringJoinRequiresExplicitConfirmedTimesEvenWhenSame(){
    var a=sharedBooking("a",1,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(4));sharingSchedule(a,true);
    var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    assertEquals("ROUTE_REVIEW_REQUIRED",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id,true),admin)).getCode());
    assertEquals("ROUTE_REVIEW_REQUIRED",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id,false,a.pickupAt,a.returnAt,List.of(b.id)),admin)).getCode());
    verify(bookings,never()).save(any());
    service.joinTrip(b.id,new JoinTripRequest(a.id,true,a.pickupAt,a.returnAt,List.of(b.id)),admin);
    assertEquals(a.tripId,b.tripId);assertEquals(a.vehicleId,b.vehicleId);assertEquals(a.driverId,b.driverId);
  }
  @Test void recurringJoinRejectsCapacityAndKeepsExistingAssignment(){
    var a=sharedBooking("a",3,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";
    var b=sharedBooking("b",2,CarBookingStatus.APPROVED);setupTrip(a,b,resource(4));sharingSchedule(a,true);
    var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    assertEquals("CAPACITY",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id,true,a.pickupAt,a.returnAt,List.of(b.id)),admin)).getCode());
    verify(bookings,never()).save(any());assertEquals(CarBookingStatus.APPROVED,b.status);
  }
  private CarBooking weeklyTrip(String id,int week,CarBookingStatus status){
    CarBooking b=sharedBooking(id,1,status);b.recurringScheduleId="s1";b.tripId=id;b.vehicleId="v1";b.driverId="d1";b.assignedVehiclePlate="51A-00000";b.assignedDriverName="Original";b.preferredVehicleId="v1";b.preferredDriverId="d1";b.pickupAt=LocalDateTime.now(clock).plusDays(week*7L);b.returnAt=b.pickupAt.plusHours(1);b.version=1L;return b;
  }
  private RecurringSchedule setupSchedule(CarBooking anchor,CarBooking... rows){
    RecurringScheduleRepository schedules=mock(RecurringScheduleRepository.class);service.configureRecurringSchedules(schedules);RecurringSchedule s=new RecurringSchedule();s.id="s1";s.version=1L;s.passengers=1;s.preferredDriverId="d1";s.preferredVehicleId="v1";s.active=true;s.autoAssign=true;
    when(schedules.findById(s.id)).thenReturn(Optional.of(s));when(schedules.save(any(RecurringSchedule.class))).thenAnswer(inv->inv.getArgument(0));
    when(bookings.findById(anchor.id)).thenReturn(Optional.of(anchor));when(bookings.findByRecurringScheduleIdOrderByPickupAtDesc(s.id)).thenReturn(List.of(rows));
    when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(Arrays.stream(rows).filter(x->x.status==CarBookingStatus.ASSIGNED||x.status==CarBookingStatus.IN_PROGRESS).toList());
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));when(vehicles.findById("v1")).thenReturn(Optional.of(resource(7)));
    Driver replacement=new Driver();replacement.id="d2";replacement.active=true;replacement.fullName="Replacement";when(drivers.findById("d2")).thenReturn(Optional.of(replacement));return s;
  }
  @Test void singleWeeklySwapPreservesCompletedAndNextWeek(){
    var old=weeklyTrip("week1",-1,CarBookingStatus.COMPLETED);var a=weeklyTrip("week3",1,CarBookingStatus.ASSIGNED);var later=weeklyTrip("week4",2,CarBookingStatus.ASSIGNED);var s=setupSchedule(a,old,a,later);
    var result=service.changeScheduleResources(s.id,new RecurringScheduleService.ResourceChange(a.id,null,"d2","Sick leave",false,a.version,s.version),user("admin","a@youngonevn.com",Role.ADMIN));
    assertEquals(1,result.tripsChanged());assertEquals("d2",a.driverId);assertEquals("d1",old.driverId);assertEquals("d1",later.driverId);assertEquals("d1",s.preferredDriverId);
    verify(audit,atLeastOnce()).save(argThat(e->e!=null&&e.details!=null&&e.details.contains("Original")&&e.details.contains("Replacement")&&e.details.contains("Sick leave")));
  }
  @Test void futureWeeklySwapUpdatesFutureOnly(){
    var old=weeklyTrip("week1",-1,CarBookingStatus.COMPLETED);var a=weeklyTrip("week3",1,CarBookingStatus.ASSIGNED);var later=weeklyTrip("week4",2,CarBookingStatus.ASSIGNED);var waiting=weeklyTrip("week5",3,CarBookingStatus.APPROVED);var s=setupSchedule(a,old,a,later,waiting);
    var result=service.changeScheduleResources(s.id,new RecurringScheduleService.ResourceChange(a.id,null,"d2","Long leave",true,a.version,s.version),user("admin","a@youngonevn.com",Role.ADMIN));
    assertEquals(2,result.tripsChanged());assertEquals(1,result.waitingUpdated());assertEquals("d1",old.driverId);assertEquals("d2",a.driverId);assertEquals("d2",later.driverId);assertEquals("d2",waiting.preferredDriverId);assertEquals("d2",s.preferredDriverId);verify(bookings,never()).save(old);
  }
  @Test void futureSwapRejectsOverlappingTripsBeforeWriting(){
    var a=weeklyTrip("week3",1,CarBookingStatus.ASSIGNED);var later=weeklyTrip("week4",2,CarBookingStatus.ASSIGNED);later.pickupAt=a.pickupAt.plusMinutes(30);later.returnAt=a.returnAt.plusMinutes(30);var s=setupSchedule(a,a,later);
    assertEquals("SCHEDULE_CONFLICT",assertThrows(AppException.class,()->service.changeScheduleResources(s.id,new RecurringScheduleService.ResourceChange(a.id,null,"d2","Sick leave",true,a.version,s.version),user("admin","a@youngonevn.com",Role.ADMIN))).getCode());verify(bookings,never()).save(any());assertEquals("d1",s.preferredDriverId);
  }
  @Test void cannotSwapCompletedOccurrence(){
    var a=weeklyTrip("week1",-1,CarBookingStatus.COMPLETED);var s=setupSchedule(a,a);assertEquals("INVALID_STATUS",assertThrows(AppException.class,()->service.changeScheduleResources(s.id,new RecurringScheduleService.ResourceChange(a.id,null,"d2","Sick leave",false,a.version,s.version),user("admin","a@youngonevn.com",Role.ADMIN))).getCode());verify(bookings,never()).save(any());
  }
  @Test void schedulerStagesRecurringBookingOnceForManagerReview(){
    var a=weeklyTrip("week3",1,CarBookingStatus.APPROVED);a.pickupAt=LocalDateTime.now(clock).plusDays(1);a.returnAt=a.pickupAt.plusHours(1);a.scheduleAutoAssignmentAttempted=false;var s=setupSchedule(a,a);s.preferredDriverId="d2";service.tryScheduledAssignment(a.id);service.tryScheduledAssignment(a.id);assertEquals(CarBookingStatus.ASSIGNED,a.status);assertEquals("d2",a.driverId);assertTrue(a.scheduleAutoAssignmentAttempted);assertEquals(Boolean.TRUE,a.dispatchApprovalPending);assertTrue(a.dispatchDraft);assertNull(a.dispatchSubmittedById);verify(mail,never()).alertDispatchReviewers(any(),any(),anyList(),anyString(),anyString());verify(bookings,times(1)).save(a);
  }
  @Test void recurringFutureReservationDoesNotReleaseRunningVehicle(){
    var running=weeklyTrip("running",0,CarBookingStatus.IN_PROGRESS);running.pickupAt=LocalDateTime.now(clock).minusHours(1);running.returnAt=LocalDateTime.now(clock).plusHours(1);
    var next=weeklyTrip("next",0,CarBookingStatus.APPROVED);next.pickupAt=LocalDateTime.now(clock).plusDays(1);next.returnAt=next.pickupAt.plusHours(1);
    setupSchedule(next,running,next);Driver assignedDriver=new Driver();assignedDriver.id="d1";assignedDriver.active=true;assignedDriver.fullName="Original";when(drivers.findById("d1")).thenReturn(Optional.of(assignedDriver));service.tryScheduledAssignment(next.id);
    assertEquals(CarBookingStatus.ASSIGNED,next.status);assertEquals(CarBookingStatus.IN_PROGRESS,running.status);
    verify(bookings,never()).save(running);
  }
  @Test void earlyStartRequiresCompletedOutboundExplicitConfirmationAndFreshVersion(){
    LocalDateTime now=LocalDateTime.now(clock);
    var parent=sharedBooking("out",1,CarBookingStatus.COMPLETED);parent.completedAt=now.minusHours(1);
    var leg=sharedBooking("back",1,CarBookingStatus.ASSIGNED);leg.parentRequestId=parent.id;
    leg.version=4L;leg.advanceScheduledReturn=true;leg.vehicleId="v1";leg.driverId="d1";
    leg.pickupAt=now.plusDays(2);leg.returnAt=leg.pickupAt.plusHours(1);leg.waitingSince=parent.completedAt;
    setupTrip(leg,parent,resource(6));
    var actor=user("fleet","fleet@youngonevn.com",Role.CAR_DISPATCHER);
    var confirm=new EarlyReturnStart(true,Map.of(leg.id,4L));
    assertFalse(service.autoStartDue(leg.id));
    assertThrows(AppException.class,()->service.start(leg.id,actor));
    assertThrows(AppException.class,()->service.start(leg.id,actor,false,null,new EarlyReturnStart(true,Map.of(leg.id,3L))));
    parent.status=CarBookingStatus.IN_PROGRESS;
    assertThrows(AppException.class,()->service.start(leg.id,actor,false,null,confirm));
    verify(bookings,never()).save(any(CarBooking.class));
    parent.status=CarBookingStatus.COMPLETED;
    service.start(leg.id,actor,false,null,confirm);
    assertEquals(CarBookingStatus.IN_PROGRESS,leg.status);
    assertEquals(now,leg.startedAt);assertFalse(leg.startedAutomatically);
    assertEquals(now.plusDays(2),leg.pickupAt);
  }
  @Test void advanceReturnUsesSeparateDriverAndStableId(){
    var a=weeklyTrip("out",1,CarBookingStatus.ASSIGNED);a.roundTrip=true;a.pickupAt=LocalDateTime.now(clock).plusHours(1);a.returnAt=a.pickupAt.plusHours(1);a.preferredReturnAt=a.returnAt.plusHours(1);a.plannedReturnDurationMinutes=60;
    var s=setupSchedule(a,a);s.returnSameResources=false;s.returnPreferredVehicleId="v1";s.returnPreferredDriverId="d2";
    Map<String,CarBooking> rows=new HashMap<>();rows.put(a.id,a);
    when(bookings.findById(anyString())).thenAnswer(inv->Optional.ofNullable(rows.get(inv.getArgument(0))));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->{CarBooking b=inv.getArgument(0);rows.put(b.id,b);return b;});
    service.prepareScheduledReturn(a.id);service.prepareScheduledReturn(a.id);
    CarBooking leg=rows.get("return-out");assertNotNull(leg);assertEquals(2,rows.size());assertEquals(CarBookingStatus.ASSIGNED,leg.status);assertEquals("d2",leg.driverId);assertEquals("d1",a.driverId);assertNull(leg.waitingSince);
    assertEquals("RETURN_NOT_READY",assertThrows(AppException.class,()->service.start(leg.id,user("admin","a@youngonevn.com",Role.ADMIN))).getCode());
  }
  @Test void changingReturnResourcesForFutureDoesNotChangeOutbound(){
    var out=weeklyTrip("out",2,CarBookingStatus.ASSIGNED);var leg=weeklyTrip("ret",1,CarBookingStatus.ASSIGNED);leg.parentRequestId="parent";
    var s=setupSchedule(leg,out,leg);s.roundTrip=true;
    service.changeScheduleResources(s.id,new RecurringScheduleService.ResourceChange(leg.id,null,"d2","Return driver sick",true,leg.version,s.version),user("admin","a@youngonevn.com",Role.ADMIN));
    assertEquals("d1",out.driverId);assertEquals("d1",s.preferredDriverId);assertEquals("d2",leg.driverId);assertEquals("d2",s.returnPreferredDriverId);assertFalse(s.returnSameResources);
  }

  @Test void explicitSharedScheduleChangePreservesCurrentBookings(){
    var a=sharedBooking("a",1,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";a.version=1L;
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);b.version=2L;setupTrip(a,b,resource(4));
    var start=a.pickupAt.plusMinutes(30);var end=a.returnAt.plusMinutes(30);
    var req=new JoinTripRequest(a.id,true,start,end,List.of(b.id),false,null,true,Map.of(a.id,1L,b.id,2L));
    var preview=service.previewJoin(b.id,req,user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER));
    assertEquals("TIME",preview.reason());assertTrue(preview.separateProposal());
    assertEquals("JOIN_REVIEW_REQUIRED",assertThrows(AppException.class,()->service.joinTrip(b.id,req,user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER))).getCode());
    verify(bookings,never()).save(any(CarBooking.class));
  }
  @Test void explicitSharedScheduleChangeRejectsStaleAndDuplicatePassengers(){
    var a=sharedBooking("a",1,CarBookingStatus.ASSIGNED);a.vehicleId="v1";a.driverId="d1";a.version=1L;
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);b.version=2L;setupTrip(a,b,resource(4));
    var start=a.pickupAt.plusMinutes(30);var end=a.returnAt.plusMinutes(30);var admin=user("admin","ops@youngonevn.com",Role.ADMIN);
    var stale=new JoinTripRequest(a.id,true,start,end,List.of(b.id),false,null,true,Map.of(a.id,0L,b.id,2L));
    assertEquals("STALE_BOOKING",assertThrows(AppException.class,()->service.joinTrip(b.id,stale,admin)).getCode());
    var person=new PassengerDetail("Same","IT","EMP-1",null);a.passengerDetails=List.of(person);b.passengerDetails=List.of(person);
    var req=new JoinTripRequest(a.id,true,start,end,List.of(b.id),false,null,true,Map.of(a.id,1L,b.id,2L));
    assertEquals("PASSENGER_TIME_CONFLICT",assertThrows(AppException.class,()->service.joinTrip(b.id,req,admin)).getCode());verify(bookings,never()).save(any());
  }
  @Test void fixedOrdinaryJoinWithoutApprovalEvidenceRequiresProposal(){
    var target=sharedBooking("target",2,CarBookingStatus.ASSIGNED);target.vehicleId="v1";target.driverId="d1";target.tripId="target-trip";
    var source=sharedBooking("source",2,CarBookingStatus.ASSIGNED);source.vehicleId="v2";source.driverId="d2";source.tripId="source-trip";source.pickupAt=target.pickupAt.plusMinutes(30);source.returnAt=target.returnAt.plusMinutes(30);
    setupTrip(target,source,resource(4));var oldStart=source.pickupAt;var start=target.pickupAt;var end=target.returnAt;
    target.version=1L;source.version=2L;
    var preview=service.previewJoin(source.id,new JoinTripRequest(target.id,true,start,end,List.of(source.id),true,null,false,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER));
    assertEquals("UNREVIEWED",preview.reason());assertTrue(preview.separateProposal());
    assertEquals("JOIN_REVIEW_REQUIRED",assertThrows(AppException.class,()->service.joinTrip(source.id,new JoinTripRequest(target.id,true,start,end,List.of(source.id),true,null,false,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER))).getCode());
    verify(bookings,never()).save(any(CarBooking.class));
  }
  private void markDispatchApproved(CarBooking target){
    target.dispatchDraft=false;target.dispatchApprovalPending=false;target.dispatchEverApproved=true;
    target.dispatchSubmissionId="review-1";target.dispatchReviewedById="fleet-manager";
    target.dispatchReviewedAt=LocalDateTime.now(clock);
  }
  @Test void sameRouteAndTimeJoinReusesApprovedPlanWithoutRewritingTarget(){
    var target=sharedBooking("target",2,CarBookingStatus.ASSIGNED);target.vehicleId="v1";target.driverId="d1";target.tripId="target-trip";target.version=1L;markDispatchApproved(target);
    var source=sharedBooking("source",2,CarBookingStatus.APPROVED);source.version=2L;source.pickupAt=target.pickupAt.plusMinutes(30);source.returnAt=target.returnAt.plusMinutes(30);
    setupTrip(target,source,resource(4));var oldTime=source.pickupAt;
    service.joinTrip(source.id,new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id),true,null,false,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER));
    assertEquals("target-trip",source.tripId);assertEquals("v1",source.vehicleId);assertEquals("d1",source.driverId);assertEquals("Driver",source.assignedDriverName);
    assertEquals(oldTime,source.requestedPickupAt);assertEquals(target.pickupAt,source.pickupAt);assertEquals(target.returnAt,source.returnAt);
    assertFalse(source.dispatchDraft);assertFalse(source.dispatchApprovalPending);assertTrue(source.dispatchEverApproved);
    assertEquals(target.dispatchSubmissionId,source.dispatchSubmissionId);assertEquals(target.dispatchReviewedAt,source.dispatchReviewedAt);
    verify(bookings,never()).save(same(target));verify(bookings).save(same(source));
  }
  @Test void approvedReturnAcceptsOneWayPassengerWithoutRestaging(){
    var target=sharedBooking("target",1,CarBookingStatus.ASSIGNED);
    target.parentRequestId="out";target.waitingSince=LocalDateTime.now(clock);target.vehicleId="v1";target.driverId="d1";
    target.version=1L;markDispatchApproved(target);
    var source=sharedBooking("source",1,CarBookingStatus.APPROVED);source.version=2L;source.roundTrip=false;
    setupTrip(target,source,resource(4));var actor=user("dispatcher","ops@youngonevn.com",Role.CAR_DISPATCHER);
    var r=new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id),true,null,false,Map.of(target.id,1L,source.id,2L));
    assertFalse(service.previewJoin(source.id,r,actor).requiresReview());
    verify(bookings,never()).save(any(CarBooking.class));
    service.joinTrip(source.id,r,actor);
    assertEquals(target.dispatchReviewedById,source.dispatchReviewedById);assertFalse(source.dispatchDraft);
    assertEquals(target.id,source.tripId);assertEquals("out",target.parentRequestId);assertNull(source.parentRequestId);
    verify(bookings,never()).save(same(target));verify(bookings).save(same(source));
  }
  @Test void rejectedMergeLeavesOriginalAssignmentsUntouched(){
    var target=sharedBooking("target",1,CarBookingStatus.ASSIGNED);
    target.vehicleId="v1";target.driverId="d1";target.version=1L;markDispatchApproved(target);
    var source=sharedBooking("source",1,CarBookingStatus.APPROVED);source.version=2L;
    setupTrip(target,source,resource(4));
    var repo=mock(JoinProposalRepository.class);service.configureJoinProposals(repo);
    User actor=user("dispatcher","ops@youngonevn.com",Role.CAR_DISPATCHER);
    User reviewer=user("reviewer","reviewer@youngonevn.com",Role.CAR_MANAGER);
    when(users.findByRoleInAndEnabledTrue(List.of(Role.CAR_MANAGER))).thenReturn(List.of(reviewer));
    when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(target,source));
    var r=new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id),true,null,false,
        Map.of(target.id,1L,source.id,2L),null,null,true);
    var result=service.proposeJoin(source.id,r,reviewer.getId(),actor);
    var captor=org.mockito.ArgumentCaptor.forClass(JoinProposal.class);
    verify(repo).save(captor.capture());when(repo.findById(result.submissionId())).thenReturn(Optional.of(captor.getValue()));
    var rejected=service.decideJoin(result.submissionId(),new DispatchDecisionRequest(false,"Cost",r.versions()),reviewer);
    assertEquals("REJECTED",rejected.state());assertEquals(CarBookingStatus.APPROVED,source.status);
    assertEquals("review-1",target.dispatchSubmissionId);verify(bookings,never()).save(any(CarBooking.class));
  }
  @Test void changingApprovedTargetTimeRequiresNewReview(){
    var target=sharedBooking("target",1,CarBookingStatus.ASSIGNED);target.vehicleId="v1";target.driverId="d1";target.version=1L;markDispatchApproved(target);
    var source=sharedBooking("source",1,CarBookingStatus.APPROVED);source.version=2L;setupTrip(target,source,resource(4));
    var preview=service.previewJoin(source.id,new JoinTripRequest(target.id,true,target.pickupAt.plusMinutes(30),target.returnAt.plusMinutes(30),List.of(source.id),false,null,true,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER));
    assertEquals("TIME",preview.reason());assertTrue(preview.separateProposal());
    assertEquals("JOIN_REVIEW_REQUIRED",assertThrows(AppException.class,()->service.joinTrip(source.id,new JoinTripRequest(target.id,true,target.pickupAt.plusMinutes(30),target.returnAt.plusMinutes(30),List.of(source.id),false,null,true,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER))).getCode());
    verify(bookings,never()).save(any(CarBooking.class));
  }
  @Test void addingStopToApprovedTargetRequiresNewReview(){
    var target=sharedBooking("target",1,CarBookingStatus.ASSIGNED);target.vehicleId="v1";target.driverId="d1";target.version=1L;markDispatchApproved(target);
    var source=sharedBooking("source",1,CarBookingStatus.APPROVED);source.version=2L;source.destination="Factory B";setupTrip(target,source,resource(4));
    var preview=service.previewJoin(source.id,new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id),true,List.of("name:office","name:hcm","name:factory b"),false,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER));
    assertEquals("ROUTE",preview.reason());assertTrue(preview.separateProposal());
    assertEquals("JOIN_REVIEW_REQUIRED",assertThrows(AppException.class,()->service.joinTrip(source.id,new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id),true,List.of("name:office","name:hcm","name:factory b"),false,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER))).getCode());
    verify(bookings,never()).save(any(CarBooking.class));
  }
  @Test void firstSpecialRequestApprovalIsNotBypassed(){
    var target=sharedBooking("target",1,CarBookingStatus.ASSIGNED);target.vehicleId="v1";target.driverId="d1";target.version=1L;markDispatchApproved(target);
    var source=sharedBooking("source",1,CarBookingStatus.APPROVED);source.version=2L;source.specialRequest=true;setupTrip(target,source,resource(4));
    var preview=service.previewJoin(source.id,new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id),true,null,false,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER));
    assertEquals("SPECIAL",preview.reason());assertTrue(preview.separateProposal());
    assertEquals("JOIN_REVIEW_REQUIRED",assertThrows(AppException.class,()->service.joinTrip(source.id,new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id),true,null,false,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER))).getCode());
    verify(bookings,never()).save(any(CarBooking.class));
  }
  @Test void fixedOrdinaryJoinRequiresConfirmationAndCurrentTargetTime(){
    var target=sharedBooking("target",2,CarBookingStatus.ASSIGNED);target.vehicleId="v1";target.driverId="d1";
    var source=sharedBooking("source",1,CarBookingStatus.APPROVED);setupTrip(target,source,resource(4));var admin=user("admin","ops@youngonevn.com",Role.ADMIN);
    assertEquals("ROUTE_REVIEW_REQUIRED",assertThrows(AppException.class,()->service.joinTrip(source.id,new JoinTripRequest(target.id,false,target.pickupAt,target.returnAt,List.of(source.id),true),admin)).getCode());
    assertEquals("STALE_TRIP",assertThrows(AppException.class,()->service.joinTrip(source.id,new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt.plusMinutes(15),List.of(source.id),true),admin)).getCode());
    verify(bookings,never()).save(any());
  }
  @Test void fixedOrdinaryJoinRejectsPartialSourceAndOverCapacity(){
    var target=sharedBooking("target",2,CarBookingStatus.ASSIGNED);target.vehicleId="v1";target.driverId="d1";target.tripId="target-trip";
    var source=sharedBooking("source",2,CarBookingStatus.ASSIGNED);source.vehicleId="v2";source.driverId="d2";source.tripId="source-trip";
    var peer=sharedBooking("peer",1,CarBookingStatus.ASSIGNED);peer.vehicleId="v2";peer.driverId="d2";peer.tripId="source-trip";
    setupTrip(target,source,resource(4));when(bookings.findById(peer.id)).thenReturn(Optional.of(peer));when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(target,source,peer));var admin=user("admin","ops@youngonevn.com",Role.ADMIN);
    assertEquals("INVALID_STATUS",assertThrows(AppException.class,()->service.joinTrip(source.id,new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id),true),admin)).getCode());
    assertEquals("CAPACITY",assertThrows(AppException.class,()->service.joinTrip(source.id,new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id,peer.id),true),admin)).getCode());
    verify(bookings,never()).save(any());
  }
  private void existingPassengerBooking(CarBooking existing){
    when(bookings.findByStatusInAndPickupAtLessThanAndReturnAtGreaterThanOrderByPickupAtAscIdAsc(anyList(),any(),any())).thenReturn(List.of(existing));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->{CarBooking b=inv.getArgument(0);if(b.id==null)b.id="new";return b;});
  }
  private CreateRequest passengerRequest(LocalDateTime start,PassengerDetail passenger){
    return new CreateRequest(start,start.plusHours(1),"Office","Factory","Meeting","manager@youngonevn.com",1,List.of(passenger));
  }
  @Test void sameRequesterCanBookDifferentPassengersAtSameTime(){
    var existing=booking();existing.status=CarBookingStatus.APPROVED;existing.passengerDetails=List.of(new PassengerDetail("B","IT","E-B","b@youngonevn.com"));
    existingPassengerBooking(existing);
    var owner=user(existing.requesterId,existing.requesterEmail,Role.USER);
    var result=service.create(passengerRequest(existing.pickupAt,new PassengerDetail("C","IT","E-C","c@youngonevn.com")),owner);
    assertEquals("C",result.passengerDetails.get(0).fullName());
  }
  @Test void differentRequesterCannotBookSamePassengerWithReservedOverlap(){
    var existing=booking();existing.status=CarBookingStatus.ASSIGNED;existing.passengerDetails=List.of(new PassengerDetail("B","IT","E-B","b@youngonevn.com"));
    existingPassengerBooking(existing);
    var owner=user("another","another@youngonevn.com",Role.USER);
    assertEquals("PASSENGER_TIME_CONFLICT",assertThrows(AppException.class,()->service.create(passengerRequest(existing.pickupAt,new PassengerDetail("B updated","IT","e-b",null)),owner)).getCode());
    verify(bookings,never()).save(any());
  }
  @Test void pendingUnassignedRequestDoesNotBlockPassengerSchedule(){
    var existing=booking();existing.status=CarBookingStatus.APPROVED;existing.passengerDetails=List.of(new PassengerDetail("B","IT","E-B",null));existingPassengerBooking(existing);
    var owner=user("another","another@youngonevn.com",Role.USER);
    assertNotNull(service.create(passengerRequest(existing.pickupAt,new PassengerDetail("B","IT","E-B",null)),owner));
  }
  @Test void samePassengerCanCreateAdjacentRequest(){
    var existing=booking();existing.status=CarBookingStatus.APPROVED;var passenger=new PassengerDetail("B","IT","E-B","b@youngonevn.com");existing.passengerDetails=List.of(passenger);
    existingPassengerBooking(existing);
    var owner=user(existing.requesterId,existing.requesterEmail,Role.USER);
    assertEquals(existing.returnAt,service.create(passengerRequest(existing.returnAt,passenger),owner).pickupAt);
  }
  @Test void sameRequesterCanJoinDifferentPassengers(){
    var target=sharedBooking("target",1,CarBookingStatus.ASSIGNED);target.vehicleId="v1";target.driverId="d1";target.tripId="target-trip";
    var source=sharedBooking("source",1,CarBookingStatus.APPROVED);source.requesterId=target.requesterId;
    target.passengerDetails=List.of(new PassengerDetail("B","IT","B1",null));source.passengerDetails=List.of(new PassengerDetail("C","IT","C1",null));
    setupTrip(target,source,resource(4));
    target.version=1L;source.version=2L;
    markDispatchApproved(target);
    service.joinTrip(source.id,new JoinTripRequest(target.id,true,target.pickupAt,target.returnAt,List.of(source.id),true,null,false,Map.of(target.id,1L,source.id,2L)),user("dispatcher","ops@youngonevn.com",Role.CAR_MANAGER));
    assertEquals("target-trip",source.tripId);
  }
  @Test void directoryGrantCoversPendingRequestsBeforeAndAfterFirstDomainLogin(){
    var repo=mock(EmployeeRepository.class);
    var directory=new EmployeeDirectoryService(repo,users,mock(org.springframework.data.mongodb.core.MongoTemplate.class),mock(org.bsl.carbooking.common.socket.AppSocketPublisher.class));
    service.configureEmployeeDirectory(directory);
    var admin=user("admin","admin@youngonevn.com",Role.ADMIN);
    var first=booking();var second=booking();second.id="b2";
    var requests=List.of(first,second);
    var email=first.managerEmail;
    when(bookings.findByStatusInOrderByCreatedAtDesc(List.of(CarBookingStatus.PENDING_APPROVAL))).thenReturn(requests);
    var employee=new Employee(email,"Reviewer","Staff","BSL","IT");
    when(repo.findAllById(any())).thenReturn(List.of(employee));
    when(repo.saveAll(any())).thenAnswer(call->call.getArgument(0));
    var granted=directory.changeApproval(new EmployeeDirectoryService.ApprovalChange(List.of(email),true)).get(0);
    when(repo.findById(email)).thenReturn(Optional.of(granted));
    assertTrue(service.pendingWithoutApprover(admin).isEmpty());
    var reviewer=user("new-user",email.toUpperCase(Locale.ROOT),Role.USER);
    reviewer.setAccountSource(org.bsl.carbooking.model.AccountSource.DOMAIN);
    when(repo.existsById(email)).thenReturn(true);
    when(users.findByEmailIgnoreCase(email)).thenReturn(Optional.of(reviewer));
    directory.registerNewAccount(reviewer);
    directory.mapAccountProfile(reviewer);
    assertTrue(reviewer.isRequestApprover());
    when(bookings.findForManager(eq(reviewer.getId()),anyString())).thenReturn(requests);
    assertEquals(2,service.managerInbox(reviewer).size());
    assertTrue(service.pendingWithoutApprover(admin).isEmpty());
    when(repo.findById(email)).thenReturn(Optional.of(granted.withOverride("DENY")));
    assertEquals(requests,service.pendingWithoutApprover(admin));
    assertTrue(service.managerInbox(reviewer).isEmpty());
  }
  @Test void revokedDesignatedManagerCannotApproveRejectOrUseEmailLink(){
    var directory=mock(org.bsl.carbooking.employee.EmployeeDirectoryService.class);service.configureEmployeeDirectory(directory);
    CarBooking b=booking();b.managerId="manager";User manager=user("manager",b.managerEmail,Role.ROOM_MANAGER);
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(directory.canApprove(manager)).thenReturn(false);
    assertThrows(AppException.class,()->service.approve(b.id,manager));assertThrows(AppException.class,()->service.reject(b.id,"No",manager));assertThrows(AppException.class,()->service.emailReview(b.id,manager));assertTrue(service.managerInbox(manager).isEmpty());verify(bookings,never()).save(any());
    when(directory.canApprove(manager)).thenReturn(true);when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    assertEquals(CarBookingStatus.APPROVED,service.approve(b.id,manager).status);
  }
  @Test void adminCanReassignPendingRequestButNotRequesterToSelf(){
    var directory=mock(org.bsl.carbooking.employee.EmployeeDirectoryService.class);service.configureEmployeeDirectory(directory);
    CarBooking b=booking();b.version=1L;User admin=user("admin","admin@youngonevn.com",Role.ADMIN);String next="new@youngonevn.com";
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    assertThrows(AppException.class,()->service.reassignApprover(b.id,b.requesterEmail,1L,admin));
    assertThrows(AppException.class,()->service.reassignApprover(b.id,next,0L,admin));
    assertEquals(next,service.reassignApprover(b.id,next,1L,admin).managerEmail);assertEquals(CarBookingStatus.PENDING_APPROVAL,b.status);
    verify(directory).requireManager(eq(next),any(User.class));verify(audit).save(any(CarAuditEvent.class));
  }
  @Test void dispatchDraftCannotStartManuallyOrAutomatically(){
    var b=removableBooking();b.dispatchApprovalPending=true;b.dispatchSubmittedById="dispatcher";
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(b));
    assertEquals("DISPATCH_APPROVAL_REQUIRED",assertThrows(AppException.class,()->service.start(b.id,user("dispatcher","dispatcher@youngonevn.com",Role.CAR_DISPATCHER))).getCode());
    assertFalse(service.autoStartDue(b.id));verify(bookings,never()).save(any());
  }
  @Test void dispatcherCannotReviewOwnPlanAndManagerCannotReviewStalePlan(){
    var b=removableBooking();b.dispatchApprovalPending=true;b.dispatchSubmittedById="dispatcher";
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(b));
    assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.reviewDispatch(b.id,new DispatchDecisionRequest(true,"",Map.of(b.id,3L)),user("dispatcher","dispatcher@youngonevn.com",Role.CAR_DISPATCHER))).getCode());
    assertEquals("STALE_BOOKING",assertThrows(AppException.class,()->service.reviewDispatch(b.id,new DispatchDecisionRequest(true,"",Map.of(b.id,2L)),user("fleet","fleet@youngonevn.com",Role.CAR_MANAGER))).getCode());
    verify(bookings,never()).save(any());
  }
  @Test void reviewDispatchRequiresExplicitDecision(){
    assertEquals("REQUIRED_FIELD",assertThrows(AppException.class,()->service.reviewDispatch("id",new DispatchDecisionRequest(null,"",Map.of()),user("fleet","fleet@youngonevn.com",Role.CAR_MANAGER))).getCode());
    verify(bookings,never()).save(any());
  }
  @Test void reviewDispatchChecksAllTripMembersIncludingPreviouslyApprovedMembers(){
    var pending=sharedBooking("a",1,CarBookingStatus.ASSIGNED);var confirmed=sharedBooking("b",1,CarBookingStatus.ASSIGNED);
    pending.tripId="shared";confirmed.tripId="shared";pending.version=1L;confirmed.version=2L;pending.dispatchApprovalPending=true;pending.dispatchSubmittedById="dispatch";
    when(bookings.findById(pending.id)).thenReturn(Optional.of(pending));when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(pending,confirmed));
    var manager=user("fleet","fleet@youngonevn.com",Role.CAR_MANAGER);
    assertEquals("STALE_BOOKING",assertThrows(AppException.class,()->service.reviewDispatch(pending.id,new DispatchDecisionRequest(true,"",Map.of(pending.id,1L)),manager)).getCode());
    assertEquals("STALE_BOOKING",assertThrows(AppException.class,()->service.reviewDispatch(pending.id,new DispatchDecisionRequest(true,"",Map.of(pending.id,1L,confirmed.id,1L)),manager)).getCode());
    verify(bookings,never()).save(any());
  }
  @Test void tenRequestsSendOneReviewOnlyAfterExplicitSubmitAndApproveTogether(){
    List<CarBooking> group=new ArrayList<>();Map<String,Long> versions=new LinkedHashMap<>();
    for(int i=0;i<10;i++){var b=sharedBooking("batch-"+i,1,CarBookingStatus.APPROVED);b.requesterName="Person "+i;b.requesterEmail="p"+i+"@youngonevn.com";b.version=1L;group.add(b);versions.put(b.id,b.version);when(bookings.findById(b.id)).thenReturn(Optional.of(b));}
    var v=resource(16);var d=new Driver();d.id="d1";d.active=true;d.fullName="Driver";
    when(vehicles.findById(v.id)).thenReturn(Optional.of(v));when(drivers.findById(d.id)).thenReturn(Optional.of(d));
    when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(group);when(bookings.findAllByOrderByCreatedAtDesc()).thenReturn(group);
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    var dispatcher=user("dispatch","dispatch@youngonevn.com",Role.CAR_DISPATCHER);var manager=user("manager","manager@youngonevn.com",Role.CAR_MANAGER);var other=user("other","other@youngonevn.com",Role.CAR_MANAGER);
    when(users.findByRoleInAndEnabledTrue(List.of(Role.CAR_MANAGER))).thenReturn(List.of(manager,other));
    service.assignTrip(new BatchAssignRequest(group.stream().map(x->x.id).toList(),v.id,d.id,"",true,group.get(0).pickupAt,group.get(0).returnAt),dispatcher);
    assertTrue(group.stream().allMatch(x->Boolean.TRUE.equals(x.dispatchDraft)&&Boolean.TRUE.equals(x.dispatchApprovalPending)));
    assertEquals(1,group.stream().map(x->x.tripId).distinct().count());assertTrue(service.dispatchInbox(manager).isEmpty());
    verify(mail,never()).alertDispatchReviewers(any(),any(),anyList(),anyString(),anyString());
    assertThrows(AppException.class,()->service.reviewDispatch(group.get(0).id,new DispatchDecisionRequest(true,"",versions),manager));
    service.submitDispatch(group.get(0).id,versions,manager.getId(),dispatcher);
    assertEquals(1,service.dispatchInbox(manager).size());assertEquals(10,service.dispatchInbox(manager).get(0).members().size());assertTrue(service.dispatchInbox(other).isEmpty());
    assertThrows(AppException.class,()->service.submitDispatch(group.get(0).id,versions,manager.getId(),dispatcher));
    verify(mail,times(1)).alertDispatchReviewers(any(CarBooking.class),eq(dispatcher),eq(List.of(manager)),anyString(),contains("10 request(s)"));
    assertThrows(AppException.class,()->service.reviewDispatch(group.get(0).id,new DispatchDecisionRequest(true,"",versions),other));
    service.reviewDispatch(group.get(0).id,new DispatchDecisionRequest(true,"",versions),manager);
    assertTrue(group.stream().allMatch(x->Boolean.FALSE.equals(x.dispatchApprovalPending)&&Boolean.FALSE.equals(x.dispatchDraft)&&Objects.equals(x.assignedDriverName,d.fullName)&&Objects.equals(x.assignedVehiclePlate,v.plateNumber)));assertTrue(service.dispatchInbox(manager).isEmpty());
    assertEquals(1,service.dispatchHistory(manager).size());assertEquals(10,service.dispatchHistory(manager).get(0).members().size());
    assertThrows(AppException.class,()->service.reviewDispatch(group.get(0).id,new DispatchDecisionRequest(true,"",versions),manager));
  }
  @Test void recallRetainsReservationAndRejectsOldApproval(){
    var a=sharedBooking("recall",1,CarBookingStatus.ASSIGNED);a.tripId="trip";a.version=1L;a.vehicleId="v1";a.driverId="d1";a.dispatchApprovalPending=true;a.dispatchDraft=false;a.dispatchSubmittedById="dispatch";a.dispatchSubmissionId="old";
    when(bookings.findById(a.id)).thenReturn(Optional.of(a));when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(a));when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    var dispatcher=user("dispatch","dispatch@youngonevn.com",Role.CAR_DISPATCHER);var manager=user("manager","manager@youngonevn.com",Role.CAR_MANAGER);
    service.recallDispatch(a.id,Map.of(a.id,1L),dispatcher);assertTrue(a.dispatchDraft);assertNull(a.dispatchSubmissionId);assertEquals("v1",a.vehicleId);assertEquals("trip",a.tripId);assertTrue(service.dispatchInbox(manager).isEmpty());
    assertThrows(AppException.class,()->service.reviewDispatch(a.id,new DispatchDecisionRequest(true,"",Map.of(a.id,1L)),manager));
    verify(mail,never()).alertDispatchReviewers(any(),any(),anyList(),anyString(),anyString());
  }
  @Test void unpublishedDraftIsRedactedInOwnerAndPassengerViewsAndCannotBeApproved(){
    var b=removableBooking();b.dispatchApprovalPending=true;b.dispatchDraft=true;
    b.assignedVehiclePlate="29A-12345";b.assignedDriverName="Driver";b.assignedDriverPhone="0123";
    var owner=user(b.requesterId,b.requesterEmail,Role.USER);var manager=user("fleet","fleet@youngonevn.com",Role.CAR_MANAGER);
    var guest=user("guest","guest@youngonevn.com",Role.USER);
    when(bookings.findById(b.id)).thenReturn(Optional.of(b));when(bookings.findByRequesterIdOrderByCreatedAtDesc(b.requesterId)).thenReturn(List.of(b));
    when(bookings.findSharedByPassengerEmail("guest@youngonevn.com")).thenReturn(List.of(b));when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(b));
    for(CarBooking visible:List.of(service.mine(owner).get(0),service.read(b.id,owner),service.shared(guest).get(0))){
      assertEquals(CarBookingStatus.APPROVED,visible.status);assertNull(visible.vehicleId);assertNull(visible.driverId);assertNull(visible.assignedDriverName);assertNull(visible.assignedDriverPhone);assertNull(visible.tripId);
    }
    assertNull(service.bookingVehiclePhoto(b.id,owner).base64());assertNull(service.bookingVehiclePhoto(b.id,guest).base64());
    assertEquals("d1",service.read(b.id,manager).driverId);assertEquals(CarBookingStatus.ASSIGNED,b.status);assertEquals("Driver",b.assignedDriverName);
    assertTrue(service.dispatchInbox(manager).isEmpty());assertThrows(AppException.class,()->service.reviewDispatch(b.id,new DispatchDecisionRequest(true,"",Map.of(b.id,3L)),manager));
    b.dispatchDraft=false; // Invalid legacy pending row: no submission evidence.
    assertTrue(service.dispatchInbox(manager).isEmpty());assertThrows(AppException.class,()->service.reviewDispatch(b.id,new DispatchDecisionRequest(true,"",Map.of(b.id,3L)),manager));
    b.dispatchSubmissionId="submitted";b.dispatchSubmittedById="dispatch";b.dispatchApproverId=manager.getId();
    assertEquals(1,service.dispatchInbox(manager).size());assertNull(service.mine(owner).get(0).assignedDriverName);assertEquals(CarBookingStatus.ASSIGNED,service.mine(owner).get(0).status);
    verify(bookings,never()).save(any());
  }
  @Test void alreadyApprovedLegacyBookingFillsMissingSnapshotsWithoutDatabaseWrites(){
    var b=removableBooking();b.dispatchApprovalPending=false;b.dispatchDraft=false;
    var v=resource(7);var d=new Driver();d.id=b.driverId;d.fullName="Driver";d.phone="0123";
    when(vehicles.findById(b.vehicleId)).thenReturn(Optional.of(v));when(drivers.findById(b.driverId)).thenReturn(Optional.of(d));when(bookings.findByRequesterIdOrderByCreatedAtDesc(b.requesterId)).thenReturn(List.of(b));
    var view=service.mine(user(b.requesterId,b.requesterEmail,Role.USER)).get(0);
    assertEquals("Driver",view.assignedDriverName);assertEquals("0123",view.assignedDriverPhone);assertEquals(v.plateNumber,view.assignedVehiclePlate);assertNull(b.assignedDriverName);verify(bookings,never()).save(any());
  }

  @Test void runningTripCanReserveIndependentOnwardLegWithoutChangingFirstLeg(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now.minusHours(1),now.plusHours(1));a.status=CarBookingStatus.IN_PROGRESS;a.startedAt=now.minusHours(1);a.tripId="trip-a";a.version=1L;
    var b=sharedBooking("b",4,CarBookingStatus.APPROVED);b.pickupLocation=a.destination;b.destination="Point C";b.pickupAt=a.returnAt;b.returnAt=b.pickupAt.plusHours(1);b.version=2L;
    setupTrip(a,b,resource(4));var operator=user("operator","ops@youngonevn.com",Role.CAR_MANAGER);
    var req=new JoinTripRequest(a.id,true,b.pickupAt,b.returnAt,List.of(b.id),false,null,true,Map.of(a.id,1L,b.id,2L));
    var saved=service.joinTrip(b.id,req,operator);
    assertEquals("trip-a",saved.continuationOfTripId);assertNotEquals(a.tripId,saved.tripId);assertEquals(List.of(a.id),saved.continuationPredecessorIds);assertEquals(a.vehicleId,saved.vehicleId);assertEquals(a.driverId,saved.driverId);assertTrue(saved.dispatchDraft);assertEquals(CarBookingStatus.ASSIGNED,saved.status);assertNull(saved.startedAt);assertEquals(CarBookingStatus.IN_PROGRESS,a.status);verify(bookings,never()).save(same(a));
    assertFalse(service.autoStartDue(saved.id));
    // Simulate subsequent approval, then confirm predecessor completion separately.
    saved.dispatchDraft=false;saved.dispatchApprovalPending=false;saved.pickupAt=now;saved.returnAt=now.plusHours(1);
    assertThrows(AppException.class,()->service.start(saved.id,operator));
    service.finish(a.id,new FinishTripRequest(now,true,"Driver confirmed arrival at point 2"),operator);
    assertEquals(CarBookingStatus.COMPLETED,a.status);assertEquals(CarBookingStatus.ASSIGNED,saved.status);assertNull(saved.startedAt);
    service.start(saved.id,operator);assertEquals(CarBookingStatus.IN_PROGRESS,saved.status);
  }
  @Test void runningTripContinuationRejectsWrongPickupAndStaleVersions(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now.minusHours(1),now.plusHours(1));a.status=CarBookingStatus.IN_PROGRESS;a.startedAt=now.minusHours(1);a.version=1L;
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);b.destination="Point C";b.pickupAt=a.returnAt;b.returnAt=b.pickupAt.plusHours(1);b.version=2L;setupTrip(a,b,resource(4));
    var operator=user("operator","ops@youngonevn.com",Role.CAR_MANAGER);var req=new JoinTripRequest(a.id,true,b.pickupAt,b.returnAt,List.of(b.id),false,null,true,Map.of(a.id,0L,b.id,2L));
    assertEquals("ROUTE_MISMATCH",assertThrows(AppException.class,()->service.joinTrip(b.id,req,operator)).getCode());
    b.pickupLocation=a.destination;assertEquals("STALE_BOOKING",assertThrows(AppException.class,()->service.joinTrip(b.id,req,operator)).getCode());verify(bookings,never()).save(any());
  }
  @Test void viewerAndStaleCancelAreRejected(){
    var b=booking();b.version=3L;when(bookings.findById(b.id)).thenReturn(Optional.of(b));
    assertEquals("FORBIDDEN",assertThrows(AppException.class,()->service.cancel(b.id,user(b.requesterId,b.requesterEmail,Role.VIEWER),3L)).getCode());
    assertEquals("STALE_BOOKING",assertThrows(AppException.class,()->service.cancel(b.id,user(b.requesterId,b.requesterEmail,Role.USER),2L)).getCode());verify(bookings,never()).save(any());
  }
  @Test void runningTripCanPickUpAtRankedIntermediateStopWithoutStartingNewPassengerEarly(){
    var now=LocalDateTime.now(clock);var a=dueAssigned("a",now.minusHours(1),now.plusHours(1));a.status=CarBookingStatus.IN_PROGRESS;a.startedAt=now.minusHours(1);a.tripId="trip-a";a.version=1L;a.pickupLocationId="p1";a.pickupLocation="Point 1";a.destinationId="p3";a.destination="Point 3";
    a.dispatchEverApproved=true;a.dispatchReviewedAt=now.minusHours(2);a.dispatchReviewedById="reviewer";
    var b=sharedBooking("b",1,CarBookingStatus.APPROVED);b.pickupLocationId="p2";b.pickupLocation="Point 2";b.destinationId="p3";b.destination="Point 3";b.pickupAt=now.plusMinutes(15);b.returnAt=a.returnAt;b.version=2L;
    var locations=mock(CarLocationRepository.class);var stops=new ArrayList<CarLocation>();for(int i=1;i<=3;i++){var stop=new CarLocation();stop.id="p"+i;stop.sortOrder=i;stop.name="Point "+i;stops.add(stop);}when(locations.findAll()).thenReturn(stops);service.configureCorridorLocations(locations);
    setupTrip(a,b,resource(7));var operator=user("operator","ops@youngonevn.com",Role.CAR_MANAGER);
    var versions=Map.of(a.id,1L,b.id,2L);
    assertEquals("DRIVER_CONFIRMATION_REQUIRED",assertThrows(AppException.class,()->service.joinTrip(b.id,new JoinTripRequest(a.id,true,b.pickupAt,b.returnAt,List.of(b.id),false,null,true,versions,"passed"),operator)).getCode());
    var saved=service.joinTrip(b.id,new JoinTripRequest(a.id,true,b.pickupAt,b.returnAt,List.of(b.id),false,null,true,versions,"ahead"),operator);
    assertEquals("OVERLAP",saved.runningJoinKind);assertTrue(saved.dispatchDraft);assertEquals(a.tripId,saved.continuationOfTripId);assertNotEquals(a.tripId,saved.tripId);assertNull(saved.startedAt);assertEquals(CarBookingStatus.IN_PROGRESS,a.status);verify(bookings,never()).save(same(a));assertFalse(service.autoStartDue(saved.id));
    // Simulate fleet approval and reaching the booked pickup time. Full approval is exercised in its own tests.
    saved.dispatchDraft=false;saved.dispatchApprovalPending=false;saved.pickupAt=now;
    assertEquals("DRIVER_CONFIRMATION_REQUIRED",assertThrows(AppException.class,()->service.start(saved.id,operator)).getCode());
    service.start(saved.id,operator,true,2L);assertEquals(CarBookingStatus.IN_PROGRESS,saved.status);
    service.finish(a.id,new FinishTripRequest(now,true,"Driver confirmed arrival"),operator);
    assertEquals(CarBookingStatus.IN_PROGRESS,saved.status);assertEquals(CarBookingStatus.COMPLETED,a.status);
  }
  private CarBooking activeRoundTrip(){
    CarBooking a=removableBooking();a.roundTrip=true;a.status=CarBookingStatus.IN_PROGRESS;
    a.pickupLocation="ST";a.destination="HCM";a.startedAt=LocalDateTime.now(clock).minusDays(3);
    a.pickupAt=a.startedAt;a.returnAt=a.startedAt.plusHours(3);a.preferredReturnAt=LocalDateTime.now(clock).minusHours(3);
    when(bookings.findById(a.id)).thenReturn(Optional.of(a));
    when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(a));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    return a;
  }
  private RoundTripFinishRequest bothLegs(){
    LocalDateTime now=LocalDateTime.now(clock);
    return new RoundTripFinishRequest(now.minusDays(3).plusHours(3),now.minusHours(3),now,true,"ok",Map.of("b1",3L));
  }
  @Test void bothLegsHaveSeparateCompletionTimesAndNoPendingReturn(){
    CarBooking a=activeRoundTrip();var req=bothLegs();
    service.finishRoundTrip(a.id,req,user("fleet","fleet@youngonevn.com",Role.CAR_DISPATCHER));
    assertEquals(req.outboundArrivalAt(),a.completedAt);
    verify(bookings).save(argThat((CarBooking r)->a.id.equals(r.parentRequestId)&&r.status==CarBookingStatus.COMPLETED&&
        req.returnDepartureAt().equals(r.startedAt)&&req.completedAt().equals(r.completedAt)&&"HCM".equals(r.pickupLocation)));
    verify(bookings,times(2)).save(any(CarBooking.class));verify(mail,never()).returnAssignmentRequired(any());
  }
  @Test void distinctReturnDaysMustNeverCloseTogether(){
    CarBooking a=activeRoundTrip(),b=a.detachedView();b.id="other";b.preferredReturnAt=a.preferredReturnAt.plusDays(1);
    when(bookings.findByStatusInOrderByCreatedAtDesc(anyList())).thenReturn(List.of(a,b));
    var req=bothLegs();var change=new RoundTripFinishRequest(req.outboundArrivalAt(),req.returnDepartureAt(),null,true,"",Map.of("b1",3L,"other",3L));
    assertThrows(AppException.class,()->service.finishRoundTrip(a.id,change,user("fleet","fleet@youngonevn.com",Role.CAR_MANAGER)));
    verify(bookings,never()).save(any(CarBooking.class));assertEquals(CarBookingStatus.IN_PROGRESS,a.status);
  }
  @Test void fullClosureRequiresDispatchPermissionAndValidTimes(){
    var a=activeRoundTrip();var req=bothLegs();
    assertThrows(AppException.class,()->service.finishRoundTrip(a.id,req,user("r1","r@youngonevn.com",Role.USER)));
    var invalid=new RoundTripFinishRequest(req.returnDepartureAt(),req.outboundArrivalAt(),null,true,"",req.versions());
    assertThrows(AppException.class,()->service.finishRoundTrip(a.id,invalid,user("fleet","fleet@youngonevn.com",Role.CAR_MANAGER)));
    verify(bookings,never()).save(any(CarBooking.class));
  }
  @Test void unassignedReturnUsesActualOutboundCrewDespiteOldSuggestions(){
    var a=activeRoundTrip();var r=a.detachedView();
    r.id="return-b1";r.parentRequestId=a.id;r.status=CarBookingStatus.APPROVED;r.startedAt=null;r.tripId=null;
    r.pickupLocation=a.destination;r.destination=a.pickupLocation;r.vehicleId="old";r.driverId="old";
    r.preferredVehicleId="suggested";r.preferredDriverId="suggested";
    when(bookings.findById(r.id)).thenReturn(Optional.of(r));
    service.finishRoundTrip(a.id,bothLegs(),user("fleet","fleet@youngonevn.com",Role.CAR_DISPATCHER));
    verify(bookings).save(argThat((CarBooking leg)->r.id.equals(leg.id)&&leg.status==CarBookingStatus.COMPLETED&&
        a.vehicleId.equals(leg.vehicleId)&&a.driverId.equals(leg.driverId)));
  }
  @Test void staleReturnConfirmationCannotCloseBothLegs(){
    var a=activeRoundTrip();var r=a.detachedView();var q=bothLegs();
    r.id="return-b1";r.parentRequestId=a.id;r.status=CarBookingStatus.ASSIGNED;r.startedAt=null;
    r.pickupLocation=a.destination;r.destination=a.pickupLocation;r.tripId="return-trip-trip";r.driverId="other";
    r.pickupAt=q.returnDepartureAt();r.version=4L;
    when(bookings.findById(r.id)).thenReturn(Optional.of(r));
    var req=new RoundTripFinishRequest(q.outboundArrivalAt(),q.returnDepartureAt(),q.completedAt(),true,"",q.versions(),
        a.startedAt,null,true,Map.of(r.id,3L));
    assertThrows(AppException.class,()->service.finishRoundTrip(a.id,req,user("fleet","fleet@youngonevn.com",Role.CAR_MANAGER)));
    verify(bookings,never()).save(any(CarBooking.class));
  }
  @Test void fullClosureDoesNotOverwriteReassignedReturn(){
    var a=activeRoundTrip();CarBooking r=a.detachedView();r.id="return-b1";r.parentRequestId=a.id;
    r.status=CarBookingStatus.ASSIGNED;r.startedAt=null;r.tripId="return-trip-trip";r.driverId="other";
    when(bookings.findById(r.id)).thenReturn(Optional.of(r));
    assertThrows(AppException.class,()->service.finishRoundTrip(a.id,bothLegs(),user("fleet","fleet@youngonevn.com",Role.CAR_MANAGER)));
    verify(bookings,never()).save(any(CarBooking.class));
  }
  @Test void dispatcherMayCorrectCompletedLegWithReasonAndVersion(){
    CarBooking m=removableBooking();m.pickupLocation="ST";m.pickupLocationId="p";m.destination="HCM";m.destinationId="d";
    m.status=CarBookingStatus.COMPLETED;m.startedAt=m.pickupAt;m.completedAt=m.returnAt;m.driverConfirmedCompletion=true;
    service.configureTimelines(mock(TripTimelineRepository.class));
    when(bookings.findById(m.id)).thenReturn(Optional.of(m));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    Driver d=new Driver();d.id="new";d.fullName="Test";d.active=true;
    when(drivers.findById("new")).thenReturn(Optional.of(d));
    User fleet=user("dispatcher","dispatcher@youngonevn.com",Role.CAR_DISPATCHER);
    var req=new CarBookingService.ClosedCorrection("v1","new",Map.of(),Map.of(m.id,3L),null,"Driver correction",true);
    assertThrows(AppException.class,()->service.correctCompleted(m.id,req,user("requester","r@youngonevn.com",Role.USER)));
    assertThrows(AppException.class,()->service.correctCompleted(m.id,new CarBookingService.ClosedCorrection("v1","new",Map.of(),Map.of(m.id,3L),null," ",true),fleet));
    assertThrows(AppException.class,()->service.correctCompleted(m.id,new CarBookingService.ClosedCorrection("v1","new",Map.of(),Map.of(m.id,2L),null,"reason",true),fleet));
    verify(bookings,never()).save(any(CarBooking.class));
    CarBooking saved=service.correctCompleted(m.id,req,fleet);
    assertEquals("new",saved.driverId);assertEquals(CarBookingStatus.COMPLETED,saved.status);
    verify(audit).save(argThat((CarAuditEvent e)->e.action.equals("COMPLETED_CORRECTED")&&e.actorId.equals("dispatcher")&&
        e.details.contains("Driver correction")&&e.details.contains("d1")&&e.details.contains("new")&&e.createdAt!=null));
  }

  @Test void dispatchCanDetachOneOfTwoReturnsWithoutChangingOtherPassenger(){
    var a=sharedBooking("return-a",2,CarBookingStatus.APPROVED);
    var b=sharedBooking("return-b",3,CarBookingStatus.APPROVED);
    for(var leg:List.of(a,b)){
      leg.parentRequestId="parent-"+leg.id;
      leg.requesterEmail=leg.id+"@youngonevn.com";
      leg.roundTrip=true;
      leg.version=1L;
      leg.waitingSince=LocalDateTime.now(clock).minusHours(1);
    }
    setupTrip(a,b,resource(6));
    var dispatcher=user("fleet","fleet@youngonevn.com",Role.CAR_DISPATCHER);
    var group=service.assignTrip(new BatchAssignRequest(List.of(a.id,b.id),"v1","d1","",true,a.pickupAt,a.returnAt),dispatcher);
    assertEquals(2,group.size());
    String trip=a.tripId;
    assertNotNull(trip);
    assertEquals(trip,b.tripId);
    var removed=service.returnToAssignment(a.id,new ReturnToAssignmentRequest(java.util.Map.of(a.id,a.version),false),dispatcher);
    assertEquals(List.of(a),removed);
    assertEquals(CarBookingStatus.APPROVED,a.status);
    assertNull(a.tripId);
    assertNull(a.vehicleId);
    assertNull(a.driverId);
    assertEquals("parent-return-a",a.parentRequestId);
    assertEquals("parent-return-b",b.parentRequestId);
    assertEquals(CarBookingStatus.ASSIGNED,b.status);
    assertEquals(trip,b.tripId);
    assertEquals("v1",b.vehicleId);
    assertEquals("d1",b.driverId);
    assertEquals(3,b.passengers);
  }

  @Test void completedDriverAndTimeEditValidatesBeforeSavingEither(){
    var m=removableBooking();
    m.pickupLocation="ST";m.pickupLocationId="p";m.destination="HCM";m.destinationId="d";
    m.status=CarBookingStatus.COMPLETED;m.startedAt=LocalDateTime.now(clock).minusHours(3);
    m.completedAt=m.startedAt.plusHours(1);m.driverConfirmedCompletion=true;
    var times=mock(TripTimelineRepository.class);
    service.configureTimelines(times);
    when(bookings.findById(m.id)).thenReturn(Optional.of(m));
    when(bookings.save(any(CarBooking.class))).thenAnswer(inv->inv.getArgument(0));
    Driver driver=new Driver();driver.id="new";driver.fullName="New Driver";driver.active=true;
    when(drivers.findById("new")).thenReturn(Optional.of(driver));
    User fleet=user("dispatcher","dispatcher@youngonevn.com",Role.CAR_DISPATCHER);
    var details=service.closedDetails(m.id,fleet);
    var first=details.moments().get(0);
    var bad=new TripTimelinePolicy.Moment("id:d",m.startedAt.minusMinutes(5),null);
    var invalid=new CarBookingService.ClosedCorrection("v1","new",Map.of(),details.versions(),null,"Correction",true,List.of(first,bad));
    assertThrows(AppException.class,()->service.correctCompleted(m.id,invalid,fleet));
    verify(bookings,never()).save(any(CarBooking.class));
    verify(times,never()).save(any(TripTimeline.class));
    var last=new TripTimelinePolicy.Moment("id:d",m.completedAt.plusMinutes(5),null);
    var change=new CarBookingService.ClosedCorrection("v1","new",Map.of(),details.versions(),null,"Correction",true,List.of(first,last));
    var saved=service.correctCompleted(m.id,change,fleet);
    assertEquals("new",saved.driverId);
    assertEquals(m.pickupAt,saved.pickupAt);
    assertEquals(m.returnAt,saved.returnAt);
    verify(times).save(argThat((TripTimeline t)->t.moments.equals(List.of(first,last))));
    verify(audit).save(argThat((CarAuditEvent e)->"COMPLETED_CORRECTED".equals(e.action)
        &&e.details.contains("Correction")&&e.details.contains(last.arrivalAt().toString())));
  }
  @Test void progressRestrictsAccessAndValidatesDates(){
    var day=LocalDate.of(2026,11,22);
    assertThrows(AppException.class,()->service.progress(day,day,user("a","a@example.com",Role.USER)));
    assertThrows(AppException.class,()->service.progress(day.plusDays(1),day,user("a","a@example.com",Role.CAR_MANAGER)));
    verifyNoInteractions(bookings);
  }
  @Test void progressGroupsSharedOvernightTripsAndHidesDrafts(){
    var date=LocalDate.of(2026,11,22);
    var a=removableBooking();a.pickupAt=date.minusDays(1).atTime(23,0);a.returnAt=date.atTime(1,0);
    a.status=CarBookingStatus.IN_PROGRESS;
    a.tripRoute=List.of(new TripRoutePolicy.Stop("s","S"),new TripRoutePolicy.Stop("c","C"),new TripRoutePolicy.Stop("v","V"));
    a.plannedStops=List.of(new PlannedStopPolicy.Moment("id:s",null,a.pickupAt),
      new PlannedStopPolicy.Moment("id:c",date.atStartOfDay(),date.atTime(0,10)),
      new PlannedStopPolicy.Moment("id:v",a.returnAt,null));
    var b=removableBooking();b.id="b2";b.tripRoute=a.tripRoute;b.pickupAt=a.pickupAt;b.returnAt=a.returnAt;
    var draft=removableBooking();draft.id="b3";draft.tripId="draft";draft.dispatchDraft=true;
    when(bookings.findByStatusInAndPickupAtLessThanAndReturnAtGreaterThanOrderByPickupAtAscIdAsc(anyList(),eq(date.plusDays(1).atStartOfDay()),eq(date.atStartOfDay()))).thenReturn(List.of(a,b,draft));
    when(bookings.findProgressMembers(Set.of("trip"))).thenReturn(List.of(a,b,draft));
    var data=service.progress(date,date,user("d","d@example.com",Role.CAR_DISPATCHER));
    assertEquals(1,data.trips().size());
    var t=data.trips().get(0);
    assertEquals("IN_PROGRESS",t.status());
    assertEquals(3,t.stops().size());
    assertEquals(date.atTime(0,10),t.stops().get(1).departureAt());
    assertEquals(a.pickupAt,t.start());
  }
}
