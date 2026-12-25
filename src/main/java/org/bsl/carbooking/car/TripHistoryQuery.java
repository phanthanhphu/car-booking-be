package org.bsl.carbooking.car;

import java.util.*;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bsl.carbooking.exception.AppException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/** Page vehicle movements, retaining every original booking for per-request actions. */
@Component
final class TripHistoryQuery {
    private final MongoTemplate mongo;
    TripHistoryQuery(MongoTemplate mongo){this.mongo=mongo;}

    private static final List<String> TRIPS=List.of("ASSIGNED","IN_PROGRESS","COMPLETED");
    private static final List<String> CLOSED=List.of("COMPLETED","CANCELLED","REJECTED","UNABLE_TO_ASSIGN");
    private static final List<String> SEARCH=List.of("requesterName","requesterEmail","managerEmail","pickupLocation",
        "destination","purpose","assignedVehiclePlate","assignedDriverName","tripId");
    private static Document op(String key,Object value){return new Document(key,value);}
    private static Document fallback(String field,Object value){return op("$ifNull",List.of("$"+field,value));}
    private static Document match(String status){
        return switch(status){
            case "ALL" -> new Document();
            case "CLOSED" -> op("status",op("$in",CLOSED));
            case "WAITING" -> op("status",op("$in",List.of("PENDING_APPROVAL","APPROVED","PENDING_ASSIGNMENT")));
            case "ASSIGNED","DISPATCH_DRAFT","PENDING_DISPATCH_APPROVAL" -> {
                String reserved=CarBookingRepository.RESERVED, submitted=CarBookingRepository.SUBMITTED;
                String clause=switch(status){
                    case "ASSIGNED" -> "{'$nor':["+reserved+"]}";
                    case "DISPATCH_DRAFT" -> "{'$and':["+reserved+",{'$nor':["+submitted+"]}]}";
                    default -> submitted;
                };
                yield Document.parse(clause).append("status","ASSIGNED");
            }
            default -> {
                try{yield op("status",CarBookingStatus.valueOf(status).name());}
                catch(IllegalArgumentException e){throw AppException.badRequest("INVALID_STATUS","Invalid history status.");}
            }
        };
    }
    private static Document historyKey(){
        // Cancelled passengers can still carry a former tripId. Never count them as riders.
        var moving=op("$in",List.of("$status",TRIPS));
        var id=op("$toString","$_id");
        var trip=op("$trim",op("input",fallback("tripId","")));
        return op("trip",moving).append("key",op("$cond",List.of(moving,
            op("$cond",List.of(op("$eq",List.of(trip,"")),id,trip)),id)));
    }
    record ClosedCounts(long legs,long entries,long trips){}
    ClosedCounts closedCounts(){
        var counts=op("_id",null).append("legs",op("$sum","$legs")).append("entries",op("$sum",1))
            .append("trips",op("$sum",op("$cond",List.of("$_id.trip",1,0))));
        var stages=List.of(op("$match",match("CLOSED")),op("$group",op("_id",historyKey())
            .append("legs",op("$sum",1))),op("$group",counts));
        var result=mongo.getCollection(mongo.getCollectionName(CarBooking.class)).aggregate(stages).allowDiskUse(true).first();
        if(result==null)return new ClosedCounts(0,0,0);
        return new ClosedCounts(((Number)result.get("legs")).longValue(),((Number)result.get("entries")).longValue(),
            ((Number)result.get("trips")).longValue());
    }
    static List<Document> pipeline(int page,int size,String status,String q,String order,String collection){
        if(page<0||!List.of(5,10,20,50).contains(size))throw AppException.badRequest("INVALID_PAGE","Invalid page or page size.");
        String term=q==null?"":q.trim();
        if(term.length()>200)throw AppException.badRequest("INVALID_SEARCH","Search is too long.");
        Object priority=switch(order){
            case "activity" -> fallback("lastActionAt",fallback("updatedAt","$createdAt"));
            case "schedule" -> "$pickupAt";
            case "created" -> "$createdAt";
            default -> throw AppException.badRequest("INVALID_SORT","Unknown booking order.");
        };
        List<Document> stages=new ArrayList<>();
        stages.add(op("$match",match(status)));
        var key=historyKey();
        var group=op("_id",key).append("ids",op("$push","$_id"))
            .append("priority",op("$max",priority)).append("created",op("$max","$createdAt"));
        if(!term.isEmpty()){
            var any=SEARCH.stream().map(field->op("$regexMatch",op("input",fallback(field,""))
                .append("regex",Pattern.quote(term)).append("options","i"))).toList();
            group.append("hit",op("$max",op("$or",any)));
        }
        stages.add(op("$group",group));
        if(!term.isEmpty())stages.add(op("$match",op("hit",true)));
        stages.add(op("$sort",op("priority",-1).append("created",-1).append("_id.key",-1).append("_id.trip",-1)));
        // Only IDs for this page enter the facet result. Load full documents after paging.
        stages.add(op("$facet",op("totals",List.of(op("$group",op("_id",null).append("n",op("$sum",1))
            .append("trips",op("$sum",op("$cond",List.of("$_id.trip",1,0))))))).append("rows",List.of(
            op("$skip",(long)page*size),op("$limit",size)))));
        stages.add(op("$unwind",op("path","$rows").append("preserveNullAndEmptyArrays",true)));
        stages.add(op("$lookup",op("from",collection).append("localField","rows.ids")
            .append("foreignField","_id").append("as","members")));
        return stages;
    }
    TripPage read(int page,int size,String status,String q,String order){
        String name=mongo.getCollectionName(CarBooking.class);
        var pipeline=pipeline(page,size,status,q,order,name);
        var rows=new ArrayList<Entry>();
        long count=0,trips=0;
        try(var cursor=mongo.getCollection(name).aggregate(pipeline).allowDiskUse(true).iterator()){
            while(cursor.hasNext()){
                var doc=cursor.next();
                var totals=doc.getList("totals",Document.class);
                if(!totals.isEmpty()){
                    count=((Number)totals.get(0).get("n")).longValue();
                    trips=((Number)totals.get(0).get("trips")).longValue();
                }
                var row=doc.get("rows",Document.class);
                if(row==null)continue;
                var key=row.get("_id",Document.class);
                var members=doc.getList("members",Document.class).stream()
                    .map(d->mongo.getConverter().read(CarBooking.class,d)).map(DispatchVisibility::internalView).toList();
                if(!members.isEmpty())rows.add(new Entry(key.getString("key"),key.getBoolean("trip"),members));
            }
        }
        return new TripPage(rows,count,trips);
    }
    public record Entry(String key,boolean trip,List<CarBooking> members){}
    public record TripPage(List<Entry> rows,long totalElements,long tripCount){}
}
