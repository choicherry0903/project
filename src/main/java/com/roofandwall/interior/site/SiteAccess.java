package com.roofandwall.interior.site;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.estimate.EstimateController;
import com.roofandwall.interior.measurement.MeasurementController;
import com.roofandwall.interior.photo.PhotoController;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.server.ResponseStatusException;

@ControllerAdvice(basePackageClasses={PhotoController.class, MeasurementController.class, EstimateController.class})
public class SiteAccess {
    private final SiteSchema schema;
    private final WorkDirectory directory;

    public SiteAccess(SiteSchema schema, WorkDirectory directory) {
        this.schema = schema;
        this.directory = directory;
    }

    @ModelAttribute
    public void check(@AuthenticationPrincipal StaffPrincipal staff) {
        if (!schema.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (staff == null || !directory.active(staff.getCompanyId(), staff.getAccountId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
