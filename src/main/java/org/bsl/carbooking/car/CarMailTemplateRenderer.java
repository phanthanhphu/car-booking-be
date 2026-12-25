package org.bsl.carbooking.car;

import java.net.URI;
import org.bsl.carbooking.common.DisplayDateTime;
import java.io.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;

/** Plain-text templates; substitutions are escaped for their output context. */
public final class CarMailTemplateRenderer {
    private CarMailTemplateRenderer() {}
    public static final String BRAND_ICON_CID = "car-booking-brand";
    public static byte[] brandIconBytes(){
        try(InputStream in=CarMailTemplateRenderer.class.getResourceAsStream("/mail/car-booking-brand-icon.png")){
            if(in==null)throw new IllegalStateException("Missing Car Booking mail icon");return in.readAllBytes();
        }catch(IOException e){throw new IllegalStateException("Cannot load Car Booking mail icon",e);}
    }
    public static Rendered browserPreview(Rendered r){
        String html=r.html().replace("cid:"+BRAND_ICON_CID,"data:image/png;base64,"+Base64.getEncoder().encodeToString(brandIconBytes()));
        for(String cid:REVIEW_ICON_CIDS)if(html.contains("cid:"+cid))html=html.replace("cid:"+cid,"data:image/png;base64,"+Base64.getEncoder().encodeToString(reviewIconBytes(cid)));
        return new Rendered(r.subject(),html);
    }
    public record Event(String id, String audience, String heading, String message, String action, String status) {}
    public record Rendered(String subject, String html) {}
    public static final List<Event> EVENTS = List.of(
        new Event("DISPATCH_REVIEW","Admin","Dispatch plan awaiting approval","Review vehicle, driver and schedule before departure.","/manager-approvals?view=dispatch","ASSIGNED"),
        new Event("DISPATCH_APPROVED","Admin","Dispatch plan approved","Vehicle and driver confirmed.","/car-assignments","ASSIGNED"),
        new Event("DISPATCH_REJECTED","Admin","Dispatch plan rejected","The proposed plan was rejected.","/car-assignments","APPROVED"),
        new Event("SPECIAL_CREATED","Admin","Special request created","Choose vehicle and driver for fleet manager review.","/car-assignments","APPROVED"),
        new Event("PASSENGER_REMOVED","Passenger","Removed from a car trip","The fleet team removed you from this trip leg. You no longer have passenger access to this leg.","/my-car-bookings","ASSIGNED"),
        new Event("PASSENGER_LIST_CHANGED","Requester","Passenger list updated","The fleet team removed a passenger from your request.","/my-car-bookings","ASSIGNED"),
        new Event("PASSENGER_UPDATE","Passenger","Shared car trip updated","You are listed as a passenger. Track this trip in Shared Trips (read-only).","/my-car-bookings","ASSIGNED"),
        new Event("SUBMITTED","Requester","Car request submitted","Your request has been sent to manager@example.com for review.","/my-car-bookings","PENDING_APPROVAL"),
        new Event("MANAGER_REVIEW","Manager","Car request awaiting your approval","Sample Requester submitted a car request. Sign in to approve or reject.","/manager-approvals","PENDING_APPROVAL"),
        new Event("APPROVED","Requester","Car request approved","Admin Team will now assign a car and driver.","/my-car-bookings","APPROVED"),
        new Event("REQUEST_CREATED_ADMIN","Admin","New car request - pending approval","Review and approve or reject this request. Vehicle assignment is unavailable until approval.","/car-assignments","PENDING_APPROVAL"),
        new Event("REJECTED_ADMIN","Admin","Car request rejected","This request was rejected; no assignment is permitted.","/car-assignments","REJECTED"),
        new Event("READY_TO_ASSIGN","Admin","Car request approved - assignment needed","Please allocate a car and driver.","/car-assignments","APPROVED"),
        new Event("REJECTED","Requester","Car request rejected","The trip is not required.","/my-car-bookings","REJECTED"),
        new Event("ASSIGNED","Requester","Car and driver confirmed","Vehicle: 29A-56789 (Toyota Innova); Driver: Sample Driver; Phone: 0900000002.","/my-car-bookings","ASSIGNED"),
        new Event("ASSIGNMENT_WITHDRAWN","Requester","Vehicle assignment withdrawn","Your approved request is waiting for another vehicle.","/my-car-bookings","APPROVED"),
        new Event("DRIVER_ASSIGNED","Driver","You have been assigned a trip","Vehicle: 29A-56789. Requester: Sample Requester.","/my-car-bookings","ASSIGNED"),
        new Event("DRIVER_REASSIGNED","Driver","Trip reassigned","You are no longer responsible for this trip.","/my-car-bookings","ASSIGNED"),
        new Event("DRIVER_CANCELLED","Driver","Trip cancelled","All requests have been cancelled. Do not depart.","/my-car-bookings","CANCELLED"),
        new Event("SCHEDULE_UPDATED","Requester","Car schedule updated by Admin","Your pickup and return times have changed.","/my-car-bookings","ASSIGNED"),
        new Event("PENDING","Requester","Car assignment pending","No vehicle available. Proposed pickup: 26/11/2026 10:00. Reply by: 25/11/2026 17:00.","/my-car-bookings","PENDING_ASSIGNMENT"),
        new Event("PROPOSAL_ACCEPTED","Admin","New trip time accepted","Requester accepted the proposed trip time. Please assign a car and driver.","/car-assignments","APPROVED"),
        new Event("PROPOSAL_DECLINED","Admin","Proposed trip time declined","Requester declined the proposed time. Please find another car or send a final response.","/car-assignments","PENDING_ASSIGNMENT"),
        new Event("UNABLE_TO_ASSIGN","Requester","Unable to arrange a vehicle","No vehicle or driver available.","/my-car-bookings","UNABLE_TO_ASSIGN"),
        new Event("TIMELINE_UPDATED","Requester","Actual trip timeline updated","Dispatch updated actual travel times. Review your trip timeline online.","/my-car-bookings","COMPLETED"),
        new Event("COMPLETED","Requester","Your car trip is completed","Your trip has been closed.","/my-car-bookings","COMPLETED"),
        new Event("CANCELLED","Requester","Car request cancelled","The request was cancelled.","/my-car-bookings","CANCELLED"),
        new Event("CANCELLED_MANAGER","Manager","Car request cancelled","The requester/Admin cancelled this request.","/manager-approvals","CANCELLED"),
        new Event("CANCELLED_ADMIN","Admin","Car request cancelled","The trip is no longer active.","/car-assignments","CANCELLED")
    );
    public static final List<String> DETAIL_KEYS = List.of("requester","requesterEmail","manager","route","pickupLocation","destination","pickup","return","purpose","passengers","vehicle","driver","driverPhone","status","reason","deadline","proposedPickup","proposedReturn","journeyType","journeyLeg");
    public static final List<String> TOKENS = List.of("bookingId","requesterName","requesterEmail","managerEmail","department","pickupLocation","destination","route","pickupAt","returnAt","purpose","passengers","vehicleName","vehiclePlate","vehicle","driverName","driverPhone","status","reason","managerNote","assignmentNote","pendingReason","responseDeadline","proposedPickupAt","proposedReturnAt","heading","message","bookingUrl","websiteUrl","journeyType","journeyLeg","recipientName");
    private static final Pattern TOKEN=Pattern.compile("\\{([^{}]+)}");
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    public static Map<String,String> defaults(String event) {
        Map<String,String> f=new LinkedHashMap<>();
        f.put("subject","[Car Booking] {heading}"); f.put("brandTitle","Car Booking System");f.put("brandSubtitle", "AUTOMATED NOTIFICATION");
        f.put("heading","{heading}");f.put("greeting", event.equals("DRIVER_REASSIGNED")?"Dear Driver,":Set.of("DRIVER_ASSIGNED","DRIVER_CANCELLED").contains(event)?"Dear {driverName},":event.equals("MANAGER_REVIEW")||event.equals("CANCELLED_MANAGER")?"Dear Manager,":Set.of("REQUEST_CREATED_ADMIN","REJECTED_ADMIN","READY_TO_ASSIGN","PROPOSAL_ACCEPTED","PROPOSAL_DECLINED","CANCELLED_ADMIN").contains(event)?"Dear Admin Team,":"Dear {requesterName},");f.put("intro","{message}");f.put("detailsTitle","Trip details");
        String[][] rows={{"Requester","{requesterName}"},{"Requester email","{requesterEmail}"},{"Manager email","{managerEmail}"},{"Route","{route}"},{"",""},{"",""},{"Pickup","{pickupAt}"},{"Estimated arrival / return","{returnAt}"},{"Purpose","{purpose}"},{"Passengers","{passengers}"},{"Vehicle","{vehicle}"},{"Driver","{driverName}"},{"Driver phone","{driverPhone}"},{"",""},{"Reason","{reason}"},{"Reply by","{responseDeadline}"},{"Proposed pickup","{proposedPickupAt}"},{"Proposed return","{proposedReturnAt}"},{"Trip type","{journeyType}"},{"Trip leg","{journeyLeg}"}};
        for(int i=0;i<rows.length;i++){f.put(DETAIL_KEYS.get(i)+"Label",rows[i][0]);f.put(DETAIL_KEYS.get(i)+"Value",rows[i][1]);}
        if(Set.of("DRIVER_ASSIGNED","DRIVER_CANCELLED","DRIVER_REASSIGNED").contains(event)){for(String k:List.of("requester","requesterEmail","manager","route","pickup","return","purpose","passengers","journeyType","journeyLeg")){f.put(k+"Label","");f.put(k+"Value","");}}
        if(event.equals("DRIVER_REASSIGNED")){for(String k:List.of("driver","driverPhone","vehicle")){f.put(k+"Label","");f.put(k+"Value","");}}
        // A driver may have no application account; their email includes the trip details instead.
        f.put("outro", event.equals("SUBMITTED")?"You can follow your approval status online. We will email you when transport is confirmed or your action is required.":event.equals("DRIVER_ASSIGNED")?"Please follow the assigned trip details.":"");f.put("passengerListTitle",driverEvent(event)?"":"Passenger list");f.put("buttonText",driverEvent(event)?"":approvalReview(event)?"Review Car Request":"View Request Details");f.put("buttonUrl","{bookingUrl}");
        if(event.equals("DISPATCH_REVIEW")){f.put("greeting","Dear Dispatch Manager,");f.put("buttonText","Review Dispatch Plan");f.put("detailsTitle","Trip overview (see full plan online)");f.put("passengerListTitle","");for(String k:List.of("requester","requesterEmail","manager","route","purpose","passengers")){f.put(k+"Label","");f.put(k+"Value","");}}
        if(event.equals("PASSENGER_UPDATE")){f.put("greeting","Dear {recipientName},");f.put("passengerListTitle","");f.put("buttonText","Track shared trip");}
        if(event.equals("PASSENGER_REMOVED")){f.put("greeting","Dear {recipientName},");f.put("passengerListTitle","");f.put("buttonText","");for(String k:List.of("requesterEmail","manager","purpose","passengers","vehicle","driver","driverPhone","reason","deadline","proposedPickup","proposedReturn")){f.put(k+"Label","");f.put(k+"Value","");}}
        f.put("footer","This is an automated message from Car Booking System.\nPlease do not reply to this email.");
        return f;
    }
    public static Map<String,String> merge(String event,Map<String,String> stored){
        Map<String,String> f=defaults(event);if(stored!=null)stored.forEach((k,v)->{if(f.containsKey(k)&&v!=null)f.put(k,v);});return f;
    }
    public static void validate(String event,Map<String,String> fields){
        if(fields==null)throw new IllegalArgumentException("Template fields are required.");
        for(var e:fields.entrySet()){
            if(!defaults(event).containsKey(e.getKey()) || e.getValue()==null || e.getValue().length()>4000)throw new IllegalArgumentException("Invalid template field: "+e.getKey());
            Matcher m=TOKEN.matcher(e.getValue());while(m.find())if(!TOKENS.contains(m.group(1)))throw new IllegalArgumentException("Unknown placeholder: "+m.group());
        }
        Map<String,String> f=merge(event,fields);
        if(f.get("subject").isBlank()||f.get("subject").length()>500||f.get("subject").matches("(?s).*[\\r\\n].*"))throw new IllegalArgumentException("Subject must be a single non-empty line (max 500 characters).");
        String url=f.get("buttonUrl");
        if(!url.isBlank()&&!validUrl(substitute(url,Map.of("bookingUrl","https://example.com/request","websiteUrl","https://example.com","bookingId","sample"))))throw new IllegalArgumentException("Button URL must be HTTP(S), {bookingUrl} or {websiteUrl}.");
    }
    static String substitute(String text,Map<String,String> tokens){
        Matcher m=TOKEN.matcher(text);StringBuffer out=new StringBuffer();while(m.find())m.appendReplacement(out,Matcher.quoteReplacement(tokens.getOrDefault(m.group(1),"")));m.appendTail(out);return out.toString();
    }
    static boolean validUrl(String s){try{URI uri=URI.create(s);return ("https".equalsIgnoreCase(uri.getScheme())||"http".equalsIgnoreCase(uri.getScheme()))&&uri.getHost()!=null&&uri.getUserInfo()==null;}catch(Exception e){return false;}}
    static String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");}
    static String plain(String s){return esc(s).replace("\r\n","\n").replace("\r","\n").replace("\n","<br>");}
    static String val(Object o){return o==null?"":o instanceof LocalDateTime t?t.format(DATE):o.toString();}
    static Map<String,String> tokens(CarBooking b,String heading,String message,String link,String root){
        Map<String,String> t=new HashMap<>();
        Object[][] pairs={{"bookingId",b.id},{"requesterName",b.requesterName},{"requesterEmail",b.requesterEmail},{"managerEmail",b.managerEmail},{"department",b.department},{"pickupLocation",b.pickupLocation},{"destination",b.destination},{"route",val(b.pickupLocation)+" → "+val(b.destination)},{"pickupAt",PlannedStopPolicy.time(b.plannedStops,new TripRoutePolicy.Stop(b.pickupLocationId,b.pickupLocation).key(),false,b.pickupAt)},{"returnAt",b.roundTrip!=null && b.assignedAt==null?b.requestedReturnAt:PlannedStopPolicy.time(b.plannedStops,new TripRoutePolicy.Stop(b.destinationId,b.destination).key(),true,b.returnAt)},{"purpose",b.purpose},{"passengers",b.passengers},{"vehicleName",b.assignedVehicleName},{"vehiclePlate",b.assignedVehiclePlate},{"vehicle",(val(b.assignedVehicleName)+" "+val(b.assignedVehiclePlate)).trim()},{"driverName",b.assignedDriverName},{"driverPhone",b.assignedDriverPhone},{"status",b.status},{"reason",b.closedReason!=null?b.closedReason:b.status==CarBookingStatus.REJECTED?b.managerNote:b.status==CarBookingStatus.PENDING_ASSIGNMENT?b.pendingReason:null},{"managerNote",b.managerNote},{"assignmentNote",b.assignmentNote},{"pendingReason",b.pendingReason},{"responseDeadline",b.status==CarBookingStatus.PENDING_ASSIGNMENT?b.responseDeadline:null},{"proposedPickupAt",b.status==CarBookingStatus.PENDING_ASSIGNMENT?b.proposedPickupAt:null},{"proposedReturnAt",b.status==CarBookingStatus.PENDING_ASSIGNMENT?b.proposedReturnAt:null},{"heading",heading},{"message",message},{"bookingUrl",link},{"websiteUrl",root}};
        for(Object[] p:pairs)t.put((String)p[0],val(p[1]));
        t.put("journeyType",Boolean.TRUE.equals(b.roundTrip)||b.parentRequestId!=null?"Round Trip":b.roundTrip==null?"Legacy trip":"One Way");
        t.put("journeyLeg",b.parentRequestId!=null?"Return leg":Boolean.TRUE.equals(b.roundTrip)?"Outbound leg":"");
        t.put("recipientName","Passenger");
        int count=0;
        if(b.passengerDetails!=null)for(var p:b.passengerDetails)if(p!=null){
            t.put("passengerName."+count,val(p.fullName()));t.put("passengerDepartment."+count,val(p.department()));count++;
        }
        t.put("passengerCount",Integer.toString(count));return t;
    }
    public static String buttonHtml(String url,String button){
        if(url==null || !validUrl(url) || button==null || button.isBlank())return "";
        String href=esc(url);String text=esc(button);
        return "<table role='presentation' cellspacing='0' cellpadding='0' border='0' style='margin:22px 0 12px;border-collapse:collapse;'><tr><td align='left'>"+
            "<!--[if mso]><v:roundrect xmlns:v='urn:schemas-microsoft-com:vml' xmlns:w='urn:schemas-microsoft-com:office:word' href='"+href+"' style='height:44px;v-text-anchor:middle;width:215px;' arcsize='10%' stroke='f' fillcolor='#155A95'><w:anchorlock/><center style='color:#FFFFFF;font-family:Arial,sans-serif;font-size:14px;font-weight:bold;'>"+text+" &gt;</center></v:roundrect><![endif]-->"+
            "<!--[if !mso]><!--><a href='"+href+"' target='_blank' style='background-color:#155A95;border:1px solid #155A95;border-radius:6px;color:#FFFFFF!important;display:inline-block;padding:13px 22px;text-decoration:none;font-family:Arial,Helvetica,sans-serif;font-size:14px;font-weight:700;line-height:18px;'>"+
            "<span style='color:#FFFFFF!important;text-decoration:none;'>"+text+" &#8594;</span></a><!--<![endif]-->"+
            "</td></tr></table>";
    }
    private static String block(String tag,String style,String value){return value.isBlank()?"":"<"+tag+" style='"+style+"'>"+plain(value)+"</"+tag+">";}
    private static String cell(Map<String,String> f,String key,String attrs){
        String label=f.getOrDefault(key+"Label",""),value=f.getOrDefault(key+"Value","");
        String divider=key.equals("pickup")&&attrs.contains("50%")?"border-right:1px solid #E1E9F0;":"";
        return "<td "+attrs+" valign='top' style='padding:13px 18px;border-top:1px solid #E1E9F0;"+divider+"line-height:1.6;'>"+
            block("div","color:#64748B;font-size:11px;margin-bottom:5px;",label)+(Set.of("pickupLocation","destination","route").contains(key)?CarLocationMailDisplay.route(value):block("div","color:#173653;font-size:14px;font-weight:700;overflow-wrap:anywhere;",value))+"</td>";
    }
    private static String details(Map<String,String> f){
        StringBuilder rows=new StringBuilder();
        if(!f.get("detailsTitle").isBlank()||!f.get("routeValue").isBlank())rows.append("<tr><td colspan='2' bgcolor='#F6F9FC' style='padding:17px 18px 15px;background:#F6F9FC;'>")
            .append(block("div","color:#64748B;font-size:11px;letter-spacing:0.7px;font-weight:700;margin-bottom:6px;",f.get("detailsTitle")))
            .append(block("div","color:#64748B;font-size:11px;",f.get("routeLabel")))
            .append(CarLocationMailDisplay.route(f.get("routeValue"))).append("</td></tr>");
        boolean pickup=!f.get("pickupValue").isBlank(),ret=!f.get("returnValue").isBlank();
        if(pickup||ret){rows.append("<tr>");if(pickup)rows.append(cell(f,"pickup",ret?"width='50%'":"colspan='2'"));if(ret)rows.append(cell(f,"return",pickup?"width='50%'":"colspan='2'"));rows.append("</tr>");}
        for(String k:List.of("pickupLocation","destination","purpose","passengers","requester","requesterEmail","manager","vehicle","driver","driverPhone","reason","deadline","proposedPickup","proposedReturn","status","journeyType","journeyLeg")){
            if(!f.get(k+"Value").isBlank())rows.append("<tr>").append(cell(f,k,"colspan='2'")).append("</tr>");
        }
        return rows.length()==0?"":"<table role='presentation' width='100%' cellspacing='0' cellpadding='0' style='width:100%;border-collapse:collapse;border:1px solid #E1E9F0;'>"+rows+"</table>";
    }
    public static Rendered render(String event,Map<String,String> fields,Map<String,String> t){
        Map<String,String> f=merge(event,fields);
        Map<String,String> visibleTokens=new HashMap<>(t);visibleTokens.put("bookingId","");
        f.replaceAll((k,v)->k.equals("buttonUrl")?substitute(v,t):DisplayDateTime.inText(substitute(v,visibleTokens)));
        String subject=f.get("subject").replaceAll("[\\r\\n]+"," ").trim();if(subject.isBlank())subject="[Car Booking] "+t.getOrDefault("heading","Car request").replaceAll("[\\r\\n]+"," ");
        String status=t.getOrDefault("status","");
        String color=switch(status){case "REJECTED","CANCELLED","UNABLE_TO_ASSIGN" -> "#B91C1C";case "APPROVED","ASSIGNED","COMPLETED" -> "#15803D";case "PENDING_APPROVAL","PENDING_ASSIGNMENT" -> "#B45309";default -> "#2563EB";};
        if(usesReviewLayout(event)) return new Rendered(subject,wrapReview(event,f,t,status,color));
        return new Rendered(subject,wrap(f,status.replace('_',' '),color,details(f)));
    }
    // All booking events use the same presentation; event-specific content and recipients remain unchanged.
    static boolean usesReviewLayout(String event){return EVENTS.stream().anyMatch(e->e.id().equals(event));}
    private static boolean approvalReview(String event){return "MANAGER_REVIEW".equals(event)||"REQUEST_CREATED_ADMIN".equals(event);}
    private static boolean driverEvent(String event){return Set.of("DRIVER_ASSIGNED","DRIVER_REASSIGNED","DRIVER_CANCELLED").contains(event);}
    public static final List<String> REVIEW_ICON_CIDS=List.of("car-review-pickup","car-review-destination","car-review-calendar","car-review-trip","car-review-passengers","car-review-purpose","car-review-requester","car-review-email","car-review-network","car-review-vehicle","car-review-phone","car-review-info");
    private static byte[] reviewResource(String filename){
        try(InputStream in=CarMailTemplateRenderer.class.getResourceAsStream("/mail/"+filename)){
            if(in==null)throw new IllegalStateException("Missing mail resource: "+filename);return in.readAllBytes();
        }catch(IOException e){throw new IllegalStateException("Cannot load mail resource: "+filename,e);}
    }
    public static byte[] reviewIconBytes(String cid){
        if(!REVIEW_ICON_CIDS.contains(cid))throw new IllegalArgumentException("Unknown review icon");
        return reviewResource(cid+".png");
    }
    private static String reviewIcon(String icon){return "<img src='cid:car-review-"+icon+"' width='18' height='18' alt='' style='display:block;border:0;outline:none;'>";}
    private static final String REVIEW_TABLE="<table role='presentation' width='100%' cellpadding='0' cellspacing='0' style='border:1px solid #DCE5ED;border-collapse:collapse;'>";
    private static final String REVIEW_GAP="<table role='presentation' width='100%' cellpadding='0' cellspacing='0'><tr><td height='16' style='font-size:0;line-height:0;'>&nbsp;</td></tr></table>";
    private static String reviewTitle(String title){return "<tr><td bgcolor='#F0F5F9' style='padding:10px 16px;font-size:11px;color:#315D7B;font-weight:bold;letter-spacing:.65px;'>"+plain(title.toUpperCase(Locale.ROOT))+"</td></tr>";}
    private static String reviewField(String label,String value,String icon,boolean email){
        // Break automatic email detection without adding mailto links. Some clients may still auto-link.
        String text=email?plain(value).replace("@","&#8203;@&#8203;"):plain(value);
        return "<table role='presentation' width='100%' cellpadding='0' cellspacing='0'><tr><td width='28' valign='top' style='padding-top:1px;'>"+reviewIcon(icon)+"</td><td valign='top' style='font-family:Arial,sans-serif;'>"+
            block("div","font-size:12px;line-height:18px;color:#5F7185;",label)+(icon.equals("pickup")||icon.equals("destination")?CarLocationMailDisplay.route(value):"<div style='font-size:14px;line-height:21px;color:#193B54;font-weight:"+(email?"400":"600")+";overflow-wrap:anywhere;'>"+text+"</div>")+"</td></tr></table>";
    }
    private static String reviewField(Map<String,String> f,String key,String icon){
        String value=f.getOrDefault(key+"Value","");if(value.isBlank())return "";
        return reviewField(f.getOrDefault(key+"Label",""),value,icon,key.equals("requesterEmail")||key.equals("manager"));
    }
    private static String reviewRow(String left,String right){
        if(left.isBlank()&&right.isBlank())return "";
        String a=" valign='top' style='padding:12px 16px;'>";
        if(left.isBlank()||right.isBlank())return "<tr><td colspan='2'"+a+left+right+"</td></tr>";
        return "<tr><td width='50%'"+a+left+"</td><td width='50%'"+a+right+"</td></tr>";
    }
    private static String reviewFull(String field,String padding){return field.isBlank()?"":"<tr><td style='padding:"+padding+";'>"+field+"</td></tr>";}
    private static String reviewDetails(Map<String,String> f,Map<String,String> t){
        // Legacy templates use the Route field; explicit location fields can override it.
        boolean defaultRoute=!f.get("routeValue").isBlank()&&f.get("routeValue").equals(t.getOrDefault("route",""));
        String pickup=f.get("pickupLocationValue").isBlank()&&defaultRoute?t.getOrDefault("pickupLocation",""):f.get("pickupLocationValue");
        String destination=f.get("destinationValue").isBlank()&&defaultRoute?t.getOrDefault("destination",""):f.get("destinationValue");
        String pickupLabel=f.get("pickupLocationLabel").isBlank()?"Pickup location":f.get("pickupLocationLabel");
        String destinationLabel=f.get("destinationLabel").isBlank()?"Destination":f.get("destinationLabel");
        StringBuilder body=new StringBuilder(REVIEW_TABLE).append(reviewTitle(f.get("detailsTitle")));
        if(!pickup.isBlank())body.append(reviewFull(reviewField(pickupLabel,pickup,"pickup",false),"15px 16px 8px"));
        if(!destination.isBlank())body.append(reviewFull(reviewField(destinationLabel,destination,"destination",false),"6px 16px 15px"));
        if((pickup.isBlank()&&destination.isBlank())||(!f.get("routeValue").isBlank()&&!f.get("routeValue").equals(t.getOrDefault("route",""))))body.append(reviewFull(reviewField(f,"route","pickup"),"12px 16px"));
        Map<String,String> display=new HashMap<>(f);
        if("Pickup".equals(display.get("pickupLabel")))display.put("pickupLabel","Pickup date & time");
        body.append("<tr><td style='border-top:1px solid #DCE5ED;'><table role='presentation' width='100%' cellpadding='0' cellspacing='0' style='table-layout:fixed;'>")
            .append(reviewRow(reviewField(display,"pickup","calendar"),reviewField(f,"journeyType","trip")))
            .append(reviewRow(reviewField(f,"passengers","passengers"),reviewField(f,"purpose","purpose")))
            .append(reviewRow(reviewField(f,"return","calendar"),reviewField(f,"journeyLeg","trip")));
        body.append(reviewRow(reviewField(f,"vehicle","vehicle"),reviewField(f,"driver","requester")))
            .append(reviewRow(reviewField(f,"driverPhone","phone"),""))
            .append(reviewRow(reviewField(f,"reason","info"),reviewField(f,"status","info")))
            .append(reviewRow(reviewField(f,"proposedPickup","calendar"),reviewField(f,"proposedReturn","calendar")))
            .append(reviewRow(reviewField(f,"deadline","calendar"),""));
        body.append("</table></td></tr></table>");
        String requester=reviewField(f,"requester","requester"),email=reviewField(f,"requesterEmail","email"),manager=reviewField(f,"manager","email");
        if(!requester.isBlank()||!email.isBlank()||!manager.isBlank()){
            body.append(REVIEW_GAP).append(REVIEW_TABLE).append(reviewTitle("Requester & approver"))
                .append("<tr><td><table role='presentation' width='100%' cellpadding='0' cellspacing='0' style='table-layout:fixed;'>")
                .append(reviewRow(requester,email)).append(reviewRow(manager,""));
            body.append("</table></td></tr></table>");
        }
        int count=Integer.parseInt(t.getOrDefault("passengerCount","0"));
        if(count>0&&!f.get("passengerListTitle").isBlank()){body.append(REVIEW_GAP).append("<table width='100%' cellpadding='0' cellspacing='0' style='border:1px solid #DCE5ED;border-collapse:collapse;font-family:Arial,Helvetica,sans-serif;font-size:13px;line-height:18px;'>")
            .append("<tr><td colspan='3' bgcolor='#F0F5F9' style='padding:9px 16px;'><table role='presentation' cellpadding='0' cellspacing='0'><tr><td width='26'>").append(reviewIcon("passengers")).append("</td><td style='font-size:11px;font-weight:bold;color:#315D7B;letter-spacing:.65px;'>").append(plain(f.get("passengerListTitle").toUpperCase(Locale.ROOT))).append("</td></tr></table></td></tr>")
            .append("<tr bgcolor='#F9FBFC' style='color:#5F7185;font-size:11px;'><th align='left' style='padding:8px 12px;font-weight:normal;'>No.</th><th align='left' style='padding:8px 12px;font-weight:normal;'>Full name</th><th align='left' style='padding:8px 12px;font-weight:normal;'>Department</th></tr>");
            for(int n=0;n<count;n++){String name=t.getOrDefault("passengerName."+n,""),department=t.getOrDefault("passengerDepartment."+n,"");body.append("<tr><td width='44' style='padding:10px 12px;border-top:1px solid #E1E8EF;'>").append(n+1).append("</td><td style='padding:10px 12px;border-top:1px solid #E1E8EF;'>").append(plain(name)).append("</td><td width='112' style='padding:10px 12px;border-top:1px solid #E1E8EF;'>").append(department.isBlank()?"—":plain(department)).append("</td></tr>");}
            body.append("</table>");
        }
        String additional=t.getOrDefault("additionalTripDetails","");
        if(!additional.isBlank())body.append(REVIEW_GAP).append(REVIEW_TABLE).append(reviewTitle("Additional trip details")).append("<tr><td style='padding:12px 16px;font-size:13px;line-height:21px;'>").append(CarLocationMailDisplay.additional(DisplayDateTime.inText(additional))).append("</td></tr></table>");
        return body.toString();
    }
    private static String reviewAction(String event,String url,String button){
        if(button.isBlank())return "";
        if(!validUrl(url))return "<p style='font-size:13px;color:#795018;'>Review link unavailable. Open "+(EVENTS.stream().filter(e->e.id().equals(event)).findFirst().map(e->switch(e.audience()){case "Admin" -> "Car Assignments";case "Manager" -> "Manager Approvals";default -> "My Car Requests";}).orElse("Car Booking"))+" on the internal Car Booking System or contact IT.</p>";
        String href=esc(url), text=esc(button);
        return "<table role='presentation' width='100%' cellspacing='0' cellpadding='0'><tr><td align='center' style='padding:23px 0 18px;'>"+
            "<!--[if mso]><v:roundrect xmlns:v='urn:schemas-microsoft-com:vml' xmlns:w='urn:schemas-microsoft-com:office:word' href='"+href+"' style='height:44px;v-text-anchor:middle;width:220px;' arcsize='9%' stroke='f' fillcolor='#17588C'><w:anchorlock/><center style='color:#FFFFFF;font-family:Arial,sans-serif;font-size:14px;font-weight:bold;'>"+text+" &#8250;</center></v:roundrect><![endif]-->"+
            "<!--[if !mso]><!--><table role='presentation' cellspacing='0' cellpadding='0'><tr><td align='center' valign='middle' width='220' height='44' bgcolor='#17588C' style='height:44px;line-height:44px;border-radius:4px;mso-padding-alt:0;'><a href='"+href+"' class='cta' style='display:block;line-height:44px;color:#FFFFFF!important;text-decoration:none!important;font-family:Arial,Helvetica,sans-serif;font-size:14px;font-weight:bold;'><span style='color:#FFFFFF!important;text-decoration:none;'><font color='#FFFFFF'>"+text+"&nbsp; &#8250;</font></span></a></td></tr></table><!--<![endif]--></td></tr></table>";
    }
    private static String wrapReview(String event,Map<String,String> f,Map<String,String> t,String status,String color){
        String intro=f.get("intro");String previous=t.getOrDefault("requesterName","")+" submitted a car request. Sign in to approve or reject.";
        if("MANAGER_REVIEW".equals(event)&&intro.equals(previous))intro=t.getOrDefault("requesterName","")+" submitted a car request. Please review the details below.";
        String footer=f.get("footer").isBlank()?"":"<tr><td align='center' bgcolor='#F7F9FB' style='padding:15px 24px;border-top:1px solid #DCE5ED;color:#708196;font-size:11px;line-height:16px;'>"+plain(f.get("footer"))+"</td></tr>";
        Map<String,String> slots=Map.ofEntries(Map.entry("BRAND_TITLE",plain(f.get("brandTitle"))),Map.entry("BRAND_SUBTITLE",plain(f.get("brandSubtitle"))),Map.entry("STATUS",plain(status.replace('_',' '))),Map.entry("STATUS_COLOR",status.equals("PENDING_APPROVAL")?"#93600E":color),Map.entry("STATUS_BG",switch(status){case "APPROVED","ASSIGNED","COMPLETED"->"#EAF6EF";case "REJECTED","CANCELLED","UNABLE_TO_ASSIGN"->"#FCEEEE";case "PENDING_APPROVAL","PENDING_ASSIGNMENT"->"#FFF2DA";default->"#EEF4F8";}),Map.entry("HEADING",plain(f.get("heading"))),Map.entry("INTRO",plain(f.get("greeting"))+(f.get("greeting").isBlank()?"":"<br>")+plain(intro)),Map.entry("DETAILS",reviewDetails(f,t)),Map.entry("OUTRO",block("p","margin:14px 0 0;font-size:13px;line-height:21px;color:#4F6072;",f.get("outro"))),Map.entry("ACTION",reviewAction(event,f.get("buttonUrl"),f.get("buttonText"))),Map.entry("FOOTER",footer),Map.entry("NETWORK",f.get("buttonText").isBlank()?"":networkNote()));
        String template=new String(reviewResource("car-review-template.html"),java.nio.charset.StandardCharsets.UTF_8);
        return Pattern.compile("@@([A-Z_]+)@@").matcher(template).replaceAll(m->Matcher.quoteReplacement(slots.getOrDefault(m.group(1),"")));
    }
    private static String networkNote(){return "<table role='presentation' width='100%' cellspacing='0' cellpadding='0' bgcolor='#EEF4F8'><tr><td width='3' bgcolor='#7A9DB9' style='font-size:0;'>&nbsp;</td><td width='34' valign='top' style='padding:13px 0 13px 12px;'>"+reviewIcon("network")+"</td><td valign='top' style='padding:12px 14px 12px 0;color:#465D70;font-size:12px;line-height:18px;'><strong style='color:#254D6B;'>Internal Network Required</strong><br>Connect to the Youngone internal network and sign in with your company account to review this request.</td></tr></table>";}
    public static Rendered test(String name){
        Map<String,String> f=defaults("SUBMITTED");f.put("heading","Email configuration");f.put("greeting","Dear "+val(name)+",");f.put("intro","This test email confirms the configured SMTP sender is working.");f.put("outro","No car request was created or changed.");f.put("buttonText","");return new Rendered("[Car Booking] Test email",wrap(f,"TEST MESSAGE","#2563EB",""));
    }
    private static String wrap(Map<String,String> f,String status,String color,String details){
        return "<!doctype html><html><head><meta charset='UTF-8'><meta name='viewport' content='width=device-width,initial-scale=1'></head>"+
                "<body style='margin:0;padding:0;background-color:#F3F6FA;font-family:Arial,Helvetica,sans-serif;color:#27384A;'>"+
                "<table role='presentation' width='100%' cellspacing='0' cellpadding='0' border='0' bgcolor='#F3F6FA' style='width:100%;border-collapse:collapse;background-color:#F3F6FA;'>"+
                "<tr><td align='center' style='padding:24px 12px;'>"+
                "<!--[if mso]><table role='presentation' width='580' align='center' cellspacing='0' cellpadding='0' border='0'><tr><td><![endif]-->"+
                "<table role='presentation' width='580' cellspacing='0' cellpadding='0' border='0' bgcolor='#FFFFFF' style='width:100%;max-width:580px;border-collapse:collapse;background-color:#FFFFFF;border:1px solid #E0E7EF;'>"+
                "<tr><td bgcolor='#153A5B' style='padding:19px 25px;background-color:#153A5B;color:#FFFFFF;'>"+
                "<table role='presentation' cellspacing='0' cellpadding='0' border='0'><tr>"+
                "<td width='39' height='39' bgcolor='#FFFFFF' align='center' valign='middle' style='width:39px;height:39px;background:#FFFFFF;border-radius:4px;'>"+
                "<img src='cid:"+BRAND_ICON_CID+"' alt='Car' width='33' height='33' style='width:33px;height:33px;display:block;margin:0 auto;border:0;outline:none;text-decoration:none;'>"+
                "</td><td style='padding-left:12px;color:#FFFFFF;'>"+block("div","font-size:15px;font-weight:700;letter-spacing:0.3px;color:#FFFFFF;",f.get("brandTitle"))+
                block("div","font-size:11px;color:#C8D9E8;margin-top:4px;",f.get("brandSubtitle"))+"</td></tr></table></td></tr>"+
                "<tr><td style='padding:24px 27px 20px;'>"+
                block("div","font-size:23px;line-height:1.25;font-weight:700;color:#153A5B;margin-bottom:12px;",f.get("heading"))+
                "<table role='presentation' cellspacing='0' cellpadding='0' border='0' width='100%' style='border-collapse:collapse;margin:0 0 20px;'>"+
                "<tr><td align='center' valign='middle' bgcolor='#F8FAFD' style='padding:12px 14px;border-left:4px solid "+color+";background-color:#F8FAFD;color:"+color+";font-size:12px;font-weight:700;letter-spacing:0.2px;text-align:center;vertical-align:middle;'>"+plain(status)+"</td></tr></table>"+
                block("p","margin:0 0 11px;font-size:14px;line-height:1.5;color:#27384A;",f.get("greeting"))+
                block("p","margin:0 0 21px;font-size:14px;line-height:1.65;color:#27384A;",f.get("intro"))+details+
                block("p","margin:17px 0 0;font-size:13px;line-height:1.6;color:#526578;",f.get("outro"))+buttonHtml(f.get("buttonUrl"),f.get("buttonText"))+"</td></tr>"+
                (f.get("footer").isBlank()?"":"<tr><td bgcolor='#F8FAFC' style='padding:15px 24px;text-align:center;border-top:1px solid #E7EDF3;background:#F8FAFC;'>"+block("p","margin:0;font-size:11px;color:#8493A7;line-height:1.6;",f.get("footer"))+"</td></tr>")+
                "</table><!--[if mso]></td></tr></table><![endif]--></td></tr></table></body></html>";
    }
}
