package org.bsl.carbooking.service;

import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.model.AccountSource;
import org.bsl.carbooking.model.Role;
import org.bsl.carbooking.model.User;
import org.bsl.carbooking.repository.BookingRepository;
import org.bsl.carbooking.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DomainAutoProvisionTest {

    private UserService service(UserRepository users) {
        return new UserService(
                users,
                mock(BookingRepository.class),
                new BCryptPasswordEncoder(4),
                mock(AppSocketPublisher.class),
                mock(NotificationService.class),
                mock(org.bsl.carbooking.security.TokenService.class)
        );
    }

    @Test
    void firstDomainLoginCreatesNormalUserWithBlankDepartment() {
        UserRepository users = mock(UserRepository.class);
        when(users.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(users.findByDomainAccountIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(users.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(users.save(any(User.class))).thenAnswer(invocation -> {
            User user = invocation.getArgument(0);
            if (user.getId() == null) user.setId("domain-1");
            return user;
        });

        ActiveDirectoryService.DirectoryUser ad = new ActiveDirectoryService.DirectoryUser(
                "nguyenvana.st",
                "nguyenvana.st@youngonevn.com",
                "nguyenvana.st@youngonevn.com",
                "Nguyen Van A"
        );

        User created = service(users).resolveOrProvisionDomainUser(ad, "nguyenvana.st@youngonevn.com");

        assertEquals("nguyenvana.st", created.getUsername());
        assertEquals("nguyenvana.st", created.getDomainAccount());
        assertEquals("nguyenvana.st@youngonevn.com", created.getEmail());
        assertEquals("", created.getDepartment());
        assertEquals(Role.USER, created.getRole());
        assertEquals(AccountSource.DOMAIN, created.getAccountSource());
        assertTrue(created.isEnabled());
        assertNull(created.getPasswordHash());
    }

    @Test
    void domainLoginReusesPreCreatedAdminAndKeepsAdminRole() {
        UserRepository users = mock(UserRepository.class);
        User admin = new User();
        admin.setId("admin-1");
        admin.setUsername("nguyenvana.st");
        admin.setEmail("nguyenvana.st@youngonevn.com");
        admin.setFullName("Nguyen Van A");
        admin.setDepartment("IT");
        admin.setRole(Role.ADMIN);
        admin.setEnabled(true);
        admin.setAccountSource(AccountSource.SYSTEM);
        admin.setPasswordHash("local-system-hash");

        when(users.findByEmailIgnoreCase("nguyenvana.st@youngonevn.com")).thenReturn(Optional.of(admin));
        when(users.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ActiveDirectoryService.DirectoryUser ad = new ActiveDirectoryService.DirectoryUser(
                "nguyenvana.st",
                "nguyenvana.st@youngonevn.com",
                "nguyenvana.st@youngonevn.com",
                "Nguyen Van A"
        );

        User resolved = service(users).resolveOrProvisionDomainUser(ad, "nguyenvana.st@youngonevn.com");

        assertEquals("admin-1", resolved.getId());
        assertEquals(Role.ADMIN, resolved.getRole());
        assertEquals(AccountSource.SYSTEM, resolved.getAccountSource());
        assertEquals("nguyenvana.st", resolved.getDomainAccount());
        verify(users, never()).delete(any(User.class));
    }
    @Test
    void domainEmailCollisionCannotInheritDifferentSystemAdmin() {
        UserRepository users=mock(UserRepository.class);
        User admin=new User();
        admin.setId("admin-1"); admin.setUsername("real.admin");
        admin.setEmail("real.admin@youngonevn.com");
        admin.setRole(Role.ADMIN); admin.setEnabled(true);
        admin.setAccountSource(AccountSource.SYSTEM);
        when(users.findByEmailIgnoreCase("real.admin@youngonevn.com")).thenReturn(Optional.of(admin));
        ActiveDirectoryService.DirectoryUser different=new ActiveDirectoryService.DirectoryUser(
                "another.person","another.person@youngonevn.com","real.admin@youngonevn.com","Other Person");
        assertThrows(org.bsl.carbooking.exception.AppException.class,
                () -> service(users).resolveOrProvisionDomainUser(different,"real.admin@youngonevn.com"));
        verify(users,never()).save(any(User.class));
    }

    @Test void firstDomainLoginRegistersEmployee(){
        UserRepository users=mock(UserRepository.class);
        when(users.save(any(User.class))).thenAnswer(i->i.getArgument(0));
        UserService service=service(users);
        var directory=mock(org.bsl.carbooking.employee.EmployeeDirectoryService.class);
        service.configureEmployeeDirectory(directory);
        var ad=new ActiveDirectoryService.DirectoryUser("new.staff","new.staff@youngonevn.com","new.staff@youngonevn.com","New Staff");
        User user=service.resolveOrProvisionDomainUser(ad,"new.staff@youngonevn.com");
        verify(directory).registerNewAccount(user);
    }
    @Test void adminCreateRegistersEmployeeBeforeMappingResponse(){
        UserRepository users=mock(UserRepository.class);
        when(users.save(any(User.class))).thenAnswer(i->{User u=i.getArgument(0);u.setId("new-id");return u;});
        UserService service=service(users);
        var directory=mock(org.bsl.carbooking.employee.EmployeeDirectoryService.class);
        service.configureEmployeeDirectory(directory);
        User actor=new User();actor.setId("admin");actor.setFullName("Admin");actor.setRole(Role.ADMIN);
        service.create(new org.bsl.carbooking.dto.Dtos.CreateUserRequest("newstaff","newstaff@youngonevn.com","New Staff","IT","Password@1234",Role.ROOM_MANAGER,true),actor);
        var order=inOrder(directory);
        order.verify(directory).registerNewAccount(any(User.class));
        order.verify(directory).mapAccountProfile(any(User.class));
    }
}
