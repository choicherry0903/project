package com.roofandwall.interior.customer.controller;

import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.repository.CustomerRepository.ProjectDetails;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.history.HistorySchema;
import com.roofandwall.interior.history.ProjectHistoryService;
import com.roofandwall.interior.assignment.AssignmentService;
import com.roofandwall.interior.tasks.TaskService;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;

import java.util.LinkedHashMap;
import java.util.stream.Collectors;

/** 목록과 기존 상세 URL이 같은 현장 기록을 표시하도록 한다. */
@Component
@Transactional(readOnly = true)
public class CustomerWorkspace {
    private final CustomerQueryService customers;
    private final ProjectHistoryService history;
    private final HistorySchema schema;
    private final WorkDirectory directory;
    private final AssignmentService assignments;
    private final TaskService tasks;

    public CustomerWorkspace(CustomerQueryService customers, ProjectHistoryService history, HistorySchema schema,
                             WorkDirectory directory, AssignmentService assignments, TaskService tasks) {
        this.customers = customers;
        this.history = history;
        this.schema = schema;
        this.directory = directory;
        this.assignments = assignments;
        this.tasks = tasks;
    }

    public void list(Model model, long companyId, String query, String status, Long projectId, boolean table, int page) {
        var found = customers.searchPage(companyId, query, status, page, table ? null : projectId);
        var results = found.rows();
        var groups = results.stream().collect(Collectors.groupingBy(CustomerItem::getCustomerId,
                LinkedHashMap::new, Collectors.toList()));
        var filters = new LinkedHashMap<String, String>();
        for (String code : CustomerItem.STEPS) filters.put(code, CustomerItem.statusLabel(code));
        filters.put("ON_HOLD", "보류");
        filters.put("CANCELLED", "취소");
        model.addAttribute("q", query);
        model.addAttribute("status", status);
        model.addAttribute("page", found.page());
        model.addAttribute("pages", found.pages());
        model.addAttribute("projectCount", found.projects());
        model.addAttribute("customerCount", found.customers());
        model.addAttribute("filters", filters);
        model.addAttribute("result", results);
        model.addAttribute("groups", groups.values());
        model.addAttribute("tableView", table);
        model.addAttribute("opened", projectId != null);
        model.addAttribute("historyReady", schema.ready());
        if (!table && (!results.isEmpty() || projectId != null)) {
            long selected = projectId == null ? results.getFirst().getId() : projectId;
            selection(model, companyId, query, status, selected, found.page());
        }
    }

    public void selection(Model model, long companyId, String query, String status, long projectId, int page) {
        model.addAttribute("q", query);
        model.addAttribute("status", status);
        model.addAttribute("page", page);
        var details = detail(model, companyId, projectId);
        model.addAttribute("commonChanges", details.changed()
                ? customers.commonChanges(companyId, details.form().getCustomerId()) : java.util.List.of());
    }

    public ProjectDetails detail(Model model, long companyId, long projectId) {
        var details = customers.requireWorkspace(companyId, projectId);
        CustomerItem form = details.form();
        model.addAttribute("form", form);
        if (directory.ready()) {
            model.addAttribute("assignment", assignments.forProject(companyId, form.getId()));
            model.addAttribute("projectTasks", tasks.forProject(companyId, form.getId()));
        }
        model.addAttribute("historyReady", schema.ready());
        model.addAttribute("history", history.timeline(companyId, form.getId()));
        model.addAttribute("steps", CustomerItem.STEPS);
        model.addAttribute("stepLabels", CustomerItem.STEPS.stream().map(CustomerItem::statusLabel).toList());
        return details;
    }
}
