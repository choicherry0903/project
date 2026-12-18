package com.roofandwall.interior.site;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.billing.BillingSchema;
import com.roofandwall.interior.care.CareSchema;
import com.roofandwall.interior.operations.OperationsSchema;
import com.roofandwall.interior.finance.FinancePermissions;
import org.springframework.ui.Model;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@ControllerAdvice
public class SiteAdvice {
    private final SiteSchema schema;

    private final BillingSchema billing;

    private final OperationsSchema operations;

    private final FinancePermissions finance;

    private final CareSchema care;

    public SiteAdvice(SiteSchema schema, BillingSchema billing, OperationsSchema operations, FinancePermissions finance, CareSchema care) {
        this.care = care;
        this.schema = schema;
        this.billing = billing;
        this.operations = operations;
        this.finance = finance;
    }

    @ModelAttribute
    public void financeAccess(@AuthenticationPrincipal StaffPrincipal staff, Model model) {
        var member = staff == null ? null : finance.membership(staff.getCompanyId(), staff.getAccountId());
        model.addAttribute("financeReady",member!=null && (member.admin() || member.enabled()));
        model.addAttribute("financeAdmin",member!=null && member.admin());
        model.addAttribute("briefingReady",member!=null && care.ready());
    }

    @ModelAttribute("careReady")
    public boolean careReady(@AuthenticationPrincipal StaffPrincipal staff) {
        return staff != null && care.ready();
    }

    @ModelAttribute("operationsReady")
    public boolean operationsReady(@AuthenticationPrincipal StaffPrincipal staff) {
        return staff != null && operations.ready();
    }

    @ModelAttribute("billingReady")
    public boolean billingReady(@AuthenticationPrincipal StaffPrincipal staff) {
        return staff != null && billing.ready();
    }

    @ModelAttribute("siteReady")
    public boolean siteReady(@AuthenticationPrincipal StaffPrincipal staff) {
        return staff != null && schema.ready();
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    public String oversizedUpload() { return "site/too-large"; }
}
