package com.roofandwall.interior.billing;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;

@Service
@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
public class BillingLedger {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final JdbcClient jdbc;

    public BillingLedger(JdbcClient jdbc) { this.jdbc = jdbc; }

    public static String money(long value) { return String.format(Locale.KOREA, "%,d", value); }

    public record Contract(long id, long version, long projectId, long estimateId, int revision,
                           long quoted, long original, LocalDateTime consentedAt, String method,
                           String scope, String excluded, String terms, LocalDate startDate, LocalDate endDate,
                           String customer, String phone, String site, String address, String issuer, String author) {}

    public record Change(long id, long estimateId, int revision, long delta, String reason,
                         LocalDateTime consentedAt, String method, String author, long before, long after) {}

    public record Plan(long id, long version, String name, LocalDate dueDate, long amount, long paid) {
        public long remaining() { return Math.subtractExact(amount,paid); }
    }

    public record Entry(long id, long planId, Long originalId, String type, LocalDate date,
                        long amount, String method, String reason, String author) {
        public long signed() {
            return switch (type) {
                case "RECEIPT" -> amount;
                case "REFUND","CANCEL" -> Math.negateExact(amount);
                default -> 0;
            };
        }
    }

    public record Account(Contract contract, List<Change> changes, List<Plan> plans, List<Entry> entries) {
        public long total() { return changes.isEmpty() ? contract.original : changes.getLast().after; }
        public long paid() { return plans.stream().mapToLong(Plan::paid).reduce(0L, Math::addExact); }
        public long remaining() { return Math.subtractExact(total(), paid()); }
        public long planned() { return plans.stream().mapToLong(Plan::amount).reduce(0L, Math::addExact); }
        public long delta() { return Math.subtractExact(total(), contract.original); }
        public int percent() {
            if (total() <= 0) return 0;
            if (remaining() == 0) return 100;
            return Math.min(99, BigDecimal.valueOf(paid()).movePointRight(2)
                    .divide(BigDecimal.valueOf(total()),0,RoundingMode.HALF_UP).intValueExact());
        }
        public boolean managed() {
            return contract.startDate != null && contract.endDate != null && contract.quoted >= 0
                    && filled(contract.customer) && filled(contract.phone) && filled(contract.site)
                    && filled(contract.address) && filled(contract.issuer);
        }
        private static boolean filled(String value) { return value != null && !value.isBlank(); }

        // 예전 거래의 부호나 종류를 추측해 새 입금 또는 환불을 허용하지 않는다.
        public boolean reliable() {
            if (contract.revision <= 0 || total() <= 0 || (!plans.isEmpty() && planned()!=total())
                    || changes.stream().anyMatch(c -> c.revision<=0 || c.after<=0)) return false;
            var ids = new HashSet<Long>();
            for (var p : plans) {
                if (p.amount < 0 || p.paid < 0 || p.paid > p.amount) return false;
                ids.add(p.id);
            }
            var payments = new HashMap<Long,Entry>();
            var reversed = new HashMap<Long,Long>();
            for (var e : entries.reversed()) {
                if (!ids.contains(e.planId) || e.amount <= 0) return false;
                if ("RECEIPT".equals(e.type)) {
                    if (e.originalId != null) return false;
                    payments.put(e.id,e);
                } else {
                    var original = payments.get(e.originalId);
                    if (original == null || original.planId != e.planId || e.date.isBefore(original.date)) return false;
                    if ("CANCEL".equals(e.type)) {
                        if (e.amount != original.amount) return false;
                    } else if (!"REFUND".equals(e.type)) return false;
                    if (reversed.merge(e.originalId,e.amount,Math::addExact)>original.amount) return false;
                }
            }
            return true;
        }
    }

