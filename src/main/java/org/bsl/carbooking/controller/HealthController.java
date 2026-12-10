package org.bsl.carbooking.controller;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
@RestController public class HealthController {
 @GetMapping("/api/health") public Map<String,String> health(){return Map.of("status","UP","service","car-booking-backend","employeeDirectoryRevision","employee-approvers-explicit-v2");}
}
