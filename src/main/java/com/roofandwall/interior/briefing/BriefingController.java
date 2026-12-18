package com.roofandwall.interior.briefing;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.care.CareSchema;
import com.roofandwall.interior.draft.WritingAssistant;
import com.roofandwall.interior.finance.FinancePermissions;
import com.roofandwall.interior.finance.report.FinanceReportService;
import com.roofandwall.interior.work.WorkBoardService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.YearMonth;
import java.util.Arrays;

@Controller
@RequestMapping("/briefing")
public class BriefingController {
    private final CareSchema schema;
    private final FinancePermissions permissions;
    private final WorkBoardService boards;
    private final FinanceReportService reports;
    private final BriefingService briefing;
    private final WritingAssistant assistant;

    public BriefingController(CareSchema schema, FinancePermissions permissions, WorkBoardService boards,
                              FinanceReportService reports, BriefingService briefing, WritingAssistant assistant) {
        this.schema=schema;
        this.permissions=permissions;
        this.boards=boards;
        this.reports=reports;
        this.briefing=briefing;
        this.assistant=assistant;
    }

    @GetMapping
    public String page(@AuthenticationPrincipal StaffPrincipal staff,
                       @RequestParam(defaultValue="all") String filter, Model model) {
        populate(staff,filter,model);
        return "briefing/index";
    }

    @PostMapping
    public String suggest(@AuthenticationPrincipal StaffPrincipal staff,
                          @RequestParam(defaultValue="all") String filter, Model model) {
        var digest=populate(staff,filter,model);
        if (!digest.groups().isEmpty()) {
            var text=assistant.generate("BRIEFING",digest.counts());
            model.addAttribute("aiText",text);
            model.addAttribute("unavailable",text==null);
        }
        return "briefing/index";
    }

    private BriefingService.Digest populate(StaffPrincipal staff,String filter,Model model) {
        if (!schema.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        long company=staff.getCompanyId();
        var member=permissions.membership(company,staff.getAccountId());
        if (member==null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (!"all".equals(filter) && !"risk".equals(filter)
                && Arrays.stream(BriefingService.Topic.values()).noneMatch(t->t.key().equals(filter)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var board=boards.board(company,staff.getAccountId(),true,"open");
        var finance=member.enabled() || member.admin() ? reports.summary(company,YearMonth.from(board.asOf())) : null;
        var digest=briefing.build(company,board,finance,member.admin());
        model.addAttribute("day",board.day());
        model.addAttribute("digest",digest);
        model.addAttribute("filter",filter);
        model.addAttribute("selected",digest.select(filter));
        return digest;
    }
}
