package org.bsl.carbooking.audit;

import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.MongoTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in real MongoDB regression. Uses a unique disposable test database. */
@EnabledIfEnvironmentVariable(named="AUDIT_TEST_MONGO_URI", matches=".+")
class SystemAuditGroupingIntegrationTest {
    @Test void oneActionOneRowAndAllDetailsRemainAvailable(){
        String db="audit_group_test_"+UUID.randomUUID().toString().replace("-","");
        try(var client=MongoClients.create(System.getenv("AUDIT_TEST_MONGO_URI"))){
            var mongo=new MongoTemplate(client,db);
            try{
                var controller=new SystemAuditController(mongo);
                var first=AuditOperation.create("create","car_bookings");
                var second=AuditOperation.create("create","car_bookings");
                Date time=new Date();
                insert(mongo,first,"car_bookings","request-1",time);
                for(int i=0;i<6;i++)insert(mongo,first,"notifications","notification-"+i,time);
                for(int i=0;i<2;i++)insert(mongo,first,"mail_outbox","mail-"+i,time);
                insert(mongo,second,"car_bookings","request-2",time);
                var activity=controller.list(0,25,"","","",null,null,"activity");
                assertEquals(2,activity.total());
                var row=activity.rows().stream().filter(r->first.id().equals(r.getString("operationId"))).findFirst().orElseThrow();
                assertEquals("car_bookings",row.getString("collection"));
                assertEquals(9,((Number)row.get("eventCount")).intValue());
                assertEquals(9,controller.changes(row.getString("id"),0,10).total());
                assertEquals(9,controller.changes(row.getString("id"),0,10).rows().size());
                assertEquals(1,controller.list(0,25,"","","notification-3",null,null,"activity").total());
                assertEquals(10,controller.list(0,25,"","","",null,null,"technical").total());
                assertEquals(1,controller.list(0,1,"","","",null,null,"activity").rows().size());
                // A legacy log is never guessed into a group based on equal timestamps.
                insert(mongo,null,"car_bookings","legacy",time);
                insert(mongo,null,"notifications","legacy-notification",time);
                assertEquals(3,controller.list(0,25,"","","",null,null,"activity").total());
                assertEquals(12,controller.list(0,25,"","","",null,null,"technical").total());
            }finally{client.getDatabase(db).drop();}
        }
    }
    private void insert(MongoTemplate mongo,AuditOperation op,String collection,String entityId,Date time){
        Document row=new Document("createdAt",time).append("collection",collection).append("entityId",entityId)
            .append("actorName","Test user").append("actorUsername","test").append("action","CREATE")
            .append("request","POST /api/car-bookings").append("changes",List.of(new Document("field","status").append("before",null).append("after","NEW")));
        if(op!=null)row.append("operationId",op.id()).append("operationName",op.name()).append("operationPriority",op.priority(collection));
        mongo.insert(row,SystemAuditListener.COLLECTION);
    }
}
