package com.roofandwall.interior.billing;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.server.ResponseStatusException;

@ControllerAdvice(basePackages={"com.roofandwall.interior.contract", "com.roofandwall.interior.payment"})
public class BillingAccess {
    private final BillingSchema schema;
    private final WorkDirectory staff;

    public BillingAccess(BillingSchema schema, WorkDirectory staff) {
        this.schema = schema;
        this.staff = staff;
    }

    @ModelAttribute
    public void check(@AuthenticationPrincipal StaffPrincipal principal) {
        if (!schema.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (principal == null || !staff.active(principal.getCompanyId(),principal.getAccountId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
