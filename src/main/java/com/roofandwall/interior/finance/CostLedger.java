package com.roofandwall.interior.finance;

import com.roofandwall.interior.operations.OperationsSite;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigInteger;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly=true)
public class CostLedger {
    private final JdbcClient jdbc;
    private final OperationsSite sites;
    private final Clock clock;

    public CostLedger(JdbcClient jdbc, OperationsSite sites, Clock clock) {
        this.jdbc = jdbc;
        this.sites = sites;
        this.clock = clock;
    }

    public LocalDate today() { return LocalDate.now(clock); }

    public record Payment(long id, long cost, LocalDate date, long amount, String memo,
                          String author, String cancelledBy, String reason) {
        public boolean cancelled() { return cancelledBy!=null; }
    }

    public record Cost(long id, long version, long project, String site, LocalDate incurred, LocalDate due,
                       String category, String process, String payee, String title, String memo,
                       long amount, long paid, String author, String voidReason, boolean voided,
                       Long orderId, Long schedule, Long log, String worker, Long rate, boolean half, long overtime,
                       boolean receipt, List<Payment> payments) {
        public boolean managed() { return author!=null; }
        public boolean active() { return managed() && !voided && amount>0; }
        public long remaining() { return active() ? amount-paid : 0; }
        public boolean late(LocalDate today) { return remaining()>0 && due!=null && due.isBefore(today); }
        public String key() { return UUID.randomUUID().toString(); }
        public String kind() {
            return switch (category) {
                case "MATERIAL" -> "자재비";
                case "LABOR" -> "인건비";
                case "OUTSOURCE" -> "외주비";
                case "EXPENSE" -> "경비";
                default -> category;
            };
        }
        public String state() {
            if (!managed()) return "이전 자료 · 확인 필요";
            if (voided) return "비용 취소";
            if (amount==0) return "원가 없음";
            if (remaining()==0) return "지급 완료";
            return paid>0 ? "부분 지급" : "미지급";
        }
        public String path() { return "/customers/"+project+"/costs#cost-"+id; }
    }

    public record Totals(BigInteger amount, BigInteger paid, BigInteger overdue) {
        public BigInteger remaining() { return amount.subtract(paid); }
        public String won(Number n) { return NumberFormat.getIntegerInstance(Locale.KOREA).format(n)+"원"; }
    }

    public record Party(String payee, String worker) {}
    public record Balance(Party party, List<Cost> items, Totals totals) {}

    public Totals totals(List<Cost> costs) {
        var day=today();
        BigInteger amount=BigInteger.ZERO, paid=BigInteger.ZERO, late=BigInteger.ZERO;
        for (var cost:costs) {
            if (!cost.active()) continue;
            amount=amount.add(BigInteger.valueOf(cost.amount));
            paid=paid.add(BigInteger.valueOf(cost.paid));
            if (cost.late(day)) late=late.add(BigInteger.valueOf(cost.remaining()));
        }
        return new Totals(amount,paid,late);
    }

    public List<Balance> balances(List<Cost> costs) {
        return costs.stream().collect(Collectors.groupingBy(c->new Party(c.payee,"LABOR".equals(c.category)?c.worker:null),
                LinkedHashMap::new, Collectors.toList())).entrySet().stream()
                .map(e->new Balance(e.getKey(),e.getValue(),totals(e.getValue()))).toList();
    }

    private static final String ROWS = """
            SELECT k.id,k.version,k.project_id,p.name AS site,k.incurred_date,k.due_date,k.category,k.process_name,
                   k.payee,k.title,k.memo,k.supply_amount,k.paid_amount,a.display_name,k.void_reason,k.voided_at,
                   i.purchase_order_id,k.schedule_id,k.log_id,k.worker_code,k.daily_rate,k.half_day,k.overtime_amount,k.receipt_type
            FROM interior_cms.project_costs k
            JOIN interior_cms.construction_projects p ON p.company_id=k.company_id AND p.id=k.project_id
            JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id
            LEFT JOIN interior_cms.staff_accounts a ON a.company_id=k.company_id AND a.id=k.created_by
            LEFT JOIN interior_cms.purchase_order_items i ON i.company_id=k.company_id AND i.id=k.order_item_id
            WHERE k.company_id=:company AND NOT c.archived
            """;

