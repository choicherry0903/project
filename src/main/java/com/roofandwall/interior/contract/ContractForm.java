package com.roofandwall.interior.contract;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

public class ContractForm {
    private String requestKey;
    private Long estimateId;
    private String amount;
    @DateTimeFormat(pattern = "uuuu-MM-dd'T'HH:mm")
    private LocalDateTime consentedAt;
    private String consentMethod;

    private String issuer;
    private String scope;
    private String excludedWork;
    private String specialTerms;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate startDate;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate endDate;
    private Long customerVersion;
    private Long projectVersion;

    private Long version;
    private String direction;
    private String reason;
    private Long planId;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate dueDate;

    long validate(LocalDateTime now, boolean change) {
        try {
            if (!UUID.fromString(requestKey).toString().equals(requestKey)) throw new IllegalArgumentException();
        } catch (NullPointerException | IllegalArgumentException invalid) {
            renewKey();
            throw new IllegalArgumentException("저장 요청을 갱신했습니다. 내용을 확인하고 다시 저장해 주세요.");
        }
        if (estimateId == null) throw new IllegalArgumentException("기준 견적을 선택해 주세요.");
        if (consentedAt == null || consentedAt.isAfter(now))
            throw new IllegalArgumentException("고객 동의 일시는 현재 또는 이전 시각으로 입력해 주세요.");
        text(consentMethod, 200, true, "동의 방법");
        if (change) {
            if (!"ADD".equals(direction) && !"DEDUCT".equals(direction))
                throw new IllegalArgumentException("추가 또는 감액을 선택해 주세요.");
            text(reason, 1000, true, "변경 사유");
        } else {
            text(issuer, 200, true, "시공 업체와 연락처");
            text(scope, 2000, true, "공사 범위");
            text(excludedWork, 2000, false, "제외 사항");
            text(specialTerms, 2000, false, "특약");
            if (startDate == null || endDate == null || endDate.isBefore(startDate))
                throw new IllegalArgumentException("공사 시작일과 종료일을 순서대로 입력해 주세요.");
        }
        if (amount == null || !amount.matches("[0-9]{1,19}"))
            throw new IllegalArgumentException("금액은 1원 이상, 숫자만 입력해 주세요.");
        try {
            long value = Long.parseLong(amount);
            if (value == 0) throw new IllegalArgumentException("금액은 1원 이상 입력해 주세요.");
            return change && "DEDUCT".equals(direction) ? -value : value;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("금액이 저장할 수 있는 범위를 초과했습니다.");
        }
    }

    private static void text(String value, int limit, boolean required, String label) {
        if (required && (value == null || value.isBlank())) throw new IllegalArgumentException(label + " 입력이 필요합니다.");
        if (value != null && value.length() > limit)
            throw new IllegalArgumentException(label + " 항목은 " + limit + "자까지 입력할 수 있습니다.");
    }

    public void renewKey() { requestKey = UUID.randomUUID().toString(); }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String value) { requestKey = value; }
    public Long getEstimateId() { return estimateId; }
    public void setEstimateId(Long value) { estimateId = value; }
    public String getAmount() { return amount; }
    public void setAmount(String value) { amount = value; }
    public LocalDateTime getConsentedAt() { return consentedAt; }
    public void setConsentedAt(LocalDateTime value) { consentedAt = value; }
    public String getConsentMethod() { return consentMethod; }
    public void setConsentMethod(String value) { consentMethod = value; }
    public String getIssuer() { return issuer; }
    public void setIssuer(String value) { issuer = value; }
    public String getScope() { return scope; }
    public void setScope(String value) { scope = value; }
    public String getExcludedWork() { return excludedWork; }
    public void setExcludedWork(String value) { excludedWork = value; }
    public String getSpecialTerms() { return specialTerms; }
    public void setSpecialTerms(String value) { specialTerms = value; }
    public LocalDate getStartDate() { return startDate; }
    public void setStartDate(LocalDate value) { startDate = value; }
    public LocalDate getEndDate() { return endDate; }
    public void setEndDate(LocalDate value) { endDate = value; }
    public Long getCustomerVersion() { return customerVersion; }
    public void setCustomerVersion(Long value) { customerVersion = value; }
    public Long getProjectVersion() { return projectVersion; }
    public void setProjectVersion(Long value) { projectVersion = value; }
    public Long getVersion() { return version; }
    public void setVersion(Long value) { version = value; }
    public String getDirection() { return direction; }
    public void setDirection(String value) { direction = value; }
    public String getReason() { return reason; }
    public void setReason(String value) { reason = value; }
    public Long getPlanId() { return planId; }
    public void setPlanId(Long value) { planId = value; }
    public LocalDate getDueDate() { return dueDate; }
    public void setDueDate(LocalDate value) { dueDate = value; }
}
