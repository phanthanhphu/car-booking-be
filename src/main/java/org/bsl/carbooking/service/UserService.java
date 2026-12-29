package org.bsl.carbooking.service;

import org.bsl.carbooking.dto.Dtos.*;
import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.repository.BookingRepository;
import org.bsl.carbooking.repository.UserRepository;
import org.bsl.carbooking.security.PasswordPolicy;
import org.bsl.carbooking.security.TokenService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import java.security.SecureRandom;
import java.util.*;
import org.springframework.util.StringUtils;

@Service
public class UserService {
    private final UserRepository repo;
    private final BookingRepository bookings;
    private final PasswordEncoder encoder;
    private final SecureRandom random = new SecureRandom();
    private final AppSocketPublisher socket;
    private final NotificationService notifications;
    private final TokenService tokens;
    private org.bsl.carbooking.employee.EmployeeDirectoryService employeeDirectory;
    @org.springframework.beans.factory.annotation.Autowired
    void configureEmployeeDirectory(org.bsl.carbooking.employee.EmployeeDirectoryService directory){this.employeeDirectory=directory;}

    public UserService(UserRepository repo, BookingRepository bookings, PasswordEncoder encoder,
                       AppSocketPublisher socket, NotificationService notifications, TokenService tokens) {
        this.repo = repo;
        this.bookings = bookings;
        this.encoder = encoder;
        this.socket = socket;
        this.notifications = notifications;
        this.tokens = tokens;
    }

    public List<UserResponse> list(){List<User> records=repo.findAll();if(employeeDirectory!=null)employeeDirectory.mapAccountProfiles(records);return records.stream().map(ResponseMapper::user).toList();}

