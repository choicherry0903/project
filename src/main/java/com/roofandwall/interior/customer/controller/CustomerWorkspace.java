package com.roofandwall.interior.customer.controller;

import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.history.HistorySchema;
import com.roofandwall.interior.history.ProjectHistoryService;
import com.roofandwall.interior.assignment.AssignmentService;
import com.roofandwall.interior.tasks.TaskService;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;

import java.util.LinkedHashMap;
import java.util.stream.Collectors;

/** 목록과 기존 상세 URL이 같은 현장 기록을 표시하도록 한다. */
@Component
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

    public void list(Model model, long companyId, String query, String status, Long projectId, boolean table) {
        var results = customers.search(companyId, query, status);
        var groups = results.stream().collect(Collectors.groupingBy(CustomerItem::getCustomerId,
                LinkedHashMap::new, Collectors.toList()));
        var filters = new LinkedHashMap<String, String>();
        for (String code : CustomerItem.STEPS) filters.put(code, CustomerItem.statusLabel(code));
        filters.put("ON_HOLD", "보류");
        filters.put("CANCELLED", "취소");
        model.addAttribute("q", query);
        model.addAttribute("status", status);
        model.addAttribute("filters", filters);
        model.addAttribute("result", results);
        model.addAttribute("groups", groups.values());
        model.addAttribute("tableView", table);
        model.addAttribute("opened", projectId != null);
        model.addAttribute("historyReady", schema.ready());
        if (!table && (!results.isEmpty() || projectId != null)) {
            long selected = projectId == null ? results.getFirst().getId() : projectId;
            detail(model, companyId, customers.requireDetail(companyId, selected));
        }
    }

    public void detail(Model model, long companyId, CustomerItem form) {
        model.addAttribute("form", form);
        if (directory.ready()) {
            model.addAttribute("assignment", assignments.forProject(companyId, form.getId()));
            model.addAttribute("projectTasks", tasks.forProject(companyId, form.getId()));
        }
        model.addAttribute("historyReady", schema.ready());
        model.addAttribute("history", history.timeline(companyId, form.getId()));
        model.addAttribute("commonChanges", customers.commonChanges(companyId, form.getCustomerId()));
        model.addAttribute("steps", CustomerItem.STEPS);
        model.addAttribute("stepLabels", CustomerItem.STEPS.stream().map(CustomerItem::statusLabel).toList());
    }
}
