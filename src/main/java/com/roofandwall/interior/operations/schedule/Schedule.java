package com.roofandwall.interior.operations.schedule;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public record Schedule(long id, long version, long projectId, String site, String customer, String type,
                       LocalDateTime startsAt, LocalDateTime endsAt, String status, String notes, String delayReason,
                       LocalDate firstLog, LocalDate lastLog, List<Person> workers) {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final Map<String, String> STATES = Map.of("PLANNED", "예정", "IN_PROGRESS", "진행 중",
            "DELAYED", "지연", "COMPLETED", "완료", "CANCELLED", "취소");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    public record Person(String code, String name, String info, boolean active, boolean leader) {
        public String label() {
            return name + " · " + info + (active ? "" : " (비활성)");
        }
    }

    public String state() { return STATES.getOrDefault(status, status); }
    public boolean cancelled() { return "CANCELLED".equals(status); }
    public String period() { return DATE.format(startsAt) + " ~ " + DATE.format(endsAt); }
    public String crew() {
        return workers.isEmpty() ? "인력 미배정" : workers.stream()
                .map(w -> w.name + (w.leader ? " (팀장)" : "") + (w.active ? "" : " (비활성)"))
                .collect(Collectors.joining(", "));
    }
    public String timeOn(LocalDate day) {
        return (startsAt.toLocalDate().isBefore(day) ? "00:00" : TIME.format(startsAt)) + "–"
                + (endsAt.toLocalDate().isAfter(day) ? "24:00" : TIME.format(endsAt));
    }
}
