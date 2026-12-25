package org.bsl.carbooking.car;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

/** Index the time of the business action, including actions which only append audit events. */
@Component
public class BookingActivity implements ApplicationRunner {
    private final MongoTemplate mongo;
    public BookingActivity(MongoTemplate mongo){this.mongo=mongo;}

    // A second repository save would invalidate merge and approval versions.
    // Use a monotonic, metadata-only update within the existing Mongo session.
    void record(CarBooking booking,LocalDateTime at){
        if(at==null||booking.id==null)return;
        if(booking.lastActionAt!=null&&!at.isAfter(booking.lastActionAt))return;
        Object key=ObjectId.isValid(booking.id)?new ObjectId(booking.id):booking.id;
        setMax(key,at);
        booking.lastActionAt=at;
    }
    private void setMax(Object key,LocalDateTime at){
        Object date=mongo.getConverter().convertToMongoType(at);
        mongo.execute(CarBooking.class,collection->collection.updateOne(new Document("_id",key),
            new Document("$max",new Document("lastActionAt",date))));
    }

    // Read legacy rows in bounded pages. Preserve the original BSON _id type.
    @Override public void run(ApplicationArguments args){
        // Mongo range comparisons are type-bracketed. Return legs use string ids.
        backfill(2);
        backfill(7);
    }
    private void backfill(int bsonType){
        String collection=mongo.getCollectionName(CarBooking.class);
        Object offset=null;
        while(true){
            Criteria missing=Criteria.where("lastActionAt").is(null).and("_id").type(bsonType);
            if(offset!=null)missing.gt(offset);
            Query q=Query.query(missing).with(org.springframework.data.domain.Sort.by("_id")).limit(250);
            q.fields().include("_id").include("createdAt").include("updatedAt");
            var rows=mongo.find(q,Document.class,collection);
            if(rows.isEmpty())break;
            Map<String,LocalDateTime> latest=new HashMap<>();
            for(Document row:rows){
                CarBooking b=mongo.getConverter().read(CarBooking.class,row);
                LocalDateTime base=b.updatedAt==null?b.createdAt:b.updatedAt;
                if(base!=null)latest.put(b.id,base);
            }
            var ids=rows.stream().map(r->r.get("_id").toString()).toList();
            Query events=Query.query(Criteria.where("bookingId").in(ids));
            events.fields().include("bookingId").include("createdAt");
            for(CarAuditEvent e:mongo.find(events,CarAuditEvent.class)){
                if(e.createdAt!=null)latest.merge(e.bookingId,e.createdAt,(a,b)->a.isAfter(b)?a:b);
            }
            for(Document row:rows){
                offset=row.get("_id");
                LocalDateTime at=latest.get(offset.toString());
                if(at!=null)setMax(offset,at);
            }
            if(rows.size()<250)break;
        }
    }
}
