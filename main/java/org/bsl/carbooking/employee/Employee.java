package org.bsl.carbooking.employee;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** Corporate directory only: does not grant login, roles or approval privileges. */
@Document("employee_directory")
public record Employee(@Id String email, String fullName, String designation, String company, String department) {}
