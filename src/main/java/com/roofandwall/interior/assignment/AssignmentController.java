package com.roofandwall.interior.assignment;

import com.roofandwall.interior.assignment.AssignmentService.Target;
import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping({"/customers/{projectId}/assign", "/inquiries/{inquiryId}/assign"})
public class AssignmentController {
    private final AssignmentService service;
    private final WorkDirectory directory;

    public AssignmentController(AssignmentService service, WorkDirectory directory) {
        this.service = service;
        this.directory = directory;
    }

    @GetMapping
    public String form(@PathVariable(required = false) Long projectId, @PathVariable(required = false) Long inquiryId,
                       @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        long companyId = staff.getCompanyId();
        var assignment = service.current(companyId, new Target(projectId, inquiryId), false);
        var employees = directory.staff(companyId);
        model.addAttribute("assignment", assignment);
        model.addAttribute("projectId", projectId);
        model.addAttribute("inquiryId", inquiryId);
        model.addAttribute("employees", employees);
        // 비활성화된 기존 담당자는 다른 담당을 변경해도 자동으로 해제하지 않는다.
        model.addAttribute("inactiveSales", assignment.salesId() != null &&
                employees.stream().noneMatch(s -> s.id() == assignment.salesId()));
        model.addAttribute("inactiveSite", assignment.siteManagerId() != null &&
                employees.stream().noneMatch(s -> s.id() == assignment.siteManagerId()));
        model.addAttribute("changes", service.history(companyId, assignment.customerId(), projectId));
        return "assignment/form";
    }

    @PostMapping
    public String change(@PathVariable(required = false) Long projectId, @PathVariable(required = false) Long inquiryId,
                         @AuthenticationPrincipal StaffPrincipal staff, @RequestParam long customerVersion,
                         @RequestParam(required = false) Long assignmentVersion, @RequestParam long salesId,
                         @RequestParam(required = false) Long siteManagerId, Model model, RedirectAttributes redirect) {
        if (projectId != null && (assignmentVersion == null || siteManagerId == null)
                || inquiryId != null && (assignmentVersion != null || siteManagerId != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        try {
            boolean changed = service.update(staff.getCompanyId(), new Target(projectId, inquiryId),
                    staff.getAccountId(), customerVersion, assignmentVersion, salesId == 0 ? null : salesId,
                    siteManagerId == null || siteManagerId == 0 ? null : siteManagerId);
            redirect.addFlashAttribute("assignmentNotice", changed ? "담당자를 변경했습니다." : "변경된 담당자가 없습니다.");
            return "redirect:" + (projectId == null ? "/inquiries/" + inquiryId : "/customers/" + projectId) + "/assign";
        } catch (OptimisticLockingFailureException ex) {
            model.addAttribute("assignmentError", "다른 직원이 먼저 수정했습니다. 최신 정보를 확인하고 다시 선택해 주세요.");
        } catch (IllegalArgumentException ex) {
            model.addAttribute("assignmentError", ex.getMessage());
        } catch (DataAccessException ex) {
            model.addAttribute("assignmentError", "저장하지 못했습니다. 현재 담당자를 확인하고 다시 시도해 주세요.");
        }
        return form(projectId, inquiryId, staff, model);
    }
}
