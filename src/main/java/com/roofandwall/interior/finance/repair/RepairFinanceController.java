package com.roofandwall.interior.finance.repair;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.operations.OperationsSite;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/customers/{projectId}/repairs/{id}/finance")
public class RepairFinanceController {
    private final RepairFinanceService finance;
    private final OperationsSite sites;

    public RepairFinanceController(RepairFinanceService finance,OperationsSite sites) {
        this.finance=finance;
        this.sites=sites;
    }

    @GetMapping
    public String page(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,@PathVariable long id,Model model) {
        model.addAttribute("project",sites.require(staff.getCompanyId(),projectId));
        model.addAttribute("book",finance.statement(staff.getCompanyId(),projectId,id));
        model.addAttribute("today",finance.today());
        model.addAttribute("methods",RepairFinanceService.METHODS);
        return "repair-finance/index";
    }

    @PostMapping("/charge")
    public String charge(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,@PathVariable long id,
                         @RequestParam long version,@RequestParam String amount,@RequestParam(defaultValue="") String reason,
                         RedirectAttributes flash) {
        return save(projectId,id,flash,"A/S 청구액을 저장했습니다.",()->
                finance.charge(staff.getCompanyId(),projectId,id,staff.getAccountId(),version,amount.strip(),reason.strip()));
    }

    @PostMapping("/receipts")
    public String receipt(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,@PathVariable long id,
                          @RequestParam long version,@RequestParam String requestKey,@RequestParam(required=false) Long originalId,
                          @RequestParam(defaultValue="") String receivedDate,@RequestParam(defaultValue="") String amount,
                          @RequestParam(defaultValue="") String method,@RequestParam(defaultValue="") String reason,
                          RedirectAttributes flash) {
        return save(projectId,id,flash,originalId==null ? "A/S 수금을 기록했습니다." : "선택한 수금 입력을 취소했습니다.",()->
                finance.record(staff.getCompanyId(),projectId,id,staff.getAccountId(),version,requestKey,originalId,
                        receivedDate,amount.strip(),method,reason.strip()));
    }

    @PostMapping("/costs")
    public String costs(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,@PathVariable long id,
                        @RequestParam long version,@RequestParam long costId,@RequestParam long costVersion,
                        @RequestParam boolean attach,RedirectAttributes flash) {
        return save(projectId,id,flash,attach ? "기존 비용을 연결했습니다." : "기존 비용의 연결을 해제했습니다.",()->
                finance.link(staff.getCompanyId(),projectId,id,version,costId,costVersion,attach));
    }

    private static String save(long project,long repair,RedirectAttributes flash,String message,Runnable action) {
        try {
            action.run();
            flash.addFlashAttribute("success",message);
        } catch (OptimisticLockingFailureException | DuplicateKeyException conflict) {
            flash.addFlashAttribute("problem","이미 처리했거나 정보가 바뀐 요청입니다. 최신 정산 내역을 확인해 주세요.");
        } catch (IllegalArgumentException invalid) {
            flash.addFlashAttribute("problem",invalid.getMessage());
        } catch (DataAccessException failure) {
            flash.addFlashAttribute("problem","정산을 저장하지 못했습니다. 최신 내역을 확인한 뒤 다시 시도해 주세요.");
        }
        return "redirect:/customers/"+project+"/repairs/"+repair+"/finance";
    }
}
