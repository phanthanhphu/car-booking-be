package org.bsl.carbooking.service;

import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.config.BookingRulesProperties;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.mail.MailOutboxService;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.time.*;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The approval deadline is the meeting DATE for ADMIN, not the meeting start time. */
class BookingSameDayApprovalTest {
    private final BookingRepository bookings=mock(BookingRepository.class);
    private final MeetingRoomRepository rooms=mock(MeetingRoomRepository.class);
    private final UserRepository users=mock(UserRepository.class);
    private final BookingHistoryRepository history=mock(BookingHistoryRepository.class);
    private final BookingRulesProperties rules=mock(BookingRulesProperties.class);
    private final ResponseMapper mapper=mock(ResponseMapper.class);
    private final MongoRoomApprovalLockService locks=mock(MongoRoomApprovalLockService.class);
    private final AppSocketPublisher socket=mock(AppSocketPublisher.class);
    private final NotificationService notifications=mock(NotificationService.class);
    private final MongoTemplate mongo=mock(MongoTemplate.class);
    private final MailOutboxService mail=mock(MailOutboxService.class);

    private BookingService serviceAt(String localDateTime){
        Clock clock=Clock.fixed(LocalDateTime.parse(localDateTime).atZone(ZoneId.of("Asia/Ho_Chi_Minh")).toInstant(),
                ZoneId.of("Asia/Ho_Chi_Minh"));
        return new BookingService(bookings,rooms,users,history,rules,clock,mapper,locks,socket,notifications,mongo,mail);
    }
    private User actor(Role role){
        User actor=new User();actor.setId("approver");actor.setFullName("Approver");actor.setRole(role);
        return actor;
    }
    private Booking pending(LocalDateTime start,LocalDateTime end){
        Booking b=new Booking();b.setId("booking-1");b.setCreatedById("owner");
        b.setRoomId("room-1");b.setTitle("Daily meeting");b.setAttendeeCount(2);
        b.setStartAt(start);b.setEndAt(end);b.setStatus(BookingStatus.PENDING);
        when(bookings.findById("booking-1")).thenReturn(Optional.of(b));
        return b;
    }
    @BeforeEach void prepare(){
        MeetingRoom r=new MeetingRoom();r.setId("room-1");r.setName("Room 1");r.setCapacity(12);
        when(rooms.findById("room-1")).thenReturn(Optional.of(r));
        when(locks.tryAcquire(anyString(),any())).thenReturn("lock-token");
        when(rules.getBusinessStart()).thenReturn(LocalTime.of(7,0));
        when(rules.getBusinessEnd()).thenReturn(LocalTime.of(18,0));
        when(rules.getMinDurationMinutes()).thenReturn(15L);
        when(rules.getMaxDurationMinutes()).thenReturn(660L);
        when(rules.getMaxAdvanceDays()).thenReturn(90L);
        when(bookings.save(any(Booking.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test void adminCanApproveMeetingAlreadyStartedToday(){
        Booking b=pending(LocalDateTime.of(2026,11,16,9,0),LocalDateTime.of(2026,11,16,11,0));
        assertDoesNotThrow(() -> serviceAt("2026-11-16T10:30:00").approve(b.getId(),actor(Role.ADMIN)));
        assertEquals(BookingStatus.APPROVED,b.getStatus());
        verify(mail).bookingApproved(eq(b),any(User.class));
    }
    @Test void adminCanApproveEvenAfterMeetingEndedAsLongAsItIsSameDate(){
        Booking b=pending(LocalDateTime.of(2026,11,16,9,0),LocalDateTime.of(2026,11,16,10,0));
        assertDoesNotThrow(() -> serviceAt("2026-11-16T23:59:59").approve(b.getId(),actor(Role.ADMIN)));
        assertEquals(BookingStatus.APPROVED,b.getStatus());
    }
    @Test void adminCannotApproveFromMidnightOfNextDayEvenBeforeExpiryJobRuns(){
        Booking b=pending(LocalDateTime.of(2026,11,16,9,0),LocalDateTime.of(2026,11,16,10,0));
        AppException error=assertThrows(AppException.class,
                () -> serviceAt("2026-11-17T00:00:00").approve(b.getId(),actor(Role.ADMIN)));
        assertEquals("BOOKING_PAST",error.getCode());
        assertEquals(BookingStatus.PENDING,b.getStatus());
        verify(bookings,never()).save(any(Booking.class));
        verify(mail,never()).bookingApproved(any(Booking.class),any(User.class));
    }
    @Test void roomManagerStillCannotApproveAfterStartTime(){
        Booking b=pending(LocalDateTime.of(2026,11,16,9,0),LocalDateTime.of(2026,11,16,10,0));
        AppException error=assertThrows(AppException.class,
                () -> serviceAt("2026-11-16T09:30:00").approve(b.getId(),actor(Role.ROOM_MANAGER)));
        assertEquals("BOOKING_PAST",error.getCode());
        assertEquals(BookingStatus.PENDING,b.getStatus());
    }
    @Test void managerCanStillApproveBeforeStartTime(){
        Booking b=pending(LocalDateTime.of(2026,11,16,13,0),LocalDateTime.of(2026,11,16,14,0));
        assertDoesNotThrow(() -> serviceAt("2026-11-16T09:30:00").approve(b.getId(),actor(Role.ROOM_MANAGER)));
        assertEquals(BookingStatus.APPROVED,b.getStatus());
    }
    @Test void sameDayApprovalStillRejectsConflictingApprovedRoom(){
        Booking b=pending(LocalDateTime.of(2026,11,16,9,0),LocalDateTime.of(2026,11,16,10,0));
        when(bookings.countByRoomIdAndStatusAndStartAtLessThanAndEndAtGreaterThanAndIdNot(
                eq("room-1"),eq(BookingStatus.APPROVED),any(),any(),eq("booking-1"))).thenReturn(1L);
        AppException error=assertThrows(AppException.class,
                () -> serviceAt("2026-11-16T17:00:00").approve(b.getId(),actor(Role.ADMIN)));
        assertEquals("ROOM_TIME_CONFLICT",error.getCode());
        assertEquals(BookingStatus.PENDING,b.getStatus());
    }
}