    public List<Cost> list(long company, Long project) {
        var query=jdbc.sql(ROWS+(project==null ? """
                AND k.voided_at IS NULL AND k.created_by IS NOT NULL AND k.supply_amount>k.paid_amount
                ORDER BY k.due_date NULLS LAST,k.id
                """ : " AND k.project_id=:project ORDER BY k.incurred_date DESC,k.id DESC")).param("company",company);
        if (project!=null) query.param("project",project);
        var costs=query.query((r,n)->new Cost(r.getLong("id"), r.getLong("version"), r.getLong("project_id"),
                r.getString("site"),r.getObject("incurred_date",LocalDate.class),r.getObject("due_date",LocalDate.class),
                r.getString("category"),r.getString("process_name"),r.getString("payee"),r.getString("title"),
                r.getString("memo"),r.getLong("supply_amount"),r.getLong("paid_amount"),r.getString("display_name"),
                r.getString("void_reason"),r.getObject("voided_at")!=null,r.getObject("purchase_order_id",Long.class),
                r.getObject("schedule_id",Long.class),r.getObject("log_id",Long.class),r.getString("worker_code"),
                r.getObject("daily_rate",Long.class),r.getBoolean("half_day"),r.getLong("overtime_amount"),
                r.getString("receipt_type")!=null,new ArrayList<Payment>())).list();
        if (project!=null && !costs.isEmpty()) {
            var map=new HashMap<Long,Cost>();
            costs.forEach(c->map.put(c.id,c));
            jdbc.sql("""
                    SELECT t.id,t.cost_id,t.paid_date,t.amount,t.memo,a.display_name,b.display_name,t.cancel_reason
                    FROM interior_cms.cost_payments t
                    JOIN interior_cms.project_costs k ON k.company_id=t.company_id AND k.id=t.cost_id
                    JOIN interior_cms.staff_accounts a ON a.company_id=t.company_id AND a.id=t.created_by
                    LEFT JOIN interior_cms.staff_accounts b ON b.company_id=t.company_id AND b.id=t.cancelled_by
                    WHERE t.company_id=:company AND k.project_id=:project ORDER BY t.paid_date DESC,t.id DESC
                    """).param("company",company).param("project",project).query(r->{
                var cost=map.get(r.getLong(2));
                if (cost!=null) cost.payments.add(new Payment(r.getLong(1),cost.id,r.getObject(3,LocalDate.class),
                        r.getLong(4),r.getString(5),r.getString(6),r.getString(7),r.getString(8)));
            });
        }
        return costs;
    }

    private record Locked(long id, long version, long amount, long paid, String category, LocalDate incurred, boolean voided) {}

    private Locked lock(long company,long project,long id,long version) {
        sites.lock(company,project);
        var cost=jdbc.sql("""
                SELECT id,version,supply_amount,paid_amount,category,incurred_date,voided_at FROM interior_cms.project_costs
                WHERE company_id=:company AND project_id=:project AND id=:id
                    AND created_by IS NOT NULL FOR UPDATE
                """).param("company",company).param("project",project).param("id",id)
                .query((r,n)->new Locked(r.getLong(1),r.getLong(2),r.getLong(3),r.getLong(4),r.getString(5),
                        r.getObject(6,LocalDate.class),r.getObject(7)!=null)).optional()
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (cost.voided || cost.version!=version) throw conflict();
        var total=jdbc.sql("""
                SELECT COALESCE(SUM(amount),0) FROM interior_cms.cost_payments
                WHERE company_id=:company AND cost_id=:id AND cancelled_at IS NULL
                """).param("company",company).param("id",id).query(BigInteger.class).single();
        if (!total.equals(BigInteger.valueOf(cost.paid)) || cost.amount<cost.paid)
            throw new IllegalArgumentException("지급 이력과 누계가 다릅니다. 내역을 먼저 확인해 주세요.");
        return cost;
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("지급 상태가 변경되었습니다. 새로 표시된 금액을 확인해 주세요.");
    }

