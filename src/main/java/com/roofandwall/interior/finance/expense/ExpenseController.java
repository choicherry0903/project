package com.roofandwall.interior.finance.expense;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerRegistrationValidator;
import com.roofandwall.interior.operations.OperationsSite;
import com.roofandwall.interior.photo.PhotoProcessor;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;
import java.util.Map;

@Controller
@RequestMapping("/customers/{projectId}/costs")
public class ExpenseController {
    private static final Map<String,String> KINDS = Map.of("LABOR","인건비","OUTSOURCE","외주비","EXPENSE","기타 경비");
    private final OperationsSite sites;
    private final ExpenseService expenses;
    private final PhotoProcessor photos;

    public ExpenseController(OperationsSite sites,ExpenseService expenses,PhotoProcessor photos) {
        this.sites = sites;
        this.expenses = expenses;
        this.photos = photos;
    }

    @ModelAttribute(value="project",binding=false)
    public CustomerItem project(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId) {
        return sites.require(staff.getCompanyId(),projectId);
    }

    @InitBinder("expense")
    void init(WebDataBinder binder) {
        binder.setAllowedFields("requestKey","kind","repairId","repairVersion","scheduleId","scheduleVersion","logId","logVersion","incurredDate",
                "dueDate","processName","title","payee","partner","amount","memo","rows[*].selected","rows[*].code",
                "rows[*].rateVersion","rows[*].dailyRate","rows[*].halfDay","rows[*].overtime","rows[*].saveRate");
        binder.registerCustomEditor(String.class,new StringTrimmerEditor(true));
    }

    @ExceptionHandler(InvalidPropertyException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void badIndex() {}

    private ExpenseService.Source prepare(long company,long project,String kind,Long scheduleId,Long logId,Model model) {
        if (kind == null || !KINDS.containsKey(kind)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var source = expenses.source(company,project,scheduleId,logId);
        model.addAttribute("source",source);
        model.addAttribute("kindLabel",KINDS.get(kind));
        model.addAttribute("today",expenses.today());
        model.addAttribute("categories",CustomerRegistrationValidator.CATEGORIES);
        return source;
    }

    @GetMapping("/new")
    public String open(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,
                       @RequestParam(defaultValue="EXPENSE") String kind,@RequestParam(required=false) Long scheduleId,
                       @RequestParam(required=false) Long logId,@RequestParam(defaultValue="") String link,
                       @RequestParam(required=false) Long repairId,Model model) {
        if (!link.isEmpty()) {
            if (!link.matches("[SL][1-9][0-9]{0,17}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            if (link.startsWith("S")) scheduleId = Long.valueOf(link.substring(1));
            else logId = Long.valueOf(link.substring(1));
        }
        var source = prepare(staff.getCompanyId(),projectId,kind,scheduleId,logId,model);
        var form=expenses.create(staff.getCompanyId(),kind,source);
        expenses.forRepair(staff.getCompanyId(),projectId,repairId,form);
        model.addAttribute("expense",form);
        return "expense/form";
    }

    @PostMapping("/new")
    public String save(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,
                       @ModelAttribute("expense") ExpenseForm form,BindingResult errors,
                       @RequestParam(required=false) List<MultipartFile> receipt,Model model,RedirectAttributes flash) {
        prepare(staff.getCompanyId(),projectId,form.getKind(),form.getScheduleId(),form.getLogId(),model);
        if (errors.hasErrors()) errors.reject("invalid","날짜 또는 선택 항목을 다시 확인해 주세요.");
        var files = receipt == null ? List.<MultipartFile>of() : receipt.stream()
                .filter(f -> !f.isEmpty() || (f.getOriginalFilename() != null && !f.getOriginalFilename().isBlank())).toList();
        if (files.size() > 1) errors.reject("file","영수증 사진은 한 장만 첨부해 주세요.");
        if (!files.isEmpty()) model.addAttribute("reselect",true);
        if (!errors.hasErrors()) {
            try {
                var image = files.isEmpty() ? null : photos.reencode(files.getFirst());
                var id = expenses.save(staff.getCompanyId(),projectId,staff.getAccountId(),form,image);
                flash.addFlashAttribute("actionId",id);
                flash.addFlashAttribute("success",KINDS.get(form.getKind())+" 등록 내역을 확인해 주세요.");
                if (form.getRepairId()!=null) return "redirect:/customers/"+projectId+"/repairs/"+form.getRepairId()+"/finance";
                return "redirect:/customers/" + projectId + "/costs#cost-" + id;
            } catch (DuplicateKeyException | OptimisticLockingFailureException stale) {
                model.addAttribute("conflict",true);
                errors.reject("conflict","일정·작업일지·일당이 변경되었거나 이미 처리된 요청입니다. 최신 정보를 다시 불러와 주세요.");
            } catch (IllegalArgumentException invalid) {
                errors.reject("invalid",invalid.getMessage());
            } catch (DataAccessException failure) {
                errors.reject("save","비용을 저장하지 못했습니다. 입력값을 확인하고 다시 시도해 주세요.");
            }
        }
        return "expense/form";
    }

    @GetMapping("/{id}/receipt")
    public ResponseEntity<byte[]> receipt(@AuthenticationPrincipal StaffPrincipal staff,@PathVariable long projectId,@PathVariable long id) {
        var image = expenses.receipt(staff.getCompanyId(),projectId,id);
        String extension = image.type().equals("image/png") ? ".png" : ".jpg";
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(image.type())).contentLength(image.bytes().length)
                .cacheControl(CacheControl.noStore().cachePrivate()).header("X-Content-Type-Options","nosniff")
                .header("Cross-Origin-Resource-Policy","same-origin")
                .header(HttpHeaders.CONTENT_DISPOSITION,"inline; filename=\"receipt-" + id + extension + "\"")
                .body(image.bytes());
    }
}
