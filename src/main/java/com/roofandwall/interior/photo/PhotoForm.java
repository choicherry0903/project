package com.roofandwall.interior.photo;

import org.springframework.validation.Errors;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public class PhotoForm {
    static final Map<String, String> PHASES;
    static {
        var labels = new LinkedHashMap<String, String>();
        labels.put("BEFORE", "시공 전");
        labels.put("DURING", "시공 중");
        labels.put("AFTER", "시공 후");
        PHASES = Collections.unmodifiableMap(labels);
    }

    private String roomName;
    private String phase;
    private String notes;
    private String requestKey;
    private Long version;

    public String getRoomName() { return roomName; }
    public void setRoomName(String roomName) { this.roomName = roomName; }
    public String getPhase() { return phase; }
    public void setPhase(String phase) { this.phase = phase; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    void validate(Errors errors, boolean editing) {
        if (roomName == null || roomName.isBlank() || roomName.length() > 100)
            errors.rejectValue("roomName", "invalid", "공간명을 100자 이내로 입력해 주세요.");
        if (!PHASES.containsKey(phase))
            errors.rejectValue("phase", "invalid", "시공 전, 시공 중, 시공 후 중 하나를 선택해 주세요.");
        if (notes != null && notes.length() > 1000)
            errors.rejectValue("notes", "length", "특이사항은 1,000자 이내로 입력해 주세요.");
        if (editing) {
            if (version == null || version < 0) errors.reject("version", "사진을 다시 열어 변경 내용을 확인해 주세요.");
        } else {
            try {
                if (requestKey == null || !UUID.fromString(requestKey).toString().equals(requestKey))
                    throw new IllegalArgumentException();
            } catch (IllegalArgumentException invalid) {
                requestKey = UUID.randomUUID().toString();
                errors.reject("key", "등록 요청을 갱신했습니다. 사진을 다시 선택해 주세요.");
            }
        }
    }
}
