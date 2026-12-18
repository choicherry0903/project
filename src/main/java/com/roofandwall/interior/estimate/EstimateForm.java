package com.roofandwall.interior.estimate;

import org.springframework.format.annotation.DateTimeFormat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** 금액은 입력 문자열을 검증한 뒤 계산한다. 클라이언트가 산출한 합계는 받지 않는다. */
public class EstimateForm {
    public static final int MAX_ITEMS = 100;
    private String requestKey;
    private Long version;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate validUntil;
    private String scopeOfWork;
    private String excludedWork;
    private String revisionReason;
    private String discount = "0";
    private String taxPercent = "10";
    private List<Item> items = new ArrayList<>();
    private List<Long> removedIds = new ArrayList<>();

    public static class Item {
        private Long id;
        private String category;
        private String name;
        private String unit;
        private String quantity;
        private String unitPrice;
        private String freeItemReason;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getCategory() { return category; }
        public void setCategory(String value) { category = value; }
        public String getName() { return name; }
        public void setName(String value) { name = value; }
        public String getUnit() { return unit; }
        public void setUnit(String value) { unit = value; }
        public String getQuantity() { return quantity; }
        public void setQuantity(String value) { quantity = value; }
        public String getUnitPrice() { return unitPrice; }
        public void setUnitPrice(String value) { unitPrice = value; }
        public String getFreeItemReason() { return freeItemReason; }
        public void setFreeItemReason(String value) { freeItemReason = value; }

        private boolean matches(Item saved) {
            return id == null && Objects.equals(category, saved.category) && Objects.equals(name, saved.name)
                    && Objects.equals(unit, saved.unit) && Objects.equals(freeItemReason, saved.freeItemReason)
                    && sameNumber(quantity, saved.quantity) && sameNumber(unitPrice, saved.unitPrice);
        }
    }

    record Line(Item item, BigDecimal quantity, long price, long amount) {}
    record Calculation(List<Line> lines, long discount, BigDecimal rate, long supply, long tax, long total) {}

    private static boolean sameNumber(String value, String saved) {
        if (value == null || saved == null) return Objects.equals(value, saved);
        return new BigDecimal(value).compareTo(new BigDecimal(saved)) == 0;
    }

    // 저장 시 부여된 ID와 차수는 제외하고, 항목 순서와 미정·무상 여부까지 대조한다.
    boolean sameContents(EstimateForm saved, boolean copy) {
        if (!removedIds.isEmpty() || items.size() != saved.items.size()
                || !Objects.equals(validUntil, saved.validUntil) || !Objects.equals(scopeOfWork, saved.scopeOfWork)
                || !Objects.equals(excludedWork, saved.excludedWork) || !Objects.equals(revisionReason, saved.revisionReason))
            return false;
        try {
            calculate(copy);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).matches(saved.items.get(i))) return false;
        }
        return sameNumber(discount, saved.discount) && sameNumber(taxPercent, saved.taxPercent);
    }

    Calculation calculate(boolean needsReason) {
        text(scopeOfWork, 2000, false, "공사 범위");
        text(excludedWork, 2000, false, "제외 사항");
        text(revisionReason, 1000, needsReason, "변경 사유");
        if (items.isEmpty() || items.size() > MAX_ITEMS)
            throw new IllegalArgumentException("견적 항목을 1~" + MAX_ITEMS + "개 입력해 주세요.");
        if (taxPercent == null || !taxPercent.matches("[0-9]{1,3}(\\.[0-9]{1,2})?")
                || new BigDecimal(taxPercent).compareTo(BigDecimal.valueOf(100)) > 0)
            throw new IllegalArgumentException("세율은 0~100% 사이로 소수점 둘째 자리까지 입력해 주세요.");
        var rate = new BigDecimal(taxPercent).movePointLeft(2);
        long deduction = won(discount, "할인액");
        var lines = new ArrayList<Line>();
        long subtotal = 0;
        try {
            for (int i = 0; i < items.size(); i++) {
                var item = items.get(i);
                String prefix = (i + 1) + "번 항목의 ";
                if (item == null) throw new IllegalArgumentException("견적 항목의 순서를 확인해 주세요.");
                text(item.category, 30, true, prefix + "공정");
                text(item.name, 200, true, prefix + "품명");
                text(item.unit, 20, true, prefix + "단위");
                BigDecimal quantity = BigDecimal.ZERO;
                if (item.quantity != null) {
                    if (!item.quantity.matches("[0-9]{1,10}(\\.[0-9]{1,2})?")
                            || new BigDecimal(item.quantity).signum() <= 0)
                        throw new IllegalArgumentException(prefix + "수량은 0보다 크게, 정수 10자리와 소수 2자리 이내로 입력해 주세요.");
                    quantity = new BigDecimal(item.quantity);
                }
                long price = item.unitPrice == null ? 0 : won(item.unitPrice, prefix + "단가");
                text(item.freeItemReason, 500, item.unitPrice != null && price == 0, prefix + "무상 사유");
                long amount = quantity.multiply(BigDecimal.valueOf(price)).setScale(0, RoundingMode.HALF_UP).longValueExact();
                subtotal = Math.addExact(subtotal, amount);
                lines.add(new Line(item, quantity, price, amount));
            }
            if (deduction > subtotal) throw new IllegalArgumentException("할인액은 항목 합계를 초과할 수 없습니다.");
            long supply = subtotal - deduction;
            long tax = BigDecimal.valueOf(supply).multiply(rate).setScale(0, RoundingMode.HALF_UP).longValueExact();
            return new Calculation(lines, deduction, rate, supply, tax, Math.addExact(supply, tax));
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("견적 금액이 저장 가능한 범위를 초과합니다. 수량과 단가를 확인해 주세요.");
        }
    }

    private static long won(String value, String label) {
        if (value == null || !value.matches("[0-9]{1,19}") || new BigDecimal(value).compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0)
            throw new IllegalArgumentException(label + "에 0원 이상의 정수를 입력해 주세요.");
        return Long.parseLong(value);
    }

    private static void text(String value, int limit, boolean required, String label) {
        if (required && (value == null || value.isBlank())) throw new IllegalArgumentException(label + " 입력이 필요합니다.");
        if (value != null && value.length() > limit)
            throw new IllegalArgumentException(label + " 항목은 " + limit + "자까지 입력할 수 있습니다.");
    }

    public void renewKey() { requestKey = UUID.randomUUID().toString(); }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String value) { requestKey = value; }
    public Long getVersion() { return version; }
    public void setVersion(Long value) { version = value; }
    public LocalDate getValidUntil() { return validUntil; }
    public void setValidUntil(LocalDate value) { validUntil = value; }
    public String getScopeOfWork() { return scopeOfWork; }
    public void setScopeOfWork(String value) { scopeOfWork = value; }
    public String getExcludedWork() { return excludedWork; }
    public void setExcludedWork(String value) { excludedWork = value; }
    public String getRevisionReason() { return revisionReason; }
    public void setRevisionReason(String value) { revisionReason = value; }
    public String getDiscount() { return discount; }
    public void setDiscount(String value) { discount = value; }
    public String getTaxPercent() { return taxPercent; }
    public void setTaxPercent(String value) { taxPercent = value; }
    public List<Item> getItems() { return items; }
    public void setItems(List<Item> values) { items = values; }
    public List<Long> getRemovedIds() { return removedIds; }
    public void setRemovedIds(List<Long> values) { removedIds = values; }
}
