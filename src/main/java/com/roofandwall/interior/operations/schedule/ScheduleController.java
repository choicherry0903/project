package com.roofandwall.interior.operations.schedule;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.service.CustomerRegistrationValidator;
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

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

@Controller
public class ScheduleController {
    private static final String BASE = "/customers/{projectId}/schedules";
    private static final String EDIT = BASE + "/{id}/edit";
    private final ScheduleService schedules;
    private final OperationsSite sites;
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy년 M월");

    public ScheduleController(ScheduleService schedules, OperationsSite sites) {
        this.schedules = schedules;
        this.sites = sites;
    }

    @InitBinder("draft")
    void init(WebDataBinder binder) {
        binder.setAllowedFields("requestKey","version","type","status","startsAt","endsAt","notes","delayReason","workers","leader");
        binder.registerCustomEditor(String.class,new StringTrimmerEditor(true));
    }

    public record Day(LocalDate date, List<Schedule> entries) {
        public String label() { return date.getMonthValue() + "/" + date.getDayOfMonth() + " " + "월화수목금토일".charAt(date.getDayOfWeek().getValue()-1); }
    }

    // 일정이 걸쳐 있는 날짜에만 배치한다. 정확히 자정에 종료하면 다음 날에는 표시하지 않는다.
    private static List<Day> calendarDays(LocalDate from, LocalDate until, List<Schedule> entries) {
        var days = from.datesUntil(until).map(date -> new Day(date, new ArrayList<>())).toList();
        for (var entry : entries) {
            var start = entry.startsAt().toLocalDate();
            var end = entry.endsAt().minusNanos(1).toLocalDate();
            int first = (int) (start.isBefore(from) ? 0 : start.toEpochDay() - from.toEpochDay());
            int last = (int) (end.isBefore(until) ? end.toEpochDay() - from.toEpochDay() : days.size() - 1);
            for (int index = first; index <= last; index++) days.get(index).entries().add(entry);
        }
        return days;
    }

    @GetMapping("/schedule")
    public String calendar(@AuthenticationPrincipal StaffPrincipal staff, @RequestParam(required=false) LocalDate date,
                           @RequestParam(defaultValue="month") String view, @RequestParam(required=false) Long projectId,
                           @RequestParam(defaultValue="") String worker,
                           @RequestHeader(value="X-Cms-Fragment",defaultValue="") String fragment, Model model) {
        long company = staff.getCompanyId();
        var today = LocalDate.now(Schedule.SEOUL);
        var focus = date == null ? today : date;
        if (!Set.of("month","week","day").contains(view) || focus.getYear() < 1 || focus.getYear() > 9999)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        boolean gridOnly = fragment.equals("schedule-grid");
        var filters = schedules.calendarFilters(company, projectId, worker, gridOnly);
        boolean month = view.equals("month"), week = view.equals("week");
        var from = month ? focus.withDayOfMonth(1) : week ? focus.with(DayOfWeek.MONDAY) : focus;
        var until = month ? from.plusMonths(1) : week ? from.plusWeeks(1) : from.plusDays(1);
        var list = schedules.period(company,projectId,from,until,worker);
        model.addAttribute("days",calendarDays(from,until,list));
        model.addAttribute("count",list.size());
        model.addAttribute("today",today);
        model.addAttribute("date",focus);
        model.addAttribute("view",view);
        model.addAttribute("firstColumn",from.getDayOfWeek().getValue());
        model.addAttribute("heading",month ? from.format(MONTH) :
                week ? from + " ~ " + until.minusDays(1) : focus.toString());
        model.addAttribute("prev",month ? focus.minusMonths(1) : week ? focus.minusWeeks(1) : focus.minusDays(1));
        model.addAttribute("next",month ? focus.plusMonths(1) : week ? focus.plusWeeks(1) : focus.plusDays(1));
        model.addAttribute("projectId",projectId);
        model.addAttribute("projects",filters.projects());
        model.addAttribute("people",filters.people());
        model.addAttribute("worker",worker);
        if (gridOnly) return "schedule/calendar :: grid";
        return fragment.equals("main") ? "schedule/calendar :: main" : "schedule/calendar";
    }

