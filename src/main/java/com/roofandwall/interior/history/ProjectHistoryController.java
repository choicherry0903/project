package com.roofandwall.interior.history;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.customer.service.CustomerRegistrationValidator;
import com.roofandwall.interior.tasks.TaskService;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Controller
@RequestMapping("/customers/{projectId}")
public class ProjectHistoryController {
    private static final List<String> CHANNELS = List.of("전화", "방문", "문자", "카카오톡", "이메일", "기타");
    private final ProjectHistoryService history;
    private final CustomerQueryService customers;
    private final CustomerRegistrationValidator validator;
    private final HistorySchema schema;
    private final TaskService tasks;
    private final WorkDirectory directory;

    public ProjectHistoryController(ProjectHistoryService history, CustomerQueryService customers,
                                    CustomerRegistrationValidator validator, HistorySchema schema,
                                    TaskService tasks, WorkDirectory directory) {
        this.history = history;
        this.customers = customers;
        this.validator = validator;
        this.schema = schema;
        this.tasks = tasks;
        this.directory = directory;
    }

    @ModelAttribute(value = "project", binding = false)
    public CustomerItem project(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff) {
        if (!schema.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return customers.requireProject(staff.getCompanyId(), projectId);
    }

    @InitBinder("draft")
    public void bind(WebDataBinder binder) {
        binder.setAllowedFields("requestKey", "consultedAt", "channel", "revision", "reason", "projectVersion",
                "target", "consultationItems[*].category", "consultationItems[*].customCategory",
                "consultationItems[*].content", "addTask", "task.kind", "task.dueAt",
                "task.assigneeId", "task.description");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @GetMapping({"/consultations/new", "/consultations/{entryId}/correct"})
    public String consultationForm(@PathVariable long projectId, @PathVariable(required = false) Long entryId,
                                   @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        var current = prepareConsultation(staff.getCompanyId(), projectId, entryId, model);
        var draft = new HistoryForm();
        draft.setRequestKey(UUID.randomUUID().toString());
        if (current == null) {
            draft.setChannel(CHANNELS.getFirst());
            draft.setConsultedAt(LocalDateTime.now(HistoryEntry.SEOUL).truncatedTo(ChronoUnit.MINUTES));
            draft.getConsultationItems().add(new CustomerItem.ConsultationItem());
            if (directory.ready()) {
                Long manager = directory.projectManager(staff.getCompanyId(), projectId);
                draft.getTask().setAssigneeId(manager == null ? staff.getAccountId() : manager);
            }
        } else {
            draft.setRevision(current.revision());
            draft.setChannel(current.channel());
            draft.setConsultedAt(current.occurredAt().atZoneSameInstant(HistoryEntry.SEOUL).toLocalDateTime());
            draft.setConsultationItems(current.items());
        }
        model.addAttribute("draft", draft);
        return "history/consultation";
    }

    private HistoryEntry prepareConsultation(long companyId, long projectId, Long entryId, Model model) {
        var current = entryId == null ? null : history.consultation(companyId, projectId, entryId);
        model.addAttribute("current", current);
        model.addAttribute("categories", CustomerRegistrationValidator.CATEGORIES);
        model.addAttribute("channels", CHANNELS);
        if (entryId == null && directory.ready()) {
            model.addAttribute("taskStaff", directory.staff(companyId));
            model.addAttribute("taskKinds", TaskService.KINDS);
        }
        return current;
    }

    @PostMapping({"/consultations/new", "/consultations/{entryId}/correct"})
    public String submitConsultation(@PathVariable long projectId, @PathVariable(required = false) Long entryId,
                                     @AuthenticationPrincipal StaffPrincipal staff,
                                     @ModelAttribute("draft") HistoryForm draft, BindingResult errors, Model model) {
        var current = prepareConsultation(staff.getCompanyId(), projectId, entryId, model);
        validateRequest(draft, errors, current != null);
        if (draft.getChannel() == null || (!CHANNELS.contains(draft.getChannel())
                && !(current != null && "등록 시 입력".equals(current.channel()) && current.channel().equals(draft.getChannel())))) {
            errors.reject("channel", "상담 경로를 선택해 주세요.");
        }
        if (draft.getConsultedAt() == null || draft.getConsultedAt().isAfter(LocalDateTime.now(HistoryEntry.SEOUL))) {
            errors.reject("time", "상담 일시는 현재 또는 이전 시간으로 입력해 주세요.");
        }
        if (draft.getConsultationItems().isEmpty()) draft.getConsultationItems().add(new CustomerItem.ConsultationItem());
        validator.validateConsultations(draft, errors);
        if (draft.getConsultationItems().stream().noneMatch(ProjectHistoryService::hasContent)) {
            errors.reject("empty", "상담 내용을 한 항목 이상 입력해 주세요.");
        }
        if (entryId == null && (draft.isAddTask() || directory.ready())) {
            if (draft.isAddTask()) tasks.validate(staff.getCompanyId(), draft.getTask(), errors);
            return save(projectId, "history/consultation", errors, model,
                    () -> tasks.saveWithConsultation(staff.getCompanyId(), projectId, staff.getAccountId(), draft));
        }
        return save(projectId, "history/consultation", errors, model,
                () -> history.saveConsultation(staff.getCompanyId(), projectId, staff.getAccountId(), entryId, draft));
    }

    @GetMapping("/stage")
    public String stageForm(@ModelAttribute(value = "project", binding = false) CustomerItem project, Model model) {
        var draft = new HistoryForm();
        draft.setRequestKey(UUID.randomUUID().toString());
        draft.setProjectVersion(project.getProjectVersion());
        model.addAttribute("draft", draft);
        model.addAttribute("options", ProjectHistoryService.stageOptions(project.getStatus(), project.isOnHold()));
        return "history/stage";
    }

    @PostMapping("/stage")
    public String changeStage(@ModelAttribute(value = "project", binding = false) CustomerItem project,
                              @AuthenticationPrincipal StaffPrincipal staff, @ModelAttribute("draft") HistoryForm draft,
                              BindingResult errors, Model model) {
        model.addAttribute("options", ProjectHistoryService.stageOptions(project.getStatus(), project.isOnHold()));
        validateRequest(draft, errors, true);
        if (draft.getTarget() == null) errors.reject("stage", "변경할 단계를 선택해 주세요.");
        return save(project.getId(), "history/stage", errors, model,
                () -> history.changeStage(staff.getCompanyId(), project.getId(), staff.getAccountId(), draft));
    }

    private void validateRequest(HistoryForm draft, BindingResult errors, boolean reasonRequired) {
        try {
            if (!UUID.fromString(draft.getRequestKey()).toString().equals(draft.getRequestKey())) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException | NullPointerException ex) {
            draft.setRequestKey(UUID.randomUUID().toString());
            errors.reject("key", "요청이 만료되었습니다. 내용을 확인하고 다시 저장해 주세요.");
        }
        if (reasonRequired && (draft.getReason() == null || draft.getReason().length() > 1000)) {
            errors.reject("reason", "사유를 1~1,000자로 입력해 주세요.");
        }
    }

    private String save(long projectId, String page, BindingResult errors, Model model, Runnable operation) {
        if (errors.hasErrors()) return page;
        try {
            operation.run();
            return "redirect:/customers?projectId=" + projectId;
        } catch (ProjectHistoryService.ReusedRequest conflict) {
            if ("history/consultation".equals(page) && model.getAttribute("current")==null) {
                ((HistoryForm)errors.getTarget()).setRequestKey(UUID.randomUUID().toString());
                errors.reject("reused", "이미 사용한 등록 화면입니다. 이번 입력은 저장되지 않았습니다. 별도 상담으로 추가하려면 내용을 확인한 뒤 다시 저장해 주세요.");
            } else {
                errors.reject("reused", "이미 처리한 요청입니다. 이번 입력은 저장되지 않았습니다. 최신 기록을 확인해 주세요.");
                model.addAttribute("conflict", true);
            }
        } catch (OptimisticLockingFailureException conflict) {
            errors.reject("conflict", "저장할 수 없습니다. 새 창에서 최신 기록을 확인하고 변경 사항을 반영해 주세요.");
            model.addAttribute("conflict", true);
        } catch (DataAccessException ex) {
            errors.reject("failed", "저장하지 못했습니다. 입력한 내용은 유지됩니다. 잠시 후 다시 시도해 주세요.");
        }
        return page;
    }
}
