package org.bsl.carbooking.car;

import com.mongodb.client.result.DeleteResult;
import org.bsl.carbooking.model.AppNotification;
import org.bsl.carbooking.model.MailOutboxMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class CarBookingWriteGateResetTest {
  @Test void deletesOnlyBookingCollectionsAndScopedSharedRows(){
    MongoTemplate mongo=mock(MongoTemplate.class);
    CarBookingWriteGate gate=new CarBookingWriteGate(mongo,mock(MongoDatabaseFactory.class),false,false);
    when(mongo.remove(any(Query.class),eq(CarBooking.class))).thenReturn(DeleteResult.acknowledged(3));
    when(mongo.remove(any(Query.class),eq(CarAuditEvent.class))).thenReturn(DeleteResult.acknowledged(4));
    when(mongo.remove(any(Query.class),eq(AppNotification.class))).thenReturn(DeleteResult.acknowledged(5));
    when(mongo.remove(any(Query.class),eq(MailOutboxMessage.class))).thenReturn(DeleteResult.acknowledged(6));
    assertEquals(new CarBookingService.TestResetResult(3,4,5,6),gate.execute(gate::clearTestBookingData));
    ArgumentCaptor<Query> booking=ArgumentCaptor.forClass(Query.class),history=ArgumentCaptor.forClass(Query.class),notification=ArgumentCaptor.forClass(Query.class),email=ArgumentCaptor.forClass(Query.class);
    verify(mongo).remove(booking.capture(),eq(CarBooking.class));
    verify(mongo).remove(history.capture(),eq(CarAuditEvent.class));
    verify(mongo).remove(notification.capture(),eq(AppNotification.class));
    verify(mongo).remove(email.capture(),eq(MailOutboxMessage.class));
    assertTrue(booking.getValue().getQueryObject().isEmpty());assertTrue(history.getValue().getQueryObject().isEmpty());
    assertEquals("CAR_BOOKING",notification.getValue().getQueryObject().get("entityType"));
    assertEquals(2,email.getValue().getQueryObject().size());
    assertTrue(email.getValue().getQueryObject().toString().contains("^car:"));
    assertTrue(email.getValue().getQueryObject().toString().contains("^CAR_"));
    verifyNoMoreInteractions(mongo);
  }
}
