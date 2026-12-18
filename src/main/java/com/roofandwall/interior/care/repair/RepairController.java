package com.roofandwall.interior.care.repair;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.care.repair.RepairService.Repair;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.operations.OperationsSite;
import com.roofandwall.interior.work.WorkDirectory;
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

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

@Controller
@RequestMapping("/customers/{projectId}/repairs")
public class RepairController {
    private final OperationsSite sites;
    private final RepairService repairs;
    private final WorkDirectory directory;

    public RepairController(OperationsSite sites, RepairService repairs, WorkDirectory directory) {
        this.sites = sites;
        this.repairs = repairs;
        this.directory = directory;
    }

    @ModelAttribute(value="project",binding=false)
    public CustomerItem site(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId) {
        return sites.require(staff.getCompanyId(),projectId);
    }

    @InitBinder("repairForm")
    void bind(WebDataBinder binder) {
        binder.setAllowedFields("previousId","requestKey","receivedDate","category","location","symptom",
                "assigneeId","visitAt","dueDate","urgency","chargeType","version","photoIds","status","resolution","note");
        binder.registerCustomEditor(String.class,new StringTrimmerEditor(true));
    }

    @GetMapping
    public String list(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @RequestParam(defaultValue="false") boolean open, Model model) {
        var entries = repairs.list(staff.getCompanyId(),projectId);
        var pending = entries.stream().filter(r -> !r.closed()).toList();
        model.addAttribute("entries",open ? pending : entries);
        model.addAttribute("total",entries.size());
        model.addAttribute("pending",pending.size());
        model.addAttribute("late",pending.stream().filter(Repair::late).count());
        model.addAttribute("open",open);
        return "repair/list";
    }

    @GetMapping("/new")
    public String create(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @RequestParam(required=false) Long previousId, Model model) {
        long company = staff.getCompanyId();
        Repair prior = previousId == null ? null : repairs.require(company,projectId,previousId);
        if (prior != null && !prior.closed()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        var form = RepairForm.create(repairs.today(),prior);
        model.addAttribute("repairForm",form);
        return prepare(company,projectId,null,prior,form,model);
    }

    @GetMapping("/{id}")
    public String detail(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @PathVariable long id, Model model) {
        long company = staff.getCompanyId();
        var entry = repairs.require(company,projectId,id);
        var form = RepairForm.edit(entry,repairs.linked(company,projectId,id));
        model.addAttribute("repairForm",form);
        return prepare(company,projectId,entry,null,form,model);
    }

    @PostMapping({"/new","/{id}/update"})
    public String save(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @PathVariable(required=false) Long id, @ModelAttribute("repairForm") RepairForm form,
                       BindingResult errors, Model model, RedirectAttributes redirect) {
        long company = staff.getCompanyId();
        if (!errors.hasErrors()) {
            try {
                long saved = repairs.save(company,projectId,staff.getAccountId(),id,form);
                redirect.addFlashAttribute("repairMessage",id == null ? "하자·A/S를 접수했습니다." : "처리 이력을 저장했습니다.");
                return "redirect:/customers/"+projectId+"/repairs/"+saved;
            } catch (OptimisticLockingFailureException | DuplicateKeyException conflict) {
                errors.reject("conflict","이미 접수했거나 내용이 바뀌었습니다. 입력 내용을 복사한 뒤 최신 기록을 확인하세요.");
                model.addAttribute("conflict",true);
            } catch (IllegalArgumentException invalid) {
                errors.reject("invalid",invalid.getMessage());
            } catch (DataAccessException failed) {
                errors.reject("save","저장하지 못했습니다. 입력 내용과 사진을 확인해 주세요.");
            }
        }
        var entry = id == null ? null : repairs.require(company,projectId,id);
        var prior = id == null && form.getPreviousId()!=null ? repairs.require(company,projectId,form.getPreviousId()) : null;
        return prepare(company,projectId,entry,prior,form,model);
    }

    private String prepare(long company, long project, Repair entry, Repair prior, RepairForm form, Model model) {
        model.addAttribute("entry",entry);
        model.addAttribute("prior",prior);
        model.addAttribute("today",repairs.today());
        model.addAttribute("employees",directory.staff(company));
        model.addAttribute("states",RepairService.STATES);
        model.addAttribute("warranties",repairs.warranties(company,project));
        var pictures = repairs.gallery(company,project);
        model.addAttribute("pictures",pictures);
        if (entry != null) {
            model.addAttribute("events",repairs.events(company,project,entry.id()));
            var recurrences = repairs.list(company,project).stream()
                    .filter(r -> Objects.equals(r.previousId(),entry.id())).toList();
            model.addAttribute("recurrences",recurrences);
            model.addAttribute("canRepeat",entry.closed() && recurrences.stream().allMatch(Repair::closed));
            var linked = new HashSet<>(repairs.linked(company,project,entry.id()));
            model.addAttribute("linked",pictures.stream().filter(p -> linked.contains(p.id())).toList());
        }
        return "repair/detail";
    }
}