    @GetMapping(BASE)
    public String project(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId, Model model) {
        model.addAttribute("project",sites.require(staff.getCompanyId(),projectId));
        var list = schedules.forProject(staff.getCompanyId(),projectId);
        var live = list.stream().filter(e -> !e.cancelled()).toList();
        model.addAttribute("contract",schedules.contract(staff.getCompanyId(),projectId));
        model.addAttribute("entries",list);
        model.addAttribute("today", LocalDate.now(Schedule.SEOUL));
        model.addAttribute("start",live.isEmpty() ? null : live.getFirst().startsAt().toLocalDate());
        model.addAttribute("finish",live.stream().map(e -> e.endsAt().minusNanos(1).toLocalDate()).max(Comparator.naturalOrder()).orElse(null));
        return "schedule/project";
    }

    private Schedule prepare(long company,long project,Long id,Model model) {
        model.addAttribute("project",sites.require(company,project));
        var current = id == null ? null : schedules.require(company,project,id);
        model.addAttribute("current",current);
        var crew = current == null ? List.<Schedule.Person>of() : current.workers();
        model.addAttribute("assigned",crew.stream().map(Schedule.Person::code).collect(java.util.stream.Collectors.toSet()));
        model.addAttribute("oldLeader",crew.stream().filter(Schedule.Person::leader).map(Schedule.Person::code).findFirst().orElse(null));
        model.addAttribute("people",schedules.directory(company));
        model.addAttribute("categories",CustomerRegistrationValidator.CATEGORIES);
        return current;
    }

    @GetMapping({BASE+"/new",EDIT})
    public String edit(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @PathVariable(required=false) Long id, @RequestParam(required=false) LocalDate date, Model model) {
        var current = prepare(staff.getCompanyId(),projectId,id,model);
        if (current != null && current.cancelled()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        model.addAttribute("draft",ScheduleForm.from(current,date == null ? LocalDate.now(Schedule.SEOUL) : date));
        return "schedule/form";
    }

    @PostMapping({BASE+"/new",EDIT})
    public String save(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @PathVariable(required=false) Long id, @ModelAttribute("draft") ScheduleForm draft, BindingResult errors,
                       Model model, RedirectAttributes flash) {
        prepare(staff.getCompanyId(),projectId,id,model);
        draft.validate(id == null,errors);
        if (errors.hasErrors()) return "schedule/form";
        try {
            long saved = schedules.save(staff.getCompanyId(),projectId,id,draft);
            flash.addFlashAttribute("message","일정을 저장했습니다.");
            return back(projectId,saved);
        } catch (OptimisticLockingFailureException | DuplicateKeyException stale) {
            errors.reject("conflict","일정이 이미 변경되었습니다. 최신 일정을 확인한 뒤 다시 작성해 주세요.");
            model.addAttribute("conflict",true);
        } catch (IllegalArgumentException invalid) {
            errors.reject("invalid",invalid.getMessage());
        } catch (DataAccessException failure) {
            errors.reject("save","일정을 저장하지 못했습니다. 입력값을 확인한 뒤 다시 시도해 주세요.");
        }
        return "schedule/form";
    }

    @PostMapping(BASE+"/{id}/cancel")
    public String cancel(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @PathVariable long id, @RequestParam long version, RedirectAttributes flash) {
        try {
            schedules.cancel(staff.getCompanyId(),projectId,id,version);
            flash.addFlashAttribute("message","일정이 취소되었습니다.");
        } catch (OptimisticLockingFailureException stale) {
            flash.addFlashAttribute("error","이미 변경된 일정입니다. 현재 상태를 확인해 주세요.");
        } catch (IllegalArgumentException invalid) {
            flash.addFlashAttribute("error",invalid.getMessage());
        }
        return back(projectId,id);
    }

    private String back(long project, long id) {
        return "redirect:/customers/" + project + "/schedules#schedule-" + id;
    }
}
