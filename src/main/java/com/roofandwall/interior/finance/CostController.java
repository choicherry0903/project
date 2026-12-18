package com.roofandwall.interior.finance;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.finance.repair.RepairFinanceService;
import com.roofandwall.interior.operations.OperationsSite;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

@Controller
public class CostController {
    private static final String BASE="/customers/{projectId}/costs";
    private final CostLedger ledger;
    private final OperationsSite sites;
    private final FinancePermissions permissions;
    private final RepairFinanceService repairs;

    public CostController(CostLedger ledger, OperationsSite sites, FinancePermissions permissions, RepairFinanceService repairs) {
        this.repairs=repairs;
        this.ledger=ledger;
        this.sites=sites;
        this.permissions=permissions;
    }

    @GetMapping(BASE)
    public String book(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,Model model) {
        var company=staff.getCompanyId();
        model.addAttribute("project",sites.require(company,projectId));
        var entries=ledger.list(company,projectId);
        model.addAttribute("repairLinks",repairs.links(company,projectId));
        model.addAttribute("entries",entries);
        model.addAttribute("totals",ledger.totals(entries));
        model.addAttribute("today",ledger.today());
        return "costs/book";
    }

    @GetMapping("/finance/settlements")
    public String settlements(@AuthenticationPrincipal StaffPrincipal staff, @RequestParam(defaultValue="") String q,
                              @RequestParam(defaultValue="false") boolean late, Model model) {
        var search=q.strip();
        var today=ledger.today();
        var entries=ledger.list(staff.getCompanyId(),null).stream()
                .filter(c->!late || c.late(today))
                .filter(c->search.isEmpty() || c.site().contains(search) || (c.payee()!=null && c.payee().contains(search)))
                .toList();
        model.addAttribute("q",search);
        model.addAttribute("late",late);
        model.addAttribute("today",today);
        model.addAttribute("balances",ledger.balances(entries));
        model.addAttribute("totals",ledger.totals(entries));
        return "costs/settlements";
    }

    @GetMapping("/finance/permissions")
    public String staff(@AuthenticationPrincipal StaffPrincipal staff, Model model) {
        model.addAttribute("members",permissions.members(staff.getCompanyId(),staff.getAccountId()));
        return "costs/permissions";
    }

    @PostMapping("/finance/permissions/{target}")
    public String permit(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long target,
                         @RequestParam boolean enabled,@RequestParam long version,RedirectAttributes flash) {
        try {
            permissions.set(staff.getCompanyId(),staff.getAccountId(),target,enabled,version);
            flash.addFlashAttribute("success",enabled?"원가·정산 권한을 부여했습니다.":"원가·정산 권한을 회수했습니다.");
        } catch (OptimisticLockingFailureException | DuplicateKeyException ex) {
            flash.addFlashAttribute("problem","권한이 변경되었습니다. 명부를 다시 확인해 주세요.");
        }
        return "redirect:/finance/permissions";
    }

    @PostMapping(BASE+"/{id}/payments")
    public String pay(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,@PathVariable long id,
                      @RequestParam long version,@RequestParam String paidDate,@RequestParam String amount,
                      @RequestParam String requestKey,@RequestParam(defaultValue="") String memo,RedirectAttributes flash) {
        return change(projectId,id,flash,"지급 내역을 기록했습니다.",()->{
            if (!amount.strip().matches("(?:[0-9]{1,19}|[0-9]{1,3}(?:,[0-9]{3}){1,6})"))
                throw new IllegalArgumentException("지급액을 원 단위 숫자로 입력해 주세요.");
            ledger.pay(staff.getCompanyId(),projectId,staff.getAccountId(),id,version,
                    LocalDate.parse(paidDate),Long.parseLong(amount.strip().replace(",","")),memo,requestKey);
        });
    }

    @PostMapping(BASE+"/{id}/due")
    public String due(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,@PathVariable long id,
                      @RequestParam long version,@RequestParam String dueDate,RedirectAttributes flash) {
        return change(projectId,id,flash,"지급 예정일을 변경했습니다.",()->ledger.due(staff.getCompanyId(),projectId,
                id,version,dueDate.isBlank()?null:LocalDate.parse(dueDate)));
    }

    @PostMapping(BASE+"/{id}/cancel")
    public String cancel(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,@PathVariable long id,
                         @RequestParam long version,@RequestParam(required=false) Long paymentId,
                         @RequestParam String reason,RedirectAttributes flash) {
        return change(projectId,id,flash,paymentId==null?"비용을 취소했습니다.":"지급 기록을 취소했습니다.",
                ()->ledger.cancel(staff.getCompanyId(),projectId,staff.getAccountId(),id,version,paymentId,reason));
    }

    private String change(long project,long id,RedirectAttributes flash,String message,Runnable operation) {
        flash.addFlashAttribute("actionId",id);
        try {
            operation.run();
            flash.addFlashAttribute("success",message);
        } catch (DateTimeParseException | NumberFormatException invalid) {
            flash.addFlashAttribute("problem","날짜와 금액을 확인해 주세요.");
        } catch (IllegalArgumentException invalid) {
            flash.addFlashAttribute("problem",invalid.getMessage());
        } catch (DuplicateKeyException | OptimisticLockingFailureException stale) {
            flash.addFlashAttribute("problem","이미 기록했거나 내역이 변경되었습니다. 최신 잔액을 확인해 주세요.");
        }
        return "redirect:/customers/"+project+"/costs#cost-"+id;
    }
}
