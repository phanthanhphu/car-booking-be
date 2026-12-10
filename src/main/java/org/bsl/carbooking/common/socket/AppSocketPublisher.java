package org.bsl.carbooking.common.socket;

import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class AppSocketPublisher {
    private final AppEventSocketHandler handler;
    public AppSocketPublisher(AppEventSocketHandler handler){this.handler=handler;}
    public void publish(String type){
        String safe = type == null ? "DATA_CHANGED" : type.replaceAll("[^A-Z0-9_]", "");
        if (safe.isEmpty()) return;
        if(TransactionSynchronizationManager.isActualTransactionActive() && TransactionSynchronizationManager.isSynchronizationActive()){
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                if (sync instanceof Pending pending && pending.owner == this) { pending.types.add(safe); return; }
            }
            Pending pending = new Pending(this); pending.types.add(safe);
            TransactionSynchronizationManager.registerSynchronization(pending); return;
        }
        broadcast(safe);
    }
    private static final class Pending implements TransactionSynchronization {
        final AppSocketPublisher owner;
        final Set<String> types = new LinkedHashSet<>();
        Pending(AppSocketPublisher owner) { this.owner = owner; }
        @Override public void afterCommit(){ types.forEach(owner::broadcast); }
    }
    private void broadcast(String safe){
        handler.broadcast("{\"type\":\""+safe+"\",\"at\":\""+ Instant.now()+"\"}");
    }
}
