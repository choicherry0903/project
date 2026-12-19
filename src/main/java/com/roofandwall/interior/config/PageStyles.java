package com.roofandwall.interior.config;

import org.springframework.stereotype.Component;

import java.util.List;

/** 요청 경로나 제목이 바뀌어도 실제로 렌더링하는 화면과 그 화면의 조각에 필요한 CSS만 사용한다. */
@Component
public final class PageStyles {
    public List<String> forTemplate(String template, boolean operations, boolean care, boolean finance, boolean admin) {
        return dependencies(template).stream().filter(sheet -> switch (sheet) {
            case "operations", "schedule", "order", "work-log" -> operations;
            case "completion", "repair", "briefing", "draft" -> care;
            case "repair-finance" -> care && finance;
            case "analytics", "performance", "analysis-operations" -> care && admin;
            case "costs", "expense", "report" -> finance;
            default -> true;
        }).toList();
    }

    private List<String> dependencies(String template) {
        return switch (template) {
            // 목록과 상세는 전체 문서 교체 없이 서로 이동한다.
            case "customer/customer-list", "customer/customer-detail" ->
                    List.of("customers", "history", "assignment", "tasks", "site");
            case "customer/customer-registration" -> List.of("customers", "tasks", "inquiry");
            case "customer/project-registration" -> List.of("customers", "tasks");
            case "history/consultation" -> List.of("history", "tasks");
            case "history/stage" -> List.of("history");
            case "assignment/form" -> List.of("assignment");
            case "tasks/form" -> List.of("tasks");
            case "work/alerts" -> List.of("work");
            case "inquiry/list" -> List.of("customers", "inquiry");
            case "inquiry/detail" -> List.of("tasks", "inquiry");
            case "inquiry/new", "inquiry/unavailable" -> List.of("inquiry");
            case "briefing/index" -> List.of("work", "briefing");
            case "draft/index" -> List.of("draft");
            case "photo/gallery", "photo/detail" -> List.of("site", "photo");
            case "measurement/index" -> List.of("site", "measurement");
            case "estimate/list", "estimate/detail" -> List.of("site", "estimate");
            case "estimate/form" -> List.of("site", "estimate-form");
            case "contract/index", "contract/form" -> List.of("site", "contract");
            case "payment/index", "payment/plans", "payment/receipts" -> List.of("site", "payment");
            case "workers/list" -> List.of("work", "operations", "schedule");
            case "workers/form" -> List.of("operations");
            case "schedule/calendar" -> List.of("operations", "schedule");
            case "schedule/form", "schedule/project" -> List.of("site", "operations", "schedule");
            case "order/form", "order/index", "order/material" -> List.of("site", "operations", "order");
            case "log/form", "log/list" -> List.of("site", "operations", "work-log");
            case "completion/index" -> List.of("site", "completion");
            case "repair/list", "repair/detail" -> List.of("site", "repair", "repair-finance");
            case "repair-finance/index" -> List.of("site", "repair-finance");
            case "costs/book" -> List.of("site", "costs");
            case "costs/permissions", "costs/settlements" -> List.of("costs");
            case "expense/form" -> List.of("site", "expense");
            case "report/profit" -> List.of("site", "repair-finance", "report");
            case "report/index" -> List.of("repair-finance", "report");
            case "report/budget" -> List.of("site", "report");
            case "analytics/index" -> List.of("analytics", "performance", "analysis-operations");
            default -> List.of();
        };
    }
}
