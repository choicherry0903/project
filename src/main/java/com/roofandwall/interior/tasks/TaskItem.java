package com.roofandwall.interior.tasks;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** 화면과 입력 양식의 모든 시각은 한국 시간이다. */
public record TaskItem(long id, Long projectId, Long inquiryId, String customerName, String projectName,
                       String kind, long assigneeId, String assigneeName, LocalDateTime dueAt,
                       String description, LocalDateTime completedAt, long version) {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm");

    public boolean completed() { return completedAt != null; }
    public boolean overdue() { return !completed() && dueAt.isBefore(LocalDateTime.now(SEOUL)); }
    public String dueLabel() { return LABEL.format(dueAt); }
    public String completedLabel() { return completed() ? LABEL.format(completedAt) : ""; }
    public String returnPath() {
        return projectId == null ? "/inquiries/" + inquiryId : "/customers?projectId=" + projectId;
    }
}
