package com.roofandwall.interior.measurement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** 길이는 m, 면적은 ㎡. 천장의 실측값은 시공 포함 여부와 분리한다. */
public record Measurement(long id, String roomKey, String roomName, int revision,
                          BigDecimal widthM, BigDecimal depthM, BigDecimal perimeter, BigDecimal height,
                          BigDecimal openingArea, BigDecimal ceilingArea, boolean includeCeiling,
                          String surfaceCondition, String surveyor, OffsetDateTime measuredAt) {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm")
            .withZone(ZoneId.of("Asia/Seoul"));

    public boolean rectangular() { return widthM != null && depthM != null; }
    public String whenLabel() { return DATE.format(measuredAt); }
    public BigDecimal wallArea() {
        return perimeter.multiply(height).subtract(openingArea).setScale(2, RoundingMode.HALF_UP);
    }
    public BigDecimal includedCeilingArea() { return includeCeiling ? ceilingArea : BigDecimal.ZERO.setScale(2); }
    public BigDecimal totalArea() { return wallArea().add(includedCeilingArea()); }
}
