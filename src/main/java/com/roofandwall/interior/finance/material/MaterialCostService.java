package com.roofandwall.interior.finance.material;

import com.roofandwall.interior.finance.FinancePermissions;
import com.roofandwall.interior.finance.FinanceSchema;
import com.roofandwall.interior.operations.order.PurchaseOrder;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

@Service
public class MaterialCostService {
    private final JdbcClient jdbc;
    private final FinanceSchema schema;
    private final FinancePermissions permissions;
    private final Clock clock;

    public MaterialCostService(JdbcClient jdbc, FinanceSchema schema, FinancePermissions permissions, Clock clock) {
        this.jdbc = jdbc;
        this.schema = schema;
        this.permissions = permissions;
        this.clock = clock;
    }

    public boolean ready() { return schema.ready(); }

    public void requireReturnAccess(long company, long staff) {
        if (!ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (!permissions.allowed(company, staff)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @Transactional(readOnly = true)
    public Map<Long,Long> links(long company, long project, long staff) {
        if (!ready() || !permissions.allowed(company, staff)) return Map.of();
        var result = new HashMap<Long,Long>();
        jdbc.sql("""
                SELECT id, order_item_id FROM interior_cms.project_costs
                WHERE company_id=:company AND project_id=:project AND category='MATERIAL'
                  AND order_item_id IS NOT NULL AND voided_at IS NULL
                """).param("company",company).param("project",project)
                .query(r -> { result.put(r.getLong("order_item_id"),r.getLong("id")); });
        return result;
    }

    private record Cost(long id, long version, long amount, long paid) {}

    // 반드시 입고·반품과 같은 트랜잭션에서 호출한다. 발주 잠금 뒤 원가를 잠가 지급과의 경합을 막는다.
    @Transactional(propagation = Propagation.MANDATORY)
    public void sync(long company, long project, long staff, PurchaseOrder order, PurchaseOrder.Item item, BigDecimal net) {
        if (!ready()) return;
        String key = "order-item:" + item.id();
        var current = jdbc.sql("""
                SELECT id, version, supply_amount, paid_amount FROM interior_cms.project_costs
                WHERE company_id=:company AND project_id=:project AND source_key=:key
                  AND category='MATERIAL' AND order_item_id=:item AND voided_at IS NULL AND created_by IS NOT NULL FOR UPDATE
                """).param("company",company).param("project",project).param("key",key).param("item",item.id())
                .query((r,n) -> new Cost(r.getLong("id"),r.getLong("version"),
                        r.getLong("supply_amount"),r.getLong("paid_amount"))).optional();
        // 누적 순입고 수량에 한 번만 반올림한다. 입고 회차별 반올림 금액을 더하면 1원씩 어긋날 수 있다.
        long amount = item.costFor(net);
        String memo = "발주 #" + order.id() + " · 순입고 " + net.stripTrailingZeros().toPlainString()
                + item.material().unit() + " × 단가 " + item.cost() + "원";
        if (current.isEmpty()) {
            if (item.received().signum() > 0) throw conflict();
            jdbc.sql("""
                    INSERT INTO interior_cms.project_costs
                        (company_id,created_at,updated_at,project_id,incurred_date,category,supply_amount,
                         payment_status,source_key,memo,payee,title,process_name,created_by,order_item_id)
                    VALUES (:company,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:project,:date,'MATERIAL',:amount,
                            'UNPAID',:key,:memo,:supplier,:name,:process,:staff,:item)
                    """).param("company",company).param("project",project).param("date",LocalDate.now(clock))
                    .param("amount",amount).param("key",key).param("memo",memo).param("supplier",order.supplier())
                    .param("name",item.material().name()).param("process",item.material().category())
                    .param("staff",staff).param("item",item.id()).update();
            return;
        }
        var cost = current.get();
        var paid = jdbc.sql("""
                SELECT COALESCE(SUM(amount),0) FROM interior_cms.cost_payments
                WHERE company_id=:company AND cost_id=:cost AND cancelled_at IS NULL
                """).param("company",company).param("cost",cost.id()).query(BigDecimal.class).single();
        if (cost.amount() != item.costFor(item.received()) || cost.paid() < 0 || cost.paid() > cost.amount()
                || paid.compareTo(BigDecimal.valueOf(cost.paid())) != 0)
            throw conflict();
        if (amount < cost.paid())
            throw new IllegalArgumentException("반품 후 자재원가가 이미 지급한 금액보다 작습니다. 지급 내역을 먼저 확인해 주세요.");
        String status = cost.paid() == 0 ? "UNPAID" : cost.paid() == amount ? "PAID" : "PARTIAL";
        int updated = jdbc.sql("""
                UPDATE interior_cms.project_costs SET supply_amount=:amount, memo=:memo, payment_status=:status,
                    version=version+1, updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version
                  AND voided_at IS NULL AND paid_amount<=:amount
                """).param("amount",amount).param("memo",memo).param("status",status).param("company",company)
                .param("project",project).param("id",cost.id()).param("version",cost.version()).update();
        if (updated != 1) throw conflict();
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("입고 내역이 일치하지 않습니다. 새로고침 후 담당자에게 문의해 주세요.");
    }
}
