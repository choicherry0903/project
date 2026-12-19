package com.roofandwall.interior.measurement;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;

@Controller
@RequestMapping("/customers/{projectId}/measurements")
public class MeasurementController {
    private final MeasurementService measurements;
    private final CustomerQueryService customers;

    public MeasurementController(MeasurementService measurements, CustomerQueryService customers) {
        this.measurements = measurements;
        this.customers = customers;
    }

    @InitBinder("draft")
    public void bind(WebDataBinder binder) {
        binder.setAllowedFields("requestKey", "revision", "roomName", "mode", "widthM", "depthM",
                "perimeter", "height", "openingArea", "ceilingArea", "includeCeiling", "surfaceCondition");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    @GetMapping({"", "/{id}/edit"})
    public String page(@PathVariable long projectId, @PathVariable(required = false) Long id,
                       @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        var current = prepare(staff.getCompanyId(), projectId, id, model);
        model.addAttribute("draft", MeasurementForm.from(current));
        return "measurement/index";
    }

    @PostMapping({"", "/{id}/edit"})
    public String save(@PathVariable long projectId, @PathVariable(required = false) Long id,
                       @AuthenticationPrincipal StaffPrincipal staff, @ModelAttribute("draft") MeasurementForm draft,
                       BindingResult errors, Model model, RedirectAttributes redirect) {
        prepare(staff.getCompanyId(), projectId, id, model);
        var values = draft.validate(id != null, errors);
        if (errors.hasErrors()) return "measurement/index";
        try {
            boolean saved = measurements.save(staff.getCompanyId(), projectId, staff.getAccountId(), id, draft, values);
            redirect.addFlashAttribute("savedMessage", saved
                    ? draft.getRoomName() + " 실측을 저장했습니다."
                    : "동일한 실측값이 이미 있어 새 기록을 만들지 않았습니다.");
            return "redirect:/customers/" + projectId + "/measurements";
        } catch (DuplicateKeyException | OptimisticLockingFailureException ex) {
            errors.reject("conflict", "이미 다른 실측값이 저장되었습니다. 입력 내용은 유지됩니다. 최신 기록을 확인해 주세요.");
            model.addAttribute("conflict", true);
        } catch (DataAccessException ex) {
            errors.reject("save", "실측을 저장하지 못했습니다. 입력값을 확인하고 다시 시도해 주세요.");
        }
        return "measurement/index";
    }

    private Measurement prepare(long companyId, long projectId, Long id, Model model) {
        model.addAttribute("project", customers.requireProject(companyId, projectId));
        var rooms = measurements.rooms(companyId, projectId);
        var current = MeasurementService.current(rooms, id);
        model.addAttribute("rooms", rooms);
        model.addAttribute("current", current);
        var zero = BigDecimal.ZERO.setScale(2);
        var wall = rooms.stream().map(room -> room.current().wallArea()).reduce(zero, BigDecimal::add);
        var ceiling = rooms.stream().map(room -> room.current().includedCeilingArea()).reduce(zero, BigDecimal::add);
        model.addAttribute("wall", wall);
        model.addAttribute("ceiling", ceiling);
        model.addAttribute("total", wall.add(ceiling));
        return current;
    }
}
