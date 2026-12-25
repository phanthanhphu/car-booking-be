package org.bsl.carbooking.audit;

import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/audit-logs")
@PreAuthorize("hasRole('ADMIN')")
public class SystemAuditController {
    private final MongoTemplate mongo;
    public SystemAuditController(MongoTemplate mongo){this.mongo=mongo;}
    public record Page(List<Document> rows,long total,int page,int size){}
    private static Document stage(String key,Object value){return new Document(key,value);}
    private static Document dates(String from,String to){
        Document range=new Document();
        ZoneId zone=ZoneId.of("Asia/Ho_Chi_Minh");
        try{
            LocalDate start=from==null||from.isBlank()?null:LocalDate.parse(from);
            LocalDate end=to==null||to.isBlank()?null:LocalDate.parse(to);
            if(start!=null&&end!=null&&start.isAfter(end))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"From date must not be after To date");
            if(start!=null)range.put("$gte",Date.from(start.atStartOfDay(zone).toInstant()));
            if(end!=null)range.put("$lt",Date.from(end.plusDays(1).atStartOfDay(zone).toInstant()));
        }catch(DateTimeException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid date; use YYYY-MM-DD");}
        return range;
    }
    private static Document serialize(Document row){
        row.put("id",Objects.toString(row.remove("_id"),""));
        Date date=row.getDate("createdAt");if(date!=null)row.put("createdAt",date.toInstant().toString());
        return row;
    }
    private Page raw(Query q,int page,int size){
        long total=mongo.count(q,SystemAuditListener.COLLECTION);
        q.with(Sort.by(Sort.Order.desc("createdAt"),Sort.Order.desc("_id"))).skip((long)page*size).limit(size);
        List<Document> rows=mongo.find(q,Document.class,SystemAuditListener.COLLECTION);
        rows.forEach(SystemAuditController::serialize);
        return new Page(rows,total,page,size);
    }
    @GetMapping public Page list(@RequestParam(name="page",defaultValue="0") int page,@RequestParam(name="size",defaultValue="25") int size,
        @RequestParam(name="collection",defaultValue="") String collection,@RequestParam(name="action",defaultValue="") String action,
        @RequestParam(name="search",defaultValue="") String search,@RequestParam(name="from",required=false) String from,@RequestParam(name="to",required=false) String to,
        @RequestParam(name="view",defaultValue="activity") String view){
        int p=Math.max(0,page),s=Math.max(1,Math.min(50,size));
        String term=search.trim();term=term.substring(0,Math.min(150,term.length()));
        Document range=dates(from,to);
        if("technical".equals(view)){
            Query q=new Query();
            if(!collection.isBlank())q.addCriteria(Criteria.where("collection").is(collection));
            if(!action.isBlank())q.addCriteria(Criteria.where("action").is(action));
            if(!term.isBlank()){Pattern pattern=Pattern.compile(Pattern.quote(term),Pattern.CASE_INSENSITIVE);q.addCriteria(new Criteria().orOperator(Criteria.where("actorUsername").regex(pattern),Criteria.where("actorName").regex(pattern),Criteria.where("entityId").regex(pattern)));}
            if(!range.isEmpty()){Criteria d=Criteria.where("createdAt");if(range.containsKey("$gte"))d.gte(range.get("$gte"));if(range.containsKey("$lt"))d.lt(range.get("$lt"));q.addCriteria(d);}
            return raw(q,p,s);
        }
        // Keep the raw evidence append-only. Group at read time, with a bounded summary
        // (no $push of arbitrary-sized snapshots). Legacy events never share an inferred ID.
        List<Document> pipeline=new ArrayList<>();
        Document project=new Document("createdAt",1).append("collection",1).append("action",1).append("entityId",1)
            .append("actorUsername",1).append("actorName",1).append("actorId",1).append("request",1).append("operationId",1).append("operationName",1)
            .append("priority",stage("$ifNull",List.of("$operationPriority",1)))
            .append("fieldCount",stage("$size",stage("$ifNull",List.of("$changes",List.of()))));
        if(!term.isBlank()){
            List<Document> matches=new ArrayList<>();
            for(String field:List.of("actorUsername","actorName","entityId"))matches.add(stage("$regexMatch",new Document("input",stage("$ifNull",List.of("$"+field,""))).append("regex",Pattern.quote(term)).append("options","i")));
            project.append("matches",stage("$cond",List.of(stage("$or",matches),1,0)));
        }
        pipeline.add(stage("$project",project));
        pipeline.add(stage("$sort",new Document("priority",1).append("createdAt",1).append("_id",1)));
        Document group=new Document("_id",stage("$ifNull",List.of("$operationId","$_id")))
            .append("primary",stage("$first","$$ROOT")).append("createdAt",stage("$min","$createdAt"))
            .append("eventCount",stage("$sum",1)).append("fieldCount",stage("$sum","$fieldCount"));
        if(!term.isBlank())group.append("matches",stage("$max","$matches"));
        pipeline.add(stage("$group",group));
        // Legacy/system notification and outbox-only noise is available in Technical Logs.
        // Explicit HTTP actions on those modules remain visible as activities.
        pipeline.add(stage("$match",stage("$or",List.of(
            stage("primary.collection",stage("$nin",List.of("notifications","mail_outbox"))),
            new Document("primary.operationId",stage("$type","string")).append("primary.request",stage("$ne","BACKGROUND")) ))));
        Document match=new Document();
        if(!collection.isBlank())match.append("primary.collection",collection);
        if(!action.isBlank())match.append("primary.action",action);
        if(!range.isEmpty())match.append("createdAt",range);
        if(!term.isBlank())match.append("matches",1);
        if(!match.isEmpty())pipeline.add(stage("$match",match));
        pipeline.add(stage("$sort",new Document("createdAt",-1).append("_id",-1)));
        pipeline.add(stage("$facet",new Document("rows",List.of(stage("$skip",(long)p*s),stage("$limit",s)))
            .append("total",List.of(stage("$count","count")))));
        Document result=mongo.execute(SystemAuditListener.COLLECTION,c->c.aggregate(pipeline).allowDiskUse(true).first());
        if(result==null)return new Page(List.of(),0,p,s);
        List<Document> rows=new ArrayList<>();
        for(Document g:result.getList("rows",Document.class,List.of())){
            Document row=g.get("primary",Document.class);row.put("createdAt",g.get("createdAt"));
            row.put("eventCount",g.get("eventCount"));row.put("fieldCount",g.get("fieldCount"));
            row.remove("matches");row.remove("priority");rows.add(serialize(row));
        }
        List<Document> counts=result.getList("total",Document.class,List.of());
        long total=counts.isEmpty()?0:((Number)counts.get(0).get("count")).longValue();
        return new Page(rows,total,p,s);
    }
    @GetMapping("/{id}/changes") public Page changes(@PathVariable("id") String id,
        @RequestParam(name="page",defaultValue="0") int page,@RequestParam(name="size",defaultValue="10") int size){
        if(!ObjectId.isValid(id))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Audit event not found");
        Document anchor=mongo.execute(SystemAuditListener.COLLECTION,c->c.find(new Document("_id",new ObjectId(id))).first());
        if(anchor==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Audit event not found");
        String operation=anchor.getString("operationId");
        Query q=Query.query(operation==null?Criteria.where("_id").is(anchor.get("_id")):Criteria.where("operationId").is(operation));
        int p=Math.max(0,page),s=Math.max(1,Math.min(25,size));
        long total=mongo.count(q,SystemAuditListener.COLLECTION);
        q.with(Sort.by(Sort.Order.asc("operationPriority"),Sort.Order.asc("createdAt"),Sort.Order.asc("_id"))).skip((long)p*s).limit(s);
        List<Document> rows=mongo.find(q,Document.class,SystemAuditListener.COLLECTION);rows.forEach(SystemAuditController::serialize);
        return new Page(rows,total,p,s);
    }
}
