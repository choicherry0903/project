package com.roofandwall.interior.care.completion;

import org.springframework.format.annotation.DateTimeFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;

public record CompletionForm(Long inspectionId, Long version, String requestKey,
                             Boolean scopeChecked, Boolean finishChecked, Boolean cleanupChecked,
                             Boolean utilitiesChecked, String note, String decision, String feedback,
                             Long customerVersion, Long projectVersion, Boolean confirmed,
                             @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime completedAt,
                             String issuer, String confirmationMethod, String handoverNote,
                             Long warrantyId, String processName,
                             @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate startsOn,
                             @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate endsOn, String terms) {
    boolean checked() {
        return Boolean.TRUE.equals(scopeChecked) && Boolean.TRUE.equals(finishChecked)
                && Boolean.TRUE.equals(cleanupChecked) && Boolean.TRUE.equals(utilitiesChecked);
    }
}
