package com.roofandwall.interior.tasks;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.dao.DataAccessException;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Set;
import java.util.UUID;

@Controller
public class TaskController {
    private final TaskService tasks;
    private final WorkDirectory directory;
    private final CustomerQueryService customers;

    public TaskController(TaskService tasks, WorkDirectory directory, CustomerQueryService customers) {
        this.tasks = tasks;
        this.directory = directory;
        this.customers = customers;
    }

    @ModelAttribute
    public void requireSchema() {
        if (!directory.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @InitBinder("taskForm")
    public void bind(WebDataBinder binder) {
        binder.setAllowedFields("kind", "assigneeId", "dueAt", "description", "version", "requestKey");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @GetMapping({"/customers/{projectId}/tasks/new", "/inquiries/{inquiryId}/tasks/new", "/tasks/{id}", "/tasks/{id}/edit"})
    public String open(@PathVariable(required = false) Long projectId, @PathVariable(required = false) Long inquiryId,
                       @PathVariable(required = false) Long id,
                       @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        long companyId = staff.getCompanyId();
        var inquiry = inquiryId == null ? null : tasks.inquiry(companyId, inquiryId);
        if (inquiry != null && inquiry.projectId() != null)
            return "redirect:/customers/" + inquiry.projectId() + "/tasks/new";
        var current = prepare(companyId, projectId, inquiry, id, model);
        var form = new TaskForm();
        if (current == null) {
            form.setRequestKey(UUID.randomUUID().toString());
            Long manager = inquiry == null ? directory.projectManager(companyId, projectId) : inquiry.managerId();
            form.setAssigneeId(manager == null ? staff.getAccountId() : manager);
        } else {
            form.setKind(current.kind());
            form.setAssigneeId(current.assigneeId());
            form.setDueAt(current.dueAt());
            form.setDescription(current.description());
            form.setVersion(current.version());
        }
        model.addAttribute("taskForm", form);
        return "tasks/form";
    }

    private TaskItem prepare(long companyId, Long projectId, TaskService.InquiryTarget inquiry, Long id, Model model) {
        var current = id == null ? null : tasks.require(companyId, id);
        if (current != null) {
            model.addAttribute("taskSubject", current.customerName() + " › " +
                    (current.inquiryId() == null ? current.projectName() : "빠른 상담 #" + current.inquiryId()));
            model.addAttribute("backPath", current.returnPath());
            model.addAttribute("actionPath", "/tasks/" + id + "/edit");
        } else if (inquiry != null && inquiry.projectId() == null) {
            model.addAttribute("taskSubject", inquiry.name() + " › 빠른 상담 #" + inquiry.id());
            model.addAttribute("backPath", "/inquiries/" + inquiry.id());
            model.addAttribute("actionPath", "/inquiries/" + inquiry.id() + "/tasks/new");
        } else {
            if (inquiry != null) {
                projectId = inquiry.projectId();
                model.addAttribute("converted", true);
            }
            var project = customers.requireProject(companyId, projectId);
            model.addAttribute("taskSubject", project.getCustomerName() + " › " + project.getProjectName());
            model.addAttribute("backPath", "/customers?projectId=" + projectId);
            model.addAttribute("actionPath", "/customers/" + projectId + "/tasks/new");
        }
        model.addAttribute("currentTask", current);
        model.addAttribute("taskKinds", TaskService.KINDS);
        model.addAttribute("taskStaff", directory.staff(companyId));
        return current;
    }

    @PostMapping({"/customers/{projectId}/tasks/new", "/inquiries/{inquiryId}/tasks/new", "/tasks/{id}/edit"})
    public String save(@PathVariable(required = false) Long projectId, @PathVariable(required = false) Long inquiryId,
                       @PathVariable(required = false) Long id,
                       @AuthenticationPrincipal StaffPrincipal staff, @ModelAttribute("taskForm") TaskForm form,
                       BindingResult errors, Model model) {
        long companyId = staff.getCompanyId();
        var inquiry = inquiryId == null ? null : tasks.inquiry(companyId, inquiryId);
        var current = prepare(companyId, projectId, inquiry, id, model);
        tasks.validate(companyId, form, errors);
        if (current == null) {
            try {
                if (!UUID.fromString(form.getRequestKey()).toString().equals(form.getRequestKey()))
                    throw new IllegalArgumentException();
            } catch (IllegalArgumentException | NullPointerException ex) {
                form.setRequestKey(UUID.randomUUID().toString());
                errors.reject("key", "요청을 갱신했습니다. 입력한 내용을 확인하고 다시 저장해 주세요.");
            }
        }
        if (errors.hasErrors() || (inquiry != null && inquiry.projectId() != null)) return "tasks/form";
        try {
            if (current != null) return "redirect:" + tasks.update(companyId, id, form).returnPath();
            if (inquiry != null) {
                tasks.createForInquiry(companyId, inquiry.customerId(), inquiry.id(), staff.getAccountId(),
                        form.getAssigneeId(), form.getDueAt(), form.getKind(), form.getDescription(), form.getRequestKey());
                return "redirect:/inquiries/" + inquiry.id();
            }
            tasks.createForProject(companyId, projectId, staff.getAccountId(), form.getAssigneeId(),
                    form.getDueAt(), form.getKind(), form.getDescription(), form.getRequestKey());
            return "redirect:/customers?projectId=" + projectId;
        } catch (TaskService.ReusedTask conflict) {
            form.setRequestKey(UUID.randomUUID().toString());
            errors.reject("reused", "이미 사용한 등록 화면입니다. 이번 입력은 저장되지 않았습니다. 별도 업무로 추가하려면 내용을 확인한 뒤 다시 등록해 주세요.");
        } catch (OptimisticLockingFailureException ex) {
            if (inquiryId != null) prepare(companyId, null, tasks.inquiry(companyId, inquiryId), null, model);
            else model.addAttribute("conflict", true);
        } catch (DataAccessException ex) {
            errors.reject("failed", "저장하지 못했습니다. 입력한 내용을 확인한 후 다시 시도해 주세요.");
        }
        return "tasks/form";
    }

    @PostMapping("/tasks/{id}/toggle")
    public String toggle(@PathVariable long id, @RequestParam Long version,
                         @RequestHeader(value = "X-Cms-Fragment", defaultValue = "") String fragment,
                         @RequestParam(defaultValue = "") String returnTo,
                         @RequestParam(defaultValue = "") String view, @RequestParam(required = false) Boolean mine,
                         @AuthenticationPrincipal StaffPrincipal staff, Model model, RedirectAttributes redirect) {
        try {
            var task = tasks.toggle(staff.getCompanyId(), id, staff.getAccountId(), version);
            if ("task-results".equals(fragment)) {
                model.addAttribute("tasks", task.projectId() != null
                        ? tasks.forProject(staff.getCompanyId(), task.projectId())
                        : tasks.forInquiry(staff.getCompanyId(), task.inquiryId()));
                return "tasks/list :: rows";
            }
            if (!"home".equals(returnTo)) return "redirect:" + task.returnPath();
            if (Set.of("open", "late", "today", "done").contains(view)) redirect.addAttribute("view", view);
            if (mine != null) redirect.addAttribute("mine", mine);
            return "redirect:/home";
        } catch (OptimisticLockingFailureException ex) {
            model.addAttribute("conflict", true);
        } catch (DataAccessException ex) {
            model.addAttribute("failed", true);
        }
        return open(null, null, id, staff, model);
    }
}
