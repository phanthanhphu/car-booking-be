package org.bsl.carbooking.car;
import org.bsl.carbooking.mail.MailConfigService;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.repository.MailOutboxRepository;
import org.bsl.carbooking.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.time.LocalDateTime;
import java.time.Clock;
import java.util.*;

@Service
public class CarMailService {
  private static final Logger log=LoggerFactory.getLogger(CarMailService.class);
  private final MailConfigService config;
  private final MailOutboxRepository outbox;
  private final UserRepository users;
  private final String url;
  private final Clock clock;
  private final CarMailTemplateService templates;
  public CarMailService(MailConfigService c,MailOutboxRepository o,UserRepository u,Clock clock,CarMailTemplateService templates,
            @Value("${app.mail.base-url:}") String url){this.config=c;this.outbox=o;this.users=u;this.url=url;this.clock=clock;this.templates=templates;}
  private RecurringScheduleRepository schedules;
  @org.springframework.beans.factory.annotation.Autowired
  void configureSchedules(RecurringScheduleRepository repository){this.schedules=repository;}
  // Emails are queued via the original MongoDB outbox and sent by its SMTP worker.
  // A broken SMTP configuration is logged, never mistaken for a successfully delivered email.
  public void send(CarBooking b,String event,String recipient,String heading,String message,String action){
    try {
      if(RecurringSchedulePolicy.driverMail(event))return;
      if(b.recurringScheduleId!=null && RecurringSchedulePolicy.suppressRequester(schedules==null?null:schedules.findById(b.recurringScheduleId).orElse(null),b,recipient))return;
      if (!config.isMailEnabled()){log.warn("Car mail disabled: {} {}",b.id,event);return;}
      if(recipient==null || !recipient.trim().matches("(?i)^[^\\s@<>]+@[^\\s@<>]+\\.[^\\s@<>]+$"))return;
      Optional<MailSenderIdentity> opt=config.defaultCarSender();
      if(opt.isEmpty()){log.warn("No valid default car SMTP sender for {}",event);return;}
      MailSenderIdentity sender=opt.get();
      String root=config.bookingWebsiteUrl(url);
      var rendered=templates.render(b,event,heading,message,action,root);
      MailOutboxMessage mail=new MailOutboxMessage();
      mail.setEventKey("car:"+b.id+":"+event+":"+UUID.randomUUID());
      mail.setBookingId(b.id);mail.setEventType("CAR_"+event);
      mail.setSenderId(sender.getId());mail.setFromEmail(sender.getEmail());mail.setFromName(sender.getDisplayName());
      mail.setRecipientEmail(recipient.trim());mail.setSubject(rendered.subject());
      mail.setHtmlBody(rendered.html());mail.setNextAttemptAt(LocalDateTime.now(clock));outbox.save(mail);
    } catch (RuntimeException e){log.error("Car mail queue failed for booking {} event {}: {}",b.id,event,e.toString(),e);}
  }
  public void alertAdmins(CarBooking b,String event,String heading,String message){
    Set<String> emails=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    if(config.carAdminNotificationEnabled(event))emails.addAll(config.bookingRecipients());
    users.findByRoleInAndEnabledTrue(List.of(Role.ADMIN,Role.CAR_MANAGER)).forEach(u->{if(u.getEmail()!=null&&!u.getEmail().isBlank())emails.add(u.getEmail());});
    for(String email:emails)send(b,event,email,heading,message,"/car-assignments");
  }
}
