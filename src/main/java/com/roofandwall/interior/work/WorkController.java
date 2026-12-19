package com.roofandwall.interior.work;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.briefing.BriefingService;
import com.roofandwall.interior.finance.report.FinanceReportService;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.ZoneId;
import java.util.Set;

@Controller
public class WorkController {
    private static final Set<String> VIEWS = Set.of("open", "today", "late", "done", "new", "unassigned");
    private static final Set<String> PAYMENTS = Set.of("all", "soon", "late");
    private final WorkBoardService boards;
    private final WorkDirectory directory;
    private final HomeTaskSnapshot snapshot;

    private final FinanceReportService reports;
    private final BriefingService briefing;
    private final Clock clock;

    public WorkController(WorkBoardService boards, WorkDirectory directory, FinanceReportService reports,
                          BriefingService briefing, Clock clock, HomeTaskSnapshot snapshot) {
        this.snapshot = snapshot;
        this.briefing = briefing;
        this.boards = boards;
        this.directory = directory;
        this.reports = reports;
        this.clock = clock;
    }

    @Bean
    static Clock workClock() {
        return Clock.system(ZoneId.of("Asia/Seoul"));
    }

    @GetMapping("/")
    public String root() { return "redirect:/home"; }

    @GetMapping("/home")
    public String home(@AuthenticationPrincipal StaffPrincipal staff, Model model,
                       @RequestHeader(value = "Sec-Fetch-Dest", defaultValue = "") String destination,
                       @RequestHeader(value = "X-Cms-Fragment", defaultValue = "") String fragment,
                       @RequestHeader(value = "X-Cms-Overview", defaultValue = "") String overviewId,
                       @RequestHeader(value = "Accept", defaultValue = "") String accept,
                       @RequestParam(defaultValue = "false") boolean full,
                       @RequestParam(defaultValue = "open") String view,
                       @RequestParam(defaultValue = "") String payments,
                       @RequestParam(defaultValue = "") String field,
                       @RequestParam(defaultValue = "") String care,
                       @RequestParam(defaultValue = "false") boolean mine) {
        if (!directory.ready()) return "redirect:/aicounsult";
        view = filters(model, view, mine);
        // A browser navigation gets actionable tasks first. Keep complete HTML for non-browser
        // clients, the explicit fallback, and the existing task POST -> redirect -> fetch flow.
        boolean overview = "home-summary".equals(fragment);
        boolean document = "document".equals(destination) ||
                (destination.isEmpty() && accept.contains("text/html"));
        long company = staff.getCompanyId(), account = staff.getAccountId();
        WorkBoardService.Board board;
        if (document && !full && !overview) {
            var list = boards.workList(company, account, mine, view);
            if (!list.noVisibleCases()) {
                model.addAttribute("deferred", true);
                if ("open".equals(view)) model.addAttribute("overviewId", snapshot.remember(company, account, list.work()));
                model.addAttribute("day", boards.todayLabel());
                model.addAttribute("board", list);
                return "work/home";
            }
            board = boards.emptyBoard(company, account);
        } else if (overview) {
            board = boards.overview(company, account, snapshot.take(overviewId, company, account));
        } else {
            board = boards.board(company, account, mine, view);
        }
        model.addAttribute("payments", PAYMENTS.contains(payments) ? payments : "");
        model.addAttribute("board", board);
        model.addAttribute("day", board.day());
        model.addAttribute("fieldFilter", board.operations().selected(field));
        model.addAttribute("careFilter", board.care().selected(care));
        var month = java.time.YearMonth.now(clock);
        var finance = !Boolean.TRUE.equals(model.getAttribute("financeReady")) ? null
                : board.hasProjects() ? reports.summary(company, month)
                : FinanceReportService.emptySummary(company, month);
        if (finance!=null) model.addAttribute("financeSummary",finance);
        if (Boolean.TRUE.equals(model.getAttribute("briefingReady"))) {
            model.addAttribute("digest",briefing.build(staff.getCompanyId(),board,finance,
                    Boolean.TRUE.equals(model.getAttribute("financeAdmin"))));
        }
        return overview ? "work/overview :: results" : "work/home";
    }

    private String filters(Model model, String view, boolean mine) {
        if (!VIEWS.contains(view)) view = "open";
        model.addAttribute("view", view);
        model.addAttribute("mine", mine);
        // Keep the initial HTML bounded even when one category contains many sites.
        model.addAttribute("inlineRows", 5);
        return view;
    }

    @GetMapping("/home/tasks")
    public String tasks(@AuthenticationPrincipal StaffPrincipal staff, Model model,
                        @RequestParam(defaultValue = "open") String view,
                        @RequestParam(defaultValue = "false") boolean mine) {
        if (!directory.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        view = filters(model, view, mine);
        model.addAttribute("board", boards.workList(staff.getCompanyId(), staff.getAccountId(), mine, view));
        return "work/tasks :: results";
    }

    @GetMapping("/home/panel")
    public String panel(@AuthenticationPrincipal StaffPrincipal staff, Model model,
                        @RequestParam String panel, @RequestParam(defaultValue = "") String payments,
                        @RequestParam(defaultValue = "") String field, @RequestParam(defaultValue = "") String care,
                        @RequestParam(defaultValue = "open") String view,
                        @RequestParam(defaultValue = "false") boolean mine) {
        if (!directory.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        filters(model, view, mine);
        long company = staff.getCompanyId(), account = staff.getAccountId();
        model.addAttribute("panel", panel);
        if ("payments".equals(panel) && Boolean.TRUE.equals(model.getAttribute("billingReady"))) {
            model.addAttribute("report", boards.collections(company, account));
            model.addAttribute("payments", PAYMENTS.contains(payments) ? payments : "");
            return "work/collections";
        }
        if ("field".equals(panel) && Boolean.TRUE.equals(model.getAttribute("operationsReady"))) {
            var report = boards.operations(company, account);
            model.addAttribute("report", report);
            model.addAttribute("selected", report.selected(field));
        } else if ("care".equals(panel) && Boolean.TRUE.equals(model.getAttribute("careReady"))) {
            var report = boards.care(company, account);
            model.addAttribute("report", report);
            model.addAttribute("selected", report.selected(care));
        } else {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return "work/status";
    }

    @GetMapping("/alerts")
    public String alerts(@AuthenticationPrincipal StaffPrincipal staff, Model model) {
        if (!directory.ready()) return "redirect:/aicounsult";
        var board = boards.board(staff.getCompanyId(), staff.getAccountId(), true, "open");
        model.addAttribute("board", board);
        model.addAttribute("alerts", board.alerts());
        model.addAttribute("unread", board.unread());
        model.addAttribute("days", WorkBoardService.FOLLOW_UP_DAYS);
        return "work/alerts";
    }

    @PostMapping("/alerts/read")
    public String read(@AuthenticationPrincipal StaffPrincipal staff, @RequestParam String key, Model model,
                       @RequestHeader(value = "X-Cms-Fragment", defaultValue = "") String fragment) {
        if (!directory.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        var alerts = boards.acknowledge(staff.getCompanyId(), staff.getAccountId(), key);
        if ("alert-results".equals(fragment)) {
            model.addAttribute("alerts", alerts);
            model.addAttribute("unread", alerts.stream().filter(a -> !a.read()).count());
            return "work/alerts :: #alert-results";
        }
        return "redirect:/alerts";
    }
}
