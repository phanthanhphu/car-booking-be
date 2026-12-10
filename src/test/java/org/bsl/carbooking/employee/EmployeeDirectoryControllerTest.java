package org.bsl.carbooking.employee;

import java.util.List;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.service.AuthService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EmployeeDirectoryControllerTest {
    final EmployeeDirectoryService directory=mock(EmployeeDirectoryService.class);
    final EmployeeDirectoryController controller=new EmployeeDirectoryController(directory,mock(AuthService.class));
    @Test void emptyDirectoryReturnsEmptyList(){
        when(directory.list()).thenReturn(List.of());
        assertEquals(List.of(),controller.list());
    }
    @Test void failureIsNotDisguisedAsEmptyList(){
        when(directory.list()).thenThrow(new IllegalStateException("database unavailable"));
        AppException ex=assertThrows(AppException.class,controller::list);
        assertEquals("EMPLOYEE_DIRECTORY_READ_FAILED",ex.getCode());
        assertEquals(500,ex.getStatus().value());
        assertFalse(ex.getMessage().contains("database unavailable"));
    }
}
