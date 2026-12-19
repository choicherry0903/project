package com.roofandwall.interior.contract;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.history.HistorySchema;
import com.roofandwall.interior.payment.PlanForm;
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
@RequestMapping("/customers/{projectId}/contract")
public class ContractController {
    private final CustomerQueryService customers;
    private final HistorySchema history;
    private final ContractService contracts;
    private final BillingLedger ledger;

    public ContractController(CustomerQueryService customers, HistorySchema history,
                              ContractService contracts, BillingLedger ledger) {
        this.customers = customers;
        this.history = history;
        this.contracts = contracts;
        this.ledger = ledger;
    }

    @ModelAttribute(value = "project", binding = false)
    public CustomerItem project(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff) {
        return customers.requireProject(staff.getCompanyId(), projectId);
    }

    @InitBinder("draft")
    void bind(WebDataBinder binder) {
        binder.setAllowedFields("requestKey", "estimateId", "amount", "consentedAt", "consentMethod", "issuer",
                "scope", "excludedWork", "specialTerms", "startDate", "endDate", "customerVersion",
                "projectVersion", "version", "direction", "reason", "planId", "dueDate");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @GetMapping
    public String overview(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        long company = staff.getCompanyId();
        var account = ledger.find(company, projectId).orElse(null);
        model.addAttribute("account", account);
        var quotes = contracts.quotes(company, projectId, account);
        model.addAttribute("choices", quotes.choices());
        model.addAttribute("visibleQuotes", quotes.visibleIds());
        model.addAttribute("historyReady", history.ready());
        return "contract/index";
    }

    @GetMapping("/new")
    public String create(@AuthenticationPrincipal StaffPrincipal staff,
                         @ModelAttribute(value = "project", binding = false) CustomerItem project,
                         @RequestParam long estimateId, Model model) {
        long company = staff.getCompanyId();
        if (ledger.exists(company, project.getId()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 계약이 등록된 현장입니다.");
        var doc = contracts.quote(company, project, estimateId);
        var draft = new ContractForm();
        draft.renewKey();
        draft.setEstimateId(estimateId);
        draft.setAmount(Long.toString(doc.header().total()));
        draft.setConsentedAt(contracts.now());
        draft.setScope(doc.header().scope());
        draft.setExcludedWork(doc.header().excluded());
        draft.setIssuer(doc.hasSnapshot() ? doc.issuer() : null);
        draft.setCustomerVersion(project.getCustomerVersion());
        draft.setProjectVersion(project.getProjectVersion());
        model.addAttribute("draft", draft);
        model.addAttribute("quote", doc.header());
        return page(false, model);
    }

    @GetMapping("/changes/new")
    public String change(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId, Model model) {
        long company = staff.getCompanyId();
        var account = ledger.require(company, projectId);
        var choices = contracts.quotes(company, projectId, account).choices();
        if (!account.managed() || !account.reliable() || choices.isEmpty())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "계약과 기준 견적을 먼저 확인해 주세요.");
        var draft = new ContractForm();
        draft.renewKey();
        draft.setVersion(account.contract().version());
        draft.setConsentedAt(contracts.now());
        if (choices.size() == 1) draft.setEstimateId(choices.getFirst().id());
        model.addAttribute("draft", draft);
        model.addAttribute("account", account);
        model.addAttribute("choices", choices);
        return page(true, model);
    }

    @PostMapping({"/new", "/{section:changes}/new"})
    public String save(@AuthenticationPrincipal StaffPrincipal staff,
                       @ModelAttribute(value = "project", binding = false) CustomerItem project,
                       @PathVariable(required = false) String section,
                       @ModelAttribute("draft") ContractForm draft, BindingResult errors, Model model,
                       RedirectAttributes redirect) {
        boolean change = section != null;
        long company = staff.getCompanyId();
        long projectId = project.getId();
        if (!errors.hasErrors()) {
            try {
                if (change) contracts.change(company, projectId, staff.getAccountId(), draft);
                else contracts.register(company, projectId, staff.getAccountId(), draft);
                redirect.addFlashAttribute("message", change ? "계약 변경을 기록했습니다." : "계약을 등록했습니다. 수금 계획을 설정해 주세요.");
                return "redirect:/customers/" + projectId + "/contract";
            } catch (OptimisticLockingFailureException | DuplicateKeyException conflict) {
                errors.reject("conflict", "이미 처리된 요청이거나 계약 관련 정보가 변경되었습니다. 현재 입력을 복사한 후 최신 내용을 확인해 주세요.");
                model.addAttribute("conflict", true);
            } catch (IllegalArgumentException invalid) {
                errors.reject("contract", invalid.getMessage());
            } catch (DataAccessException failure) {
                errors.reject("save", "계약 내용을 저장하지 못했습니다. 입력 내용을 확인한 후 다시 시도해 주세요.");
            }
        }
        if (change) {
            var account = ledger.require(company, projectId);
            model.addAttribute("account", account);
            model.addAttribute("choices", contracts.quotes(company, projectId, account).choices());
        } else {
            if (draft.getEstimateId() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            model.addAttribute("quote", contracts.quote(company, project, draft.getEstimateId()).header());
        }
        return page(change, model);
    }

    private String page(boolean change, Model model) {
        model.addAttribute("change", change);
        model.addAttribute("planLimit", PlanForm.LIMIT);
        model.addAttribute("title", change ? "계약 변경" : "계약 등록");
        model.addAttribute("now", contracts.now().toString());
        return "contract/form";
    }
}
