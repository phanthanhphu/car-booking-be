package org.bsl.carbooking.service;
import org.springframework.context.annotation.Profile;

import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.mail.MailOutboxService;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

/** A PENDING request expires only AFTER the booking calendar date has passed. */
@Profile("legacy-room")
@Component
public class BookingPendingExpiryJob {
    private static final Logger log=LoggerFactory.getLogger(BookingPendingExpiryJob.class);
    public static final String EXPIRED_REASON="Automatically cancelled because the meeting date passed without approval.";
    private final BookingRepository bookings;
    private final BookingHistoryRepository history;
    private final MeetingRoomRepository rooms;
    private final MongoTemplate mongo;
    private final Clock clock;
    private final NotificationService notifications;
    private final MailOutboxService mailOutbox;
    private final AppSocketPublisher socket;

    public BookingPendingExpiryJob(BookingRepository bookings,BookingHistoryRepository history,
            MeetingRoomRepository rooms,MongoTemplate mongo,Clock clock,
            NotificationService notifications,MailOutboxService mailOutbox,AppSocketPublisher socket){
        this.bookings=bookings;this.history=history;this.rooms=rooms;this.mongo=mongo;
        this.clock=clock;this.notifications=notifications;this.mailOutbox=mailOutbox;this.socket=socket;
    }

    // Also runs on application startup and catches up bookings missed during downtime.
    @Scheduled(fixedDelay=60000)
    public void cancelExpiredPending(){
        LocalDateTime now=LocalDateTime.now(clock);
        LocalDateTime todayStart=now.toLocalDate().atStartOfDay();
        boolean changed=false;
        for(Booking item:bookings.findByStatusAndStartAtBefore(BookingStatus.PENDING,todayStart)){
            // Atomic conditional transition across multiple running servers. A booking
            // changed by an approver/edit in the meantime is NOT cancelled here.
            Query query=new Query(Criteria.where("_id").is(item.getId())
                    .and("status").is(BookingStatus.PENDING)
                    .and("startAt").lt(todayStart));
            Update update=new Update().set("status",BookingStatus.CANCELLED)
                    .set("cancelledAt",now).set("adminNote",EXPIRED_REASON)
                    .set("updatedAt",now);
            Booking cancelled;
            try {
                cancelled=mongo.findAndModify(query,update,FindAndModifyOptions.options().returnNew(true),Booking.class);
            } catch(RuntimeException e){
                log.error("Unable to expire pending booking {}",item.getId(),e);
                continue;
            }
            if(cancelled==null)continue;
            changed=true;
            // Mail outbox has unique event keys, so retries cannot send duplicates.
            try {
                BookingHistory entry=new BookingHistory();
                entry.setBookingId(cancelled.getId());entry.setAction(BookingAction.STATUS_CHANGED);
                entry.setNote(EXPIRED_REASON); // null actorId = SYSTEM
                history.save(entry);
                String roomName=rooms.findById(cancelled.getRoomId())
                        .map(MeetingRoom::getName).orElse("meeting room");
                notifications.notifyUser(cancelled.getCreatedById(),NotificationType.BOOKING_CANCELLED,
                        "Booking request expired", "Your pending request "+cancelled.getTitle()+
                        " at "+roomName+" was automatically cancelled after its date passed.",
                        "BOOKING",cancelled.getId(),"/my-bookings");
                notifications.notifyBookingManagersExcept(null,NotificationType.BOOKING_CANCELLED,
                        "Unapproved booking automatically cancelled",
                        "Pending request "+cancelled.getTitle()+" at "+roomName+
                        " was cancelled because its meeting date passed.",
                        "BOOKING",cancelled.getId(),"/approvals");
            } catch(RuntimeException e){
                log.error("Unable to record expiry notifications for booking {}",cancelled.getId(),e);
            }
            // Independent from in-app notification failures.
            mailOutbox.bookingExpired(cancelled);
        }
        if(changed)socket.publish("BOOKING_CHANGED");
    }
}
