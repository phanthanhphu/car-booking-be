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
import java.util.function.Supplier;
import java.util.regex.Pattern;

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

  // Scope is inside the existing write gate, including its optional Mongo transaction.
  // Do not send intermediate events from an operation that throws.
  private record Intent(CarMailService service,CarBooking booking,String event,String template,String recipient,String heading,String message,String action,String stableKey,String recipientName){}
  private static final ThreadLocal<List<Intent>> CURRENT=new ThreadLocal<>();
  static <T> T inOperation(Supplier<T> work){
    if(CURRENT.get()!=null)return work.get();
    List<Intent> pending=new ArrayList<>();CURRENT.set(pending);
    try{T result=work.get();flush(pending);return result;}finally{CURRENT.remove();}
  }
  private static boolean compatible(Intent a,Intent b){
    return a.service==b.service&&a.recipient.equals(b.recipient)&&CarMailPolicy.family(a.event).equals(CarMailPolicy.family(b.event))&&CarMailPolicy.related(a.booking.id,a.booking.parentRequestId,a.booking.tripId,b.booking.id,b.booking.parentRequestId,b.booking.tripId);
  }
  private static void flush(List<Intent> pending){
    List<List<Intent>> groups=new ArrayList<>();
    for(Intent item:pending){
      List<Intent> group=new ArrayList<>();group.add(item);
      for(Iterator<List<Intent>> it=groups.iterator();it.hasNext();){List<Intent> old=it.next();if(old.stream().anyMatch(x->compatible(x,item))){group.addAll(old);it.remove();}}
      groups.add(group);
    }
    for(var group:groups){group.sort(Comparator.<Intent>comparingInt(x->CarMailPolicy.priority(x.event)).thenComparing(x->x.booking.parentRequestId!=null));group.get(0).service.deliver(group);}
  }
  private static String actorEmail(User actor){return actor==null?null:actor.getEmail();}
  private boolean allowed(CarBooking b,String event,String recipient){
    if(RecurringSchedulePolicy.driverMail(event))return false;
    if(b.recurringScheduleId!=null && RecurringSchedulePolicy.suppressRequester(schedules==null?null:schedules.findById(b.recurringScheduleId).orElse(null),b,recipient))return false;
    return !recipient.isBlank()&&PassengerAccess.validOptionalEmail(recipient);
  }
  private void queue(CarBooking b,String event,String template,String recipient,String heading,String message,String action,String stableKey,String recipientName){
    try{
      recipient=PassengerAccess.email(recipient);
      if(!allowed(b,event,recipient))return;
      if(stableKey!=null&&outbox.existsByEventKey(stableKey))return;
      // Freeze the mail view now: later saves in this operation must not change a prior intent.
      CarBooking snapshot=copy(b,event);
      Intent item=new Intent(this,snapshot,event,template,recipient,heading,message,action,stableKey,recipientName);
      List<Intent> pending=CURRENT.get();if(pending==null)flush(List.of(item));else pending.add(item);
    }catch(RuntimeException e){log.error("Car mail preparation failed for booking {} event {}",b.id,event,e);}
  }
  private static CarBooking copy(CarBooking b,String event){
    CarBooking v=PassengerAccess.trackingView(b);
    v.requesterEmail=b.requesterEmail;v.managerEmail=b.managerEmail;v.department=b.department;v.purpose=b.purpose;v.tripId=b.tripId;v.recurringScheduleId=b.recurringScheduleId;
    boolean reviewer="DISPATCH_REVIEW".equals(event);
    if(reviewer||!DispatchVisibility.pending(b)){
      v.vehicleId=b.vehicleId;v.assignedVehicleName=b.assignedVehicleName;v.assignedVehiclePlate=b.assignedVehiclePlate;v.assignedDriverName=b.assignedDriverName;v.assignedDriverPhone=b.assignedDriverPhone;
      v.assignmentNote=b.assignmentNote;
    }
    if(reviewer){v.status=b.status;v.dispatchDraft=b.dispatchDraft;v.dispatchApprovalPending=b.dispatchApprovalPending;}
    v.managerNote=b.managerNote;v.pendingReason=b.pendingReason;v.closedReason=b.closedReason;
    v.passengerDetails=b.passengerDetails==null?null:b.passengerDetails.stream().filter(Objects::nonNull).toList();return v;
  }
  public void send(CarBooking b,String event,String recipient,String heading,String message,String action){queue(b,event,event,recipient,heading,message,action,null,null);}
  public void sendExcept(CarBooking b,String event,String recipient,String heading,String message,String action,User actor){if(!CarMailPolicy.sameEmail(recipient,actorEmail(actor)))send(b,event,recipient,heading,message,action);}
  private static String legKey(CarBooking b){return (b.parentRequestId==null?"out:":"return:")+(b.tripId==null?b.id:b.tripId);}
  private static String summary(CarBooking b){return (b.parentRequestId!=null?"Return leg":Boolean.TRUE.equals(b.roundTrip)?"Outbound leg":"One way")+"\nPickup location: "+Objects.toString(b.pickupLocation,"")+"\nDestination: "+Objects.toString(b.destination,"")+"\nPickup: "+CarMailTemplateRenderer.val(PlannedStopPolicy.time(b.plannedStops,new TripRoutePolicy.Stop(b.pickupLocationId,b.pickupLocation).key(),false,b.pickupAt))+"; Estimated arrival: "+CarMailTemplateRenderer.val(PlannedStopPolicy.time(b.plannedStops,new TripRoutePolicy.Stop(b.destinationId,b.destination).key(),true,b.returnAt))+"; Car: "+Objects.toString(b.assignedVehiclePlate,"")+"; Driver: "+Objects.toString(b.assignedDriverName,"")+"; Phone: "+Objects.toString(b.assignedDriverPhone,"");}
  private void deliver(List<Intent> group){
    Intent first=group.get(0);CarBooking b=first.booking;
    try{
      if(!config.isMailEnabled()){log.warn("Car mail disabled: {} {}",b.id,first.event);return;}
      Optional<MailSenderIdentity> opt=config.defaultCarSender();if(opt.isEmpty()){log.warn("No valid default car SMTP sender for {}",first.event);return;}
      String key=first.stableKey!=null?first.stableKey:"car:"+b.id+":"+first.event+":"+UUID.randomUUID();
      if(first.stableKey!=null&&outbox.existsByEventKey(key))return;
      MailSenderIdentity sender=opt.get();String root=config.bookingWebsiteUrl(url);
      // One message for a physical shared trip. Distinct outbound/return legs retain their details.
      StringBuilder extra=new StringBuilder();Set<String> shown=new HashSet<>();shown.add(legKey(b));
      Set<String> related=new LinkedHashSet<>();related.add(b.id);
      for(Intent i:group){related.add(i.booking.id);if(shown.add(legKey(i.booking))){extra.append(summary(i.booking)).append(". ").append(i.message).append("\n\n");}}
      String heading=first.heading;
      if(CarMailPolicy.family(first.event).equals("ASSIGNED")&&group.stream().anyMatch(i->i.booking.parentRequestId!=null)&&group.stream().anyMatch(i->i.booking.parentRequestId==null&&Boolean.TRUE.equals(i.booking.roundTrip)))heading="Round trip car assignments confirmed";
      var rendered=templates.render(b,first.template,heading,first.message,first.action,root,first.recipientName,extra.toString().trim());
      String html=rendered.html();
      MailOutboxMessage message=new MailOutboxMessage();message.setEventKey(key);message.setBookingId(b.id);message.setRelatedBookingIds(new ArrayList<>(related));message.setEventType("CAR_"+first.event);
      message.setSenderId(sender.getId());message.setFromEmail(sender.getEmail());message.setFromName(sender.getDisplayName());message.setRecipientEmail(first.recipient);message.setSubject(rendered.subject());message.setHtmlBody(html);message.setNextAttemptAt(LocalDateTime.now(clock));outbox.save(message);
    }catch(RuntimeException e){log.error("Car mail queue failed for booking {} event {}",b.id,first.event,e);}
  }
  private boolean previouslyNotified(CarBooking b,String recipient){
    try{
      List<String> ids=new ArrayList<>();ids.add(b.id);if(b.parentRequestId!=null)ids.add(b.parentRequestId);
      // Include queued/in-flight confirmations so a cancellation can correct them if they deliver later.
      return outbox.findCarAssignmentHistory("^\\s*"+Pattern.quote(recipient)+"\\s*$",ids).stream().anyMatch(m->Set.of("SENT","QUEUED","RETRY","SENDING").contains(Objects.toString(m.getStatus(),""))&&CarMailPolicy.assignmentHistory(m.getEventType(),m.getSubject(),m.getHtmlBody()));
    }catch(RuntimeException e){log.error("Could not verify prior assignment mail for {}",b.id,e);return false;}
  }
  private static String passengerName(CarBooking b,String recipient){if(b.passengerDetails!=null)for(var p:b.passengerDetails)if(p!=null&&CarMailPolicy.sameEmail(p.email(),recipient))return p.fullName();return "Passenger";}
  private void passenger(CarBooking b,String event,String recipient,String heading,String message,User actor){
    if(CarMailPolicy.sameEmail(recipient,actorEmail(actor)))return;
    CarBooking view=PassengerAccess.trackingView(b);view.tripId=b.tripId;view.closedReason=b.closedReason;
    if(!PassengerAccess.recipients(b).contains(recipient)){view.assignedVehicleName=null;view.assignedVehiclePlate=null;view.assignedDriverName=null;view.assignedDriverPhone=null;}
    queue(view,event,event.equals("PASSENGER_REMOVED")?"PASSENGER_REMOVED":"PASSENGER_UPDATE",recipient,heading,message,"/my-car-bookings",null,passengerName(b,recipient));
  }
  public void passengerAssigned(CarBooking b,String heading,User actor){
    for(String recipient:PassengerAccess.recipients(b))passenger(b,"PASSENGER_ASSIGNED",recipient,heading,"Your car and driver are confirmed. Sign in to Shared Trips to track the trip (read-only).",actor);
  }
  public void passengerChange(CarBooking b,String heading,String message,User actor){passengerChange(b,heading,message,actor,null);}
  public void passengerChange(CarBooking b,String heading,String message,User actor,Set<String> previous){
    Set<String> current=PassengerAccess.recipients(b);Set<String> all=new LinkedHashSet<>(current);if(previous!=null)all.addAll(previous);
    String event=b.status==CarBookingStatus.CANCELLED||b.status==CarBookingStatus.UNABLE_TO_ASSIGN?"PASSENGER_CANCELLED":"PASSENGER_SCHEDULE_UPDATED";
    for(String recipient:all){if(!previouslyNotified(b,recipient)){
        // An already assigned booking can acquire a newly added passenger via Edit Request.
        if(current.contains(recipient)&&previous!=null&&!previous.contains(recipient)&&b.status==CarBookingStatus.ASSIGNED&&!DispatchVisibility.pending(b))passenger(b,"PASSENGER_ASSIGNED",recipient,"Car and driver confirmed","You have been added to a confirmed car trip.",actor);
        continue;
      }
      if(!current.contains(recipient))passenger(b,"PASSENGER_REMOVED",recipient,"Removed from a car trip","You are no longer listed on this trip leg.",actor);
      else passenger(b,event,recipient,heading,message,actor);
    }
  }
  public void passengerRemoved(CarBooking b,CarDtos.PassengerDetail removed,String reason,User actor){
    String recipient=PassengerAccess.email(removed.email());String owner=PassengerAccess.email(b.requesterEmail);
    sendExcept(b,"PASSENGER_LIST_CHANGED",b.requesterEmail,"Passenger list updated","The fleet team removed "+removed.fullName()+" from your request. Updated seat count: "+b.passengers+". Reason: "+reason,"/my-car-bookings",actor);
    if(!recipient.isEmpty()&&!recipient.equals(owner)&&!CarMailPolicy.sameEmail(recipient,actorEmail(actor))&&previouslyNotified(b,recipient)){
      if(!PassengerAccess.recipients(b).contains(recipient)){
        CarBooking view=PassengerAccess.trackingView(b);view.tripId=b.tripId;view.assignedVehicleName=null;view.assignedVehiclePlate=null;view.assignedDriverName=null;view.assignedDriverPhone=null;
        queue(view,"PASSENGER_REMOVED","PASSENGER_REMOVED",recipient,"Removed from a car trip","The fleet team removed you from this trip leg. Reason: "+reason,"/my-car-bookings",null,removed.fullName());
      }
    }
  }
  public void alertDispatchReviewers(CarBooking b,User actor,List<User> reviewers,String submission,String summary){
    Set<String> recipients=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    for(User reviewer:reviewers){String email=PassengerAccess.email(reviewer.getEmail());if(!email.isBlank()&&!CarMailPolicy.sameEmail(email,actorEmail(actor))&&recipients.add(email))
      queue(b,"DISPATCH_REVIEW","DISPATCH_REVIEW",email,"Dispatch plan awaiting approval",summary+(b.tripRoute==null?"":" Route: "+b.tripRoute.stream().map(TripRoutePolicy.Stop::name).collect(java.util.stream.Collectors.joining(" → "))),"/manager-approvals?view=dispatch&submission="+submission,"car:dispatch:"+submission+":"+email,reviewer.getFullName());}
  }
  public void alertAdmins(CarBooking b,String event,String heading,String message){alertAdminsExcept(b,event,heading,message,null);}
  private Set<String> adminRecipients(String event){
    Set<String> emails=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    if(config.carAdminNotificationEnabled(event))emails.addAll(config.bookingRecipients());
    users.findByRoleInAndEnabledTrue(List.of(Role.ADMIN,Role.CAR_MANAGER,Role.CAR_DISPATCHER)).forEach(u->{if(u.getEmail()!=null&&!u.getEmail().isBlank())emails.add(u.getEmail().trim());});return emails;
  }
  public void alertAdminsExcept(CarBooking b,String event,String heading,String message,User actor){for(String email:adminRecipients(event))sendExcept(b,event,email,heading,message,"/car-assignments",actor);}
  public void returnAssignmentRequired(CarBooking leg){
    if(leg==null||leg.parentRequestId==null||leg.status!=CarBookingStatus.APPROVED)return;
    // A new task is required even when dispatch recorded outbound completion. Stable key prevents recovery/scheduler spam.
    for(String email:adminRecipients("READY_TO_ASSIGN")){
      boolean replan=leg.scheduleAutoAssignmentFailure!=null&&leg.scheduleAutoAssignmentFailure.startsWith("Outbound arrived after planned return");
      String key="car:"+leg.id+":RETURN_ASSIGNMENT_REQUIRED:"+(replan?"replan:":"")+PassengerAccess.email(email);
      queue(leg,"RETURN_ASSIGNMENT_REQUIRED","READY_TO_ASSIGN",email,"Return car assignment required","The return leg needs a car and driver. Please arrange return transport.","/car-assignments",key,null);
    }
  }
}
