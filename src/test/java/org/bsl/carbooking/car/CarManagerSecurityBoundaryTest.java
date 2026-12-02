package org.bsl.carbooking.car;
import org.bsl.carbooking.controller.AdminUserController;
import org.bsl.carbooking.controller.AdminMailController;
import org.springframework.security.access.prepost.PreAuthorize;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CarManagerSecurityBoundaryTest {
  @Test void systemControllersRemainAdminOnly(){
    for(Class<?> type:new Class<?>[]{AdminUserController.class,AdminMailController.class,CarMailTemplateController.class}){
      PreAuthorize rule=type.getAnnotation(PreAuthorize.class);
      assertNotNull(rule,type.getName());assertEquals("hasRole('ADMIN')",rule.value(),type.getName());
    }
  }
}
