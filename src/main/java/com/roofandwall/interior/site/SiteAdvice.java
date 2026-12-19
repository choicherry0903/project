package com.roofandwall.interior.site;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.billing.BillingSchema;
import com.roofandwall.interior.care.CareSchema;
import com.roofandwall.interior.operations.OperationsSchema;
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

    private final CareSchema care;

    public SiteAdvice(SiteSchema schema, BillingSchema billing, OperationsSchema operations, CareSchema care) {
        this.care = care;
        this.schema = schema;
        this.billing = billing;
        this.operations = operations;
    }

    @ModelAttribute("briefingReady")
    public boolean briefingReady(Model model) {
        return Boolean.TRUE.equals(model.getAttribute("hasMembership")) && care.ready();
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
