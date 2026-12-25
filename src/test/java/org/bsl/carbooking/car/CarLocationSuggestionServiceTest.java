package org.bsl.carbooking.car;

import java.time.Clock;
import java.util.*;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CarLocationSuggestionServiceTest {
    private final CarLocationSuggestionRepository repo=mock(CarLocationSuggestionRepository.class);
    private final CarLocationService directory=mock(CarLocationService.class);
    private final CarBookingWriteGate gate=mock(CarBookingWriteGate.class);
    private final NotificationService notifications=mock(NotificationService.class);
    private final CarLocationSuggestionService service=new CarLocationSuggestionService(repo,directory,gate,notifications,Clock.systemUTC());
    private User user(Role role){var u=new User();u.setId(role.name());u.setFullName(role.name());u.setEmail("test@example.com");u.setRole(role);return u;}
    private CarLocationSuggestion pending(){var item=new CarLocationSuggestion();item.id="suggestion";item.version=0L;item.requesterId="USER";item.kind="DESTINATION";item.note="Unverified address";return item;}
    @BeforeEach void setup(){when(gate.execute(any())).thenAnswer(i->((java.util.function.Supplier<?>)i.getArgument(0)).get());when(repo.save(any(CarLocationSuggestion.class))).thenAnswer(i->{var item=(CarLocationSuggestion)i.getArgument(0);item.id="suggestion";return item;});}
    @Test void submitsUnverifiedNoteAndNotifiesOnlyAdmins(){var item=service.submit("PICKUP","  New   address  ",user(Role.USER));assertEquals("New address",item.note);assertEquals("PENDING",item.status);assertNull(item.locationId);verifyNoInteractions(directory);verify(notifications).notifyAdminsExcept(isNull(),eq(NotificationType.CAR_LOCATION_REQUESTED),anyString(),anyString(),eq("CAR_LOCATION_SUGGESTION"),eq("suggestion"),eq("/car-locations"));}
    @Test void repeatedPendingNoteIsIdempotent(){var item=pending();when(repo.findByRequesterIdAndStatus("USER","PENDING")).thenReturn(List.of(item));assertSame(item,service.submit("DESTINATION","unverified address",user(Role.USER)));verify(repo,never()).save(any());verifyNoInteractions(notifications,directory);}
    @Test void validatesAndProtectsAdminQueue(){assertThrows(AppException.class,()->service.submit("DESTINATION"," ",user(Role.USER)));assertThrows(AppException.class,()->service.submit("INVALID","Address",user(Role.USER)));assertThrows(AppException.class,()->service.submit("PICKUP","Address",user(Role.VIEWER)));assertThrows(AppException.class,()->service.pending(user(Role.CAR_MANAGER)));assertThrows(AppException.class,()->service.resolve("suggestion",0L,"APPROVED","a",null,user(Role.CAR_DISPATCHER)));verifyNoInteractions(repo,notifications,directory);}
    @Test void approvalRequiresTrustedDirectoryAndNotifiesRequester(){var item=pending();when(repo.findById("suggestion")).thenReturn(Optional.of(item));assertThrows(AppException.class,()->service.resolve("suggestion",0L,"APPROVED",null,null,user(Role.ADMIN)));var location=new CarLocation();location.id="verified";location.name="Verified office";location.address="Confirmed address";when(directory.resolve("verified",false)).thenReturn(location);var saved=service.resolve("suggestion",0L,"APPROVED","verified",null,user(Role.ADMIN));assertEquals("APPROVED",saved.status);assertEquals("verified",saved.locationId);assertEquals("Unverified address",saved.note);verify(notifications).notifyUser(eq("USER"),eq(NotificationType.CAR_LOCATION_RESOLVED),anyString(),anyString(),eq("CAR_LOCATION_SUGGESTION"),eq("suggestion"),eq("/new-car-request"));assertThrows(AppException.class,()->service.resolve("suggestion",0L,"REJECTED",null,"duplicate",user(Role.ADMIN)));}
    @Test void rejectionRequiresReasonAndNeverCreatesLocation(){var item=pending();when(repo.findById("suggestion")).thenReturn(Optional.of(item));assertThrows(AppException.class,()->service.resolve("suggestion",0L,"REJECTED",null,"",user(Role.ADMIN)));assertThrows(AppException.class,()->service.resolve("suggestion",4L,"REJECTED",null,"invalid",user(Role.ADMIN)));var saved=service.resolve("suggestion",0L,"REJECTED",null,"Address cannot be verified",user(Role.ADMIN));assertEquals("REJECTED",saved.status);assertNull(saved.locationId);verifyNoInteractions(directory);verify(notifications).notifyUser(eq("USER"),eq(NotificationType.CAR_LOCATION_RESOLVED),anyString(),anyString(),eq("CAR_LOCATION_SUGGESTION"),eq("suggestion"),eq("/new-car-request"));}
}
