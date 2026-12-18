package com.roofandwall.interior.finance.repair;

import com.roofandwall.interior.care.CareSchema;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.time.YearMonth;
import java.util.List;

import static java.math.BigInteger.ZERO;

@Component
public class RepairReport {
    private final JdbcClient jdbc;
    private final CareSchema schema;

    public RepairReport(JdbcClient jdbc,CareSchema schema) {
        this.jdbc=jdbc;
        this.schema=schema;
    }

    public record Line(long project,long id,String site,String type,BigInteger billed,BigInteger collected,
                       BigInteger monthReceipts,BigInteger cost) {
        public BigInteger due() { return billed.subtract(collected); }
        public BigInteger effect() { return billed.subtract(cost); }
        public String label() { return "PAID".equals(type)?"유상":"FREE".equals(type)?"무상":"검토 중"; }
        public String path() { return "/customers/"+project+"/repairs/"+id+"/finance"; }
    }
    public record Totals(List<Line> rows,BigInteger billed,BigInteger collected,BigInteger monthReceipts,
                         BigInteger cost,BigInteger freeCost,BigInteger paidCost) {
        public BigInteger due() { return billed.subtract(collected); }
        public BigInteger effect() { return billed.subtract(cost); }
        public BigInteger pendingCost() { return cost.subtract(freeCost).subtract(paidCost); }
    }

    public static Totals totals(List<Line> rows) {
        BigInteger billed=ZERO, collected=ZERO, monthly=ZERO, cost=ZERO, free=ZERO, paid=ZERO;
        for (var row:rows) {
            billed=billed.add(row.billed);
            collected=collected.add(row.collected);
            monthly=monthly.add(row.monthReceipts);
            cost=cost.add(row.cost);
            if ("FREE".equals(row.type)) free=free.add(row.cost);
            if ("PAID".equals(row.type)) paid=paid.add(row.cost);
        }
        return new Totals(rows,billed,collected,monthly,cost,free,paid);
    }

    // 수금과 원가를 각각 먼저 합산해 여러 번 나눠 받은 건에서도 비용이 중복되지 않는다.
    public List<Line> read(long company,Long project,YearMonth month) {
        if (!schema.ready()) return List.of();
        var query=jdbc.sql("""
                SELECT a.project_id,a.id,c.name,p.name,a.charge_type,a.charge_amount,
                       COALESCE(t.collected,0),COALESCE(t.monthly,0),COALESCE(k.cost,0)
                FROM interior_cms.after_service_requests a
                JOIN interior_cms.construction_projects p ON p.company_id=a.company_id AND p.id=a.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN (
                    SELECT repair_id,SUM(CASE WHEN kind='RECEIPT' THEN amount ELSE -amount END) AS collected,
                           SUM(CASE WHEN received_date BETWEEN :start AND :endDate
                               THEN CASE WHEN kind='RECEIPT' THEN amount ELSE -amount END ELSE 0 END) AS monthly
                    FROM interior_cms.repair_receipts WHERE company_id=:company GROUP BY repair_id
                ) t ON t.repair_id=a.id
                LEFT JOIN (
                    SELECT project_id,repair_id,SUM(supply_amount) AS cost FROM interior_cms.project_costs
                    WHERE company_id=:company AND created_by IS NOT NULL AND supply_amount>0 AND voided_at IS NULL
                          AND repair_id IS NOT NULL GROUP BY project_id,repair_id
                ) k ON k.repair_id=a.id AND k.project_id=a.project_id
                WHERE a.company_id=:company AND a.created_by IS NOT NULL AND a.request_key IS NOT NULL
                """ + (project==null?"":" AND a.project_id=:project") + " ORDER BY a.received_date DESC,a.id DESC")
                .param("company",company).param("start",month.atDay(1)).param("endDate",month.atEndOfMonth());
        if (project!=null) query.param("project",project);
        return query.query((r,n)->new Line(r.getLong(1),r.getLong(2),r.getString(3)+" · "+r.getString(4),
                r.getString(5),BigInteger.valueOf(r.getLong(6)),r.getBigDecimal(7).toBigIntegerExact(),
                r.getBigDecimal(8).toBigIntegerExact(),r.getBigDecimal(9).toBigIntegerExact())).list();
    }
}
