package com.roofandwall.interior.operations;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.operations.PartnerDirectory.Partner;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/workers")
public class PartnerController {
    private final PartnerDirectory partners;
    private final WorkDirectory employees;

    public PartnerController(PartnerDirectory partners, WorkDirectory employees) {
        this.partners = partners;
        this.employees = employees;
    }

    @GetMapping
    public String list(@AuthenticationPrincipal StaffPrincipal staff, Model model) {
        model.addAttribute("partners",partners.list(staff.getCompanyId()));
        model.addAttribute("employees",employees.staff(staff.getCompanyId()));
        return "workers/list";
    }

    @GetMapping({"/new","/{id}/edit"})
    public String edit(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable(required=false) Long id, Model model) {
        model.addAttribute("person", id==null ? Partner.create() : partners.require(staff.getCompanyId(),id));
        return "workers/form";
    }

    @PostMapping({"/new","/{id}/edit"})
    public String save(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable(required=false) Long id,
                       @RequestParam String name, @RequestParam String companyName, @RequestParam String trade,
                       @RequestParam(defaultValue="") String phone, @RequestParam(defaultValue="") String requestKey,
                       @RequestParam(defaultValue="-1") long version, @RequestParam(defaultValue="true") boolean active,
                       Model model, RedirectAttributes redirect) {
        if (id!=null && id<=0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var person = new Partner(id==null?0:id, version, name.strip(), companyName.strip(), trade.strip(),
                phone.isBlank()?null:phone.strip(), id==null || active, requestKey);
        model.addAttribute("person",person);
        try {
            if (id==null && !requestKey.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))
                throw new IllegalArgumentException("등록 화면을 다시 열어 주세요.");
            if (person.name().isBlank() || person.name().length()>50 || person.companyName().isBlank()
                    || person.companyName().length()>100 || person.trade().isBlank() || person.trade().length()>50)
                throw new IllegalArgumentException("작업자 이름과 공종은 50자, 소속은 100자 이내로 입력해 주세요.");
            if (person.phone()!=null && (!person.phone().matches("[+0-9() -]{7,30}")
                    || person.phone().replaceAll("[^0-9]", "").length()<7))
                throw new IllegalArgumentException("연락처에 숫자 7자리 이상을 입력하거나 비워 주세요.");
            partners.save(staff.getCompanyId(),person);
        } catch (OptimisticLockingFailureException | IllegalArgumentException error) {
            model.addAttribute("problem",error.getMessage());
            return "workers/form";
        } catch (DuplicateKeyException concurrentRequest) {
            model.addAttribute("problem","이미 처리된 요청입니다. 작업자 명부를 확인해 주세요.");
            return "workers/form";
        }
        redirect.addFlashAttribute("message",person.name()+" 작업자 정보를 저장했습니다.");
        return "redirect:/workers";
    }
}
