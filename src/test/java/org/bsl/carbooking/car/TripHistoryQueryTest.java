package org.bsl.carbooking.car;

import java.util.List;
import org.bson.Document;
import org.bsl.carbooking.exception.AppException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TripHistoryQueryTest {
    @Test void searchPreservesAllMembersAndPagesGroups(){
        var stages=TripHistoryQuery.pipeline(2,10,"CLOSED",".*","activity","car_bookings");
        assertEquals(List.of("$match","$group","$match","$sort","$facet","$unwind","$lookup"),
            stages.stream().map(d->d.keySet().iterator().next()).toList());
        var group=stages.get(1).get("$group",Document.class);
        assertEquals(new Document("$push","$_id"),group.get("ids"));
        assertTrue(group.get("hit").toString().contains(java.util.regex.Pattern.quote(".*")));
        var rows=stages.get(4).get("$facet",Document.class).getList("rows",Document.class);
        assertEquals(List.of(new Document("$skip",20L),new Document("$limit",10)),rows);
        assertEquals("rows.ids",stages.get(6).get("$lookup",Document.class).getString("localField"));
    }
    @Test void filtersUseValidDocumentsAndRestrictUnknownOptions(){
        for(String s:List.of("ALL","WAITING","DISPATCH_DRAFT","PENDING_DISPATCH_APPROVAL","ASSIGNED","COMPLETED"))
            assertDoesNotThrow(()->{TripHistoryQuery.pipeline(0,10,s,"","activity","car_bookings");});
        assertThrows(AppException.class,()->TripHistoryQuery.pipeline(-1,10,"ALL","","activity","car_bookings"));
        assertThrows(AppException.class,()->TripHistoryQuery.pipeline(0,999,"ALL","","activity","car_bookings"));
        assertThrows(AppException.class,()->TripHistoryQuery.pipeline(0,10,"UNKNOWN","","activity","car_bookings"));
        assertThrows(AppException.class,()->TripHistoryQuery.pipeline(0,10,"ALL","","unknown","car_bookings"));
        assertThrows(AppException.class,()->TripHistoryQuery.pipeline(0,10,"ALL","x".repeat(201),"activity","car_bookings"));
    }
}
