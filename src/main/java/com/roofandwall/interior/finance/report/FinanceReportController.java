package com.roofandwall.interior.finance.report;

import com.roofandwall.interior.auth.service.StaffPrincipal;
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

import java.time.*;

@Controller
public class FinanceReportController {
    private static final String PROFIT="/customers/{projectId}/profit";
    private final OperationsSite sites;
    private final BudgetService budgets;
    private final FinanceReportService reports;
    private final Clock clock;

    public FinanceReportController(OperationsSite sites, BudgetService budgets, FinanceReportService reports, Clock clock) {
        this.sites=sites;
        this.budgets=budgets;
        this.reports=reports;
        this.clock=clock;
    }

    @InitBinder("budgetForm")
    void bind(WebDataBinder binder) {
        binder.setAllowedFields("estimateId","version","targetRate","processes[*]","amounts[*]");
        binder.setAutoGrowCollectionLimit(101);
        binder.registerCustomEditor(String.class,new StringTrimmerEditor(true));
    }

    @GetMapping("/finance")
    public String dashboard(@AuthenticationPrincipal StaffPrincipal staff, @RequestParam(required=false) String month, Model model) {
        var period=YearMonth.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        model.addAttribute("currentMonth", period);
        if (month!=null && !month.isBlank()) {
            if (!month.matches("[0-9]{4}-(0[1-9]|1[0-2])") || month.startsWith("0000"))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            period=YearMonth.parse(month);
        }
        model.addAttribute("report",reports.summary(staff.getCompanyId(),period));
        return "report/index";
    }

    @GetMapping(PROFIT)
    public String site(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId, Model model) {
        long company=staff.getCompanyId();
        model.addAttribute("project",sites.require(company,projectId));
        model.addAttribute("profit",reports.profit(company,projectId));
        return "report/profit";
    }

    @GetMapping(PROFIT+"/budget")
    public String budget(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @RequestParam(required=false) Long estimateId, Model model) {
        long company=staff.getCompanyId();
        model.addAttribute("project",sites.require(company,projectId));
        var selection=budgets.select(company,projectId,estimateId);
        model.addAttribute("selection",selection);
        model.addAttribute("budgetForm",selection.form());
        return "report/budget";
    }

    @PostMapping(PROFIT+"/budget")
    public String save(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @ModelAttribute("budgetForm") BudgetForm form, BindingResult errors,
                       Model model, RedirectAttributes redirect) {
        long company=staff.getCompanyId();
        model.addAttribute("project",sites.require(company,projectId));
        if (!errors.hasErrors()) {
            try {
                budgets.save(company,projectId,staff.getAccountId(),form);
                redirect.addFlashAttribute("message","공정별 예상 원가와 목표 이익률을 저장했습니다.");
                return "redirect:/customers/"+projectId+"/profit";
            } catch (OptimisticLockingFailureException | DuplicateKeyException conflict) {
                errors.reject("conflict","기준 견적이나 예산이 변경되었습니다. 입력 내용을 복사한 후 최신 정보를 확인해 주세요.");
                model.addAttribute("conflict",true);
            } catch (IllegalArgumentException invalid) {
                errors.reject("invalid",invalid.getMessage());
            } catch (DataAccessException error) {
                errors.reject("save","예산을 저장하지 못했습니다. 내용을 확인한 뒤 다시 시도해 주세요.");
            }
        }
        model.addAttribute("selection",budgets.select(company,projectId,form.getEstimateId()));
        return "report/budget";
    }
}
