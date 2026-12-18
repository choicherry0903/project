package com.roofandwall.interior.finance;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.server.ResponseStatusException;

@ControllerAdvice(basePackageClasses=FinanceAccess.class)
public class FinanceAccess {
    private final FinancePermissions permissions;
    private final FinanceSchema schema;

    public FinanceAccess(FinancePermissions permissions, FinanceSchema schema) {
        this.permissions = permissions;
        this.schema = schema;
    }

    @ModelAttribute
    public void check(@AuthenticationPrincipal StaffPrincipal staff) {
        if (!schema.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (staff==null || !permissions.allowed(staff.getCompanyId(),staff.getAccountId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
