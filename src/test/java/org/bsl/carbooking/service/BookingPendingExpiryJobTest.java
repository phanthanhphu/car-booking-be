package org.bsl.carbooking.service;

import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.mail.MailOutboxService;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BookingPendingExpiryJobTest {
    private final BookingRepository bookings=mock(BookingRepository.class);
    private final BookingHistoryRepository history=mock(BookingHistoryRepository.class);
    private final MeetingRoomRepository rooms=mock(MeetingRoomRepository.class);
    private final MongoTemplate mongo=mock(MongoTemplate.class);
    private final NotificationService notifications=mock(NotificationService.class);
    private final MailOutboxService mail=mock(MailOutboxService.class);
    private final AppSocketPublisher socket=mock(AppSocketPublisher.class);
    private final Clock clock=Clock.fixed(Instant.parse("2026-11-14T17:00:00Z"),ZoneId.of("Asia/Ho_Chi_Minh"));
    private final BookingPendingExpiryJob job=new BookingPendingExpiryJob(
            bookings,history,rooms,mongo,clock,notifications,mail,socket);

    @Test void cancelsOnlyPreviousDayPendingBookingAndQueuesEmailOnce(){
        Booking pending=new Booking();pending.setId("p-1");pending.setStatus(BookingStatus.PENDING);
        pending.setCreatedById("owner");pending.setRoomId("r-1");pending.setTitle("Yesterday meeting");
        pending.setStartAt(LocalDateTime.of(2026,11,14,14,0));
        when(bookings.findByStatusAndStartAtBefore(eq(BookingStatus.PENDING),any()))
                .thenReturn(List.of(pending));
        Booking changed=new Booking();changed.setId("p-1");changed.setStatus(BookingStatus.CANCELLED);
        changed.setCreatedById("owner");changed.setRoomId("r-1");changed.setTitle("Yesterday meeting");
        when(mongo.findAndModify(any(Query.class),any(Update.class),any(FindAndModifyOptions.class),eq(Booking.class)))
                .thenReturn(changed).thenReturn(null);
        job.cancelExpiredPending();
        job.cancelExpiredPending();
        verify(bookings,times(2)).findByStatusAndStartAtBefore(
                BookingStatus.PENDING,LocalDateTime.of(2026,11,15,0,0));
        verify(mail,times(1)).bookingExpired(changed);
        verify(socket,times(1)).publish("BOOKING_CHANGED");
        verify(notifications,times(1)).notifyBookingManagersExcept(isNull(),eq(NotificationType.BOOKING_CANCELLED),
                anyString(),anyString(),eq("BOOKING"),eq("p-1"),eq("/approvals"));
    }


    @Test void cutoffIsMidnightOfNextDayAndDoesNotExpireCurrentDate(){
        // Nov 15 00:00 in the configured meeting-room time zone.
        when(bookings.findByStatusAndStartAtBefore(eq(BookingStatus.PENDING),any())).thenReturn(List.of());
        job.cancelExpiredPending();
        verify(bookings).findByStatusAndStartAtBefore(
                BookingStatus.PENDING,LocalDateTime.of(2026,11,15,0,0));
        verify(mongo,never()).findAndModify(any(Query.class),any(Update.class),any(FindAndModifyOptions.class),eq(Booking.class));
    }

    @Test void noExpiredPendingMeansNoSideEffects(){
        job.cancelExpiredPending();
        verify(mongo,never()).findAndModify(any(Query.class),any(Update.class),any(FindAndModifyOptions.class),eq(Booking.class));
        verifyNoInteractions(mail,socket);
    }
}
