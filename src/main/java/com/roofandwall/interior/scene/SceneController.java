package com.roofandwall.interior.scene;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import com.roofandwall.interior.customer.controller.CustomerWorkspace;
import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.dto.CustomerItem;

/** 고객·현장과 상담 내용을 조회한다. 수정·삭제는 CustomerController에서 처리한다. */
@Controller
public class SceneController {
    private final CustomerWorkspace workspace;

    public SceneController(CustomerWorkspace workspace) {
        this.workspace = workspace;
    }

    @GetMapping("/customers/detail")
    public String detail(@RequestParam(required = false) Long projectId,
                         @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String status,
                         @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "") String view,
                         @RequestHeader(value = "X-Cms-Fragment", defaultValue = "") String fragment,
                         @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        model.addAttribute("q", q.strip());
        model.addAttribute("status", status);
        model.addAttribute("page", Math.max(1, page));
        model.addAttribute("tableView", "table".equals(view));
        model.addAttribute("selected", projectId != null);
        if (projectId == null) model.addAttribute("form", new CustomerItem());
        else workspace.detail(model, staff.getCompanyId(), projectId);
        return "main".equals(fragment) ? "customer/customer-detail :: #main" : "customer/customer-detail";
    }
}
