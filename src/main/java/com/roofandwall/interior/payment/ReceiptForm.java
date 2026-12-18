package com.roofandwall.interior.payment;

import java.util.List;

public class ReceiptForm {
    static final List<String> METHODS = List.of("계좌이체", "현금", "카드", "기타");
    private Long version;
    private String requestKey;
    private String type;
    private Long planId;
    private Long originalId;
    private String transactionDate;
    private String amount;
    private String method;
    private String reason;
    private boolean confirmDuplicate;

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public Long getPlanId() { return planId; }
    public void setPlanId(Long planId) { this.planId = planId; }
    public Long getOriginalId() { return originalId; }
    public void setOriginalId(Long originalId) { this.originalId = originalId; }
    public String getTransactionDate() { return transactionDate; }
    public void setTransactionDate(String transactionDate) { this.transactionDate = transactionDate; }
    public String getAmount() { return amount; }
    public void setAmount(String amount) { this.amount = amount; }
    public String getMethod() { return method; }
    public void setMethod(String method) { this.method = method; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public boolean isConfirmDuplicate() { return confirmDuplicate; }
    public void setConfirmDuplicate(boolean confirmDuplicate) { this.confirmDuplicate = confirmDuplicate; }
}
