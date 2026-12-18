package com.roofandwall.interior.history;

import com.roofandwall.interior.customer.dto.CustomerItem;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

public class HistoryForm extends CustomerItem {
    @DateTimeFormat(pattern = "uuuu-MM-dd'T'HH:mm")
    private LocalDateTime consultedAt;
    private String channel;
    private Integer revision;
    private String target;
    private String reason;

    public LocalDateTime getConsultedAt() { return consultedAt; }
    public void setConsultedAt(LocalDateTime value) { consultedAt = value; }
    public String getChannel() { return channel; }
    public void setChannel(String value) { channel = value; }
    public Integer getRevision() { return revision; }
    public void setRevision(Integer value) { revision = value; }
    public String getTarget() { return target; }
    public void setTarget(String value) { target = value; }
    public String getReason() { return reason; }
    public void setReason(String value) { reason = value; }
}
