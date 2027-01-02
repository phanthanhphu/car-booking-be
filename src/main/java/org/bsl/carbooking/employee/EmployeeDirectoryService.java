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
import org.springframework.dao.DuplicateKeyException;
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
    public record Input(String fullName,String designation,String company,String department,String email,String employeeId) {
        public Input(String fullName,String designation,String company,String department,String email){this(fullName,designation,company,department,email,null);}
    }
    public record PassengerOption(String fullName,String employeeId,String department,String email) {}
    private static PassengerOption passengerOption(Employee e){return new PassengerOption(e.fullName(),e.employeeId(),e.department(),e.email());}
    public PassengerOption passengerMe(User actor){Employee e=lookup(actor.getEmail());return e!=null&&e.active()?passengerOption(e):new PassengerOption(actor.getFullName(),null,actor.getDepartment(),actor.getEmail());}
    public List<PassengerOption> passengerSearch(String query){String q=normalize(query);if(q.length()<2||q.length()>150)return List.of();Pattern p=Pattern.compile(Pattern.quote(q),Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);Query filter=new Query(new Criteria().andOperator(Criteria.where("resigned").ne(true),new Criteria().orOperator(Criteria.where("_id").regex(p),Criteria.where("fullName").regex(p),Criteria.where("employeeId").regex(p),Criteria.where("department").regex(p)))).with(Sort.by("fullName","email")).limit(20);return mongo.find(filter,Employee.class).stream().map(EmployeeDirectoryService::passengerOption).toList();}
    public record ImportResult(int added,int updated,int skippedResigned,int invalid,List<String> errors) {}
    public static String normalize(String s){return s==null?"":s.trim().toLowerCase(Locale.ROOT);}
    private static String field(String s){String v=s==null?"":s.trim();if(v.length()>250)throw AppException.badRequest("EMPLOYEE_FIELD_TOO_LONG","Employee field exceeds 250 characters.");return v;}
    private static Employee validate(Input i){if(i==null)throw AppException.badRequest("EMPLOYEE_INVALID","Employee information is required.");String email=normalize(i.email());String name=field(i.fullName());if(name.isEmpty()||email.length()>254||email.indexOf('@')>64||!email.matches("[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*@youngonevn\\.com"))throw AppException.badRequest("EMPLOYEE_INVALID","Name and valid @youngonevn.com email are required.");return new Employee(email,name,field(i.designation()),field(i.company()),field(i.department())).withEmployeeId(i.employeeId()==null?null:field(i.employeeId()));}
    public List<Employee> list(){return repo.findAll(Sort.by("fullName","email")).stream().filter(Employee::active).toList();}
    public List<Employee> approvers(){
        Map<String,Employee> result=new LinkedHashMap<>();
        list().stream().filter(Employee::approvalGranted).forEach(e->result.put(e.email(),e));
        automaticManagers().forEach(e->result.put(e.email(),e));
        return result.values().stream().sorted(Comparator.comparing(Employee::fullName,Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)).thenComparing(Employee::email)).toList();
    }
    // A Department Manager role is an approval grant, unless HR marks the person resigned
    // or an administrator explicitly revoked request approval. Never persist a synthetic HR row.
    private List<Employee> automaticManagers(){
        List<User> managers=users.findByRoleAndEnabledTrue(Role.ROOM_MANAGER);
        Set<String> emails=new LinkedHashSet<>();
        for(User u:managers)if(!normalize(u.getEmail()).isEmpty())emails.add(normalize(u.getEmail()));
        Map<String,Employee> directory=new HashMap<>();
        if(!emails.isEmpty())repo.findAllById(emails).forEach(e->directory.put(e.email(),e));
        List<Employee> result=new ArrayList<>();
        for(User u:managers){String email=normalize(u.getEmail());Employee e=directory.get(email);
            if(email.isEmpty()||!approvalAllowed(u,e))continue;
            result.add(e==null?new Employee(email,u.getFullName(),"Department Manager","",u.getDepartment()).withOverride("ALLOW"):e.withOverride("ALLOW"));
        }
        return result;
    }
    private boolean accountEligible(User user){return user!=null&&user.isEnabled()&&user.getRole()!=null&&user.getRole()!=Role.VIEWER;}
    private boolean accountAllowsAssignment(String email){return users.findByEmailIgnoreCase(email).map(this::accountEligible).orElse(true);}
    private boolean approvalAllowed(User user,Employee e){return RequestApprovalPolicy.allowed(user,e);}
    public boolean canApprove(User user){return accountEligible(user)&&approvalAllowed(user,lookup(user.getEmail()));}
    public record ApprovalChange(List<String> emails,Boolean granted) {}
    public synchronized List<Employee> changeApproval(ApprovalChange input){
        if(input==null||input.granted()==null||input.emails()==null||input.emails().isEmpty()||input.emails().size()>2000)throw AppException.badRequest("APPROVER_SELECTION_INVALID","Select 1 to 2000 employees.");
        Set<String> ids=new LinkedHashSet<>();for(String email:input.emails())ids.add(normalize(email));
        Map<String,Employee> found=new HashMap<>();repo.findAllById(ids).forEach(e->found.put(e.email(),e));
        for(String id:ids)if(!found.containsKey(id)||!found.get(id).active())throw AppException.badRequest("EMPLOYEE_NOT_ACTIVE","Employee is missing or resigned: "+id);
        if(Boolean.TRUE.equals(input.granted())){
            // Missing accounts inherit the directory grant on first matching login.
            for(String id:ids)if(!accountAllowsAssignment(id))throw AppException.badRequest("APPROVER_ACCOUNT_REQUIRED","An enabled login account with matching email is required: "+id);
        }
        List<Employee> changed=ids.stream().map(id->found.get(id).withOverride(input.granted()?"ALLOW":"DENY")).toList();
        List<Employee> saved=repo.saveAll(changed);socket.publish("USER_CHANGED");return saved;
    }
    /** Insert a minimal directory profile for a newly provisioned corporate account only.
     * Existing HR records (including resigned records and explicit approval overrides)
     * are authoritative. Never overwrite them, even if another writer inserts concurrently.
     */
    public void registerNewAccount(User user){
        if(user==null)return;
        String email=normalize(user.getEmail());
        if(email.length()>254||email.indexOf('@')>64||!email.matches("[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*@youngonevn\\.com"))return;
        if(repo.existsById(email))return;
        Employee employee=new Employee(email,field(user.getFullName()),"","",field(user.getDepartment()));
        if(employee.fullName().isEmpty())return;
        try{repo.insert(employee);}catch(DuplicateKeyException ex){
            // A concurrent import or create may already have inserted this email.
            if(!repo.existsById(email))throw ex;
        }
    }
    public Employee lookup(String email){String id=normalize(email);return id.isEmpty()?null:repo.findById(id).orElse(null);}
    public void mapProfile(User user,String verifiedEmail){if(user==null)return;Employee e=lookup(verifiedEmail);if(e!=null&&e.active()){user.setFullName(e.fullName());user.setDepartment(e.department());}}
    // Map profile fields only, never email identity, password, enabled state or role.
    public void mapAccountProfile(User u){if(u==null)return;Employee e=lookup(u.getEmail());if(e!=null&&e.active()){u.setFullName(e.fullName());u.setDepartment(e.department());}u.setRequestApprover(approvalAllowed(u,e));}
    public void mapAccountProfiles(List<User> records){
        Set<String> emails=new HashSet<>();for(User u:records)if(!normalize(u.getEmail()).isEmpty())emails.add(normalize(u.getEmail()));
        Map<String,Employee> found=new HashMap<>();if(!emails.isEmpty())repo.findAllById(emails).forEach(e->found.put(e.email(),e));
        for(User u:records){Employee e=found.get(normalize(u.getEmail()));if(e!=null&&e.active()){u.setFullName(e.fullName());u.setDepartment(e.department());}u.setRequestApprover(approvalAllowed(u,e));}
    }
    private boolean eligible(Employee e){return e.approvalGranted()&&accountAllowsAssignment(e.email());}
    public boolean isSelectableApprover(String email){
        String id=normalize(email);
        if(id.isEmpty())return false;
        // A directory grant can receive requests before first login. Decisions still require canApprove.
        return users.findByEmailIgnoreCase(id).map(this::canApprove)
            .orElseGet(()->Optional.ofNullable(lookup(id)).map(Employee::approvalGranted).orElse(false));
    }
    public void requireManager(String email,User actor){if(!isSelectableApprover(email))throw AppException.badRequest("DIRECTORY_MANAGER_REQUIRED","This person is not currently on the approver list. Please contact Admin for assistance.");if(normalize(actor.getEmail()).equals(normalize(email)))throw AppException.badRequest("SELF_APPROVAL","Requester cannot approve their own request.");}
    public List<Employee> search(String query,User actor){
        String q=normalize(query);if(q.length()>150)return List.of();
        List<Criteria> conditions=new ArrayList<>();
        conditions.add(Criteria.where("_id").ne(normalize(actor.getEmail())));
        conditions.add(Criteria.where("approvalOverride").is("ALLOW"));
        conditions.add(Criteria.where("resigned").ne(true));
        if(!q.isEmpty()){
            Pattern p=Pattern.compile(Pattern.quote(q),Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);
            conditions.add(new Criteria().orOperator(Criteria.where("_id").regex(p),Criteria.where("fullName").regex(p),Criteria.where("department").regex(p)));
        }
        Query filter=new Query(new Criteria().andOperator(conditions.toArray(new Criteria[0]))).with(Sort.by("fullName","email"));
        Map<String,Employee> result=new LinkedHashMap<>();
        mongo.find(filter,Employee.class).stream().filter(this::eligible).forEach(e->result.put(e.email(),e));
        for(Employee e:automaticManagers())if(!normalize(actor.getEmail()).equals(e.email())&&(q.isEmpty()||normalize(e.email()).contains(q)||normalize(e.fullName()).contains(q)||normalize(e.department()).contains(q)))result.putIfAbsent(e.email(),e);
        return new ArrayList<>(result.values());
    }
    public synchronized Employee create(Input input){Employee e=validate(input);if(repo.existsById(e.email()))throw AppException.conflict("EMPLOYEE_EXISTS","Employee email already exists.");Employee saved=repo.insert(e);socket.publish("USER_CHANGED");return saved;}
    public synchronized Employee update(String email,Input input){String id=normalize(email);if(!repo.existsById(id))throw AppException.notFound("Employee not found.");Employee e=validate(input);if(!id.equals(e.email()))throw AppException.badRequest("EMPLOYEE_EMAIL_IMMUTABLE","Email is the employee key. Add a new record to change it.");Employee previous=lookup(id);if(previous==null||!previous.active())throw AppException.notFound("Employee not found.");Employee saved=repo.save(e.withOverride(previous.approvalOverride()).withEmployeeId(input.employeeId()==null?previous.employeeId():e.employeeId()));socket.publish("USER_CHANGED");return saved;}
    public synchronized void delete(String email){repo.deleteById(normalize(email));socket.publish("USER_CHANGED");}
    public synchronized ImportResult importWorkbook(InputStream input){
        final List<EmployeeWorkbook.Row> rows;try{rows=EmployeeWorkbook.read(input);}catch(Exception ex){throw AppException.badRequest("EMPLOYEE_XLSX_INVALID", "Cannot read Excel: "+(ex instanceof java.io.IOException?ex.getMessage():"Invalid XLSX format."));}
        int added=0,updated=0,skipped=0,invalid=0;List<String> errors=new ArrayList<>();Map<String,Employee> accepted=new LinkedHashMap<>();Set<String> resigned=new HashSet<>();
        for(var r:rows){String status=normalize(r.resigned());if("y".equals(status)){skipped++;resigned.add(normalize(r.email()));continue;}if(!"n".equals(status)){invalid++;if(errors.size()<100)errors.add("Row "+r.number()+": Nghỉ Việc must be N or Y.");continue;}
            try{Employee e=validate(new Input(r.name(),r.designation(),r.company(),r.department(),r.email(),r.employeeId()));if(accepted.putIfAbsent(e.email(),e)!=null){invalid++;if(errors.size()<100)errors.add("Row "+r.number()+": duplicate email.");}}catch(AppException ex){invalid++;if(errors.size()<100)errors.add("Row "+r.number()+": "+ex.getMessage());}}
        for(String email:resigned){if(accepted.remove(email)!=null){invalid++;if(errors.size()<100)errors.add("Conflicting N/Y rows for the same email; skipped.");}}
        boolean resignedChanged=false;for(String email:resigned){Employee old=lookup(email);if(old!=null&&old.active()){repo.save(old.withOverride("DENY").withResigned(true));resignedChanged=true;}}
        for(Employee e:accepted.values()){Employee old=lookup(e.email());if(old!=null||repo.existsById(e.email()))updated++;else added++;repo.save(old==null?e:e.withOverride(old.approvalOverride()).withEmployeeId(e.employeeId()==null?old.employeeId():e.employeeId()));}
        if(added+updated>0||resignedChanged)socket.publish("USER_CHANGED");return new ImportResult(added,updated,skipped,invalid,List.copyOf(errors));
    }
}
