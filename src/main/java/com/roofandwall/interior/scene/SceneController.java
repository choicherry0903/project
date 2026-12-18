package com.roofandwall.interior.scene;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import com.roofandwall.interior.customer.controller.CustomerWorkspace;
import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;

/** 고객·현장과 상담 내용을 조회한다. 수정·삭제는 CustomerController에서 처리한다. */
@Controller
public class SceneController {
    private final CustomerQueryService customerQueryService;

    private final CustomerWorkspace workspace;

    public SceneController(CustomerQueryService customerQueryService, CustomerWorkspace workspace) {
        this.customerQueryService = customerQueryService;
        this.workspace = workspace;
    }

    @GetMapping("/customers/detail")
    public String detail(@RequestParam(required = false) Long projectId,
                         @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        model.addAttribute("selected", projectId != null);
        if (projectId == null) model.addAttribute("form", new CustomerItem());
        else workspace.detail(model, staff.getCompanyId(), customerQueryService.requireDetail(staff.getCompanyId(), projectId));
        return "customer/customer-detail";
    }
}
