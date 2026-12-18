package com.roofandwall.interior.finance.expense;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public class ExpenseForm {
    private String kind;
    private String requestKey;
    private Long repairId;
    private Long repairVersion;
    private Long scheduleId;
    private Long scheduleVersion;
    private Long logId;
    private Long logVersion;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate incurredDate;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate dueDate;
    private String title;
    private String payee;
    private String partner;
    private String processName;
    private String amount;
    private String memo;
    private List<Row> rows = new ArrayList<>();

    public String getKind() { return kind; }
    public Long getRepairId() { return repairId; }
    public void setRepairId(Long repairId) { this.repairId = repairId; }
    public Long getRepairVersion() { return repairVersion; }
    public void setRepairVersion(Long repairVersion) { this.repairVersion = repairVersion; }
    public void setKind(String kind) { this.kind = kind; }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public Long getScheduleVersion() { return scheduleVersion; }
    public void setScheduleVersion(Long scheduleVersion) { this.scheduleVersion = scheduleVersion; }
    public Long getLogId() { return logId; }
    public void setLogId(Long logId) { this.logId = logId; }
    public Long getLogVersion() { return logVersion; }
    public void setLogVersion(Long logVersion) { this.logVersion = logVersion; }
    public LocalDate getIncurredDate() { return incurredDate; }
    public void setIncurredDate(LocalDate incurredDate) { this.incurredDate = incurredDate; }
    public LocalDate getDueDate() { return dueDate; }
    public void setDueDate(LocalDate dueDate) { this.dueDate = dueDate; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getPayee() { return payee; }
    public void setPayee(String payee) { this.payee = payee; }
    public String getPartner() { return partner; }
    public void setPartner(String partner) { this.partner = partner; }
    public String getProcessName() { return processName; }
    public void setProcessName(String processName) { this.processName = processName; }
    public String getAmount() { return amount; }
    public void setAmount(String amount) { this.amount = amount; }
    public String getMemo() { return memo; }
    public void setMemo(String memo) { this.memo = memo; }
    public List<Row> getRows() { return rows; }
    public void setRows(List<Row> rows) { this.rows = rows; }

    public static class Row {
        private boolean selected;
        private String code;
        private Long rateVersion;
        private String dailyRate;
        private boolean halfDay;
        private String overtime;
        private boolean saveRate;

        public boolean isSelected() { return selected; }
        public void setSelected(boolean selected) { this.selected = selected; }
        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public Long getRateVersion() { return rateVersion; }
        public void setRateVersion(Long rateVersion) { this.rateVersion = rateVersion; }
        public String getDailyRate() { return dailyRate; }
        public void setDailyRate(String dailyRate) { this.dailyRate = dailyRate; }
        public boolean isHalfDay() { return halfDay; }
        public void setHalfDay(boolean halfDay) { this.halfDay = halfDay; }
        public String getOvertime() { return overtime; }
        public void setOvertime(String overtime) { this.overtime = overtime; }
        public boolean isSaveRate() { return saveRate; }
        public void setSaveRate(boolean saveRate) { this.saveRate = saveRate; }
    }
}
