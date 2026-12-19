package com.roofandwall.interior.billing;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.*;

@Service
public class CollectionBoard {
    private final JdbcClient jdbc;
    private final BillingSchema schema;

    public CollectionBoard(JdbcClient jdbc, BillingSchema schema) {
        this.jdbc=jdbc;
        this.schema=schema;
    }

    public record Due(long projectId, String subject, long planId, String name, LocalDate date, long amount, String status) {
        public String path() { return "/customers/" + projectId + "/payments"; }
        public String balance() { return BillingLedger.money(amount) + "원"; }
        public String label() {
            return switch (status) {
                case "late" -> "입금 지연";
                case "today" -> "오늘 입금 예정";
                case "soon" -> "입금 예정";
                case "missing" -> "수금 계획 미등록";
                default -> "입금 대기";
            };
        }
        public boolean soon() { return "today".equals(status) || "soon".equals(status); }
        public boolean late() { return "late".equals(status); }
        public String key() { return projectId+":"+planId+":"+status+":"+date+":"+amount; }
    }

    public record Review(long projectId, String subject) {}

    public record Summary(List<Due> all, List<Due> soon, List<Due> late, List<Review> review) {
        public static Summary empty() {
            return new Summary(List.of(), List.of(), List.of(), List.of());
        }

        public List<String> filters() { return List.of("all","soon","late"); }
        public List<Due> rows(String filter) {
            return switch (filter) {
                case "soon" -> soon;
                case "late" -> late;
                default -> all;
            };
        }
        public String amount(String filter) {
            BigInteger sum = rows(filter).stream().map(d -> BigInteger.valueOf(d.amount)).reduce(BigInteger.ZERO,BigInteger::add);
            return String.format(Locale.KOREA,"%,d원",sum);
        }
        public int count(String filter) {
            return rows(filter).size();
        }
        public long projects() {
            return all.stream().map(Due::projectId).distinct().count();
        }
    }

    private record Installment(long projectId, String subject, long total, boolean managed, Long plan,
                               String name, LocalDate date, long amount, long paid, boolean invalid) {}

