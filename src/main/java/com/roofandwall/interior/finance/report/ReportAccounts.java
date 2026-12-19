package com.roofandwall.interior.finance.report;

import com.roofandwall.interior.billing.BillingLedger.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;

/** 현장 수에 관계없이 네 번에 읽고 계약 화면과 같은 Account 검증을 적용한다. */
@Repository
class ReportAccounts {
    private final JdbcClient jdbc;
    private static final String ACTIVE = """
            JOIN interior_cms.construction_contracts k ON k.company_id=t.company_id AND k.id=t.contract_id
            JOIN interior_cms.construction_projects p ON p.company_id=k.company_id AND p.id=k.project_id
            JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
            """;

    ReportAccounts(JdbcClient jdbc) { this.jdbc=jdbc; }

    private static LocalDateTime consent(ResultSet rs) throws SQLException {
        return rs.getObject("consented_at",OffsetDateTime.class).atZoneSameInstant(ZoneId.of("Asia/Seoul")).toLocalDateTime();
    }

    Map<Long,Account> read(long company) {
        Map<Long,Account> accounts = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT k.id,k.version,k.project_id,k.estimate_id,e.revision,k.quoted_amount,k.total_amount,
                       k.consented_at,k.consent_method,k.start_date,k.end_date,k.customer_name,k.customer_phone,
                       k.site_name,k.site_address,k.issuer
                FROM interior_cms.construction_contracts k
                JOIN interior_cms.construction_projects p ON p.company_id=k.company_id AND p.id=k.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN interior_cms.estimates e ON e.company_id=k.company_id AND e.project_id=p.id AND e.id=k.estimate_id
                WHERE k.company_id=:company
                """).param("company",company).query(r -> {
            var contract = new Contract(r.getLong("id"),r.getLong("version"),r.getLong("project_id"),
                    r.getLong("estimate_id"),r.getInt("revision"),r.getObject("quoted_amount")==null?-1:r.getLong("quoted_amount"),
                    r.getLong("total_amount"),consent(r),r.getString("consent_method"),null,null,null,
                    r.getObject("start_date",LocalDate.class),r.getObject("end_date",LocalDate.class),
                    r.getString("customer_name"),r.getString("customer_phone"),r.getString("site_name"),
                    r.getString("site_address"),r.getString("issuer"),null);
            accounts.put(contract.projectId(),new Account(contract,new ArrayList<>(),new ArrayList<>(),new ArrayList<>()));
        });
        if (accounts.isEmpty()) return accounts;
        jdbc.sql("""
                SELECT t.id,t.estimate_id,t.delta_amount,t.consented_at,t.consent_method,k.project_id,e.revision
                FROM interior_cms.contract_changes t
                """ + ACTIVE + """
                LEFT JOIN interior_cms.estimates e ON e.company_id=t.company_id AND e.project_id=p.id AND e.id=t.estimate_id
                WHERE t.company_id=:company ORDER BY t.id
                """).param("company",company).query(r -> {
            var account=accounts.get(r.getLong("project_id"));
            long before=account.total(), delta=r.getLong("delta_amount");
            account.changes().add(new Change(r.getLong("id"),r.getLong("estimate_id"),r.getInt("revision"),delta,
                    null,consent(r),r.getString("consent_method"),null,before,Math.addExact(before,delta)));
        });
        // 다른 계약의 회차를 잘못 참조하는 과거 거래는 해당 계약의 검증에만 영향을 줘야 한다.
        record PlanKey(long project, long plan) {}
        var paid = new HashMap<PlanKey,Long>();
        jdbc.sql("""
                SELECT t.id,t.plan_id,t.original_transaction_id,t.type,t.transaction_date,t.amount,t.method,k.project_id
                FROM interior_cms.payment_transactions t
                """ + ACTIVE +
                " WHERE t.company_id=:company ORDER BY t.id DESC").param("company",company).query(r -> {
            var entry=new Entry(r.getLong("id"),r.getLong("plan_id"),r.getObject("original_transaction_id",Long.class),
                    r.getString("type"),r.getObject("transaction_date",LocalDate.class),r.getLong("amount"),
                    r.getString("method"),null,null);
            accounts.get(r.getLong("project_id")).entries().add(entry);
        });
        for (var account : accounts.values()) for (var e : account.entries().reversed())
            paid.merge(new PlanKey(account.contract().projectId(),e.planId()),e.signed(),Math::addExact);
        jdbc.sql("""
                SELECT t.id,t.version,t.name,t.due_date,t.amount,k.project_id
                FROM interior_cms.payment_plans t
                """ + ACTIVE +
                " WHERE t.company_id=:company").param("company",company).query(r -> {
            var id=r.getLong("id");
            long project=r.getLong("project_id");
            accounts.get(project).plans().add(new Plan(id,r.getLong("version"),r.getString("name"),
                    r.getObject("due_date",LocalDate.class),r.getLong("amount"),paid.getOrDefault(new PlanKey(project,id),0L)));
        });
        return accounts;
    }
}
