package com.roofandwall.interior.operations.log;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.Errors;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

public class WorkLogForm {
    private Long scheduleId;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate workDate;
    private Integer headcount;
    private String content;
    private String issue;
    private String nextPlan;
    private List<Long> photoIds = List.of();
    private String requestKey;
    private Long version;

    static WorkLogForm create(Long scheduleId, LocalDate today) {
        var form = new WorkLogForm();
        form.scheduleId = scheduleId;
        form.workDate = today;
        form.requestKey = UUID.randomUUID().toString();
        return form;
    }

    static WorkLogForm edit(WorkLogService.Entry entry) {
        var form = new WorkLogForm();
        form.scheduleId = entry.schedule().id();
        form.workDate = entry.workDate();
        form.headcount = entry.headcount();
        form.content = entry.content();
        form.issue = entry.issue();
        form.nextPlan = entry.nextPlan();
        form.photoIds = entry.photoIds();
        form.version = entry.version();
        return form;
    }

    void validate(Errors errors, LocalDate today, boolean editing) {
        if (editing) {
            if (version == null || version < 0) errors.reject("version", "최신 작업일지를 다시 열어 주세요.");
        } else if (requestKey == null || !requestKey.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            requestKey = UUID.randomUUID().toString();
            errors.reject("key", "등록 요청을 갱신했습니다. 내용을 확인하고 다시 저장해 주세요.");
        }
        if (scheduleId == null || scheduleId <= 0) errors.rejectValue("scheduleId", "schedule", "공사 일정을 선택해 주세요.");
        if (workDate == null || workDate.getYear() < 1 || workDate.isAfter(today))
            errors.rejectValue("workDate", "date", "작업일은 오늘 또는 이전 날짜로 입력해 주세요.");
        if (headcount == null || headcount < 1 || headcount > 9999)
            errors.rejectValue("headcount", "count", "작업 인원은 1~9,999명으로 입력해 주세요.");
        if (content == null || content.isBlank() || content.length() > 2000)
            errors.rejectValue("content", "content", "작업 내용을 2,000자 이내로 입력해 주세요.");
        if (nextPlan != null && nextPlan.length() > 1000)
            errors.rejectValue("nextPlan", "plan", "다음 계획은 1,000자 이내로 입력해 주세요.");
        if (issue != null && issue.length() > 1000)
            errors.rejectValue("issue", "issue", "문제는 1,000자 이내로 입력해 주세요.");
        if (photoIds == null || photoIds.stream().anyMatch(id -> id == null || id <= 0)
                || new HashSet<>(photoIds).size() != photoIds.size())
            errors.rejectValue("photoIds", "photos", "연결할 사진을 다시 선택해 주세요.");
    }

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public LocalDate getWorkDate() { return workDate; }
    public void setWorkDate(LocalDate workDate) { this.workDate = workDate; }
    public Integer getHeadcount() { return headcount; }
    public void setHeadcount(Integer headcount) { this.headcount = headcount; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public String getIssue() { return issue; }
    public void setIssue(String issue) { this.issue = issue; }
    public String getNextPlan() { return nextPlan; }
    public void setNextPlan(String nextPlan) { this.nextPlan = nextPlan; }
    public List<Long> getPhotoIds() { return photoIds; }
    public void setPhotoIds(List<Long> photoIds) { this.photoIds = photoIds; }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
}
