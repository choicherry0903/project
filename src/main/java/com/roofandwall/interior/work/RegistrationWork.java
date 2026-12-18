package com.roofandwall.interior.work;

import com.roofandwall.interior.assignment.AssignmentService;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.tasks.TaskService;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;
import org.springframework.validation.Errors;

/** 새 고객의 첫 현장과 기존 고객의 추가 현장에서 공유하는 담당자·후속 업무 처리. */
@Component
public class RegistrationWork {
    private final WorkDirectory directory;
    private final AssignmentService assignments;
    private final TaskService tasks;

    public RegistrationWork(WorkDirectory directory, AssignmentService assignments, TaskService tasks) {
        this.directory = directory;
        this.assignments = assignments;
        this.tasks = tasks;
    }

    public void prepare(Model model, long company) {
        if (directory.ready()) {
            model.addAttribute("taskStaff", directory.staff(company));
            model.addAttribute("taskKinds", TaskService.KINDS);
        }
    }

    public void validate(long company, CustomerItem form, Errors errors) {
        if (form.getSalesId() != null && (!directory.ready() || !directory.active(company, form.getSalesId())))
            errors.reject("sales", "현재 업체의 영업 담당자를 선택해 주세요.");
        if (form.getSiteManagerId() != null && (!directory.ready() || !directory.active(company, form.getSiteManagerId())))
            errors.reject("site", "현재 업체의 현장 담당자를 선택해 주세요.");
        if (form.isAddTask()) tasks.validate(company, form.getTask(), errors);
    }

    public void record(long company, long customer, long project, long staff, CustomerItem form, boolean newCustomer) {
        assignments.recordInitial(company, customer, project, newCustomer ? form.getSalesId() : null,
                form.getSiteManagerId(), staff);
        if (form.isAddTask()) {
            var task = form.getTask();
            tasks.createForProject(company, project, staff, task.getAssigneeId(), task.getDueAt(),
                    task.getKind(), task.getDescription(), form.getRequestKey());
        }
    }
}
