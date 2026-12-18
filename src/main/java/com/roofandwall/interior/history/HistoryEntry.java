package com.roofandwall.interior.history;

import com.roofandwall.interior.customer.dto.CustomerItem.ConsultationItem;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** 한 번의 상담과 그 정정본을 한 항목으로 묶는다. 단계 변경에는 상담 원고가 없다. */
public record HistoryEntry(long id, String author, OffsetDateTime createdAt,
                           String beforeStage, String afterStage, String reason, List<Version> versions) {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(SEOUL);

    public boolean isConsultation() { return !versions.isEmpty(); }
    public int revision() { return versions.size() - 1; }
    public String channel() { return isConsultation() ? versions.getLast().channel() : null; }
    public List<ConsultationItem> items() { return isConsultation() ? versions.getLast().items() : List.of(); }
    public OffsetDateTime occurredAt() { return isConsultation() ? versions.getLast().consultedAt() : createdAt; }
    public String whenLabel() { return LABEL.format(occurredAt()); }

    public record Version(String author, OffsetDateTime savedAt, OffsetDateTime consultedAt,
                          String channel, String reason, List<ConsultationItem> items) {
        public String savedLabel() { return LABEL.format(savedAt); }
        public String whenLabel() { return LABEL.format(consultedAt); }
    }
}
