package com.roofandwall.interior.tasks;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

public class TaskForm {
    private String kind = "고객 재연락";
    private Long assigneeId;
    @DateTimeFormat(pattern = "uuuu-MM-dd'T'HH:mm")
    private LocalDateTime dueAt;
    private String description;
    private String requestKey;
    private Long version;

    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public Long getAssigneeId() { return assigneeId; }
    public void setAssigneeId(Long assigneeId) { this.assigneeId = assigneeId; }
    public LocalDateTime getDueAt() { return dueAt; }
    public void setDueAt(LocalDateTime dueAt) { this.dueAt = dueAt; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    public String dueValue() {
        return dueAt == null ? "" : dueAt.format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm"));
    }
}
