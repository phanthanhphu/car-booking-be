package org.bsl.carbooking.employee;

import org.bsl.carbooking.model.Role;
import org.bsl.carbooking.model.User;

/** Role-based default for Department Managers; explicit revocation and HR status win. */
public final class RequestApprovalPolicy {
    private RequestApprovalPolicy() {}
    public static boolean allowed(User user, Employee employee) {
        if(user==null||!user.isEnabled()||user.getRole()==null||user.getRole()==Role.VIEWER||user.getEmail()==null||user.getEmail().isBlank()) return false;
        if(employee!=null&&(!employee.active()||"DENY".equals(employee.approvalOverride()))) return false;
        return user.getRole()==Role.ROOM_MANAGER||(employee!=null&&employee.approvalGranted());
    }
}
