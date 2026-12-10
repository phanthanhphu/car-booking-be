package org.bsl.carbooking.employee;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.mapping.Document;

/** Directory identity, explicit approval assignment and HR status; no login role changes. */
@Document("employee_directory")
public record Employee(@Id String email, String fullName, String designation, String company, String department,
                       String approvalOverride, Boolean resigned, String employeeId) {
    @PersistenceCreator public Employee {}
    public Employee(String email,String fullName,String designation,String company,String department){this(email,fullName,designation,company,department,null,null,null);}
    public Employee(String email,String fullName,String designation,String company,String department,String approvalOverride,Boolean resigned){this(email,fullName,designation,company,department,approvalOverride,resigned,null);}
    public Employee withEmployeeId(String value){return new Employee(email,fullName,designation,company,department,approvalOverride,resigned,value);}
    public boolean active(){return !Boolean.TRUE.equals(resigned);}
    @JsonProperty("approvalGranted") public boolean approvalGranted(){return active() && "ALLOW".equals(approvalOverride);}
    public Employee withOverride(String value){return new Employee(email,fullName,designation,company,department,value,resigned,employeeId);}
    public Employee withResigned(Boolean value){return new Employee(email,fullName,designation,company,department,approvalOverride,value,employeeId);}
}
