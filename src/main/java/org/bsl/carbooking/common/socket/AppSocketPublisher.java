package org.bsl.carbooking.common.socket;

import org.springframework.stereotype.Component;
import java.time.Instant;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class AppSocketPublisher {
    private final AppEventSocketHandler handler;
    public AppSocketPublisher(AppEventSocketHandler handler){this.handler=handler;}
    public void publish(String type){
        String safe = type == null ? "DATA_CHANGED" : type.replaceAll("[^A-Z0-9_]", "");
        if(TransactionSynchronizationManager.isActualTransactionActive() && TransactionSynchronizationManager.isSynchronizationActive()){
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void afterCommit(){broadcast(safe);}
            });return;
        }
        broadcast(safe);
    }
    private void broadcast(String safe){
        handler.broadcast("{\"type\":\""+safe+"\",\"at\":\""+ Instant.now()+"\"}");
    }
}
