package com.roofandwall.interior.operations.schedule;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.Errors;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

public class ScheduleForm {
    private String requestKey;
    private Long version;
    private String type;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime startsAt;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime endsAt;
    private String status;
    private String notes;
    private String delayReason;
    private String leader;
    private List<String> workers = new ArrayList<>();

    static ScheduleForm from(Schedule entry, LocalDate date) {
        var form = new ScheduleForm();
        if (entry == null) {
            form.requestKey = UUID.randomUUID().toString();
            form.startsAt = date.atTime(9, 0);
            form.endsAt = date.atTime(17, 0);
            form.status = "PLANNED";
        } else {
            form.version = entry.version();
            form.type = entry.type();
            form.startsAt = entry.startsAt();
            form.endsAt = entry.endsAt();
            form.status = entry.status();
            form.notes = entry.notes();
            form.delayReason = entry.delayReason();
            for (var worker : entry.workers()) {
                form.workers.add(worker.code());
                if (worker.leader()) form.leader = worker.code();
            }
        }
        return form;
    }

    void validate(boolean creating, Errors errors) {
        if (creating && (requestKey == null || !requestKey.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))) {
            requestKey = UUID.randomUUID().toString();
            errors.reject("key", "요청 정보가 갱신되었습니다. 일정을 다시 확인하고 저장해 주세요.");
        }
        if (type == null || type.isBlank() || type.length() > 30) errors.reject("type", "공정명을 1~30자로 입력해 주세요.");
        if (startsAt == null || endsAt == null || !endsAt.isAfter(startsAt) || startsAt.getYear() < 1
                || endsAt.getYear() > 9999 || startsAt.getNano() % 1000 != 0 || endsAt.getNano() % 1000 != 0)
            errors.reject("dates", "시작과 종료 일시를 확인해 주세요. 종료는 시작보다 늦어야 합니다.");
        if (status == null || !Schedule.STATES.containsKey(status) || "CANCELLED".equals(status))
            errors.reject("status", "일정 상태를 선택해 주세요.");
        if ("DELAYED".equals(status) && (delayReason == null || delayReason.isBlank()))
            errors.reject("reason", "지연 사유를 입력해 주세요.");
        if (delayReason != null && delayReason.length() > 500) errors.reject("reason", "사유는 500자까지 입력할 수 있습니다.");
        if (notes != null && notes.length() > 1000) errors.reject("notes", "메모는 1,000자까지 입력할 수 있습니다.");
        if (new HashSet<>(workers).size() != workers.size() || workers.stream().anyMatch(code -> code == null || !code.matches("[SP][1-9][0-9]{0,18}")))
            errors.reject("workers", "배정 인력을 다시 확인해 주세요.");
        if (leader != null && !workers.contains(leader)) errors.reject("leader", "팀장은 배정한 인력 중에서 선택해 주세요.");
    }

    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public LocalDateTime getStartsAt() { return startsAt; }
    public void setStartsAt(LocalDateTime startsAt) { this.startsAt = startsAt; }
    public LocalDateTime getEndsAt() { return endsAt; }
    public void setEndsAt(LocalDateTime endsAt) { this.endsAt = endsAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
    public String getDelayReason() { return delayReason; }
    public void setDelayReason(String delayReason) { this.delayReason = delayReason; }
    public String getLeader() { return leader; }
    public void setLeader(String leader) { this.leader = leader; }
    public List<String> getWorkers() { return workers; }
    public void setWorkers(List<String> workers) { this.workers = workers == null ? new ArrayList<>() : workers; }
}
