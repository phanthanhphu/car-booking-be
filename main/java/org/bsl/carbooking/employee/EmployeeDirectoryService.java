package org.bsl.carbooking.employee;

import java.util.*;
import java.io.InputStream;
import java.util.regex.Pattern;
import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.User;
import org.bsl.carbooking.model.Role;
import org.bsl.carbooking.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.domain.Sort;

@Service
public class EmployeeDirectoryService {
    private final EmployeeRepository repo;
    private final UserRepository users;
    private final MongoTemplate mongo;
    private final AppSocketPublisher socket;
    public EmployeeDirectoryService(EmployeeRepository repo,UserRepository users,MongoTemplate mongo,AppSocketPublisher socket){this.repo=repo;this.users=users;this.mongo=mongo;this.socket=socket;}
    public record Input(String fullName,String designation,String company,String department,String email) {}
    public record ImportResult(int added,int updated,int skippedResigned,int invalid,List<String> errors) {}
    public static String normalize(String s){return s==null?"":s.trim().toLowerCase(Locale.ROOT);}
    private static String field(String s){String v=s==null?"":s.trim();if(v.length()>250)throw AppException.badRequest("EMPLOYEE_FIELD_TOO_LONG","Employee field exceeds 250 characters.");return v;}
    private static Employee validate(Input i){if(i==null)throw AppException.badRequest("EMPLOYEE_INVALID","Employee information is required.");String email=normalize(i.email());String name=field(i.fullName());if(name.isEmpty()||email.length()>254||email.indexOf('@')>64||!email.matches("[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*@youngonevn\\.com"))throw AppException.badRequest("EMPLOYEE_INVALID","Name and valid @youngonevn.com email are required.");return new Employee(email,name,field(i.designation()),field(i.company()),field(i.department()));}
    public List<Employee> list(){return repo.findAll(Sort.by("fullName","email"));}
    public Employee lookup(String email){return repo.findById(normalize(email)).orElse(null);}
    public void mapProfile(User user,String verifiedEmail){if(user==null)return;Employee e=lookup(verifiedEmail);if(e!=null){user.setFullName(e.fullName());user.setDepartment(e.department());}}
    // Map profile fields only, never email identity, password, enabled state or role.
    private boolean domainLinked(User u){return u!=null&&(u.getAccountSource()==org.bsl.carbooking.model.AccountSource.DOMAIN||!normalize(u.getDomainAccount()).isEmpty());}
    public void mapAccountProfile(User u){if(domainLinked(u))mapProfile(u,u.getEmail());}
    public void mapAccountProfiles(List<User> records){
        Set<String> emails=new HashSet<>();for(User u:records)if(domainLinked(u)&&!normalize(u.getEmail()).isEmpty())emails.add(normalize(u.getEmail()));
        if(emails.isEmpty())return;Map<String,Employee> found=new HashMap<>();repo.findAllById(emails).forEach(e->found.put(e.email(),e));
        for(User u:records)if(domainLinked(u)){Employee e=found.get(normalize(u.getEmail()));if(e!=null){u.setFullName(e.fullName());u.setDepartment(e.department());}}
    }
    private boolean eligible(Employee e){return users.findByEmailIgnoreCase(e.email()).map(u->u.isEnabled()&&u.getRole()!=null&&u.getRole()!=Role.VIEWER).orElse(true);}
    public void requireManager(String email,User actor){Employee e=lookup(email);if(e==null||!eligible(e))throw AppException.badRequest("DIRECTORY_MANAGER_REQUIRED","Select an active manager from the employee directory.");if(normalize(actor.getEmail()).equals(e.email()))throw AppException.badRequest("SELF_APPROVAL","Requester cannot approve their own request.");}
    public List<Employee> search(String query,User actor){String q=normalize(query);if(q.length()<2||q.length()>150)return List.of();Pattern p=Pattern.compile(Pattern.quote(q),Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);Query filter=new Query(new Criteria().andOperator(Criteria.where("_id").ne(normalize(actor.getEmail())),new Criteria().orOperator(Criteria.where("_id").regex(p),Criteria.where("fullName").regex(p),Criteria.where("department").regex(p)))).with(Sort.by("fullName","email")).limit(40);return mongo.find(filter,Employee.class).stream().filter(this::eligible).limit(20).toList();}
    public synchronized Employee create(Input input){Employee e=validate(input);if(repo.existsById(e.email()))throw AppException.conflict("EMPLOYEE_EXISTS","Employee email already exists.");Employee saved=repo.insert(e);socket.publish("USER_CHANGED");return saved;}
    public synchronized Employee update(String email,Input input){String id=normalize(email);if(!repo.existsById(id))throw AppException.notFound("Employee not found.");Employee e=validate(input);if(!id.equals(e.email()))throw AppException.badRequest("EMPLOYEE_EMAIL_IMMUTABLE","Email is the employee key. Add a new record to change it.");Employee saved=repo.save(e);socket.publish("USER_CHANGED");return saved;}
    public synchronized void delete(String email){repo.deleteById(normalize(email));socket.publish("USER_CHANGED");}
    public synchronized ImportResult importWorkbook(InputStream input){
        final List<EmployeeWorkbook.Row> rows;try{rows=EmployeeWorkbook.read(input);}catch(Exception ex){throw AppException.badRequest("EMPLOYEE_XLSX_INVALID", "Cannot read Excel: "+(ex instanceof java.io.IOException?ex.getMessage():"Invalid XLSX format."));}
        int added=0,updated=0,skipped=0,invalid=0;List<String> errors=new ArrayList<>();Map<String,Employee> accepted=new LinkedHashMap<>();Set<String> resigned=new HashSet<>();
        for(var r:rows){String status=normalize(r.resigned());if("y".equals(status)){skipped++;resigned.add(normalize(r.email()));continue;}if(!"n".equals(status)){invalid++;if(errors.size()<100)errors.add("Row "+r.number()+": Nghỉ Việc must be N or Y.");continue;}
            try{Employee e=validate(new Input(r.name(),r.designation(),r.company(),r.department(),r.email()));if(accepted.putIfAbsent(e.email(),e)!=null){invalid++;if(errors.size()<100)errors.add("Row "+r.number()+": duplicate email.");}}catch(AppException ex){invalid++;if(errors.size()<100)errors.add("Row "+r.number()+": "+ex.getMessage());}}
        for(String email:resigned){if(accepted.remove(email)!=null){invalid++;if(errors.size()<100)errors.add("Conflicting N/Y rows for the same email; skipped.");}}
        for(Employee e:accepted.values()){if(repo.existsById(e.email()))updated++;else added++;repo.save(e);}
        if(added+updated>0)socket.publish("USER_CHANGED");return new ImportResult(added,updated,skipped,invalid,List.copyOf(errors));
    }
}
