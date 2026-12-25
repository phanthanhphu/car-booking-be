package org.bsl.carbooking.car;

import com.mongodb.MongoException;
import org.bson.Document;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.AppNotification;
import org.bsl.carbooking.model.MailOutboxMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.function.Supplier;

/** Optional transaction + database-wide serialization for all Car Booking writes.
 * Every application instance must enable the same setting and use the same Mongo database.
 * A shared document is written BEFORE any scheduling reads, making competing transactions
 * conflict instead of committing two independent bookings for the same resource.
 */
@Component
public class CarBookingWriteGate {
    private static final Logger log=LoggerFactory.getLogger(CarBookingWriteGate.class);
    private static final String COLLECTION="car_booking_write_gate";
    private final MongoTemplate mongo;
    private final TransactionTemplate tx;
    public CarBookingWriteGate(MongoTemplate mongo, MongoDatabaseFactory factory,
            @Value("${app.car-booking.transactions-enabled:false}") boolean enabled,
            @Value("${app.car-booking.require-transactions:false}") boolean required){
        this.mongo=mongo;
        if(required&&!enabled)throw new IllegalStateException("Car booking release requires transactions: enable app.car-booking.transactions-enabled on a MongoDB replica set.");
        if(!enabled){tx=null;log.warn("Car booking transactions disabled: run exactly ONE backend instance.");return;}
        Document hello=mongo.executeCommand(new Document("hello",1));
        if(hello.get("setName")==null && !"isdbgrid".equals(hello.getString("msg")))
            throw new IllegalStateException("Car booking transactions require a MongoDB replica set or compatible sharded cluster.");
        // Create the shared gate before opening transactions; do not reset its counter.
        try{mongo.upsert(gate(),new Update().setOnInsert("revision",0L),COLLECTION);}
        catch(DuplicateKeyException e){if(!mongo.exists(gate(),COLLECTION))throw e;}
        tx=new TransactionTemplate(new MongoTransactionManager(factory));
        log.info("Car booking transaction gate enabled.");
    }
    private Query gate(){return Query.query(Criteria.where("_id").is("global"));}
    // Invoked only inside the same serialized write gate as create/assign/start/end.
    // Never drop collections or delete shared data. Booking mail is identified by
    // BOTH markers written by CarMailService. Already sent messages cannot be recalled.
    CarBookingService.TestResetResult clearTestBookingData(){
        long emails=mongo.remove(Query.query(Criteria.where("eventKey").regex("^car:").and("eventType").regex("^CAR_")),MailOutboxMessage.class).getDeletedCount();
        long notifications=mongo.remove(Query.query(Criteria.where("entityType").is("CAR_BOOKING")),AppNotification.class).getDeletedCount();
        long events=mongo.remove(new Query(),CarAuditEvent.class).getDeletedCount();
        mongo.remove(new Query(),TripTimeline.class);
        mongo.remove(new Query(),JoinProposal.class);
        long bookings=mongo.remove(new Query(),CarBooking.class).getDeletedCount();
        return new CarBookingService.TestResetResult(bookings,events,notifications,emails);
    }
    public <T> T execute(Supplier<T> work){
        if(tx==null){synchronized(this){return work.get();}}
        try{
            return tx.execute(status->{
                var result=mongo.updateFirst(gate(),new Update().inc("revision",1L),COLLECTION);
                if(result.getMatchedCount()!=1)throw new IllegalStateException("Car booking write gate missing; stop and restore the gate.");
                return work.get();
            });
        }catch(RuntimeException failure){
            for(Throwable cause=failure;cause!=null;cause=cause.getCause()){
                if(cause instanceof MongoException m){
                    if(m.hasErrorLabel("UnknownTransactionCommitResult"))throw AppException.conflict("COMMIT_UNKNOWN","The write outcome is uncertain. Refresh and verify the request before retrying.");
                    if(m.hasErrorLabel("TransientTransactionError")||m.getCode()==112)throw AppException.conflict("CONCURRENT_UPDATE","Another operation changed fleet data. Refresh and retry.");
                }
            }
            throw failure;
        }
    }
}
