package com.roofandwall.interior.operations.order;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public record PurchaseOrder(long id, long version, String supplier, LocalDate expected, String status,
                            String memo, String reason, String author, String created, boolean managed,
                            boolean late, List<Item> items, List<Event> events) {
    static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm")
            .withZone(java.time.ZoneId.of("Asia/Seoul"));

    public record Material(long id, String category, String name, String unit, String brand, String code,
                           String color, String size, long price) {
        public String label() {
            return Stream.of(category, brand, name, code, color, size, unit)
                    .filter(s -> s != null && !s.isBlank()).collect(Collectors.joining(" · "));
        }
    }

    public record Source(long id, long estimateId, int revision, String category, String name, String unit,
                         String quantity, boolean confirmed) {}

    public record Item(long id, long version, Material material, BigDecimal required, BigDecimal ordered,
                       BigDecimal received, BigDecimal returned, long cost, Long sourceId, Long estimateId,
                       int revision, String sourceName) {
        // 반품은 종결한 물량이다. 추가 입고 가능한 수량에는 포함하지 않는다.
        public BigDecimal remaining() { return ordered.subtract(received).subtract(returned); }
        public String requiredLabel() { return required == null ? "미기록" : value(required); }
        public String quantityLabel() { return value(ordered); }
        public String receivedLabel() { return value(received); }
        public String returnedLabel() { return value(returned); }
        public String remainingLabel() { return value(remaining()); }
        public boolean shortfall() { return required != null && ordered.compareTo(required) < 0; }
        public String amount() { return won(OrderForm.cost(ordered, cost)); }
        public long costFor(BigDecimal net) { return OrderForm.cost(net, cost).longValueExact(); }
    }

    public record Event(Long itemId, String name, String type, String quantity, String note, String actor, String time) {}

    static String value(BigDecimal number) { return number.stripTrailingZeros().toPlainString(); }
    static String won(BigDecimal number) { return NumberFormat.getIntegerInstance(Locale.KOREA).format(number) + "원"; }

    public String state() {
        return switch (status) {
            case "ORDERED" -> "입고 대기";
            case "PARTIAL" -> "부분 입고";
            case "RECEIVED" -> hasReturns() ? "입고 종료 · 반품 포함" : "입고 완료";
            case "CANCELLED" -> hasReturns() || items.stream().anyMatch(i -> i.received.signum() > 0)
                    ? "잔량 취소" : "발주 취소";
            default -> status;
        };
    }

    public boolean open() { return "ORDERED".equals(status) || "PARTIAL".equals(status); }
    public boolean hasReturns() { return items.stream().anyMatch(i -> i.returned.signum() > 0); }
    public boolean editable() {
        return valid() && open() && items.stream().anyMatch(i -> i.remaining().signum() > 0);
    }
    public boolean returnable() {
        return valid() && ("PARTIAL".equals(status) || "RECEIVED".equals(status) || "CANCELLED".equals(status))
                && items.stream().anyMatch(i -> i.received.signum() > 0);
    }
    private boolean valid() {
        return managed && !items.isEmpty() && items.stream().allMatch(i -> i.ordered.signum() > 0
                && i.received.signum() >= 0 && i.returned.signum() >= 0 && i.remaining().signum() >= 0 && i.cost >= 0);
    }

    public String total() {
        return won(items.stream().map(i -> OrderForm.cost(i.ordered, i.cost)).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    public String receivedTotal() {
        return won(items.stream().map(i -> OrderForm.cost(i.received, i.cost)).reduce(BigDecimal.ZERO, BigDecimal::add));
    }
}
