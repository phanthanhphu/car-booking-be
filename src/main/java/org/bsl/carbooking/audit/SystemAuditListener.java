package org.bsl.carbooking.audit;

import java.time.Instant;
import java.lang.ref.WeakReference;
import java.util.*;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.event.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Observes synchronous Spring Data Mongo save/insert/delete events for active business collections.
 * Raw driver/bulk update operations do not publish these events. Existing booking history is retained.
 * When the caller uses a Mongo transaction, the audit insert joins it through MongoTemplate.
 */
@Component
public class SystemAuditListener extends AbstractMongoEventListener<Object> {
    public static final String COLLECTION="system_audit_logs";
    public static final Set<String> TRACKED=Set.of("car_trip_timelines","car_bookings","car_vehicles","car_drivers","car_locations","car_location_suggestions","car_recurring_schedules","users","employee_directory","mail_settings","mail_sender_identities","mail_template_customizations","notifications","mail_outbox");
    private static final Logger LOG=LoggerFactory.getLogger(SystemAuditListener.class);
    private final ObjectProvider<MongoTemplate> provider;
    private record Actor(String username,String id,String name,String path,AuditOperation operation){}
    private record SaveState(String collection,WeakReference<Document> document,Document before,Actor actor){}
    private record DeleteState(String collection,List<Document> before,Actor actor){}
    private final ThreadLocal<List<SaveState>> saves=ThreadLocal.withInitial(ArrayList::new);
    private final ThreadLocal<DeleteState> deletes=new ThreadLocal<>();
    public SystemAuditListener(ObjectProvider<MongoTemplate> provider){this.provider=provider;}
    private MongoTemplate mongo(){return provider.getObject();}
    private Document find(String collection,Object id){return id==null?null:mongo().execute(collection,c->c.find(new Document("_id",id)).first());}
    private Actor actor(){
        var auth=SecurityContextHolder.getContext().getAuthentication();
        String username=auth!=null&&auth.isAuthenticated()&&!(auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)?auth.getName():RequestContextHolder.getRequestAttributes()!=null?"UNAUTHENTICATED":"SYSTEM";
        String path=RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes r?r.getRequest().getMethod()+" "+r.getRequest().getRequestURI():"BACKGROUND";
        Document user=("SYSTEM".equals(username)||"UNAUTHENTICATED".equals(username))?null:mongo().execute("users",c->c.find(new Document("username",username)).projection(new Document("fullName",1)).first());
        AuditOperation operation=AuditOperation.background();
        if(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes r){
            var request=r.getRequest();
            String key=AuditOperation.class.getName();
            synchronized(request){
                operation=(AuditOperation)request.getAttribute(key);
                if(operation==null){
                    Object handler=request.getAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
                    String name=handler instanceof org.springframework.web.method.HandlerMethod h?h.getMethod().getName():request.getMethod();
                    operation=AuditOperation.create(name,AuditOperation.primary(request.getRequestURI()));
                    request.setAttribute(key,operation);
                }
            }
        }
        return new Actor(username,user==null?null:String.valueOf(user.get("_id")),user==null?username:Objects.toString(user.get("fullName"),username),path,operation);
    }
    @Override public void onBeforeSave(BeforeSaveEvent<Object> event){
        String collection=event.getCollectionName();if(collection==null||!TRACKED.contains(collection))return;
        Document doc=event.getDocument();if(doc==null)return;
        var pending=saves.get();pending.removeIf(x->x.document().get()==null);
        pending.add(new SaveState(collection,new WeakReference<>(doc),find(collection,doc.get("_id")),actor()));
    }
    @Override public void onAfterSave(AfterSaveEvent<Object> event){
        if(event.getCollectionName()==null||!TRACKED.contains(event.getCollectionName()))return;
        Document doc=event.getDocument();if(doc==null)return;
        var pending=saves.get();SaveState state=pending.stream().filter(x->x.collection().equals(event.getCollectionName())&&x.document().get()==doc).findFirst().orElse(null);
        pending.removeIf(x->x==state||x.document().get()==null);if(pending.isEmpty())saves.remove();
        if(state==null){LOG.error("Missing audit before-save snapshot for {}",event.getCollectionName());return;}
        write(state.collection(),doc.get("_id"),state.before()==null?"CREATE":"UPDATE",state.actor(),state.before(),doc);
    }
    @Override public void onBeforeDelete(BeforeDeleteEvent<Object> event){
        if(event.getCollectionName()==null||!TRACKED.contains(event.getCollectionName()))return;
        deletes.remove();Document query=event.getDocument();if(query==null)return;
        var mapper=new org.springframework.data.mongodb.core.convert.QueryMapper(mongo().getConverter());
        Document mapped=mapper.getMappedObject(query,mongo().getConverter().getMappingContext().getPersistentEntity(event.getType()));
        // Capture matched documents before deletion. The existing reset endpoint may delete multiple bookings.
        List<Document> before=mongo().execute(event.getCollectionName(),c->c.find(mapped).into(new ArrayList<Document>()));
        deletes.set(new DeleteState(event.getCollectionName(),before,actor()));
    }
    @Override public void onAfterDelete(AfterDeleteEvent<Object> event){
        if(event.getCollectionName()==null||!TRACKED.contains(event.getCollectionName()))return;
        DeleteState state=deletes.get();deletes.remove();if(state==null||!state.collection().equals(event.getCollectionName())){LOG.error("Missing audit before-delete snapshot for {}",event.getCollectionName());return;}
        for(Document doc:state.before())if(find(state.collection(),doc.get("_id"))==null)write(state.collection(),doc.get("_id"),"DELETE",state.actor(),doc,null);
    }
    private void write(String collection,Object id,String action,Actor actor,Document before,Document after){
        List<AuditDiff.Change> diff=AuditDiff.between(before,after);if(diff.isEmpty()&&"UPDATE".equals(action))return;
        List<Document> changes=diff.stream().map(c->new Document("field",c.field()).append("before",c.before()).append("after",c.after())).toList();
        Document log=new Document("createdAt",Date.from(Instant.now())).append("collection",collection).append("entityId",Objects.toString(id,""))
            .append("action",action).append("actorUsername",actor.username()).append("actorId",actor.id()).append("actorName",actor.name()).append("request",actor.path()).append("changes",changes);
        if(actor.operation()!=null)log.append("operationId",actor.operation().id()).append("operationName",actor.operation().name()).append("operationPriority",actor.operation().priority(collection));
        try{mongo().insert(log,COLLECTION);}catch(RuntimeException e){LOG.error("Audit insert failed for collection {} action {}",collection,action);throw e;}
    }
}
