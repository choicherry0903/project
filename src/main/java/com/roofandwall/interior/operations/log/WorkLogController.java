package com.roofandwall.interior.operations.log;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.operations.OperationsSite;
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
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/customers/{projectId}/logs")
public class WorkLogController {
    private final OperationsSite sites;
    private final WorkLogService logs;

    public WorkLogController(OperationsSite sites, WorkLogService logs) {
        this.sites = sites;
        this.logs = logs;
    }

    @ModelAttribute(value = "project", binding = false)
    public CustomerItem project(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId) {
        return sites.require(staff.getCompanyId(), projectId);
    }

    @InitBinder("logForm")
    void bind(WebDataBinder binder) {
        binder.setAllowedFields("workDate", "scheduleId", "headcount", "content", "issue", "nextPlan",
                "photoIds", "requestKey", "version");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @GetMapping
    public String list(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @RequestParam(defaultValue = "false") boolean open, Model model) {
        var entries = logs.entries(staff.getCompanyId(), projectId, null);
        var pending = entries.stream().filter(WorkLogService.Entry::open).toList();
        model.addAttribute("open", open);
        model.addAttribute("total", entries.size());
        model.addAttribute("pending", pending.size());
        model.addAttribute("entries", open ? pending : entries);
        return "log/list";
    }

    @GetMapping("/new")
    public String create(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @RequestParam(required = false) Long scheduleId, Model model) {
        long company = staff.getCompanyId();
        var schedules = logs.schedules(company, projectId);
        var available = schedules.stream().filter(s -> !s.cancelled() && !s.start().isAfter(logs.today())).toList();
        var selected = scheduleId == null ? (available.size() == 1 ? available.getFirst() : null)
                : schedules.stream().filter(s -> scheduleId == s.id()).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (selected != null && !available.contains(selected)) {
            model.addAttribute("logError", "취소되었거나 아직 시작일이 되지 않은 일정입니다. 다른 일정을 선택해 주세요.");
            selected = null;
        }
        var form = WorkLogForm.create(selected == null ? null : selected.id(),
                selected == null ? logs.today() : selected.suggested(logs.today()));
        model.addAttribute("logForm", form);
        return editPage(company, projectId, null, model);
    }

    @GetMapping("/{id}/edit")
    public String edit(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @PathVariable long id, Model model) {
        long company = staff.getCompanyId();
        var entry = logs.require(company, projectId, id);
        model.addAttribute("logForm", WorkLogForm.edit(entry));
        return editPage(company, projectId, entry, model);
    }

    private String editPage(long company, long project, WorkLogService.Entry entry, Model model) {
        var today = logs.today();
        model.addAttribute("entry", entry);
        model.addAttribute("today", today);
        model.addAttribute("schedules", logs.schedules(company, project).stream()
                .filter(s -> !s.cancelled() && !s.start().isAfter(today)).toList());
        model.addAttribute("pictures", logs.gallery(company, project));
        return "log/form";
    }

    @PostMapping({"/new", "/{id}/edit"})
    public String save(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @PathVariable(required = false) Long id, @ModelAttribute("logForm") WorkLogForm form,
                       BindingResult errors, Model model, RedirectAttributes redirect) {
        long company = staff.getCompanyId();
        var entry = id == null ? null : logs.require(company, projectId, id);
        form.validate(errors, logs.today(), entry != null);
        if (!errors.hasErrors()) {
            try {
                long saved = logs.save(company, projectId, staff.getAccountId(), id, form);
                redirect.addFlashAttribute("logMessage", "작업일지를 저장했습니다.");
                return back(projectId, saved);
            } catch (OptimisticLockingFailureException | DuplicateKeyException conflict) {
                errors.reject("conflict", "이미 처리한 요청이거나 다른 직원이 수정한 일지입니다. 입력을 복사한 뒤 최신 일지를 확인해 주세요.");
                model.addAttribute("conflict", true);
            } catch (IllegalArgumentException invalid) {
                errors.reject("invalid", invalid.getMessage());
            } catch (DataAccessException failure) {
                errors.reject("save", "일지를 저장하지 못했습니다. 입력한 내용과 사진을 확인해 주세요.");
            }
        }
        model.addAttribute("submitted", true);
        return editPage(company, projectId, entry, model);
    }

    @PostMapping("/{id}/status")
    public String status(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @PathVariable long id, @RequestParam long version, @RequestParam boolean resolved,
                         @RequestParam(required = false) String resolution, RedirectAttributes redirect) {
        try {
            logs.status(staff.getCompanyId(), projectId, staff.getAccountId(), id, version, resolved, resolution);
            redirect.addFlashAttribute("logMessage", resolved ? "문제를 해결 처리했습니다." : "문제를 다시 열었습니다.");
        } catch (OptimisticLockingFailureException conflict) {
            redirect.addFlashAttribute("logError", "이미 처리되었거나 내용이 변경되었습니다. 최신 일지를 확인해 주세요.");
        } catch (IllegalArgumentException invalid) {
            redirect.addFlashAttribute("logError", invalid.getMessage());
        } catch (DataAccessException failure) {
            redirect.addFlashAttribute("logError", "문제 상태를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }
        return back(projectId, id);
    }

    private String back(long project, long id) {
        return "redirect:/customers/" + project + "/logs#log-" + id;
    }
}
