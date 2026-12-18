package com.roofandwall.interior.operations.order;

import org.springframework.format.annotation.DateTimeFormat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class OrderForm {
    static final int LIMIT = 100;
    private String requestKey;
    private String supplierName;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate expectedDate;
    private String memo;
    private List<Item> items = new ArrayList<>();

    public static class Material {
        private String category;
        private String name;
        private String unit;
        private String brand;
        private String productCode;
        private String color;
        private String materialSize;
        private String sellingPrice = "0";
        private String requestKey;

        void validate() {
            text(category, "분류", 50, true);
            text(name, "자재명", 200, true);
            text(unit, "단위", 20, true);
            text(brand, "브랜드", 100, false);
            text(productCode, "제품 코드", 100, false);
            text(color, "색상", 100, false);
            text(materialSize, "규격", 100, false);
        }

        public String getCategory() { return category; }
        public void setCategory(String value) { category = value; }
        public String getName() { return name; }
        public void setName(String value) { name = value; }
        public String getUnit() { return unit; }
        public void setUnit(String value) { unit = value; }
        public String getBrand() { return brand; }
        public void setBrand(String value) { brand = value; }
        public String getProductCode() { return productCode; }
        public void setProductCode(String value) { productCode = value; }
        public String getColor() { return color; }
        public void setColor(String value) { color = value; }
        public String getMaterialSize() { return materialSize; }
        public void setMaterialSize(String value) { materialSize = value; }
        public String getSellingPrice() { return sellingPrice; }
        public void setSellingPrice(String value) { sellingPrice = value; }
        public String getRequestKey() { return requestKey; }
        public void setRequestKey(String value) { requestKey = value; }
    }

    public static class Item extends Material {
        private Long materialId;
        private Long estimateItemId;
        private String requiredQuantity;
        private String quantity;
        private String unitCost;

        public Long getMaterialId() { return materialId; }
        public void setMaterialId(Long value) { materialId = value; }
        public Long getEstimateItemId() { return estimateItemId; }
        public void setEstimateItemId(Long value) { estimateItemId = value; }
        public String getRequiredQuantity() { return requiredQuantity; }
        public void setRequiredQuantity(String value) { requiredQuantity = value; }
        public String getQuantity() { return quantity; }
        public void setQuantity(String value) { quantity = value; }
        public String getUnitCost() { return unitCost; }
        public void setUnitCost(String value) { unitCost = value; }
    }

    static boolean validKey(String key) {
        return key != null && key.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    static void text(String value, String label, int limit, boolean required) {
        if (required && (value == null || value.isBlank())) throw new IllegalArgumentException(label + " 입력이 필요합니다.");
        if (value != null && value.length() > limit)
            throw new IllegalArgumentException(label + " 항목은 " + limit + "자까지 입력할 수 있습니다.");
    }

    static long money(String value, String label) {
        if (value != null && value.matches("[0-9]{1,19}|[0-9]{1,3}(?:,[0-9]{3}){1,6}")) {
            try {
                return Long.parseLong(value.replace(",", ""));
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException(label + " 금액이 저장 범위를 초과합니다.");
            }
        }
        throw new IllegalArgumentException(label + " 항목에 0원 이상의 정수를 입력해 주세요.");
    }

    static BigDecimal units(String value, String label) {
        if (value != null && value.matches("[0-9]{1,10}(?:[.][0-9]{1,2})?")) {
            var number = new BigDecimal(value);
            if (number.signum() > 0) return number;
        }
        throw new IllegalArgumentException(label + " 항목에 0보다 큰 수를 소수점 둘째 자리까지 입력해 주세요.");
    }

    static BigDecimal cost(BigDecimal quantity, long price) {
        return quantity.multiply(BigDecimal.valueOf(price)).setScale(0, RoundingMode.HALF_UP);
    }

    record Line(Item item, BigDecimal required, BigDecimal ordered, long cost) {}

    List<Line> validate() {
        if (!validKey(requestKey)) throw new IllegalArgumentException("발주 화면을 다시 열어 주세요.");
        text(supplierName, "공급처", 200, true);
        text(memo, "메모", 1000, false);
        if (expectedDate == null || expectedDate.getYear() < 1 || expectedDate.getYear() > 9999)
            throw new IllegalArgumentException("입고 예정일을 확인해 주세요.");
        if (items.isEmpty() || items.size() > LIMIT)
            throw new IllegalArgumentException("발주 품목을 1~" + LIMIT + "개 입력해 주세요.");
        BigDecimal total = BigDecimal.ZERO;
        var lines = new ArrayList<Line>();
        for (int i = 0; i < items.size(); i++) {
            String label = (i + 1) + "번 품목의 ";
            var row = items.get(i);
            if (row == null) throw new IllegalArgumentException(label + "자재를 확인해 주세요.");
            if (row.materialId == null) row.validate();
            var required = units(row.requiredQuantity, label + "필요 수량");
            var ordered = units(row.quantity, label + "발주 수량");
            long price = money(row.unitCost, label + "구매 단가");
            total = total.add(cost(ordered, price));
            if (total.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0)
                throw new IllegalArgumentException("발주 금액이 저장 범위를 초과했습니다. 수량과 단가를 확인해 주세요.");
            lines.add(new Line(row, required, ordered, price));
        }
        return lines;
    }

    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String value) { requestKey = value; }
    public String getSupplierName() { return supplierName; }
    public void setSupplierName(String value) { supplierName = value; }
    public LocalDate getExpectedDate() { return expectedDate; }
    public void setExpectedDate(LocalDate value) { expectedDate = value; }
    public String getMemo() { return memo; }
    public void setMemo(String value) { memo = value; }
    public List<Item> getItems() { return items; }
    public void setItems(List<Item> value) { items = value; }

    static OrderForm blank() {
        var form = new OrderForm();
        form.requestKey = UUID.randomUUID().toString();
        form.items.add(new Item());
        return form;
    }
}