    // 변경·거래를 각각 먼저 합산해 여러 변경과 여러 입금이 있는 계약에서 중복 집계하지 않는다.
    public Summary summary(long company,long staff,LocalDate today) {
        if (!schema.ready()) return Summary.empty();
        var data = jdbc.sql("""
                WITH adjustments AS (
                    SELECT contract_id, SUM(delta_amount) AS delta
                    FROM interior_cms.contract_changes WHERE company_id=:company GROUP BY contract_id
                ), corrections AS (
                    SELECT contract_id,original_transaction_id,SUM(amount) AS reversed_amount
                    FROM interior_cms.payment_transactions WHERE company_id=:company AND original_transaction_id IS NOT NULL
                    GROUP BY contract_id,original_transaction_id
                ), payments AS (
                    SELECT t.contract_id,t.plan_id,
                        SUM(CASE WHEN t.type='RECEIPT' THEN t.amount WHEN t.type IN ('CANCEL','REFUND') AND t.amount>0 THEN -t.amount ELSE 0 END) AS paid,
                        MAX(CASE WHEN plan.id IS NULL OR t.amount<=0 OR t.type NOT IN ('RECEIPT','CANCEL','REFUND')
                              OR (t.type='RECEIPT' AND (t.original_transaction_id IS NOT NULL OR x.reversed_amount>t.amount))
                              OR (t.type IN ('CANCEL','REFUND') AND (o.id IS NULL OR o.type<>'RECEIPT'
                                  OR o.id>=t.id OR o.transaction_date>t.transaction_date))
                              OR (t.type='CANCEL' AND t.amount<>o.amount)
                            THEN 1 ELSE 0 END) AS problem
                    FROM interior_cms.payment_transactions t
                    LEFT JOIN interior_cms.payment_plans plan
                      ON plan.company_id=t.company_id AND plan.contract_id=t.contract_id AND plan.id=t.plan_id
                    LEFT JOIN interior_cms.payment_transactions o ON o.company_id=t.company_id AND o.contract_id=t.contract_id
                      AND o.plan_id=t.plan_id AND o.id=t.original_transaction_id
                    LEFT JOIN corrections x ON x.contract_id=t.contract_id AND x.original_transaction_id=t.id
                    WHERE t.company_id=:company
                    GROUP BY t.contract_id,t.plan_id
                )
                SELECT p.id AS project_id,p.name AS site,c.name AS customer,
                       k.total_amount+COALESCE(d.delta,0) AS total, k.quoted_amount>=0
                       AND k.start_date IS NOT NULL AND k.end_date IS NOT NULL AND TRIM(k.customer_name)<>''
                       AND TRIM(k.customer_phone)<>'' AND TRIM(k.site_name)<>'' AND TRIM(k.site_address)<>''
                       AND TRIM(k.issuer)<>'' AND e.revision>0 AS managed,
                       b.id AS plan_id,b.name,b.due_date,b.amount,COALESCE(t.paid,0) AS paid,
                       CASE WHEN bad.contract_id IS NULL THEN 0 ELSE 1 END AS problem
                FROM interior_cms.construction_contracts k
                JOIN interior_cms.construction_projects p ON p.company_id=k.company_id AND p.id=k.project_id
                JOIN interior_cms.customers c ON c.company_id=k.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN interior_cms.estimates e ON e.company_id=k.company_id AND e.project_id=p.id AND e.id=k.estimate_id
                LEFT JOIN adjustments d ON d.contract_id=k.id
                LEFT JOIN interior_cms.payment_plans b ON b.company_id=k.company_id AND b.contract_id=k.id
                LEFT JOIN payments t ON t.contract_id=k.id AND t.plan_id=b.id
                LEFT JOIN (SELECT DISTINCT contract_id FROM payments WHERE problem=1) bad ON bad.contract_id=k.id
                WHERE k.company_id=:company AND EXISTS (
                    SELECT 1 FROM interior_cms.staff_accounts s WHERE s.company_id=k.company_id AND s.id=:staff
                    AND s.active AND (s.email IS NULL OR s.email_verified_at IS NOT NULL)
                )
                ORDER BY p.id,b.due_date,b.id
                """).param("company",company).param("staff",staff).query((r,i) ->
                new Installment(r.getLong("project_id"),r.getString("customer")+" · "+r.getString("site"),
                        r.getLong("total"),r.getBoolean("managed"),r.getObject("plan_id",Long.class),
                        r.getString("name"),r.getObject("due_date",LocalDate.class),r.getLong("amount"),
                        r.getLong("paid"),r.getInt("problem")!=0)).list();
        var rows = new ArrayList<Due>();
        var review = new ArrayList<Review>();
        var groups = new LinkedHashMap<Long,List<Installment>>();
        for (var row : data) groups.computeIfAbsent(row.projectId,id -> new ArrayList<>()).add(row);
        for (var group : groups.values()) {
            var first = group.getFirst();
            if (!first.managed || first.total<=0 || group.stream().anyMatch(p -> p.invalid || p.paid < 0 || p.paid > p.amount)
                    || (first.plan!=null && group.stream().mapToLong(Installment::amount).reduce(0L,Math::addExact)!=first.total)) {
                review.add(new Review(first.projectId,first.subject));
            } else if (first.plan==null) {
                rows.add(new Due(first.projectId,first.subject,0,"일정 미등록",null,first.total,"missing"));
            } else for (var p : group) {
                if (p.paid == p.amount) continue;
                String status = p.date.isBefore(today) ? "late" : p.date.equals(today) ? "today" :
                        p.date.isBefore(today.plusDays(7)) ? "soon" : "future";
                rows.add(new Due(p.projectId,p.subject,p.plan,p.name,p.date,p.amount-p.paid,status));
            }
        }
        rows.sort(Comparator.comparing(Due::date,Comparator.nullsLast(Comparator.naturalOrder())));
        return new Summary(List.copyOf(rows),rows.stream().filter(Due::soon).toList(),
                rows.stream().filter(Due::late).toList(),List.copyOf(review));
    }
}
