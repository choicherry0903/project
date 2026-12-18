package com.roofandwall.interior.finance.analytics;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.care.CareSchema;
import com.roofandwall.interior.finance.FinancePermissions;
import com.roofandwall.interior.finance.report.FinanceReportService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.YearMonth;

@Controller
public class AnalyticsController {
    private final CareSchema schema;
    private final FinancePermissions permissions;
    private final FinanceReportService reports;
    private final PerformanceAnalysis performance;
    private final OperationsAnalysis operations;
    private final Clock clock;

    public AnalyticsController(CareSchema schema, FinancePermissions permissions, FinanceReportService reports,
                               PerformanceAnalysis performance, OperationsAnalysis operations, Clock clock) {
        this.schema = schema;
        this.permissions = permissions;
        this.reports = reports;
        this.performance = performance;
        this.operations = operations;
        this.clock = clock;
    }

    @GetMapping("/finance/analytics")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public String dashboard(@AuthenticationPrincipal StaffPrincipal staff, @RequestParam(required=false) String month,
                            Model model) {
        if (!schema.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        long company = staff.getCompanyId();
        var member = permissions.membership(company,staff.getAccountId());
        if (member==null || !member.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var current = YearMonth.now(clock);
        var period = current;
        if (month!=null && !month.isBlank()) {
            if (!month.matches("[0-9]{4}-(0[1-9]|1[0-2])") || month.startsWith("0000") || month.startsWith("0001"))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            period = YearMonth.parse(month);
        }
        var summary = reports.summary(company,period);
        model.addAttribute("period",period);
        model.addAttribute("current",current);
        model.addAttribute("performance",performance.read(company,period,summary));
        model.addAttribute("operations",operations.read(company,period,summary));
        model.addAttribute("reviewCount",summary.review());
        return "analytics/index";
    }
}
