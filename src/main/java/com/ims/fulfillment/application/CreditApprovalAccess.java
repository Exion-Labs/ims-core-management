package com.ims.fulfillment.application;

import com.ims.shared.exception.ForbiddenException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** Decides who may let an order exceed the customer's credit limit. */
final class CreditApprovalAccess {

    private static final String CREDIT_APPROVE = "ORDER:CREDIT_APPROVE";

    private CreditApprovalAccess() {
    }

    static void requireApprover() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities().stream().noneMatch(a -> CREDIT_APPROVE.equals(a.getAuthority()))) {
            throw new ForbiddenException("You do not have permission to approve credit above the limit");
        }
    }
}
