package com.roofandwall.interior.payment;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.billing.BillingLedger.Account;
import com.roofandwall.interior.billing.BillingLedger.Entry;
import com.roofandwall.interior.billing.BillingLedger.Plan;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import org.springframework.beans.InvalidPropertyException;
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

import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Controller
@RequestMapping("/customers/{projectId}/payments")
public class PaymentController {
    private static final Map<String, String> TYPES =
            Map.of("RECEIPT", "입금", "REFUND", "환불", "CANCEL", "오입력 취소");
    private final CustomerQueryService customers;
    private final BillingLedger ledger;
    private final PaymentService payments;

    public PaymentController(CustomerQueryService customers, BillingLedger ledger, PaymentService payments) {
        this.customers = customers;
        this.ledger = ledger;
        this.payments = payments;
    }

    @InitBinder("plans")
    void plansBinder(WebDataBinder binder) {
        binder.setAllowedFields("version", "rows[*].id", "rows[*].name", "rows[*].dueDate", "rows[*].amount", "removedIds");
        binder.setAutoGrowCollectionLimit(PlanForm.LIMIT + 1);
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @ExceptionHandler(InvalidPropertyException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalidRowIndex() {}

    @InitBinder("receipt")
    void receiptBinder(WebDataBinder binder) {
        binder.setAllowedFields("version", "requestKey", "type", "planId", "originalId", "transactionDate",
                "amount", "method", "reason", "confirmDuplicate");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    private Account prepare(long company, long project, Model model) {
        model.addAttribute("project", customers.requireProject(company, project));
        var account = ledger.find(company, project).orElse(null);
        if (account == null) return null;
        boolean reliable = account.reliable();
        model.addAttribute("account", account);
        model.addAttribute("reliable", reliable);
        model.addAttribute("editable", reliable && account.managed());
        model.addAttribute("plansById", account.plans().stream().collect(Collectors.toMap(Plan::id, Function.identity())));
        model.addAttribute("linked", account.entries().stream().map(Entry::planId).collect(Collectors.toSet()));
        model.addAttribute("today", PaymentService.today());
        model.addAttribute("types", TYPES);
        model.addAttribute("methods", ReceiptForm.METHODS);
        model.addAttribute("limit", PlanForm.LIMIT);
        model.addAttribute("refundable", reliable ? PaymentService.refundable(account) : Map.of());
        return account;
    }

    @GetMapping
    public String overview(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        prepare(staff.getCompanyId(), projectId, model);
        return "payment/index";
    }

    @GetMapping("/plans")
    public String plans(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        var account = prepare(staff.getCompanyId(), projectId, model);
        if (account == null || !PaymentService.editable(account) || account.total() == 0) return back(projectId);
        model.addAttribute("plans", PlanForm.from(account));
        return "payment/plans";
    }

    @PostMapping("/plans")
    public String savePlans(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff,
                            @ModelAttribute("plans") PlanForm plans, BindingResult errors,
                            Model model, RedirectAttributes flash) {
        var account = prepare(staff.getCompanyId(), projectId, model);
        if (account == null || !PaymentService.editable(account) || account.total() == 0) return back(projectId);
        return save(staff.getCompanyId(), projectId, model, errors, flash, "payment/plans", () -> {
            payments.savePlans(staff.getCompanyId(), projectId, plans);
            return "수금 계획을 저장했습니다.";
        });
    }

    @GetMapping("/receipts")
    public String entry(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff,
                        @RequestParam(defaultValue = "RECEIPT") String type,
                        @RequestParam(required = false) Long planId, @RequestParam(required = false) Long originalId,
                        Model model) {
        var account = prepare(staff.getCompanyId(), projectId, model);
        if (account == null || !PaymentService.editable(account) || account.plans().isEmpty()) return back(projectId);
        var form = new ReceiptForm();
        form.setVersion(account.contract().version());
        form.setRequestKey(UUID.randomUUID().toString());
        form.setTransactionDate(PaymentService.today().toString());
        form.setType(type);
        form.setOriginalId(originalId);
        var original = original(account, form);
        if (original == null) {
            var plan = account.plans().stream().filter(p -> p.remaining() > 0 && (planId == null || planId == p.id()))
                    .findFirst().orElse(null);
            if (plan == null) {
                if (planId != null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                return back(projectId);
            }
            form.setPlanId(plan.id());
        } else {
            long available = PaymentService.refundable(account).getOrDefault(original.id(), 0L);
            if (available <= 0 || ("CANCEL".equals(type) && original.amount() != available)) return back(projectId);
            form.setPlanId(original.planId());
            form.setMethod(original.method());
            if ("CANCEL".equals(type)) form.setAmount(Long.toString(available));
        }
        model.addAttribute("original", original);
        model.addAttribute("receipt", form);
        return "payment/receipts";
    }

    private static Entry original(Account account, ReceiptForm form) {
        if (form.getType() == null || !TYPES.containsKey(form.getType()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if ("RECEIPT".equals(form.getType()) && form.getOriginalId() == null) return null;
        if ("RECEIPT".equals(form.getType()) || form.getOriginalId() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return account.entries().stream().filter(e -> e.id() == form.getOriginalId() && "RECEIPT".equals(e.type()))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping("/receipts")
    public String saveEntry(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff,
                            @ModelAttribute("receipt") ReceiptForm receipt, BindingResult errors,
                            Model model, RedirectAttributes flash) {
        var account = prepare(staff.getCompanyId(), projectId, model);
        if (account == null || !PaymentService.editable(account) || account.plans().isEmpty()) return back(projectId);
        model.addAttribute("original", original(account, receipt));
        return save(staff.getCompanyId(), projectId, model, errors, flash, "payment/receipts", () -> {
            boolean created = payments.record(staff.getCompanyId(), projectId, staff.getAccountId(), receipt);
            return created ? TYPES.get(receipt.getType()) + " 내역을 기록했습니다." : "이미 처리된 거래입니다.";
        });
    }

    private String save(long companyId, long projectId, Model model, BindingResult errors, RedirectAttributes flash,
                        String page, java.util.function.Supplier<String> action) {
        if (errors.hasErrors()) {
            errors.reject("invalid", "입력값을 확인해 주세요. 최신 정보를 다시 열어 시도할 수 있습니다.");
            return page;
        }
        try {
            flash.addFlashAttribute("savedMessage", action.get());
            return back(projectId);
        } catch (DuplicateKeyException | OptimisticLockingFailureException conflict) {
            // 입력값과 제출 버전은 유지하고 다른 직원이 먼저 저장한 잔액과 회차만 다시 조회한다.
            prepare(companyId, projectId, model);
            errors.reject("conflict", "계약 또는 수금 정보가 바뀌었습니다. 최신 현황을 확인한 뒤 다시 입력해 주세요.");
            model.addAttribute("conflict", true);
        } catch (PaymentService.SimilarEntryException similar) {
            errors.reject("similar", similar.getMessage());
            model.addAttribute("similar", true);
        } catch (IllegalArgumentException invalid) {
            errors.reject("invalid", invalid.getMessage());
        } catch (DataAccessException failure) {
            errors.reject("save", "저장하지 못했습니다. 수금 현황을 확인한 뒤 다시 시도해 주세요.");
        }
        return page;
    }

    private static String back(long projectId) {
        return "redirect:/customers/" + projectId + "/payments";
    }
}
