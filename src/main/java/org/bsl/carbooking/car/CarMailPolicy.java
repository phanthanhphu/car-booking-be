package org.bsl.carbooking.car;

import java.util.*;

/** Groups notification intents only within a single successful business operation. */
final class CarMailPolicy {
    private CarMailPolicy() {}
    static String email(String value){return value==null?"":value.trim().toLowerCase(Locale.ROOT);}
    static boolean sameEmail(String a,String b){return !email(a).isEmpty()&&email(a).equals(email(b));}
    static String family(String event){return switch(event){
        case "ASSIGNED","PASSENGER_ASSIGNED","DISPATCH_APPROVED" -> "ASSIGNED";
        case "CANCELLED","UNABLE_TO_ASSIGN","CANCELLED_MANAGER","CANCELLED_ADMIN","PASSENGER_CANCELLED" -> "CANCELLED";
        case "PASSENGER_LIST_CHANGED","PASSENGER_REMOVED" -> "PASSENGER_REMOVAL";
        case "SCHEDULE_UPDATED","PASSENGER_SCHEDULE_UPDATED" -> "SCHEDULE_UPDATED";
        default -> event;
    };}
    static int priority(String event){return event.startsWith("PASSENGER_")?2:event.equals("DISPATCH_APPROVED")||event.endsWith("_ADMIN")||event.endsWith("_MANAGER")?1:0;}
    static boolean related(String id,String parent,String trip,String otherId,String otherParent,String otherTrip){
        String journey=parent==null?id:parent,otherJourney=otherParent==null?otherId:otherParent;
        return (journey!=null&&journey.equals(otherJourney))||(trip!=null&&!trip.isBlank()&&trip.equals(otherTrip));
    }
    static boolean assignmentHistory(String event,String subject,String body){
        if("CAR_PASSENGER_ASSIGNED".equals(event)||"CAR_ASSIGNED".equals(event))return true;
        if(!"CAR_PASSENGER_UPDATE".equals(event))return false;
        String text=((subject==null?"":subject)+" "+(body==null?"":body)).toLowerCase(Locale.ROOT);
        return text.contains("shared car and driver confirmed"); // identifiable pre-upgrade template only
    }
}
