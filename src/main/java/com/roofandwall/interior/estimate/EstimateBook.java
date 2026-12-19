package com.roofandwall.interior.estimate;

import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class EstimateBook {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm")
            .withZone(ZoneId.of("Asia/Seoul"));
    static final List<String> CHANNELS = List.of("이메일", "카카오톡", "문자", "전화", "직접 전달", "기타");
    private final JdbcClient jdbc;
    private final CustomerQueryService customers;

    public EstimateBook(JdbcClient jdbc, CustomerQueryService customers) {
        this.jdbc = jdbc;
        this.customers = customers;
    }

    static String label(String status) {
        return switch (status) {
            case "DRAFT" -> "작성 중";
            case "CONFIRMED" -> "확정";
            case "SENT" -> "발송 기록";
            case "ACCEPTED" -> "고객 수락";
            case "CHANGES_REQUESTED" -> "수정 요청";
            case "DECLINED" -> "고객 거절";
            default -> status;
        };
    }

    public record Header(long id, long version, int revision, String status, LocalDate until,
                         String scope, String excluded, String reason, long discount, BigDecimal rate,
                         long supply, long tax, long total, String updated, String confirmed) {
        public String state() { return label(status); }
        public boolean draft() { return "DRAFT".equals(status) && confirmed == null; }
        public boolean contractEligible() {
            return confirmed != null && Set.of("CONFIRMED","SENT","ACCEPTED").contains(status);
        }
        public String validity() { return until == null ? "유효일 별도 협의" : until + "까지 유효"; }
        public String percent() { return rate.movePointRight(2).stripTrailingZeros().toPlainString() + "%"; }
        public String amount() { return money(total); }
        public String beforeDiscount() { return money(Math.addExact(supply, discount)); }
    }

    public record Item(String category, String name, String unit, BigDecimal quantity, long price,
                       long amount, boolean noQuantity, boolean noPrice, String freeReason) {
        public String units() { return noQuantity ? "미입력" : quantity.stripTrailingZeros().toPlainString(); }
        public String unitPrice() { return noPrice ? "미입력" : money(price); }
        public String lineTotal() { return noQuantity || noPrice ? "미정" : money(amount); }
        public String summary() { return units() + " " + unit + " × " + (noPrice ? "단가 미정" : unitPrice() + "원"); }
    }

    public record Event(String status, String actor, String time, String channel, String note,
                        String customer, String site, String address, String issuer) {
        public String state() { return label(status); }
    }

    public record Document(Header header, List<Item> items, List<Event> events, String customer,
                           String site, String address, String issuer) {
        public boolean hasSnapshot() {
            return header.confirmed != null && events.stream().anyMatch(e ->
                    e.status.equals("CONFIRMED") && e.customer != null && e.site != null && e.address != null && e.issuer != null);
        }

        public String issue() {
            if (items.isEmpty()) return "품목을 하나 이상 추가해 주세요.";
            if (items.stream().anyMatch(i -> i.noQuantity || i.noPrice))
                return "수량과 단가를 모두 입력한 다음 확정해 주세요.";
            try {
                long subtotal = 0;
                for (var i : items) {
                    if (i.quantity.signum() <= 0 || i.price < 0 || i.category.isBlank() || i.name.isBlank()
                            || i.unit.isBlank() || (i.price == 0 && (i.freeReason == null || i.freeReason.isBlank())))
                        return "품목 정보와 무상 사유를 확인해 주세요.";
                    long line = i.quantity.multiply(BigDecimal.valueOf(i.price)).setScale(0, RoundingMode.HALF_UP).longValueExact();
                    if (line != i.amount) return "품목별 금액을 확인해 주세요.";
                    subtotal = Math.addExact(subtotal, line);
                }
                if (header.discount < 0 || header.discount > subtotal || header.rate.signum() < 0
                        || header.rate.compareTo(BigDecimal.ONE) > 0 || header.supply != subtotal - header.discount
                        || header.tax != header.rate.multiply(BigDecimal.valueOf(header.supply))
                                .setScale(0, RoundingMode.HALF_UP).longValueExact()
                        || Math.addExact(header.supply, header.tax) != header.total)
                    return "할인액과 세액, 합계를 확인해 주세요.";
            } catch (ArithmeticException ex) {
                return "금액이 처리 범위를 초과했습니다.";
            }
            return null;
        }
    }

    public record Difference(Item before, Item after) {
        public Item item() { return after == null ? before : after; }
        public String change() { return before == null ? "추가" : after == null ? "제외" : "변경"; }
    }

    private record Key(String category, String name, String unit) {}

    static List<Difference> differences(Document previous, Document current) {
        var unmatched = new ArrayList<>(previous.items);
        var added = new ArrayList<Item>();
        for (var item : current.items) if (!unmatched.remove(item)) added.add(item);
        var changes = new ArrayList<Difference>();
        for (var item : added) {
            var key = new Key(item.category, item.name, item.unit);
            var before = unmatched.stream().filter(i -> new Key(i.category, i.name, i.unit).equals(key))
                    .findFirst().orElse(null);
            if (before != null) unmatched.remove(before);
            changes.add(new Difference(before, item));
        }
        for (var item : unmatched) changes.add(new Difference(item, null));
        return changes;
    }

    static String money(long value) { return String.format(Locale.KOREA, "%,d", value); }

    private static Header read(ResultSet rs, int index) throws SQLException {
        var confirmed = rs.getObject("confirmed_at", OffsetDateTime.class);
        return new Header(rs.getLong("id"), rs.getLong("version"), rs.getInt("revision"), rs.getString("status"),
                rs.getObject("valid_until", LocalDate.class), rs.getString("scope_of_work"), rs.getString("excluded_work"),
                rs.getString("revision_reason"), rs.getLong("discount"), rs.getBigDecimal("tax_rate"),
                rs.getLong("supply_amount"), rs.getLong("tax_amount"), rs.getLong("total_amount"),
                TIME.format(rs.getObject("updated_at", OffsetDateTime.class)), confirmed == null ? null : TIME.format(confirmed));
    }

    private static final String SELECT_HEADER = """
            SELECT e.* FROM interior_cms.estimates e
            JOIN interior_cms.construction_projects p ON p.company_id=e.company_id AND p.id=e.project_id
            JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id
            WHERE e.company_id=:company AND e.project_id=:project AND NOT e.archived AND NOT c.archived
            """;

    public List<Header> list(long company, long project) {
        return jdbc.sql(SELECT_HEADER + " ORDER BY e.revision DESC").param("company",company)
                .param("project",project).query(EstimateBook::read).list();
    }

    public Document document(long company, CustomerItem project, long id) {
        var header = jdbc.sql(SELECT_HEADER + " AND e.id=:id").param("company",company)
                .param("project",project.getId()).param("id",id).query(EstimateBook::read).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var items = jdbc.sql("""
                SELECT * FROM interior_cms.estimate_items
                WHERE company_id=:company AND estimate_id=:id ORDER BY id
                """).param("company",company).param("id",id).query((rs,n) ->
                new Item(rs.getString("category"),rs.getString("name"),rs.getString("unit"),
                        rs.getBigDecimal("quantity"),rs.getLong("unit_price"),rs.getLong("amount"),
                        rs.getBoolean("quantity_missing"),rs.getBoolean("unit_price_missing"),
                        rs.getString("free_item_reason"))).list();
        var events = jdbc.sql("""
                SELECT e.*, s.display_name FROM interior_cms.estimate_events e
                JOIN interior_cms.staff_accounts s ON s.company_id=e.company_id AND s.id=e.actor_id
                WHERE e.company_id=:company AND e.estimate_id=:id ORDER BY e.id DESC
                """).param("company",company).param("id",id).query((rs,n) ->
                new Event(rs.getString("event_type"),rs.getString("display_name"),
                        TIME.format(rs.getObject("created_at",OffsetDateTime.class)),rs.getString("channel"),
                        rs.getString("note"),rs.getString("customer_name"),rs.getString("site_name"),
                        rs.getString("site_address"),rs.getString("issuer"))).list();
        var confirmed = events.stream().filter(e -> e.status.equals("CONFIRMED")).findFirst().orElse(null);
        return new Document(header, items, events, confirmed == null ? project.getCustomerName() : confirmed.customer,
                confirmed == null ? project.getProjectName() : confirmed.site,
                confirmed == null ? project.getSiteAddress() : confirmed.address,
                confirmed == null ? "지붕과벽" : confirmed.issuer);
    }

    @Transactional
    public void record(long company, long staff, long projectId, long id, long version,
                       String action, String channel, String note, String issuer) {
        var project = customers.requireProject(company,projectId);
        // 현장과 고객을 먼저 잠그고, 확정에 사용하는 고객 정보도 다시 조회한다.
        jdbc.sql("""
                SELECT id FROM interior_cms.customers WHERE company_id=:company AND id=:customer
                AND NOT archived FOR UPDATE
                """).param("company",company).param("customer",project.getCustomerId()).query(Long.class)
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        jdbc.sql("""
                SELECT id FROM interior_cms.construction_projects WHERE company_id=:company AND id=:id FOR UPDATE
                """).param("company",company).param("id",projectId).query(Long.class).single();
        project = customers.requireProject(company,projectId);
        var doc = document(company,project,id);
        boolean confirming = action.equals("CONFIRMED");
        boolean allowed = switch (doc.header.status) {
            case "DRAFT" -> confirming && doc.header.draft();
            case "CONFIRMED" -> doc.hasSnapshot() && action.equals("SENT");
            case "SENT" -> doc.hasSnapshot() && Set.of("ACCEPTED","CHANGES_REQUESTED","DECLINED").contains(action);
            default -> false;
        };
        if (doc.header.version != version || !allowed) throw new IllegalArgumentException("처리 상태가 변경되었습니다. 현재 견적을 확인해 주세요.");
        if (confirming && doc.issue() != null) throw new IllegalArgumentException(doc.issue());
        if (confirming && (issuer.isBlank() || issuer.length() > 200))
            throw new IllegalArgumentException("발행 업체와 연락처를 200자 이내로 입력해 주세요.");
        if (!confirming && !CHANNELS.contains(channel)) throw new IllegalArgumentException("연락 수단을 선택해 주세요.");
        if (note.length() > 1000 || (action.equals("CHANGES_REQUESTED") && note.isBlank()))
            throw new IllegalArgumentException("수정 요청 내용은 필수이며 메모는 1,000자까지 입력할 수 있습니다.");
        String confirmDate = confirming ? ", confirmed_at=CURRENT_TIMESTAMP" : "";
        int changed = jdbc.sql("""
                UPDATE interior_cms.estimates SET status=:status, updated_at=CURRENT_TIMESTAMP, version=version+1
                """ + confirmDate + """
                 WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version AND NOT archived
                """).param("company",company).param("id",id).param("project",projectId).param("version",version)
                .param("status",action).update();
        if (changed != 1) throw new IllegalArgumentException("견적이 변경되었습니다. 새로고침한 뒤 확인해 주세요.");
        jdbc.sql("""
                INSERT INTO interior_cms.estimate_events
                (company_id,estimate_id,actor_id,event_type,channel,note,customer_name,site_name,site_address,issuer)
                VALUES (:company,:id,:staff,:action,:channel,:note,:customer,:site,:address,:issuer)
                """).param("company",company).param("id",id).param("staff",staff).param("action",action)
                .param("channel",confirming ? null : channel).param("note",note.isBlank() ? null : note)
                .param("customer",confirming ? doc.customer : null).param("site",confirming ? doc.site : null)
                .param("address",confirming ? doc.address : null).param("issuer",confirming ? issuer : null).update();
    }
}