    public boolean exists(long company, long project) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM interior_cms.construction_contracts k
                JOIN interior_cms.construction_projects p ON p.company_id=k.company_id AND p.id=k.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id
                WHERE k.company_id=:company AND k.project_id=:project AND NOT c.archived
                """).param("company",company).param("project",project).query(Integer.class).single()>0;
    }

    public Optional<Account> find(long company, long project) {
        var header = jdbc.sql("""
                SELECT c.*, e.revision AS estimate_revision, a.display_name AS author
                FROM interior_cms.construction_contracts c
                JOIN interior_cms.construction_projects p ON p.company_id=c.company_id AND p.id=c.project_id
                JOIN interior_cms.customers u ON u.company_id=p.company_id AND u.id=p.customer_id AND NOT u.archived
                LEFT JOIN interior_cms.estimates e ON e.company_id=c.company_id AND e.project_id=c.project_id AND e.id=c.estimate_id
                LEFT JOIN interior_cms.staff_accounts a ON a.company_id=c.company_id AND a.id=c.created_by
                WHERE c.company_id=:company AND c.project_id=:project
                """).param("company",company).param("project",project).query((r,n) ->
                new Contract(r.getLong("id"),r.getLong("version"),project,r.getLong("estimate_id"),
                        r.getInt("estimate_revision"), r.getObject("quoted_amount")==null ? -1 : r.getLong("quoted_amount"),
                        r.getLong("total_amount"), koreanTime(r),r.getString("consent_method"),
                        r.getString("scope_snapshot"),r.getString("excluded_work"),r.getString("special_terms"),
                        r.getObject("start_date",LocalDate.class),r.getObject("end_date",LocalDate.class),
                        r.getString("customer_name"),r.getString("customer_phone"),r.getString("site_name"),
                        r.getString("site_address"),r.getString("issuer"),r.getString("author"))).optional();
        return header.map(contract -> account(company,contract));
    }

    private static LocalDateTime koreanTime(ResultSet rs) throws SQLException {
        return rs.getObject("consented_at",OffsetDateTime.class).atZoneSameInstant(SEOUL).toLocalDateTime();
    }

    private Account account(long company, Contract contract) {
        var changes = new ArrayList<Change>();
        jdbc.sql("""
                SELECT d.*, e.revision AS estimate_revision, a.display_name AS author
                FROM interior_cms.contract_changes d
                LEFT JOIN interior_cms.estimates e ON e.company_id=d.company_id AND e.id=d.estimate_id AND e.project_id=:project
                LEFT JOIN interior_cms.staff_accounts a ON a.company_id=d.company_id AND a.id=d.created_by
                WHERE d.company_id=:company AND d.contract_id=:contract ORDER BY d.id
                """).param("company",company).param("project",contract.projectId).param("contract",contract.id)
                .query(r -> {
                    long before = changes.isEmpty() ? contract.original : changes.getLast().after;
                    long delta = r.getLong("delta_amount");
                    changes.add(new Change(r.getLong("id"),r.getLong("estimate_id"),r.getInt("estimate_revision"),
                            delta,r.getString("reason"),koreanTime(r),r.getString("consent_method"),
                            r.getString("author"),before,Math.addExact(before,delta)));
                });
        var entries = jdbc.sql("""
                SELECT t.*, s.display_name AS author
                FROM interior_cms.payment_transactions t
                LEFT JOIN interior_cms.staff_accounts s ON s.company_id=t.company_id AND s.id=t.created_by
                WHERE t.company_id=:company AND t.contract_id=:contract ORDER BY t.id DESC
                """).param("company",company).param("contract",contract.id)
                .query((r,n) -> new Entry(r.getLong("id"),r.getLong("plan_id"),
                        r.getObject("original_transaction_id",Long.class),r.getString("type"),
                        r.getObject("transaction_date",LocalDate.class),r.getLong("amount"),
                        r.getString("method"),r.getString("reason"),r.getString("author"))).list();
        var paid = new HashMap<Long,Long>();
        for (var e : entries.reversed()) paid.merge(e.planId, e.signed(), Math::addExact);
        var plans = jdbc.sql("""
                SELECT id, version, name, due_date, amount FROM interior_cms.payment_plans
                WHERE company_id=:company AND contract_id=:contract ORDER BY due_date,id
                """).param("company",company).param("contract",contract.id)
                .query((r,n) -> new Plan(r.getLong("id"),r.getLong("version"),r.getString("name"),
                        r.getObject("due_date",LocalDate.class),r.getLong("amount"),
                        paid.getOrDefault(r.getLong("id"),0L))).list();
        return new Account(contract,List.copyOf(changes),plans,entries);
    }

    public Account require(long company, long project) {
        return find(company,project).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Account lock(long company, long project) {
        jdbc.sql("""
                SELECT id FROM interior_cms.customers WHERE company_id=:company AND NOT archived AND id=(
                    SELECT customer_id FROM interior_cms.construction_projects WHERE company_id=:company AND id=:project
                ) FOR UPDATE
                """).param("company",company).param("project",project).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        jdbc.sql("""
                SELECT id FROM interior_cms.construction_contracts WHERE company_id=:company AND project_id=:project FOR UPDATE
                """).param("company",company).param("project",project).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return require(company,project);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void bump(long company, long contractId, long expectedVersion) {
        int updated = jdbc.sql("""
                UPDATE interior_cms.construction_contracts SET version=version+1, updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND id=:id AND version=:version
                """).param("company",company).param("id",contractId).param("version",expectedVersion).update();
        if (updated!=1) throw new OptimisticLockingFailureException("계약 또는 수금 내역이 변경되었습니다.");
    }
}