    /**
     * Resolve a successfully authenticated Active Directory identity to the local
     * Car Booking user record. A first-time Domain user is provisioned automatically
     * as USER with a blank department. Existing SYSTEM accounts are linked rather than
     * duplicated, so a pre-created ADMIN keeps the ADMIN role when logging in via AD.
     */
    public User resolveOrProvisionDomainUser(ActiveDirectoryService.DirectoryUser directoryUser, String canonicalEmail) {
        String sam = normalize(directoryUser.getUsername());
        String email = normalize(canonicalEmail);
        String adEmail = normalize(directoryUser.getEmail());

        Optional<User> match = repo.findByEmailIgnoreCase(email);
        if (match.isEmpty() && StringUtils.hasText(adEmail) && !adEmail.equals(email)) {
            match = repo.findByEmailIgnoreCase(adEmail);
        }
        if (match.isEmpty() && StringUtils.hasText(sam)) {
            match = repo.findByDomainAccountIgnoreCase(sam);
        }
        if (match.isEmpty() && StringUtils.hasText(sam)) {
            match = repo.findByUsernameIgnoreCase(sam);
        }

        if (match.isPresent()) {
            User existing = match.get();
            // Privileged SYSTEM accounts must match the verified AD logon identity,
            // not just a mutable/display email field. Preserve intentional pre-created
            // SYSTEM/ADMIN accounts whose username is the authenticated SAM account.
            if (existing.getAccountSource() == AccountSource.SYSTEM
                    && (existing.getRole() != null && existing.getRole().canReviewCarRequests())
                    && !sam.equals(normalize(existing.getUsername()))
                    && !sam.equals(normalize(existing.getDomainAccount()))) {
                throw AppException.forbidden("Domain identity does not match the privileged System account. Ask Admin to review the account binding.");
            }
            boolean changed = false;

            if (existing.getAccountSource() == null) {
                existing.setAccountSource(StringUtils.hasText(existing.getPasswordHash()) ? AccountSource.SYSTEM : AccountSource.DOMAIN);
                changed = true;
            }
            if (!Objects.equals(normalize(existing.getDomainAccount()), sam)) {
                existing.setDomainAccount(sam);
                changed = true;
            }
            if (!StringUtils.hasText(existing.getFullName()) && StringUtils.hasText(directoryUser.getDisplayName())) {
                existing.setFullName(directoryUser.getDisplayName().trim());
                changed = true;
            }
            // Auto-provisioned Domain records use the canonical corporate email.
            // Manually-created SYSTEM accounts keep the email entered by Admin.
            if (existing.getAccountSource() == AccountSource.DOMAIN && !email.equals(normalize(existing.getEmail()))) {
                Optional<User> emailOwner = repo.findByEmailIgnoreCase(email);
                if (emailOwner.isEmpty() || Objects.equals(emailOwner.get().getId(), existing.getId())) {
                    existing.setEmail(email);
                    changed = true;
                }
            }
            return changed ? repo.save(existing) : existing;
        }

        User created = new User();
        created.setUsername(sam);
        created.setEmail(email);
        created.setFullName(StringUtils.hasText(directoryUser.getDisplayName()) ? directoryUser.getDisplayName().trim() : sam);
        created.setDepartment("");
        created.setPasswordHash(null); // Domain passwords are never persisted.
        created.setDomainAccount(sam);
        created.setAccountSource(AccountSource.DOMAIN);
        created.setRole(Role.USER);
        created.setEnabled(true);
        created = repo.save(created);
        if(employeeDirectory!=null)employeeDirectory.registerNewAccount(created);

        notifications.notifyAdminsExcept(created.getId(), NotificationType.USER_CREATED, "Domain account added",
                created.getFullName()+" signed in with Domain for the first time and was added automatically.",
                "USER", created.getId(), "/users");
        socket.publish("USER_CHANGED");
        return created;
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private String reportingManager(String id,String selfId){
        if(id==null||id.isBlank())return null;
        if(Objects.equals(id,selfId))throw AppException.badRequest("SELF_APPROVAL","Reporting manager cannot be the same user.");
        User manager=repo.findById(id).filter(User::isEnabled).orElseThrow(()->AppException.badRequest("MANAGER_NOT_FOUND","Select an active reporting manager."));
        if(manager.getRole()==null || !manager.getRole().canReviewCarRequests())throw AppException.badRequest("MANAGER_ROLE_REQUIRED","Reporting manager must have Manager, Car Booking Manager or Admin role.");
        return manager.getId();
    }
    public UserResponse create(CreateUserRequest req,User actor){
        String username=req.username().trim();
        String email=req.email().trim();
        if(repo.existsByUsernameIgnoreCase(username)) throw AppException.conflict("USERNAME_EXISTS","Username already exists.");
        if(repo.existsByEmailIgnoreCase(email)) throw AppException.conflict("EMAIL_EXISTS","Email already exists.");
        User u=new User();
        u.setUsername(username);
        u.setEmail(email);
        u.setFullName(req.fullName().trim());
        u.setDepartment(req.department().trim());
        u.setPasswordHash(encoder.encode(req.password()));
        u.setAccountSource(AccountSource.SYSTEM);
        u.setReportingManagerId(reportingManager(req.reportingManagerId(),null));
        u.setRole(req.role());
        u.setEnabled(req.enabled()==null || req.enabled());
        u.setCanViewAllDashboard(Boolean.TRUE.equals(req.canViewAllDashboard()));
        u.setCanManageSchedules(Boolean.TRUE.equals(req.canManageSchedules()));
        User persisted=repo.save(u);
        if(employeeDirectory!=null){
            employeeDirectory.registerNewAccount(persisted);
            employeeDirectory.mapAccountProfile(persisted);
        }
        UserResponse saved=ResponseMapper.user(persisted);
        notifications.notifyUser(saved.id(),NotificationType.USER_CREATED,"Account created",
                "Your Car Booking account was created by "+actor.getFullName()+".","USER",saved.id(),"/dashboard");
        notifications.notifyAdminsExcept(actor.getId(),NotificationType.USER_CREATED,"User created",
                actor.getFullName()+" created "+saved.fullName()+".","USER",saved.id(),"/users");
        socket.publish("USER_CHANGED");
        return saved;
    }

    public UserResponse update(String id,UpdateUserRequest req,User actor){
        User u=find(id);
        AccountSource source = u.getAccountSource()==null ? AccountSource.SYSTEM : u.getAccountSource();
        if (source == AccountSource.SYSTEM) {
            repo.findByEmailIgnoreCase(req.email()).ifPresent(existing->{
                if(!Objects.equals(existing.getId(),id)) throw AppException.conflict("EMAIL_EXISTS","Email already exists.");
            });
        }
        if(Objects.equals(u.getId(),actor.getId()) && (!req.enabled() || req.role()!=Role.ADMIN))
            throw AppException.badRequest("SELF_ROLE_CHANGE","Administrators cannot disable or downgrade their own account.");
        // DOMAIN email/domainAccount are directory identity fields and are not editable locally.
        if (source == AccountSource.SYSTEM) u.setEmail(req.email().trim());
        u.setFullName(req.fullName().trim());
        u.setDepartment(req.department()==null?"":req.department().trim());
        if(req.reportingManagerId()!=null)u.setReportingManagerId(reportingManager(req.reportingManagerId(),id));
        boolean authChanged=u.getRole()!=req.role() || u.isEnabled()!=req.enabled();
        u.setRole(req.role());
        u.setEnabled(req.enabled());
        if(req.canViewAllDashboard()!=null) u.setCanViewAllDashboard(req.canViewAllDashboard());
        if(req.canManageSchedules()!=null) u.setCanManageSchedules(req.canManageSchedules());
        if(authChanged) u.setAuthVersion(u.getAuthVersion()+1);
        User persisted=repo.save(u);
        if(employeeDirectory!=null)employeeDirectory.mapAccountProfile(persisted);
        UserResponse saved=ResponseMapper.user(persisted);
        if(!Objects.equals(actor.getId(),u.getId())) notifications.notifyUser(u.getId(),NotificationType.USER_UPDATED,"Account updated",
                "Your account information was updated by "+actor.getFullName()+".","USER",u.getId(),"/dashboard");
        notifications.notifyAdminsExcept(actor.getId(),NotificationType.USER_UPDATED,"User updated",
                actor.getFullName()+" updated "+u.getFullName()+".","USER",u.getId(),"/users");
        socket.publish("USER_CHANGED");
        return saved;
    }

    public UserResponse setEnabled(String id,boolean enabled,User actor){
        User u=find(id);
        if(Objects.equals(u.getId(),actor.getId()) && !enabled)
            throw AppException.badRequest("SELF_DISABLE","Administrators cannot disable their own account.");
        if(u.isEnabled()!=enabled) u.setAuthVersion(u.getAuthVersion()+1);
        u.setEnabled(enabled);
        User persisted=repo.save(u);
        if(employeeDirectory!=null)employeeDirectory.mapAccountProfile(persisted);
        UserResponse saved=ResponseMapper.user(persisted);
        if(enabled && !Objects.equals(actor.getId(),u.getId())) notifications.notifyUser(u.getId(),NotificationType.USER_STATUS_CHANGED,"Account enabled",
                "Your Car Booking account was enabled by "+actor.getFullName()+".","USER",u.getId(),"/dashboard");
        notifications.notifyAdminsExcept(actor.getId(),NotificationType.USER_STATUS_CHANGED,"User status changed",
                actor.getFullName()+" "+(enabled?"enabled ":"disabled ")+u.getFullName()+".","USER",u.getId(),"/users");
        socket.publish("USER_CHANGED");
        return saved;
    }

    public ResetPasswordResponse resetPassword(String id, User actor) {
        User target = find(id);
        if (target.getAccountSource() == AccountSource.DOMAIN) {
            throw AppException.badRequest("DOMAIN_PASSWORD_MANAGED_BY_AD",
                    "Domain account passwords are managed by Active Directory and cannot be reset here.");
        }
        boolean selfReset = Objects.equals(actor.getId(), target.getId());
        String temporaryPassword = PasswordPolicy.generate(random);
        target.setPasswordHash(encoder.encode(temporaryPassword));
        // Revoking previous tokens also ends other sessions for this account.
        target.setAuthVersion(target.getAuthVersion() + 1);
        User saved = repo.save(target);
        String replacementToken = selfReset ? tokens.generate(saved) : null;

        if (!selfReset) {
            notifications.notifyUser(saved.getId(), NotificationType.USER_PASSWORD_RESET, "Password reset",
                    "Your password was reset by " + actor.getFullName()
                            + ". Sign in using the temporary password provided by Admin.",
                    "USER", saved.getId(), "/rooms");
            notifications.notifyAdminsExcept(actor.getId(), NotificationType.USER_PASSWORD_RESET, "Password reset",
                    actor.getFullName() + " reset the password for " + saved.getFullName() + ".",
                    "USER", saved.getId(), "/users");
        }
        // Avoid broadcasting or issuing notifications during a self-reset: a refresh from
        // the existing JWT could log the Admin out before the response rotates the token.
        return new ResetPasswordResponse(temporaryPassword, replacementToken);
    }

    public void delete(String id,User actor){
        User u=find(id);
        if(Objects.equals(u.getId(),actor.getId()))
            throw AppException.badRequest("SELF_DELETE","Administrators cannot delete their own account.");
        if(bookings.existsByCreatedById(id))
            throw AppException.conflict("USER_HAS_BOOKINGS","This user has booking history. Disable the account instead of deleting it.");
        String fullName=u.getFullName();
        notifications.deleteForUser(id);
        repo.delete(u);
        notifications.notifyAdminsExcept(actor.getId(),NotificationType.USER_DELETED,"User deleted",
                actor.getFullName()+" deleted "+fullName+".","USER",id,"/users");
        socket.publish("USER_CHANGED");
    }

    private User find(String id){
        return repo.findById(id).orElseThrow(()->AppException.notFound("User not found."));
    }
}
