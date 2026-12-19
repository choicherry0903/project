package com.roofandwall.interior.inquiry;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerRegistrationValidator;
import com.roofandwall.interior.customer.service.ProjectRegistrationService;
import com.roofandwall.interior.tasks.TaskService;
import com.roofandwall.interior.work.RegistrationWork;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.stream.Collectors;

@Controller
@RequestMapping("/inquiries")
public class InquiryController {
    private final InquiryService inquiries;
    private final ProjectRegistrationService contacts;
    private final CustomerRegistrationValidator validator;
    private final WorkDirectory directory;
    private final TaskService tasks;
    private final RegistrationWork work;

    public InquiryController(InquiryService inquiries, ProjectRegistrationService contacts,
                             CustomerRegistrationValidator validator, WorkDirectory directory, TaskService tasks,
                             RegistrationWork work) {
        this.inquiries = inquiries;
        this.contacts = contacts;
        this.validator = validator;
        this.directory = directory;
        this.tasks = tasks;
        this.work = work;
    }

    @InitBinder("draft")
    void bindDraft(WebDataBinder binder) {
        binder.setAllowedFields("requestKey", "customerName", "customerPhone", "source", "memo", "salesId", "dueAt");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @InitBinder("form")
    void bindProject(WebDataBinder binder) {
        binder.setAllowedFields("projectName", "siteAddress", "siteManagerId", "addTask",
                "task.kind", "task.assigneeId", "task.dueAt", "task.description", "consultationItems[*].category",
                "consultationItems[*].customCategory", "consultationItems[*].content");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @GetMapping
    public String list(@AuthenticationPrincipal StaffPrincipal staff, Model model,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String state) {
        if (!directory.ready()) return "inquiry/unavailable";
        model.addAttribute("q", q.strip());
        model.addAttribute("state", state);
        var result = inquiries.page(staff.getCompanyId(), q.strip(), state, page);
        if (page > 1 && result.entries().isEmpty()) {
            page = 1;
            result = inquiries.page(staff.getCompanyId(), q.strip(), state, page);
        }
        model.addAttribute("page", page);
        model.addAttribute("pages", result.pages());
        model.addAttribute("total", result.total());
        model.addAttribute("entries", result.entries());
        return "inquiry/list";
    }

    @GetMapping("/new")
    public String start(@AuthenticationPrincipal StaffPrincipal staff, Model model) {
        if (!directory.ready()) return "inquiry/unavailable";
        var draft = new InquiryForm();
        draft.setRequestKey(UUID.randomUUID().toString());
        model.addAttribute("draft", draft);
        model.addAttribute("employees", directory.staff(staff.getCompanyId()));
        return "inquiry/new";
    }

    @PostMapping("/new")
    public String save(@AuthenticationPrincipal StaffPrincipal staff, @ModelAttribute("draft") InquiryForm draft,
                       BindingResult errors, Model model, @RequestParam(defaultValue = "false") boolean checkPhone,
                       @RequestParam(defaultValue = "") String checkedPhone,
                       @RequestParam(defaultValue = "") String customerChoice) {
        if (!directory.ready()) return "inquiry/unavailable";
        long company = staff.getCompanyId();
        long author = staff.getAccountId();
        model.addAttribute("employees", directory.staff(company));
        String phone = draft.getCustomerPhone();
        String digits = ProjectRegistrationService.phoneDigits(phone);
        if (phone == null || phone.length() > 15 || digits.length() < 7 || !phone.matches("[0-9+(). -]+"))
            errors.rejectValue("customerPhone", "invalid", "연락처는 숫자 7자리 이상, 기호 포함 15자 이내로 입력해 주세요.");
        try {
            if (!UUID.fromString(draft.getRequestKey()).toString().equals(draft.getRequestKey()))
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException | NullPointerException ex) {
            draft.setRequestKey(UUID.randomUUID().toString());
            if (!checkPhone) errors.reject("key", "등록 요청을 갱신했습니다. 입력한 내용을 확인한 후 다시 접수해 주세요.");
        }
        if (errors.hasErrors()) return "inquiry/new";
        try {
            model.addAttribute("checkedPhone", digits);
            if (checkPhone) {
                model.addAttribute("matches", contacts.findByPhone(company, phone));
                return "inquiry/new";
            }
            return contacts.registerByPhone(company, phone, matches -> {
                var saved = inquiries.registered(company, author, draft, customerChoice);
                if (saved.isPresent()) return replay(saved.get(), draft, errors, model);
                model.addAttribute("matches", matches);
                Long existing = null;
                if (!matches.isEmpty()) {
                    if (!digits.equals(checkedPhone)) return "inquiry/new";
                    if (!"new".equals(customerChoice)) {
                        existing = matches.stream().filter(m -> customerChoice.equals(Long.toString(m.id())))
                                .map(ProjectRegistrationService.ExistingCustomer::id).findFirst().orElse(null);
                        if (existing == null) {
                            errors.reject("customer", "같은 연락처를 사용하는 고객 중 한 명 또는 별도 신규 고객을 선택해 주세요.");
                            return "inquiry/new";
                        }
                    }
                    model.addAttribute("customerChoice", customerChoice);
                } else if (!customerChoice.isEmpty() && !"new".equals(customerChoice)) {
                    errors.reject("customer", "선택한 고객을 찾지 못했습니다. 연락처를 다시 확인해 주세요.");
                    return "inquiry/new";
                }
                if (existing == null && (draft.getCustomerName() == null || draft.getCustomerName().length() > 50))
                    errors.rejectValue("customerName", "invalid", "고객명을 50자 이내로 입력해 주세요.");
                if (draft.getSource() != null && draft.getSource().length() > 100)
                    errors.rejectValue("source", "length", "유입 경로는 100자 이내로 입력해 주세요.");
                if (draft.getMemo() != null && draft.getMemo().length() > 2000)
                    errors.rejectValue("memo", "length", "상담 메모는 2,000자 이내로 입력해 주세요.");
                if (errors.hasErrors()) return "inquiry/new";
                return "redirect:/inquiries/" + inquiries.register(company, author, draft, existing);
            });
        } catch (DuplicateKeyException duplicate) {
            // 같은 요청이 동시에 도착해 등록 트랜잭션이 롤백된 뒤 완료된 접수만 다시 연다.
            var saved = inquiries.registered(company, author, draft, customerChoice);
            if (saved.isPresent()) return replay(saved.get(), draft, errors, model);
            errors.reject("key", "등록 요청을 갱신했습니다. 다시 접수해 주세요.");
            draft.setRequestKey(UUID.randomUUID().toString());
        } catch (IllegalArgumentException invalid) {
            errors.reject("input", invalid.getMessage());
        } catch (DataAccessException ex) {
            errors.reject("save", "접수하지 못했습니다. 입력한 내용을 확인한 후 다시 시도해 주세요.");
        }
        return "inquiry/new";
    }

    private String replay(InquiryService.Replay saved, InquiryForm draft, BindingResult errors, Model model) {
        if (saved.same()) return "redirect:/inquiries/" + saved.id();
        draft.setRequestKey(UUID.randomUUID().toString());
        errors.reject("reused", "이미 사용한 접수 화면입니다. 이번 입력은 저장되지 않았습니다. 별도 상담으로 접수하려면 연락처와 고객을 다시 확인해 주세요.");
        model.addAttribute("previousInquiry",saved.id());
        return "inquiry/new";
    }

    @GetMapping("/{id}")
    public String detail(@PathVariable long id, @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        if (!directory.ready()) return "inquiry/unavailable";
        model.addAttribute("form", new CustomerItem());
        loadDetail(staff.getCompanyId(), id, model);
        return "inquiry/detail";
    }

    private InquiryService.Entry loadDetail(long company, long id, Model model) {
        var entry = inquiries.detail(company, id);
        if (entry.projectId() == null) work.prepare(model, company);
        model.addAttribute("entry", entry);
        model.addAttribute("emptyConsultation", new CustomerItem.ConsultationItem());
        model.addAttribute("inquiryTasks", tasks.forInquiry(company, id));
        return entry;
    }

    @PostMapping("/{id}/convert")
    public String convert(@PathVariable long id, @AuthenticationPrincipal StaffPrincipal staff,
                          @ModelAttribute("form") CustomerItem form, BindingResult errors,
                          @RequestParam(defaultValue = "false") boolean prepare, Model model) {
        if (!directory.ready()) return "inquiry/unavailable";
        long company = staff.getCompanyId();
        var entry = loadDetail(company, id, model);
        if (prepare) return entry.projectId() == null ? "inquiry/detail" : conflict(company, id, form, errors, model);
        form.setCustomerName(entry.name());
        form.setCustomerPhone(entry.phone());
        validator.validateDetails(form, errors);
        work.validate(company, form, errors);
        if (!errors.hasErrors()) {
            try {
                var project = inquiries.convert(company, staff.getAccountId(), id, form);
                if (project.isPresent()) return "redirect:/customers?projectId=" + project.get();
                return conflict(company, id, form, errors, model);
            } catch (IllegalArgumentException ex) {
                errors.reject("work", "현장 담당자와 후속 업무를 다시 확인해 주세요.");
            } catch (DataAccessException ex) {
                errors.reject("save", "현장으로 전환하지 못했습니다. 입력한 내용을 확인한 후 다시 시도해 주세요.");
            }
        }
        return entry.projectId() == null ? "inquiry/detail" : conflict(company, id, form, errors, model);
    }

    private String conflict(long company, long id, CustomerItem form, BindingResult errors, Model model) {
        // 전환 잠금을 기다리는 동안 다른 직원이 저장했을 수 있으므로 현장 링크를 다시 조회한다.
        model.addAttribute("entry", inquiries.detail(company, id));
        errors.reject("converted", "이미 현장으로 전환된 상담입니다. 이번 입력 내용은 저장되지 않았습니다.");
        var staff = directory.staff(company).stream().collect(Collectors.toMap(
                WorkDirectory.Employee::id, WorkDirectory.Employee::name));
        var text = new StringBuilder();
        if (form.getProjectName() != null) text.append("현장명 · ").append(form.getProjectName()).append('\n');
        if (form.getSiteAddress() != null) text.append("주소 · ").append(form.getSiteAddress()).append('\n');
        if (form.getSiteManagerId() != null)
            text.append("현장 담당 · ").append(staff.getOrDefault(form.getSiteManagerId(), "담당자 확인 필요")).append('\n');
        for (var item : form.getConsultationItems()) {
            if (item == null || (item.getContent() == null && item.getCustomCategory() == null)) continue;
            String category = item.getCustomCategory() != null ? item.getCustomCategory() : item.getCategory();
            text.append(category == null ? "상담" : category);
            if (item.getContent() != null) text.append(" · ").append(item.getContent());
            text.append('\n');
        }
        if (form.isAddTask()) {
            var task = form.getTask();
            var due = errors.getFieldValue("task.dueAt");
            text.append(task.getKind() == null ? "후속 업무" : task.getKind()).append(" · ")
                    .append(staff.getOrDefault(task.getAssigneeId(), "담당자 확인 필요")).append(" · ")
                    .append(due == null ? "기한 미입력" : due).append('\n');
            if (task.getDescription() != null) text.append(task.getDescription());
        }
        model.addAttribute("unsaved", text.toString());
        return "inquiry/detail";
    }
}
