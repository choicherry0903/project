package com.roofandwall.interior.work;

import com.roofandwall.interior.history.HistorySchema;
import com.roofandwall.interior.site.SiteSchema;
import com.roofandwall.interior.billing.BillingSchema;
import com.roofandwall.interior.operations.OperationsSchema;
import com.roofandwall.interior.finance.FinanceSchema;
import com.roofandwall.interior.care.CareSchema;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class WorkDirectory {
    public record Employee(long id, String name) {}
    public record ArchiveImpact(long inquiries, long pendingTasks, long taskRevision,
                                long photos, long measurements, long estimates, long contracts,
                                long schedules, long orders, long logs, long inspections, long repairs, long siteRevision) {}

    private final JdbcClient jdbc;
    private final HistorySchema history;
    private final SiteSchema site;
    private final BillingSchema billing;
    private final OperationsSchema operations;
    private final FinanceSchema finance;
    private final CareSchema care;
    private volatile boolean available;

    public WorkDirectory(JdbcClient jdbc, HistorySchema history, SiteSchema site, BillingSchema billing,
                         OperationsSchema operations, FinanceSchema finance, CareSchema care) {
        this.care = care;
        this.jdbc = jdbc;
        this.history = history;
        this.site = site;
        this.billing = billing;
        this.operations = operations;
        this.finance = finance;
    }

    public boolean ready() {
        if (!available) {
            available = history.ready() && jdbc.sql("""
                    SELECT COUNT(*) FROM information_schema.tables
                    WHERE LOWER(table_schema) = 'interior_cms'
                      AND LOWER(table_name) IN ('project_assignments','assignment_history',
                          'quick_inquiries','followup_tasks','notifications')
                    """).query(Integer.class).single() == 5;
        }
        return available;
    }

    public List<Employee> staff(long companyId) {
        return jdbc.sql("""
                SELECT id, display_name FROM interior_cms.staff_accounts
                WHERE company_id=:company AND active AND (email IS NULL OR email_verified_at IS NOT NULL)
                ORDER BY display_name, id
                """).param("company", companyId)
                .query((rs, n) -> new Employee(rs.getLong(1), rs.getString(2))).list();
    }

    // 고객의 상담 추가·현장 전환은 고객 버전을 올린다. 업무 추가·수정·완료는 별도로 확인한다.
    public ArchiveImpact archiveImpact(long companyId, long customerId) {
        var work = ready() ? jdbc.sql("""
                SELECT (SELECT COUNT(*) FROM interior_cms.quick_inquiries
                        WHERE company_id=:company AND customer_id=:customer AND project_id IS NULL) AS inquiries,
                       COUNT(CASE WHEN completed_at IS NULL THEN 1 END) AS pending,
                       COALESCE(SUM(version + 1),0) AS task_revision
                FROM interior_cms.followup_tasks WHERE company_id=:company AND customer_id=:customer
                """).param("company",companyId).param("customer",customerId)
                .query((rs, i) -> new ArchiveImpact(rs.getLong("inquiries"), rs.getLong("pending"),
                        rs.getLong("task_revision"), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)).single()
                : new ArchiveImpact(0,0,0,0,0,0,0,0,0,0,0,0,0);
        if (!site.ready()) return work;
        // 계약 변경, 수금 계획과 입금·정정 시 계약 버전이 함께 증가한다.
        String contracts = billing.ready() ? """
                    UNION ALL
                    SELECT company_id,project_id,version,'contract' FROM interior_cms.construction_contracts WHERE company_id=:company
                """ : "";
        String construction = operations.ready() ? """
                    UNION ALL
                    SELECT company_id,project_id,version,'schedule' FROM interior_cms.work_schedules WHERE company_id=:company
                    UNION ALL
                    SELECT company_id,project_id,version,'order' FROM interior_cms.purchase_orders WHERE company_id=:company
                    UNION ALL
                    SELECT s.company_id,s.project_id,l.version,'log' FROM interior_cms.work_logs l
                    JOIN interior_cms.work_schedules s ON s.company_id=l.company_id AND s.id=l.schedule_id
                    WHERE l.company_id=:company
                """ : "";
        String costs = finance.ready() ? """
                    UNION ALL
                    SELECT company_id,project_id,version,'cost' FROM interior_cms.project_costs WHERE company_id=:company
                    UNION ALL
                    SELECT company_id,project_id,version,'budget' FROM interior_cms.project_budgets WHERE company_id=:company
                """ : "";
        String aftercare = care.ready() ? """
                    UNION ALL
                    SELECT company_id,project_id,version,'inspection' FROM interior_cms.completion_inspections WHERE company_id=:company
                    UNION ALL
                    SELECT company_id,project_id,version,'repair' FROM interior_cms.after_service_requests WHERE company_id=:company
                """ : "";
        return jdbc.sql("""
                SELECT COUNT(CASE WHEN t.kind='photo' THEN 1 END) AS photos,
                       COUNT(CASE WHEN t.kind='measure' THEN 1 END) AS measurements,
                       COUNT(CASE WHEN t.kind='estimate' THEN 1 END) AS estimates,
                       COUNT(CASE WHEN t.kind='contract' THEN 1 END) AS contracts,
                       COUNT(CASE WHEN t.kind='schedule' THEN 1 END) AS schedules,
                       COUNT(CASE WHEN t.kind='order' THEN 1 END) AS orders,
                       COUNT(CASE WHEN t.kind='log' THEN 1 END) AS logs,
                       COUNT(CASE WHEN t.kind='inspection' THEN 1 END) AS inspections,
                       COUNT(CASE WHEN t.kind='repair' THEN 1 END) AS repairs,
                       COALESCE(SUM(t.version+1),0) AS site_revision
                FROM (
                    SELECT company_id,project_id,version,'photo' AS kind FROM interior_cms.attachments
                    WHERE company_id=:company AND record_type='SITE_PHOTO'
                    UNION ALL
                    SELECT company_id,project_id,version,'measure' FROM interior_cms.room_measurements WHERE company_id=:company
                    UNION ALL
                    SELECT company_id,project_id,version,'estimate' FROM interior_cms.estimates WHERE company_id=:company AND NOT archived
                    %s
                ) t JOIN interior_cms.construction_projects p ON p.company_id=t.company_id AND p.id=t.project_id
                WHERE p.company_id=:company AND p.customer_id=:customer
                """.formatted(contracts + construction + costs + aftercare)).param("company",companyId).param("customer",customerId)
                .query((rs,i) -> new ArchiveImpact(work.inquiries,work.pendingTasks,work.taskRevision,
                        rs.getLong("photos"),rs.getLong("measurements"),rs.getLong("estimates"),
                        rs.getLong("contracts"),rs.getLong("schedules"),rs.getLong("orders"),rs.getLong("logs"),
                        rs.getLong("inspections"),rs.getLong("repairs"),rs.getLong("site_revision"))).single();
    }

    public boolean active(long companyId, long staffId) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM interior_cms.staff_accounts
                WHERE company_id=:company AND id=:id AND active AND (email IS NULL OR email_verified_at IS NOT NULL)
                """).param("company", companyId).param("id", staffId).query(Integer.class).single() == 1;
    }

    public Long projectManager(long companyId, long projectId) {
        if (!ready()) return null;
        return jdbc.sql("""
                SELECT COALESCE(site.id, sales.id) AS manager_id
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id
                LEFT JOIN interior_cms.project_assignments a ON a.company_id=p.company_id AND a.project_id=p.id
                LEFT JOIN interior_cms.staff_accounts site ON site.company_id=p.company_id AND site.id=a.manager_id
                  AND site.active AND (site.email IS NULL OR site.email_verified_at IS NOT NULL)
                LEFT JOIN interior_cms.staff_accounts sales ON sales.company_id=c.company_id AND sales.id=c.manager_id
                  AND sales.active AND (sales.email IS NULL OR sales.email_verified_at IS NOT NULL)
                WHERE p.company_id=:company AND p.id=:id AND NOT c.archived
                """).param("company", companyId).param("id", projectId).query(Long.class).optional().orElse(null);
    }
}
