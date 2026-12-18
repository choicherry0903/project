package com.roofandwall.interior.measurement;

import org.springframework.validation.Errors;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

public class MeasurementForm {
    private static final BigDecimal LIMIT = new BigDecimal("9999999999.99");
    private String requestKey;
    private Integer revision;
    private String roomName;
    private String mode = "rectangle";
    private String widthM;
    private String depthM;
    private String perimeter;
    private String height;
    private String openingArea;
    private String ceilingArea;
    private boolean includeCeiling;
    private String surfaceCondition;

    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public Integer getRevision() { return revision; }
    public void setRevision(Integer revision) { this.revision = revision; }
    public String getRoomName() { return roomName; }
    public void setRoomName(String roomName) { this.roomName = roomName; }
    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public String getWidthM() { return widthM; }
    public void setWidthM(String widthM) { this.widthM = widthM; }
    public String getDepthM() { return depthM; }
    public void setDepthM(String depthM) { this.depthM = depthM; }
    public String getPerimeter() { return perimeter; }
    public void setPerimeter(String perimeter) { this.perimeter = perimeter; }
    public String getHeight() { return height; }
    public void setHeight(String height) { this.height = height; }
    public String getOpeningArea() { return openingArea; }
    public void setOpeningArea(String openingArea) { this.openingArea = openingArea; }
    public String getCeilingArea() { return ceilingArea; }
    public void setCeilingArea(String ceilingArea) { this.ceilingArea = ceilingArea; }
    public boolean isIncludeCeiling() { return includeCeiling; }
    public void setIncludeCeiling(boolean includeCeiling) { this.includeCeiling = includeCeiling; }
    public String getSurfaceCondition() { return surfaceCondition; }
    public void setSurfaceCondition(String surfaceCondition) { this.surfaceCondition = surfaceCondition; }

    static MeasurementForm from(Measurement current) {
        var draft = new MeasurementForm();
        if (current == null) {
            draft.requestKey = UUID.randomUUID().toString();
            return draft;
        }
        draft.revision = current.revision();
        draft.roomName = current.roomName();
        draft.mode = current.rectangular() ? "rectangle" : "direct";
        if (current.rectangular()) {
            draft.widthM = current.widthM().toPlainString();
            draft.depthM = current.depthM().toPlainString();
        }
        draft.perimeter = current.perimeter().toPlainString();
        draft.height = current.height().toPlainString();
        draft.openingArea = current.openingArea().toPlainString();
        draft.ceilingArea = current.ceilingArea().toPlainString();
        draft.includeCeiling = current.includeCeiling();
        draft.surfaceCondition = current.surfaceCondition();
        return draft;
    }

    record Dimensions(BigDecimal width, BigDecimal depth, BigDecimal perimeter,
                      BigDecimal height, BigDecimal opening, BigDecimal ceiling) {}

    Dimensions validate(boolean editing, Errors errors) {
        if (!editing) {
            try {
                if (!UUID.fromString(requestKey).toString().equals(requestKey)) throw new IllegalArgumentException();
            } catch (IllegalArgumentException | NullPointerException ex) {
                requestKey = UUID.randomUUID().toString();
                errors.reject("key", "등록 요청을 갱신했습니다. 입력값을 확인한 뒤 다시 저장해 주세요.");
            }
        }
        if (roomName == null || roomName.isBlank() || roomName.length() > 100)
            errors.reject("room", "공간명을 1~100자로 입력해 주세요.");
        if (surfaceCondition != null && surfaceCondition.length() > 1000)
            errors.reject("notes", "특이사항은 1,000자 이내로 입력해 주세요.");
        BigDecimal width = null, depth = null, length, ceiling;
        if ("rectangle".equals(mode)) {
            width = number(widthM, "가로", true, errors);
            depth = number(depthM, "세로", true, errors);
            length = width.add(depth).multiply(BigDecimal.TWO);
            ceiling = width.multiply(depth).setScale(2, RoundingMode.HALF_UP);
        } else {
            if (!"direct".equals(mode)) errors.reject("mode", "실측 방식을 선택해 주세요.");
            length = number(perimeter, "둘레", true, errors);
            ceiling = number(ceilingArea, "천장 면적", includeCeiling, errors);
        }
        var h = number(height, "높이", true, errors);
        var opening = number(openingArea, "개구부 면적", false, errors);
        if (!errors.hasErrors()) {
            var wall = length.multiply(h).subtract(opening);
            if (wall.signum() < 0) errors.reject("opening", "개구부 면적이 전체 벽면보다 큽니다.");
            var total = wall.setScale(2, RoundingMode.HALF_UP).add(includeCeiling ? ceiling : BigDecimal.ZERO);
            if (length.max(ceiling).max(total).compareTo(LIMIT) > 0)
                errors.reject("range", "계산 결과가 저장 범위를 초과합니다. 단위가 m와 ㎡인지 확인해 주세요.");
        }
        return new Dimensions(width, depth, length, h, opening, ceiling);
    }

    private static BigDecimal number(String value, String label, boolean positive, Errors errors) {
        if (!positive && value == null) return BigDecimal.ZERO;
        if (value != null && value.matches("(?:[0-9]{1,10}(?:[.][0-9]{1,2})?|[.][0-9]{1,2})")) {
            var number = new BigDecimal(value);
            if (!positive || number.signum() > 0) return number;
        }
        errors.reject("number", label + " 값은 " + (positive ? "0보다 큰" : "0 이상의") + " 수로 소수 둘째 자리까지 입력해 주세요.");
        return BigDecimal.ZERO;
    }
}
