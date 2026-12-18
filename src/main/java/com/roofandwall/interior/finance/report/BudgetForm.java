package com.roofandwall.interior.finance.report;

import java.util.ArrayList;
import java.util.List;

public class BudgetForm {
    private Long estimateId;
    private Long version;
    private String targetRate;
    private List<String> processes = new ArrayList<>();
    private List<String> amounts = new ArrayList<>();

    public Long getEstimateId() { return estimateId; }
    public void setEstimateId(Long value) { estimateId = value; }
    public Long getVersion() { return version; }
    public void setVersion(Long value) { version = value; }
    public String getTargetRate() { return targetRate; }
    public void setTargetRate(String value) { targetRate = value; }
    public List<String> getProcesses() { return processes; }
    public void setProcesses(List<String> value) { processes = value; }
    public List<String> getAmounts() { return amounts; }
    public void setAmounts(List<String> value) { amounts = value; }
}
