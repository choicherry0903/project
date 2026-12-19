package com.roofandwall.interior.customer.controller;

import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.work.RegistrationWork;
import com.roofandwall.interior.customer.service.ProjectRegistrationService;
import com.roofandwall.interior.auth.service.StaffPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.validation.BindingResult;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import com.roofandwall.interior.customer.service.CustomerRegistrationValidator;
import java.util.UUID;
import java.util.List;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.dao.OptimisticLockingFailureException;

@Controller
public class CustomerController {

    private final CustomerQueryService customerQueryService;
    private final CustomerRegistrationValidator validator;
    private final ProjectRegistrationService projectRegistration;
    private final CustomerWorkspace workspace;
    private final RegistrationWork work;

    public CustomerController(CustomerQueryService customerQueryService, CustomerRegistrationValidator validator,
                              ProjectRegistrationService projectRegistration, CustomerWorkspace workspace, RegistrationWork work) {
        this.customerQueryService = customerQueryService;
        this.validator = validator;
        this.projectRegistration = projectRegistration;
        this.workspace = workspace;
        this.work = work;
    }

    @InitBinder("form")
    public void bindRegistration(WebDataBinder binder) {
        binder.setAllowedFields("requestKey", "customerVersion", "projectVersion", "customerName", "customerPhone", "projectName", "siteAddress",
                "memo", "commonReason", "consultationItems[*].id", "consultationItems[*].category",
                "salesId", "siteManagerId", "addTask", "task.kind", "task.assigneeId", "task.dueAt", "task.description",
                "consultationItems[*].customCategory", "consultationItems[*].content");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @ModelAttribute("emptyConsultation")
    public CustomerItem.ConsultationItem emptyConsultation() {
        return new CustomerItem.ConsultationItem();
    }

    @GetMapping("/customers")
    public String list(Model model, @AuthenticationPrincipal StaffPrincipal staff,
                       @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String status,
                       @RequestParam(required = false) Long projectId, @RequestParam(defaultValue = "") String view,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestHeader(value = "X-Cms-Fragment", defaultValue = "") String fragment) {
        boolean table = "table".equals(view);
        if ("project-selection".equals(fragment) && !table && projectId != null) {
            workspace.selection(model, staff.getCompanyId(), q.strip(), status, projectId, Math.max(1, page));
            return "customer/customer-list :: #project-selection";
        }
        workspace.list(model, staff.getCompanyId(), q.strip(), status, projectId, table, page);
        return "main".equals(fragment) ? "customer/customer-list :: #main" : "customer/customer-list";
    }

    private CustomerItem newRegistrationForm() {
        var form = new CustomerItem();
        form.setRequestKey(UUID.randomUUID().toString());
        form.getConsultationItems().add(new CustomerItem.ConsultationItem());
        return form;
    }

    @GetMapping("/customers/regform")
    public String regform(Model model, @AuthenticationPrincipal StaffPrincipal staff) {
        work.prepare(model, staff.getCompanyId());
        model.addAttribute("form", newRegistrationForm());
        return "customer/customer-registration";
    }

    @PostMapping("/customers/insertCustomer")
    public String insertCustomer(@AuthenticationPrincipal StaffPrincipal staff,
                                 @ModelAttribute("form") CustomerItem form, BindingResult errors,
                                 @RequestParam(defaultValue = "false") boolean checkPhone,
                                 @RequestParam(required = false) String separatePhone, Model model) {
        String digits = ProjectRegistrationService.phoneDigits(form.getCustomerPhone());
        work.prepare(model, staff.getCompanyId());
        if (checkPhone) {
            if (digits.isEmpty() || form.getCustomerPhone().length() > 15)
                errors.rejectValue("customerPhone", "invalid", "확인할 연락처를 입력해 주세요.");
        } else {
            validator.validate(form, errors);
            work.validate(staff.getCompanyId(), form, errors);
        }
        if (errors.hasErrors()) {
            if (errors.hasFieldErrors("requestKey")) form.setRequestKey(UUID.randomUUID().toString());
            return "customer/customer-registration";
        }
        try {
            long company = staff.getCompanyId();
            if (checkPhone) return showMatches(model, digits, projectRegistration.findByPhone(company, form.getCustomerPhone()));
            return projectRegistration.registerByPhone(company, form.getCustomerPhone(), matches -> {
                // 별도 등록 동의는 확인한 연락처에만 적용한다.
                if (!matches.isEmpty() && !digits.equals(separatePhone)) {
                    if (projectRegistration.replay(company, staff.getAccountId(), null, form).isPresent())
                        return "redirect:/customers";
                    return showMatches(model, digits, matches);
                }
                customerQueryService.insertCustomer(company, staff.getAccountId(), form);
                return "redirect:/customers";
            });
        } catch (ProjectRegistrationService.ReusedRegistration conflict) {
            return reusedRegistration(form, errors, "customer/customer-registration");
        } catch (IllegalArgumentException ex) {
            errors.reject("work", "담당자와 후속 업무를 다시 확인해 주세요.");
            return "customer/customer-registration";
        } catch (DuplicateKeyException ex) {
            // INSERT 실패 트랜잭션이 롤백된 뒤, 같은 업체에서 완료된 요청인지 확인한다.
            try {
                if (projectRegistration.replay(staff.getCompanyId(), staff.getAccountId(), null, form).isPresent())
                    return "redirect:/customers";
            } catch (ProjectRegistrationService.ReusedRegistration conflict) {
                return reusedRegistration(form, errors, "customer/customer-registration");
            } catch (DataAccessException unavailable) {
                // 연결 실패도 입력 화면에서 재시도할 수 있도록 처리한다.
            }
            errors.reject("save", "등록하지 못했습니다. 입력 내용을 확인한 뒤 다시 시도해 주세요.");
            return "customer/customer-registration";
        } catch (DataAccessException ex) {
            errors.reject("save", "등록하지 못했습니다. 잠시 후 다시 시도해 주세요. 입력 내용은 유지됩니다.");
            return "customer/customer-registration";
        }
    }

    private String showMatches(Model model, String digits, List<ProjectRegistrationService.ExistingCustomer> matches) {
        model.addAttribute("matchingCustomers", matches);
        model.addAttribute("checkedPhone", digits);
        model.addAttribute("canAddProject", projectRegistration.canAddProject());
        return "customer/customer-registration";
    }

    private String reusedRegistration(CustomerItem form, BindingResult errors, String page) {
        form.setRequestKey(UUID.randomUUID().toString());
        errors.reject("reused", "이미 사용한 등록 화면입니다. 이번 입력은 저장되지 않았습니다. 별도 등록하려면 기존 기록을 확인하고 다시 저장해 주세요.");
        return page;
    }

    @GetMapping("/customers/{projectId}/projects/new")
    public String newProject(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        work.prepare(model, staff.getCompanyId());
        model.addAttribute("sourceProject", customerQueryService.requireProject(staff.getCompanyId(), projectId));
        model.addAttribute("canAddProject", projectRegistration.canAddProject());
        model.addAttribute("form", newRegistrationForm());
        return "customer/project-registration";
    }

    @PostMapping("/customers/{projectId}/projects/new")
    public String addProject(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff,
                             @ModelAttribute("form") CustomerItem form, BindingResult errors,
                             @RequestParam(defaultValue = "false") boolean prepare, Model model) {
        var source = customerQueryService.requireProject(staff.getCompanyId(), projectId);
        work.prepare(model, staff.getCompanyId());
        form.setSalesId(null);
        model.addAttribute("sourceProject", source);
        boolean canAdd = projectRegistration.canAddProject();
        model.addAttribute("canAddProject", canAdd);
        form.setCustomerName(source.getCustomerName());
        form.setCustomerPhone(source.getCustomerPhone());
        // 중복 확인에서 넘어온 현장과 상담 입력값은 유지하고 별도 확인 후 저장한다.
        if (prepare || !canAdd) return "customer/project-registration";
        validator.validate(form, errors);
        work.validate(staff.getCompanyId(), form, errors);
        if (errors.hasErrors()) {
            if (errors.hasFieldErrors("requestKey")) form.setRequestKey(UUID.randomUUID().toString());
            return "customer/project-registration";
        }
        try {
            long id = projectRegistration.addProject(staff.getCompanyId(), projectId, staff.getAccountId(), form);
            return "redirect:/customers?projectId=" + id;
        } catch (ProjectRegistrationService.ReusedRegistration conflict) {
            return reusedRegistration(form, errors, "customer/project-registration");
        } catch (IllegalArgumentException ex) {
            errors.reject("work", "담당자와 후속 업무를 다시 확인해 주세요.");
            return "customer/project-registration";
        } catch (DataAccessException ex) {
            errors.reject("save", "현장을 추가하지 못했습니다. 잠시 후 다시 시도해 주세요. 입력 내용은 유지됩니다.");
            return "customer/project-registration";
        }
    }

    @GetMapping("/customers/{projectId}/edit")
    public String edit(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        model.addAttribute("form", customerQueryService.requireDetail(staff.getCompanyId(), projectId));
        model.addAttribute("editing", true);
        model.addAttribute("projectId", projectId);
        return "customer/customer-registration";
    }

    @PostMapping("/customers/{projectId}/edit")
    public String update(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff,
                         @ModelAttribute("form") CustomerItem form, BindingResult errors, Model model,
                         @RequestParam(defaultValue = "false") boolean commonSubmitted) {
        var current = customerQueryService.requireDetail(staff.getCompanyId(), projectId);
        model.addAttribute("editing", true);
        model.addAttribute("projectId", projectId);
        form.setStatus(current.getStatus());
        form.setOnHold(current.isOnHold());
        if (!commonSubmitted) {
            form.setMemo(current.getMemo());
            if (form.getConsultationItems().isEmpty()) form.setConsultationItems(current.getConsultationItems());
        }
        validator.validateDetails(form, errors);
        validateVersions(form, errors);
        if (!errors.hasErrors()) {
            try {
                customerQueryService.updateCustomer(staff.getCompanyId(), projectId, staff.getAccountId(), form);
                return "redirect:/customers/detail?projectId=" + projectId;
            } catch (IllegalArgumentException ex) {
                errors.reject("common", ex.getMessage());
            } catch (OptimisticLockingFailureException ex) {
                errors.reject("conflict", "다른 화면에서 정보가 변경되었습니다. 최신 정보를 다시 불러온 뒤 수정해 주세요.");
            } catch (DataAccessException ex) {
                errors.reject("save", "수정하지 못했습니다. 잠시 후 다시 시도해 주세요. 입력 내용은 유지됩니다.");
            }
        }
        return "customer/customer-registration";
    }

    @GetMapping("/customers/{projectId}/delete")
    public String deleteForm(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        var form = customerQueryService.requireProject(staff.getCompanyId(), projectId);
        model.addAttribute("form", form);
        model.addAttribute("linkedSites", customerQueryService.projectNames(staff.getCompanyId(), form.getCustomerId()));
        model.addAttribute("impact", customerQueryService.archiveImpact(staff.getCompanyId(), form.getCustomerId()));
        model.addAttribute("projectId", projectId);
        return "customer/customer-delete";
    }

    @PostMapping("/customers/{projectId}/delete")
    public String delete(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff,
                         @ModelAttribute("form") CustomerItem form, BindingResult errors,
                         @RequestParam(defaultValue = "0") long taskRevision,
                         @RequestParam(defaultValue = "0") long siteRevision,
                         @RequestParam(defaultValue = "false") boolean confirmed, Model model) {
        var current = customerQueryService.requireProject(staff.getCompanyId(), projectId);
        model.addAttribute("projectId", projectId);
        form.setCustomerName(current.getCustomerName());
        form.setProjectName(current.getProjectName());
        model.addAttribute("linkedSites", customerQueryService.projectNames(staff.getCompanyId(), current.getCustomerId()));
        model.addAttribute("impact", customerQueryService.archiveImpact(staff.getCompanyId(), current.getCustomerId()));
        validateVersions(form, errors);
        if (!confirmed) errors.reject("confirmation", "삭제 안내를 확인하고 동의해 주세요.");
        if (!errors.hasErrors()) {
            try {
                customerQueryService.archiveCustomer(staff.getCompanyId(), projectId, form, taskRevision, siteRevision);
                return "redirect:/customers";
            } catch (OptimisticLockingFailureException ex) {
                errors.reject("conflict", "정보가 변경되었습니다. 삭제 화면을 다시 열어 최신 정보를 확인해 주세요.");
            } catch (DataAccessException ex) {
                errors.reject("delete", "삭제하지 못했습니다. 잠시 후 다시 시도해 주세요.");
            }
        }
        return "customer/customer-delete";
    }

    private void validateVersions(CustomerItem form, BindingResult errors) {
        if (form.getCustomerVersion() == null || form.getCustomerVersion() < 0
                || form.getProjectVersion() == null || form.getProjectVersion() < 0)
            errors.reject("version", "요청이 올바르지 않습니다. 화면을 다시 열어 주세요.");
    }
}
