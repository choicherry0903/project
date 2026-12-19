package com.roofandwall.interior.work;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** 한 현장 또는 아직 현장으로 전환되지 않은 빠른 상담. */
public record WorkCase(long customerId, Long projectId, Long inquiryId, String customerName,
                       String site, Long salesId, Long managerId, String status, boolean held,
                       LocalDateTime received, LocalDateTime contact, LocalDateTime quoted, long lastAssignment) {
    private static final DateTimeFormatter RECEIVED = DateTimeFormatter.ofPattern("MM.dd HH:mm");

    public String label() {
        return customerName + " · " + (projectId == null ? "빠른 상담 #" + inquiryId : site);
    }

    public String path() {
        return projectId == null ? "/inquiries/" + inquiryId : "/customers?projectId=" + projectId;
    }

    public String assignPath() {
        return (projectId == null ? "/inquiries/" + inquiryId : "/customers/" + projectId) + "/assign";
    }

    public String key() {
        return projectId == null ? "i" + inquiryId : "p" + projectId;
    }

    public String missing() {
        if (projectId == null || managerId != null) return salesId == null ? "영업 담당 미배정" : "";
        return salesId == null ? "영업·현장 담당 미배정" : "현장 담당 미배정";
    }

    public boolean open() {
        return !"COMPLETED".equals(status) && !"CANCELLED".equals(status);
    }

    public String receivedLabel() {
        return RECEIVED.format(received);
    }
}