    private void updatePaid(long company, Locked cost, long paid) {
        int count=jdbc.sql("""
                UPDATE interior_cms.project_costs SET paid_amount=:paid,payment_status=:status,
                  version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND id=:id AND version=:version
                """).param("company",company).param("id",cost.id).param("version",cost.version)
                .param("paid",paid).param("status",paid==0?"UNPAID":paid==cost.amount?"PAID":"PARTIAL").update();
        if (count!=1) throw conflict();
    }

    @Transactional
    public void pay(long company,long project,long actor,long id,long version,LocalDate date,long amount,String memo,String key) {
        var cost=lock(company,project,id,version);
        if (amount<=0 || amount>cost.amount-cost.paid)
            throw new IllegalArgumentException("지급액은 1원 이상, 미지급 잔액 이내로 입력해 주세요.");
        if (date.isBefore(cost.incurred) || date.isAfter(today()))
            throw new IllegalArgumentException("지급일은 비용 발생일부터 오늘 사이로 입력해 주세요.");
        if (memo.length()>500 || !key.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))
            throw new IllegalArgumentException("지급 요청과 메모를 확인해 주세요.");
        jdbc.sql("""
                INSERT INTO interior_cms.cost_payments(company_id,cost_id,paid_date,amount,memo,created_by,request_key)
                VALUES (:company,:id,:date,:amount,:memo,:actor,:key)
                """).param("company",company).param("id",id).param("date",date).param("amount",amount)
                .param("memo",memo.strip()).param("actor",actor).param("key",key).update();
        updatePaid(company,cost,cost.paid+amount);
    }

    @Transactional
    public void due(long company,long project,long id,long version,LocalDate date) {
        var cost=lock(company,project,id,version);
        if (cost.amount==cost.paid || (date!=null && (date.isBefore(cost.incurred) || date.getYear()>9999)))
            throw new IllegalArgumentException("미지급 비용의 발생일 이후로 예정일을 정해 주세요.");
        if (jdbc.sql("""
                UPDATE interior_cms.project_costs SET due_date=:due,updated_at=CURRENT_TIMESTAMP,version=version+1
                WHERE company_id=:company AND id=:id AND version=:version
                """).param("company",company).param("id",id).param("version",version).param("due",date).update()!=1)
            throw conflict();
    }

    @Transactional
    public void cancel(long company,long project,long actor,long id,long version,Long paymentId,String reason) {
        if (reason.isBlank() || reason.length()>500) throw new IllegalArgumentException("취소 사유를 500자 이내로 입력해 주세요.");
        var cost=lock(company,project,id,version);
        if (paymentId==null) {
            if ("MATERIAL".equals(cost.category)) throw new IllegalArgumentException("자재비는 발주 화면에서 반품을 기록해 주세요.");
            if (cost.paid!=0) throw new IllegalArgumentException("지급 이력을 먼저 확인해 주세요. 지급액이 있는 비용은 취소할 수 없습니다.");
            if (jdbc.sql("""
                    UPDATE interior_cms.project_costs SET voided_at=CURRENT_TIMESTAMP,voided_by=:actor,
                      void_reason=:reason,payment_status='VOID',version=version+1,updated_at=CURRENT_TIMESTAMP
                    WHERE company_id=:company AND id=:id AND version=:version
                    """).param("company",company).param("id",id).param("version",version)
                    .param("actor",actor).param("reason",reason.strip()).update()!=1) throw conflict();
            return;
        }
        var amount=jdbc.sql("""
                SELECT amount FROM interior_cms.cost_payments
                WHERE company_id=:company AND cost_id=:cost AND id=:id AND cancelled_at IS NULL
                """).param("company",company).param("cost",id).param("id",paymentId)
                .query(Long.class).optional().orElseThrow(CostLedger::conflict);
        if (jdbc.sql("""
                UPDATE interior_cms.cost_payments SET cancelled_at=CURRENT_TIMESTAMP,cancelled_by=:actor,cancel_reason=:reason
                WHERE company_id=:company AND cost_id=:cost AND id=:id AND cancelled_at IS NULL
                """).param("company",company).param("cost",id).param("id",paymentId).param("actor",actor)
                .param("reason",reason.strip()).update()!=1) throw conflict();
        updatePaid(company,cost,cost.paid-amount);
    }
}
