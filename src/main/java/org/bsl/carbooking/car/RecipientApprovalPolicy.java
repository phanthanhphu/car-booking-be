package org.bsl.carbooking.car;

import java.util.Collection;

/** Match only the authenticated account email against saved, enabled recipients. */
public final class RecipientApprovalPolicy {
    private RecipientApprovalPolicy() {}
    public static boolean isExempt(String accountEmail, Collection<String> enabledRecipients) {
        if (accountEmail == null || accountEmail.isBlank() || enabledRecipients == null) return false;
        String email = accountEmail.trim();
        return enabledRecipients.stream().anyMatch(r -> r != null && email.equalsIgnoreCase(r.trim()));
    }
}
