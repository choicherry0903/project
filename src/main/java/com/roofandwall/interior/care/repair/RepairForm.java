package com.roofandwall.interior.care.repair;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public class RepairForm {
    private Long previousId, assigneeId, version;
    private String symptom, category, location, requestKey, note, resolution, urgency, chargeType, status;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate receivedDate, dueDate;
    @DateTimeFormat(pattern = "yyyy-MM-dd'T'HH:mm")
    private LocalDateTime visitAt;
    private List<Long> photoIds = List.of();

    static RepairForm create(LocalDate today, RepairService.Repair prior) {
        var form = new RepairForm();
        form.receivedDate = today;
        form.requestKey = UUID.randomUUID().toString();
        form.urgency = "NORMAL";
        form.chargeType = "REVIEW";
        if (prior != null) {
            form.previousId = prior.id();
            form.category = prior.category();
            form.location = prior.location();
        }
        return form;
    }

    static RepairForm edit(RepairService.Repair entry, List<Long> pictures) {
        var form = new RepairForm();
        form.version = entry.version();
        form.status = entry.status();
        form.urgency = entry.urgency();
        form.assigneeId = entry.assigneeId();
        form.visitAt = entry.visitAt();
        form.dueDate = entry.dueDate();
        form.chargeType = entry.chargeType();
        form.resolution = entry.resolution();
        form.photoIds = pictures;
        return form;
    }

    public Long getPreviousId() { return previousId; }
    public void setPreviousId(Long value) { previousId = value; }
    public Long getAssigneeId() { return assigneeId; }
    public void setAssigneeId(Long value) { assigneeId = value; }
    public Long getVersion() { return version; }
    public void setVersion(Long value) { version = value; }
    public String getSymptom() { return symptom; }
    public void setSymptom(String value) { symptom = value; }
    public String getCategory() { return category; }
    public void setCategory(String value) { category = value; }
    public String getLocation() { return location; }
    public void setLocation(String value) { location = value; }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String value) { requestKey = value; }
    public String getNote() { return note; }
    public void setNote(String value) { note = value; }
    public String getResolution() { return resolution; }
    public void setResolution(String value) { resolution = value; }
    public String getUrgency() { return urgency; }
    public void setUrgency(String value) { urgency = value; }
    public String getChargeType() { return chargeType; }
    public void setChargeType(String value) { chargeType = value; }
    public String getStatus() { return status; }
    public void setStatus(String value) { status = value; }
    public LocalDate getReceivedDate() { return receivedDate; }
    public void setReceivedDate(LocalDate value) { receivedDate = value; }
    public LocalDate getDueDate() { return dueDate; }
    public void setDueDate(LocalDate value) { dueDate = value; }
    public LocalDateTime getVisitAt() { return visitAt; }
    public void setVisitAt(LocalDateTime value) { visitAt = value; }
    public List<Long> getPhotoIds() { return photoIds; }
    public void setPhotoIds(List<Long> value) { photoIds = value; }
}
