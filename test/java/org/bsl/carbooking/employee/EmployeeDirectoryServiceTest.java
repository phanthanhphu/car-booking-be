package org.bsl.carbooking.employee;

import org.junit.jupiter.api.Test;
import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.AccountSource;
import org.bsl.carbooking.model.Role;
import org.bsl.carbooking.model.User;
import org.bsl.carbooking.repository.UserRepository;
import org.springframework.data.mongodb.core.MongoTemplate;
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
    final EmployeeDirectoryService service=new EmployeeDirectoryService(repo,users,mock(MongoTemplate.class),socket);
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
    @Test void rejectsSelfAndMissingManager(){User u=new User();u.setEmail("test@youngonevn.com");when(repo.findById("test@youngonevn.com")).thenReturn(Optional.of(new Employee("test@youngonevn.com","Test","Manager","BSL","IT")));assertThrows(AppException.class,()->service.requireManager("test@youngonevn.com",u));assertThrows(AppException.class,()->service.requireManager("absent@youngonevn.com",u));}
    @Test void rejectsViewerAndAllowsNotYetProvisionedManager(){User actor=new User();actor.setEmail("requester@youngonevn.com");Employee employee=new Employee("manager@youngonevn.com","Manager","Manager","BSL","IT");when(repo.findById(employee.email())).thenReturn(Optional.of(employee));when(users.findByEmailIgnoreCase(employee.email())).thenReturn(Optional.empty());assertDoesNotThrow(()->service.requireManager(employee.email(),actor));User viewer=new User();viewer.setRole(Role.VIEWER);when(users.findByEmailIgnoreCase(employee.email())).thenReturn(Optional.of(viewer));assertThrows(AppException.class,()->service.requireManager(employee.email(),actor));}
}
