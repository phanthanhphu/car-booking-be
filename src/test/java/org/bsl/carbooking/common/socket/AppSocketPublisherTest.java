package org.bsl.carbooking.common.socket;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class AppSocketPublisherTest {
    @Test void publishesOncePerCategoryAfterCommit() {
        var handler=mock(AppEventSocketHandler.class);
        var publisher=new AppSocketPublisher(handler);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            publisher.publish("CAR_BOOKING_CHANGED");
            publisher.publish("CAR_BOOKING_CHANGED");
            publisher.publish("CAR_RESOURCE_CHANGED");
            verifyNoInteractions(handler);
            var callbacks=TransactionSynchronizationManager.getSynchronizations();
            assertEquals(1,callbacks.size());
            callbacks.forEach(TransactionSynchronization::afterCommit);
            verify(handler).broadcast(contains("\"type\":\"CAR_BOOKING_CHANGED\""));
            verify(handler).broadcast(contains("\"type\":\"CAR_RESOURCE_CHANGED\""));
            verifyNoMoreInteractions(handler);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
    @Test void rollbackDoesNotPublish() {
        var handler=mock(AppEventSocketHandler.class);
        var publisher=new AppSocketPublisher(handler);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            publisher.publish("CAR_BOOKING_CHANGED");
            TransactionSynchronizationManager.getSynchronizations().forEach(s->s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            verifyNoInteractions(handler);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
    @Test void standaloneWritesPublishImmediately() {
        var handler=mock(AppEventSocketHandler.class);
        new AppSocketPublisher(handler).publish("CAR_BOOKING_CHANGED");
        verify(handler).broadcast(contains("\"type\":\"CAR_BOOKING_CHANGED\""));
    }
}
