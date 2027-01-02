package org.bsl.carbooking.employee;

import org.junit.jupiter.api.Test;
import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.AccountSource;
import org.bsl.carbooking.model.Role;
import org.bsl.carbooking.model.User;
import org.bsl.carbooking.repository.UserRepository;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.mockito.ArgumentCaptor;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class EmployeeDirectoryServiceTest {
    final EmployeeRepository repo=mock(EmployeeRepository.class);
    final UserRepository users=mock(UserRepository.class);
    final AppSocketPublisher socket=mock(AppSocketPublisher.class);
    final MongoTemplate mongo=mock(MongoTemplate.class);
    final EmployeeDirectoryService service=new EmployeeDirectoryService(repo,users,mongo,socket);
    static String row(int n,String... values){StringBuilder s=new StringBuilder("<row r=\""+n+"\">");for(int i=0;i<values.length;i++)s.append("<c r=\"").append((char)('A'+i)).append(n).append("\" t=\"inlineStr\"><is><t>").append(values[i]).append("</t></is></c>");return s.append("</row>").toString();}
    static InputStream workbook(String... rows)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();try(ZipOutputStream z=new ZipOutputStream(out)){
            Map<String,String> parts=Map.of("xl/workbook.xml","<workbook xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet r:id=\"rId1\"/></sheets></workbook>","xl/_rels/workbook.xml.rels","<Relationships><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>","xl/worksheets/sheet1.xml","<worksheet><sheetData>"+row(1,"STT","HName","HDesignation","HGroupCompanyName","HSubSection","HEmail","Nghỉ Việc")+String.join("",rows)+"</sheetData></worksheet>");for(var e:parts.entrySet()){z.putNextEntry(new ZipEntry(e.getKey()));z.write(e.getValue().getBytes(StandardCharsets.UTF_8));z.closeEntry();}}
        return new ByteArrayInputStream(out.toByteArray());
    }
    @Test void importsOnlyNAndNormalizesEmail()throws Exception{
        var result=service.importWorkbook(workbook(row(2,"1","Test A","Manager","BSL","IT"," TEST@YOUNGONEVN.COM ","n"),row(3,"2","Test B","Staff","BSL","IT","left@youngonevn.com","Y"),row(4,"3","Test C","Staff","BSL","IT","other@youngonevn.com",""),row(5,"4","Duplicate","Staff","BSL","IT","test@youngonevn.com","N")));
        assertEquals(1,result.added());assertEquals(1,result.skippedResigned());assertEquals(2,result.invalid());verify(repo).save(new Employee("test@youngonevn.com","Test A","Manager","BSL","IT"));verify(repo,times(1)).save(any());verify(socket).publish("USER_CHANGED");
    }
    @Test void repeatImportUpdatesExisting(){when(repo.existsById("test@youngonevn.com")).thenReturn(true);try{var result=service.importWorkbook(workbook(row(2,"1","New Name","Manager","BSL","HR","test@youngonevn.com","N")));assertEquals(1,result.updated());assertEquals(0,result.added());}catch(IOException ex){fail(ex);}}
    @Test void mappingDoesNotChangeRoleOrLoginIdentity(){User u=new User();u.setEmail("TEST@youngonevn.com");u.setFullName("Old");u.setDepartment("Old");u.setAccountSource(AccountSource.DOMAIN);u.setRole(Role.ADMIN);u.setAuthVersion(4);when(repo.findById("test@youngonevn.com")).thenReturn(Optional.of(new Employee("test@youngonevn.com","New","Manager","BSL","IT")));service.mapAccountProfile(u);assertEquals("New",u.getFullName());assertEquals("IT",u.getDepartment());assertEquals("TEST@youngonevn.com",u.getEmail());assertEquals(Role.ADMIN,u.getRole());assertEquals(4,u.getAuthVersion());verify(repo,never()).save(any());}
    private User account(String email){User u=new User();u.setEmail(email);u.setRole(Role.USER);return u;}
    @Test void rejectsSelfAndMissingManager(){
        User u=account("test@youngonevn.com");Employee e=new Employee(u.getEmail(),"Test","Manager","BSL","IT").withOverride("ALLOW");
        when(repo.findById(e.email())).thenReturn(Optional.of(e));when(users.findByEmailIgnoreCase(e.email())).thenReturn(Optional.of(u));
        assertThrows(AppException.class,()->service.requireManager(e.email(),u));assertThrows(AppException.class,()->service.requireManager("absent@youngonevn.com",u));
    }
    @Test void allowsPreassignedEmailButRejectsDisabledViewerAndUnassignedManager(){
        User actor=account("requester@youngonevn.com");Employee employee=new Employee("manager@youngonevn.com","Manager","Manager","BSL","IT").withOverride("ALLOW");
        when(repo.findById(employee.email())).thenReturn(Optional.of(employee));when(users.findByEmailIgnoreCase(employee.email())).thenReturn(Optional.empty());
        assertDoesNotThrow(()->service.requireManager(employee.email(),actor));
        User manager=account(employee.email());when(users.findByEmailIgnoreCase(employee.email())).thenReturn(Optional.of(manager));
        assertDoesNotThrow(()->service.requireManager(employee.email(),actor));
        manager.setEnabled(false);assertThrows(AppException.class,()->service.requireManager(employee.email(),actor));
        manager.setEnabled(true);manager.setRole(Role.VIEWER);assertThrows(AppException.class,()->service.requireManager(employee.email(),actor));
        manager.setRole(Role.USER);when(repo.findById(employee.email())).thenReturn(Optional.of(employee.withOverride(null)));
        assertThrows(AppException.class,()->service.requireManager(employee.email(),actor));
    }
    @Test void emptySearchListsAllEligibleApproversAndDoesNotLimitToTwenty(){
        User actor=account("requester@youngonevn.com");
        List<Employee> allowed=new ArrayList<>();
        for(int i=0;i<25;i++){
            Employee e=new Employee("m"+i+"@youngonevn.com","Manager "+i,"Manager","BSL","IT").withOverride("ALLOW");
            allowed.add(e);when(users.findByEmailIgnoreCase(e.email())).thenReturn(Optional.of(account(e.email())));
        }
        Employee disabled=new Employee("disabled@youngonevn.com","Disabled","Manager","BSL","IT").withOverride("ALLOW");
        User inactive=account(disabled.email());inactive.setEnabled(false);when(users.findByEmailIgnoreCase(disabled.email())).thenReturn(Optional.of(inactive));
        List<Employee> rows=new ArrayList<>(allowed);rows.add(disabled);rows.add(new Employee("denied@youngonevn.com","Denied","Manager","BSL","IT").withOverride("DENY"));
        when(mongo.find(any(Query.class),eq(Employee.class))).thenReturn(rows);
        assertEquals(allowed,service.search("",actor));
        ArgumentCaptor<Query> captor=ArgumentCaptor.forClass(Query.class);verify(mongo).find(captor.capture(),eq(Employee.class));
        String query=captor.getValue().getQueryObject().toJson();
        assertTrue(query.contains(actor.getEmail()));assertTrue(query.contains("ALLOW"));assertTrue(query.contains("resigned"));
        assertFalse(query.contains("$regex"));assertEquals(0,captor.getValue().getLimit());
    }
    @Test void unknownApproverReturnsContactAdminMessage(){
        User actor=account("requester@youngonevn.com");
        AppException ex=assertThrows(AppException.class,()->service.requireManager("unknown@youngonevn.com",actor));
        assertEquals("DIRECTORY_MANAGER_REQUIRED",ex.getCode());assertTrue(ex.getMessage().contains("Please contact Admin"));
    }
    @Test void titleNeverGrantsPermission(){
        for(String title:List.of("Asst.manager","Asst. Manager","Assistant Manager","Sr. Manager","Director","General Manager","Staff","Supervisor","")){
            Employee e=new Employee("m@youngonevn.com","M",title,"BSL","IT");
            assertFalse(e.approvalGranted(),title);assertTrue(e.withOverride("ALLOW").approvalGranted());assertFalse(e.withOverride("DENY").approvalGranted());assertFalse(e.withOverride("ALLOW").withResigned(true).approvalGranted());
        }
    }
    @Test void systemAccountMatchesEmailAndNeedsExplicitAssignment(){
        Employee e=new Employee("m@youngonevn.com","Directory Name","Manager","BSL","IT");User u=account("M@YOUNGONEVN.COM");u.setAccountSource(AccountSource.SYSTEM);
        when(repo.findById(e.email())).thenReturn(Optional.of(e));service.mapAccountProfile(u);
        assertEquals("Directory Name",u.getFullName());assertEquals("IT",u.getDepartment());assertFalse(u.isRequestApprover());assertFalse(service.canApprove(u));
        when(repo.findById(e.email())).thenReturn(Optional.of(e.withOverride("ALLOW")));service.mapAccountProfile(u);assertTrue(u.isRequestApprover());assertTrue(service.canApprove(u));
        when(repo.findById(e.email())).thenReturn(Optional.of(e.withOverride("DENY")));service.mapAccountProfile(u);assertFalse(u.isRequestApprover());assertFalse(service.canApprove(u));
    }
    @Test void importPreservesGrantButPromotionDoesNotGrant() throws Exception {
        Employee old=new Employee("m@youngonevn.com","M","Staff","BSL","IT");when(repo.findById(old.email())).thenReturn(Optional.of(old));
        service.importWorkbook(workbook(row(2,"1","M","Director","BSL","IT",old.email(),"N")));
        verify(repo).save(new Employee(old.email(),"M","Director","BSL","IT"));
        when(repo.findById(old.email())).thenReturn(Optional.of(old.withOverride("ALLOW")));
        service.importWorkbook(workbook(row(2,"1","M","Staff","BSL","IT",old.email(),"N")));
        verify(repo).save(old.withOverride("ALLOW"));
    }
    @Test void explicitRevocationSurvivesImport() throws Exception {
        Employee old=new Employee("m@youngonevn.com","M","Manager","BSL","IT").withOverride("DENY");
        when(repo.findById(old.email())).thenReturn(Optional.of(old));
        service.importWorkbook(workbook(row(2,"1","M","Director","BSL","IT",old.email(),"N")));
        verify(repo).save(new Employee(old.email(),"M","Director","BSL","IT").withOverride("DENY"));
    }
    @Test void resignedExistingEmployeeIsDisabledWithoutDeletingAccount() throws Exception {
        Employee old=new Employee("m@youngonevn.com","M","Manager","BSL","IT").withOverride("ALLOW");when(repo.findById(old.email())).thenReturn(Optional.of(old));
        service.importWorkbook(workbook(row(2,"1","M","Manager","BSL","IT",old.email(),"Y")));
        verify(repo).save(old.withOverride("DENY").withResigned(true));verify(socket).publish("USER_CHANGED");verifyNoInteractions(users);
    }
    @Test void grantBatchRejectsDisabledAccountBeforeWritingAnyPermission(){
        Employee a=new Employee("a@youngonevn.com","A","Staff","BSL","IT"),b=new Employee("b@youngonevn.com","B","Manager","BSL","IT");
        when(repo.findAllById(any())).thenReturn(List.of(a,b));when(users.findByEmailIgnoreCase(a.email())).thenReturn(Optional.of(account(a.email())));
        User disabled=account(b.email());disabled.setEnabled(false);
        when(users.findByEmailIgnoreCase(b.email())).thenReturn(Optional.of(disabled));
        AppException ex=assertThrows(AppException.class,()->service.changeApproval(new EmployeeDirectoryService.ApprovalChange(List.of(a.email(),b.email()),true)));
        assertEquals("APPROVER_ACCOUNT_REQUIRED",ex.getCode());verify(repo,never()).saveAll(any());verifyNoInteractions(socket);
    }
    @Test void pendingGrantAppliesOnMatchingLoginOnly(){
        Employee e=new Employee("pending@youngonevn.com","Pending","Staff","BSL","IT");
        when(repo.findAllById(any())).thenReturn(List.of(e));
        when(repo.saveAll(any())).thenAnswer(call -> call.getArgument(0));
        Employee saved=service.changeApproval(new EmployeeDirectoryService.ApprovalChange(List.of(e.email()),true)).get(0);
        assertTrue(saved.approvalGranted());
        when(repo.findById(e.email())).thenReturn(Optional.of(saved));
        assertTrue(service.isSelectableApprover(e.email()));
        assertFalse(service.canApprove(null));
        when(mongo.find(any(Query.class),eq(Employee.class))).thenReturn(List.of(saved));
        assertEquals(List.of(saved),service.search("",account("other@youngonevn.com")));
        User user=account("PENDING@youngonevn.com");
        service.mapAccountProfile(user);
        assertTrue(user.isRequestApprover());
        User other=account("other@youngonevn.com");
        service.mapAccountProfile(other);
        assertFalse(other.isRequestApprover());
        when(users.findByEmailIgnoreCase(e.email())).thenReturn(Optional.of(user));
        assertTrue(service.isSelectableApprover(e.email()));
        when(repo.findById(e.email())).thenReturn(Optional.of(saved.withOverride("DENY")));
        service.mapAccountProfile(user);
        assertFalse(user.isRequestApprover());
    }
    @Test void assignAndRevokeAreExplicitOverrides(){
        Employee old=new Employee("s@youngonevn.com","S","Staff","BSL","IT");when(repo.findAllById(any())).thenReturn(List.of(old));
        when(users.findByEmailIgnoreCase(old.email())).thenReturn(Optional.of(account(old.email())));
        when(repo.saveAll(any())).thenAnswer(invocation->{List<Employee> result=new ArrayList<>();((Iterable<Employee>)invocation.getArgument(0)).forEach(result::add);return result;});
        assertTrue(service.changeApproval(new EmployeeDirectoryService.ApprovalChange(List.of(old.email()),true)).get(0).approvalGranted());
        when(users.findByEmailIgnoreCase(old.email())).thenReturn(Optional.empty());
        assertFalse(service.changeApproval(new EmployeeDirectoryService.ApprovalChange(List.of(old.email()),false)).get(0).approvalGranted());
        assertThrows(AppException.class,()->service.changeApproval(new EmployeeDirectoryService.ApprovalChange(List.of(old.email()),null)));
    }
    @Test void departmentManagerAutomaticallyAppearsInApproversAndManagerSearchWithoutDirectoryRecord(){
        User manager=account("new.manager@youngonevn.com");manager.setRole(Role.ROOM_MANAGER);manager.setFullName("New Manager");manager.setDepartment("IT");
        User actor=account("requester@youngonevn.com");
        when(users.findByRoleAndEnabledTrue(Role.ROOM_MANAGER)).thenReturn(List.of(manager));
        when(users.findByEmailIgnoreCase(manager.getEmail())).thenReturn(Optional.of(manager));
        when(repo.findById(manager.getEmail())).thenReturn(Optional.empty());
        when(repo.findAllById(any())).thenReturn(List.of());
        when(mongo.find(any(Query.class),eq(Employee.class))).thenReturn(List.of());
        service.mapAccountProfile(manager);assertTrue(manager.isRequestApprover());
        assertEquals(List.of(manager.getEmail()),service.approvers().stream().map(Employee::email).toList());
        assertEquals(List.of(manager.getEmail()),service.search("new manager",actor).stream().map(Employee::email).toList());
        assertTrue(service.search("",manager).isEmpty());assertTrue(service.isSelectableApprover(manager.getEmail()));
        assertDoesNotThrow(()->service.requireManager(manager.getEmail(),actor));
        assertThrows(AppException.class,()->service.requireManager(manager.getEmail(),manager));
        verify(repo,never()).save(any());
        manager.setRole(Role.USER);when(users.findByRoleAndEnabledTrue(Role.ROOM_MANAGER)).thenReturn(List.of());
        service.mapAccountProfile(manager);assertFalse(manager.isRequestApprover());assertFalse(service.isSelectableApprover(manager.getEmail()));assertTrue(service.approvers().isEmpty());
    }
    @Test void departmentManagerRespectsExplicitRevocationAndResignation(){
        User manager=account("m@youngonevn.com");manager.setRole(Role.ROOM_MANAGER);
        Employee e=new Employee(manager.getEmail(),"M","Manager","BSL","IT");
        when(repo.findById(e.email())).thenReturn(Optional.of(e));assertTrue(service.canApprove(manager));
        when(repo.findById(e.email())).thenReturn(Optional.of(e.withOverride("DENY")));assertFalse(service.canApprove(manager));
        when(repo.findById(e.email())).thenReturn(Optional.of(e.withOverride("ALLOW").withResigned(true)));assertFalse(service.canApprove(manager));
        when(repo.findById(e.email())).thenReturn(Optional.of(e));manager.setEnabled(false);assertFalse(service.canApprove(manager));
    }
    @Test void newCorporateAccountCreatesEmployeeWithoutGrantingApproval(){
        User u=account(" NEW@YOUNGONEVN.COM ");u.setFullName("New Employee");u.setDepartment("IT");
        service.registerNewAccount(u);
        verify(repo).insert(new Employee("new@youngonevn.com","New Employee","","","IT"));
        verify(repo,never()).save(any(Employee.class));
    }
    @Test void existingEmployeeRecordIsNeverOverwritten(){
        User u=account("existing@youngonevn.com");u.setFullName("New name");
        when(repo.existsById(u.getEmail())).thenReturn(true);
        service.registerNewAccount(u);
        verify(repo,never()).insert(any(Employee.class));verify(repo,never()).save(any(Employee.class));
    }
    @Test void nonCorporateAccountIsNotInsertedIntoEmployeeDirectory(){
        User u=account("external@example.com");u.setFullName("External");
        service.registerNewAccount(u);verifyNoInteractions(repo);
    }
    @Test void concurrentEmployeeInsertDoesNotOverwriteExistingRow(){
        User u=account("new@youngonevn.com");u.setFullName("New Employee");
        when(repo.existsById(u.getEmail())).thenReturn(false,true);
        when(repo.insert(any(Employee.class))).thenThrow(new org.springframework.dao.DuplicateKeyException("race"));
        assertDoesNotThrow(()->service.registerNewAccount(u));verify(repo,never()).save(any(Employee.class));
    }
}
