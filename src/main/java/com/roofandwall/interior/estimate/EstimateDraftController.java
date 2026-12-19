package com.roofandwall.interior.estimate;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.customer.service.CustomerRegistrationValidator;
import com.roofandwall.interior.measurement.MeasurementService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Controller
@RequestMapping("/customers/{projectId}/estimates")
public class EstimateDraftController {
    private final CustomerQueryService customers;
    private final EstimateDraftService drafts;
    private final MeasurementService measurements;

    public EstimateDraftController(CustomerQueryService customers,
                                   EstimateDraftService drafts, MeasurementService measurements) {
        this.customers = customers;
        this.drafts = drafts;
        this.measurements = measurements;
    }

    @ModelAttribute(value = "project", binding = false)
    public CustomerItem project(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId) {
        return customers.requireProject(staff.getCompanyId(), projectId);
    }

    @InitBinder("estimateForm")
    void bind(WebDataBinder binder) {
        binder.setAllowedFields("version", "requestKey", "scopeOfWork", "excludedWork", "revisionReason",
                "validUntil", "discount", "taxPercent", "removedIds", "items[*].id", "items[*].category",
                "items[*].name", "items[*].unit", "items[*].quantity", "items[*].unitPrice", "items[*].freeItemReason");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @GetMapping({"/new", "/{id}/{action:edit|copy}"})
    public String open(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @PathVariable(required = false) Long id, @PathVariable(required = false) String action, Model model) {
        var form = drafts.open(staff.getCompanyId(), projectId, id, "copy".equals(action));
        model.addAttribute("estimateForm", form);
        return page(staff.getCompanyId(), projectId, id, action, model);
    }

    @PostMapping({"/new", "/{id}/{action:edit|copy}"})
    public String save(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @PathVariable(required = false) Long id, @PathVariable(required = false) String action,
                       @ModelAttribute("estimateForm") EstimateForm form, BindingResult errors, Model model,
                       HttpServletResponse response) {
        boolean copy = "copy".equals(action);
        if (id == null || copy) {
            try {
                if (!UUID.fromString(form.getRequestKey()).toString().equals(form.getRequestKey()))
                    throw new IllegalArgumentException();
            } catch (IllegalArgumentException | NullPointerException ex) {
                form.renewKey();
                errors.reject("request", "저장 요청을 갱신했습니다. 내용을 확인한 후 다시 저장해 주세요.");
            }
        }
        if (!errors.hasErrors()) {
            try {
                long saved = drafts.save(staff.getCompanyId(), projectId, id, copy, form);
                return "redirect:/customers/" + projectId + "/estimates/" + saved;
            } catch (ResponseStatusException ex) {
                if (!"edit".equals(action) || !HttpStatus.CONFLICT.equals(ex.getStatusCode())) throw ex;
                // 편집 중 다른 화면에서 확정한 경우 기존 409를 유지하면서 입력을 복사할 수 있게 한다.
                response.setStatus(HttpStatus.CONFLICT.value());
                errors.reject("confirmed", "이미 확정된 견적입니다. 이번 입력은 저장되지 않았습니다. 확정본을 새 차수로 복사한 뒤 아래 변경 내용을 옮겨 주세요.");
                model.addAttribute("conflict", true);
                model.addAttribute("confirmedId", id);
            } catch (EstimateDraftService.ReusedRequest ex) {
                form.renewKey();
                model.addAttribute("savedId", ex.savedId);
                errors.reject("duplicate", "이미 저장된 견적과 내용이 달라 현재 입력을 유지했습니다. 다시 저장하면 새 차수가 만들어집니다.");
            } catch (OptimisticLockingFailureException ex) {
                errors.reject("conflict", "견적 내용이 변경되었습니다. 새 창에서 최신 견적을 확인해 주세요.");
                model.addAttribute("conflict", true);
            } catch (IllegalArgumentException ex) {
                errors.reject("estimate", ex.getMessage());
            } catch (DuplicateKeyException ex) {
                form.renewKey();
                errors.reject("duplicate", "견적 차수 또는 저장 요청이 중복되었습니다. 목록을 확인한 후 다시 저장해 주세요.");
            } catch (DataAccessException ex) {
                errors.reject("save", "견적서를 저장하지 못했습니다. 입력한 내용을 확인한 후 다시 시도해 주세요.");
            }
        }
        if (form.getItems().isEmpty()) form.getItems().add(new EstimateForm.Item());
        return page(staff.getCompanyId(), projectId, id, action, model);
    }

    private String page(long companyId, long projectId, Long id, String action, Model model) {
        String base = "/customers/" + projectId + "/estimates";
        model.addAttribute("submitPath", id == null ? base + "/new" : base + "/" + id + "/" + action);
        model.addAttribute("returnPath", id == null ? base : base + "/" + id);
        model.addAttribute("copy", "copy".equals(action));
        model.addAttribute("heading", id == null ? "견적서 작성" : "copy".equals(action) ? "새 차수로 복사" : "견적서 수정");
        model.addAttribute("measurements", measurements.latest(companyId, projectId));
        model.addAttribute("categories", CustomerRegistrationValidator.CATEGORIES);
        model.addAttribute("maxItems", EstimateForm.MAX_ITEMS);
        return "estimate/form";
    }
}
