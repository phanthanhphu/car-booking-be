package org.bsl.carbooking.employee;

import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import org.bsl.carbooking.service.AuthService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.bsl.carbooking.exception.AppException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@RestController
@RequestMapping("/api")
public class EmployeeDirectoryController {
    private static final Logger log=LoggerFactory.getLogger(EmployeeDirectoryController.class);
    private final EmployeeDirectoryService directory;
    private final AuthService auth;
    public EmployeeDirectoryController(EmployeeDirectoryService directory,AuthService auth){this.directory=directory;this.auth=auth;}
    @GetMapping("/admin/users/employees") @PreAuthorize("hasRole('ADMIN')") public List<Employee> list(){
        try { return directory.list(); }
        catch (RuntimeException ex) {
            log.error("EMPLOYEE_DIRECTORY_READ_FAILED: GET /api/admin/users/employees",ex);
            throw new AppException(HttpStatus.INTERNAL_SERVER_ERROR,"EMPLOYEE_DIRECTORY_READ_FAILED",
                    "Cannot load employee directory. Check backend log: EMPLOYEE_DIRECTORY_READ_FAILED.");
        }
    }
    @PostMapping("/admin/users/employees") @PreAuthorize("hasRole('ADMIN')") public Employee create(@RequestBody EmployeeDirectoryService.Input input){return directory.create(input);}
    @PutMapping("/admin/users/employees/{email}") @PreAuthorize("hasRole('ADMIN')") public Employee update(@PathVariable("email") String email,@RequestBody EmployeeDirectoryService.Input input){return directory.update(email,input);}
    @DeleteMapping("/admin/users/employees/{email}") @PreAuthorize("hasRole('ADMIN')") @ResponseStatus(HttpStatus.NO_CONTENT) public void delete(@PathVariable("email") String email){directory.delete(email);}
    @PostMapping(value="/admin/users/employees/import",consumes="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") @PreAuthorize("hasRole('ADMIN')") public EmployeeDirectoryService.ImportResult upload(HttpServletRequest request) throws java.io.IOException{return directory.importWorkbook(request.getInputStream());}
    @GetMapping("/admin/users/approvers") @PreAuthorize("hasRole('ADMIN')") public List<Employee> approvers(){return directory.approvers();}
    @PutMapping("/admin/users/approvers") @PreAuthorize("hasRole('ADMIN')") public List<Employee> changeApproval(@RequestBody EmployeeDirectoryService.ApprovalChange input){return directory.changeApproval(input);}
    @GetMapping("/employees/passenger-search") @PreAuthorize("isAuthenticated()") public List<EmployeeDirectoryService.PassengerOption> passengerSearch(@RequestParam(name="q",defaultValue="") String q){auth.current();return directory.passengerSearch(q);}
    @GetMapping("/employees/passenger-me") @PreAuthorize("isAuthenticated()") public EmployeeDirectoryService.PassengerOption passengerMe(){return directory.passengerMe(auth.current());}
    public record ManagerOption(String email,String fullName,String department,String company) {}
    @GetMapping("/employees/manager-search") @PreAuthorize("isAuthenticated()") public List<ManagerOption> search(@RequestParam(name="q",defaultValue="") String q){return directory.search(q,auth.current()).stream().map(e->new ManagerOption(e.email(),e.fullName(),e.department(),e.company())).toList();}
}
