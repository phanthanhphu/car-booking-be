package org.bsl.carbooking.mail;

import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.mail.MailDtos.OutboxResponse;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class MailOutboxService {
    private static final Logger log=LoggerFactory.getLogger(MailOutboxService.class);
    private final MailConfigService config;
    private final MailTemplateEditorService templateEditor;
    private final MailOutboxRepository outbox;
    private final MeetingRoomRepository rooms;
    private final UserRepository users;
    private final Clock clock;
    private final String appUrl;

    // Compatibility constructor for existing unit tests that directly create this service.
    public MailOutboxService(MailConfigService config,MailOutboxRepository outbox,MeetingRoomRepository rooms,
                             UserRepository users,Clock clock,String appUrl){
        this(config,outbox,rooms,users,clock,appUrl,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public MailOutboxService(MailConfigService config,MailOutboxRepository outbox,MeetingRoomRepository rooms,
                             UserRepository users,Clock clock,
                             @Value("${app.mail.base-url:}") String appUrl,MailTemplateEditorService templateEditor){
        this.config=config;this.outbox=outbox;this.rooms=rooms;this.users=users;this.clock=clock;this.templateEditor=templateEditor;
        // Only explicitly configured HTTP(S) destinations are included in emails.
        this.appUrl=appUrl!=null && appUrl.matches("(?i)^https?://[^\\s<>]+$")?appUrl.replaceAll("/+$",""):"";
    }
    public void bookingCreated(Booking b){
        safely(()->{
            MeetingRoom room=getRoom(b);
            Optional<MailSenderIdentity> from=config.senderForRoom(room);
            if(from.isEmpty()) {log.warn("No enabled sender configured for room {}",room.getId());return;}
            User requester=users.findById(b.getCreatedById()).orElse(null);
            // Send two independent messages: User gets a safe confirmation, Admin gets approval actions.
            // Equal addresses intentionally get both role-specific versions, not a shared CC.
            String owner=b.getCreatedByEmail()!=null && !b.getCreatedByEmail().isBlank() ?
                    b.getCreatedByEmail() : (requester!=null?requester.getEmail():null);
            String userUrl=link("/my-bookings",b.getId()),adminUrl=link("/approvals",b.getId());
            enqueue("booking:"+b.getId()+":pending:user",b.getId(),"PENDING",from.get(),owner,
                    personalized("CREATED","USER",BookingMailTemplates.pendingConfirmation(b,room,requester,userUrl),
                            b,room,requester,null,userUrl));
            notifyAdmins(b,room,from.get(),"CREATED",
                    personalized("CREATED","ADMIN",BookingMailTemplates.created(b,room,requester,adminUrl),
                            b,room,requester,null,adminUrl));

        });
    }
    private BookingMailTemplates.Content personalized(String event,String audience,BookingMailTemplates.Content original,
            Booking b,MeetingRoom room,User requester,User actor,String originalLink){
        if(templateEditor==null)return original;
        return templateEditor.apply(event,audience,original,b,room,requester,actor,originalLink,
                config.bookingWebsiteUrl(appUrl));
    }
    private static void addRecipient(Map<String,String> recipients,String email){
        if(email==null)return;
        String normalized=email.trim().toLowerCase(Locale.ROOT);
        if(normalized.matches("(?i)^[^\\s@<>]+@[^\\s@<>]+\\.[^\\s@<>]+$"))
            recipients.putIfAbsent(normalized,email.trim());
    }
    private void notifyAdmins(Booking b,MeetingRoom room,MailSenderIdentity sender,String event,
                              BookingMailTemplates.Content template){
        if(!config.adminNotificationEnabled(event))return;
        Map<String,String> recipients=new LinkedHashMap<>();
        for(String email:config.bookingRecipients())addRecipient(recipients,email);
        // Room-specific assignees are intentionally included, because they're explicitly assigned as managers.
        for(String userId:new LinkedHashSet<>(room.getAssignedMailManagerIds())){
            users.findById(userId).filter(u->u.isEnabled() && u.getRole()!=null && u.getRole().canManageBookings())
                    .ifPresent(u->addRecipient(recipients,u.getEmail()));
        }
        for(String email:recipients.values()){
            enqueue("booking:"+b.getId()+":"+event.toLowerCase(Locale.ROOT)+":admin:"+email.toLowerCase(Locale.ROOT),
                    b.getId(),event,sender,email,template);
        }
    }
    public void bookingApproved(Booking b,User admin){
        queueUserOutcome(b,admin,"APPROVED");
    }
    public void bookingRejected(Booking b,User admin){
        queueUserOutcome(b,admin,"REJECTED");
    }
    private void queueUserOutcome(Booking b,User admin,String type){
        safely(()->{
            MeetingRoom room=getRoom(b);
            Optional<MailSenderIdentity> from=config.senderForRoom(room);
            if(from.isEmpty()){log.warn("No enabled sender configured for room {}",room.getId());return;}
            User requester=users.findById(b.getCreatedById()).orElse(null);
            // Keep the same original recipient for REQUEST and CANCEL even if
            // the user's directory email changes later.
            String email=b.getCreatedByEmail()!=null && !b.getCreatedByEmail().isBlank() ?
                    b.getCreatedByEmail() : (requester!=null?requester.getEmail():null);
            BookingMailTemplates.Content template="APPROVED".equals(type)?
                    BookingMailTemplates.approved(b,room,requester,admin,link("/my-bookings",b.getId())):
                    BookingMailTemplates.rejected(b,room,requester,admin,link("/my-bookings",b.getId()));
            String calendar = "APPROVED".equals(type) && email != null ?
                    OutlookCalendarInvite.build(b,room,from.get().getEmail(),email,false,clock,link("/my-bookings",b.getId())) : null;
            template=personalized(type,"USER",template,b,room,requester,admin,link("/my-bookings",b.getId()));
            enqueue("booking:"+b.getId()+":"+type.toLowerCase(Locale.ROOT)+":user",b.getId(),type,from.get(),email,template,
                    calendar==null?null:"REQUEST",calendar);
            BookingMailTemplates.Content adminTemplate="APPROVED".equals(type)?
                    BookingMailTemplates.adminApproved(b,room,requester,admin,link("/approvals",b.getId())):
                    BookingMailTemplates.adminRejected(b,room,requester,admin,link("/approvals",b.getId()));
            notifyAdmins(b,room,from.get(),type,personalized(type,"ADMIN",adminTemplate,b,room,requester,admin,
                    link("/approvals",b.getId())));
        });
    }
    public void bookingCancelled(Booking b,User actor){
        safely(()->{
            MeetingRoom room=getRoom(b);
            Optional<MailSenderIdentity> sender=config.senderForRoom(room);
            if(sender.isEmpty()){log.warn("No enabled sender for cancelled booking {}",b.getId());return;}
            User requester=users.findById(b.getCreatedById()).orElse(null);
            String ownerEmail=b.getCreatedByEmail()!=null && !b.getCreatedByEmail().isBlank() ?
                    b.getCreatedByEmail() : (requester!=null?requester.getEmail():null);
            BookingMailTemplates.Content ownerTemplate=BookingMailTemplates.cancelled(b,room,requester,actor,
                    link("/my-bookings",b.getId()));
            boolean hadInvitation=b.getApprovedAt()!=null;
            String calendar=hadInvitation && ownerEmail!=null ? OutlookCalendarInvite.build(b,room,
                    sender.get().getEmail(),ownerEmail,true,clock,link("/my-bookings",b.getId())) : null;
            ownerTemplate=personalized("CANCELLED","USER",ownerTemplate,b,room,requester,actor,
                    link("/my-bookings",b.getId()));
            enqueue("booking:"+b.getId()+":cancelled:user",b.getId(),"CANCELLED",sender.get(),ownerEmail,
                    ownerTemplate,calendar==null?null:"CANCEL",calendar);
            // Admin notification contains a management-oriented message, never Outlook REQUEST/CANCEL.
            notifyAdmins(b,room,sender.get(),"CANCELLED",
                    personalized("CANCELLED","ADMIN",BookingMailTemplates.adminCancelled(b,room,requester,actor,
                            link("/approvals",b.getId())),b,room,requester,actor,link("/approvals",b.getId())));
        });
    }
    /** System expiry is distinct from a manual cancellation: no Outlook CANCEL ICS
     * is needed for a request that has never been approved. */
    public void bookingExpired(Booking b){
        safely(()->{
            MeetingRoom room=getRoom(b);
            Optional<MailSenderIdentity> sender=config.senderForRoom(room);
            if(sender.isEmpty()){log.warn("No enabled sender for expired booking {}",b.getId());return;}
            User requester=users.findById(b.getCreatedById()).orElse(null);
            String email=b.getCreatedByEmail()!=null && !b.getCreatedByEmail().isBlank() ?
                    b.getCreatedByEmail() : (requester!=null?requester.getEmail():null);
            String userUrl=link("/my-bookings",b.getId()),adminUrl=link("/approvals",b.getId());
            enqueue("booking:"+b.getId()+":expired:user",b.getId(),"CANCELLED",sender.get(),email,
                    personalized("CANCELLED","USER",BookingMailTemplates.autoExpired(b,room,requester,userUrl),
                            b,room,requester,null,userUrl));
            // Expiry is a mandatory administrative notice, independent of the
            // manual-cancellation notification toggle.
            Map<String,String> recipients=new LinkedHashMap<>();
            for(String recipient:config.bookingRecipients())addRecipient(recipients,recipient);
            for(String userId:new LinkedHashSet<>(room.getAssignedMailManagerIds())){
                users.findById(userId).filter(u->u.isEnabled() && u.getRole()!=null && u.getRole().canManageBookings())
                        .ifPresent(u->addRecipient(recipients,u.getEmail()));
            }
            for(User admin:users.findByRoleAndEnabledTrue(Role.ADMIN)) addRecipient(recipients,admin.getEmail());
            BookingMailTemplates.Content template=personalized("CANCELLED","ADMIN",
                    BookingMailTemplates.adminAutoExpired(b,room,requester,adminUrl),
                    b,room,requester,null,adminUrl);
            for(String recipient:recipients.values()){
                enqueue("booking:"+b.getId()+":expired:admin:"+recipient.toLowerCase(Locale.ROOT),
                        b.getId(),"CANCELLED",sender.get(),recipient,template);
            }
        });
    }

    private void safely(Runnable action){
        if(!config.isMailEnabled())return;
        try{action.run();}catch(RuntimeException e){
            // An outage of the mail subsystem must not undo successful booking changes.
            log.error("Unable to queue booking mail: {}",e.toString(),e);
        }
    }
    public void queueTest(String senderId,User admin){queueTest(senderId,admin,null);}
    public void queueTest(String senderId,User admin,String recipientOverride){
        if(!config.isMailEnabled())throw AppException.badRequest("MAIL_DISABLED","Enable mail in Email Sender Management first.");
        String target=recipientOverride==null || recipientOverride.isBlank()?admin.getEmail():recipientOverride.trim();
        if(target==null || !target.matches("(?i)^[^\\s@<>]+@[^\\s@<>]+\\.[^\\s@<>]+$") || target.length()>254)
            throw AppException.badRequest("INVALID_TEST_RECIPIENT","Please supply a valid test recipient email.");
        MailSenderIdentity from=config.requireEnabledSender(senderId);
        var test=org.bsl.carbooking.car.CarMailTemplateRenderer.test(admin.getFullName());
        enqueue("test:"+UUID.randomUUID(),null,"TEST",from,target,new BookingMailTemplates.Content(test.subject(),test.html()));
    }
    private void enqueue(String key,String bookingId,String type,MailSenderIdentity from,String email,BookingMailTemplates.Content template){
        enqueue(key,bookingId,type,from,email,template,null,null);
    }
    private void enqueue(String key,String bookingId,String type,MailSenderIdentity from,String email,
                         BookingMailTemplates.Content template,String calendarMethod,String calendarBody){
        if(email==null || !email.trim().matches("(?i)^[^\\s@<>]+@[^\\s@<>]+\\.[^\\s@<>]+$")){
            log.warn("Skipping {} mail; invalid recipient for booking {}",type,bookingId);return;
        }
        MailOutboxMessage m=new MailOutboxMessage();
        m.setEventKey(key);m.setBookingId(bookingId);m.setEventType(type);
        m.setSenderId(from.getId());m.setFromEmail(from.getEmail());m.setFromName(from.getDisplayName());m.setRecipientEmail(email.trim());
        m.setSubject(template.subject());m.setHtmlBody(template.html());
        m.setCalendarMethod(calendarMethod);m.setCalendarBody(calendarBody);
        m.setNextAttemptAt(LocalDateTime.now(clock));
        try{outbox.save(m);}catch(DuplicateKeyException ignored){/* idempotent event */}
    }
    private MeetingRoom getRoom(Booking b){return rooms.findById(b.getRoomId()).orElseThrow(()->AppException.notFound("Room not found."));}
    private String link(String path,String id){
        String base=config.bookingWebsiteUrl(appUrl);
        if(base==null || base.isBlank()) return null;
        base=base.replaceAll("/+$", "");
        return base+path+"?booking="+java.net.URLEncoder.encode(id,java.nio.charset.StandardCharsets.UTF_8);
    }
    public List<OutboxResponse> history(){return outbox.findTop100ByOrderByCreatedAtDesc().stream().map(this::toResponse).toList();}
    private OutboxResponse toResponse(MailOutboxMessage m){return new OutboxResponse(m.getId(),m.getBookingId(),m.getEventType(),m.getFromEmail(),m.getRecipientEmail(),m.getSubject(),m.getStatus(),m.getAttempts(),m.getLastError(),m.getCreatedAt(),m.getSentAt());}
    public void retry(String id){
        MailOutboxMessage mail=outbox.findById(id).orElseThrow(()->AppException.notFound("Email delivery log not found."));
        if(!"FAILED".equals(mail.getStatus()))throw AppException.badRequest("MAIL_NOT_FAILED","Only permanently failed messages may be retried.");
        mail.setStatus("QUEUED");mail.setAttempts(0);mail.setLastError(null);
        mail.setLockedUntil(null);mail.setNextAttemptAt(LocalDateTime.now(clock));
        outbox.save(mail);
    }
}
