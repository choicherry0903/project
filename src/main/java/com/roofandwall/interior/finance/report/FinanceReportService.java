package com.roofandwall.interior.finance.report;

import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.finance.repair.RepairReport;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.*;
import java.time.YearMonth;
import java.util.*;

import static java.math.BigInteger.ZERO;
import static java.math.BigInteger.valueOf;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class FinanceReportService {
    private final JdbcClient jdbc;
    private final BillingLedger ledger;
    private final ReportAccounts accounts;
    private final BudgetService budgets;
    private final RepairReport repairs;

    public FinanceReportService(JdbcClient jdbc, BillingLedger ledger, ReportAccounts accounts, BudgetService budgets, RepairReport repairs) {
        this.jdbc=jdbc;
        this.ledger=ledger;
        this.accounts=accounts;
        this.budgets=budgets;
        this.repairs=repairs;
    }

    private static String percent(BigInteger profit, BigInteger amount) {
        return amount.signum()<=0 ? "—" : new BigDecimal(profit).movePointRight(2)
                .divide(new BigDecimal(amount),2,RoundingMode.HALF_UP).toPlainString()+"%";
    }

    public record Site(long id, String name, boolean review, BigInteger revenue, BigInteger received,
                       BigInteger actual, BigInteger paid, BigDecimal target, BigInteger budget, RepairReport.Totals repairs) {
        public boolean contracted() { return revenue.signum()>0; }
        public BigInteger constructionCost() { return actual.subtract(repairs.cost()); }
        public boolean costed() { return contracted() && constructionCost().signum()>0; }
        public BigInteger profitBase() { return costed() ? revenue.add(repairs.billed()) : ZERO; }
        public BigInteger profit() { return costed() ? profitBase().subtract(actual) : ZERO; }
        public BigInteger beforeRepairs() { return costed() ? revenue.subtract(constructionCost()) : ZERO; }
        public BigInteger due() { return revenue.subtract(received); }
        public BigInteger payable() { return actual.subtract(paid); }
        public String margin() { return !contracted() ? "—" : costed() ? percent(profit(),profitBase()) : "공사 원가 미등록"; }
        public boolean below() {
            return costed() && target!=null && new BigDecimal(profit()).movePointRight(2)
                    .compareTo(new BigDecimal(profitBase()).multiply(target))<0;
        }
    }

    public record ContractMonth(BigInteger original, BigInteger changes, BigInteger receipts) {
        public static final ContractMonth EMPTY = new ContractMonth(ZERO,ZERO,ZERO);
        public BigInteger contracted() { return original.add(changes); }
        private ContractMonth plus(ContractMonth other) {
            return new ContractMonth(original.add(other.original),changes.add(other.changes),receipts.add(other.receipts));
        }
    }

    public record Summary(YearMonth month, BigInteger original, BigInteger changes, BigInteger receipts,
                          BigInteger payments, BigInteger incurred, BigInteger receivable, BigInteger payable,
                          BigInteger revenue, BigInteger profitBase, BigInteger profit, List<Site> sites, long excluded,
                          RepairReport.Totals repairs, long companyId, Map<YearMonth,ContractMonth> contractMonths) {
        public BigInteger contracted() { return original.add(changes); }
        public BigInteger cash() { return receipts.subtract(payments); }
        public String margin() { return percent(profit,profitBase); }
        public long withoutCost() { return sites.stream().filter(s -> s.contracted() && !s.costed()).count(); }
        public String emptyReason() { return withoutCost()>0 ? "공사 원가 미등록" : "—"; }
        public long below() { return sites.stream().filter(Site::below).count(); }
        public long review() { return sites.stream().filter(Site::review).count(); }
    }

    public record Comparison(String name, BigInteger expected, BigInteger actual) {
        public BigInteger difference() { return (expected==null ? ZERO : expected).subtract(actual); }
    }
    public record Profit(Site site, BudgetService.Budget budget, List<Comparison> lines, long excluded) {
        public BigInteger difference() { return budget.total().subtract(site.actual); }
    }

    private record Cost(String process, BigInteger amount, BigInteger paid) {}
    private record Project(long id,String name,BigDecimal target,BigInteger budget) {}
    private record ProjectTotals(Project project, BigInteger actual, BigInteger paid,
                                 BigInteger incurred, BigInteger payments, long excluded) {}
    private static final String COST_SCOPE = """
            FROM interior_cms.project_costs x
            JOIN interior_cms.construction_projects p ON p.company_id=x.company_id AND p.id=x.project_id
            JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
            """;
    private static final String ACTIVE = "x.created_by IS NOT NULL AND x.supply_amount>0";
    // 전량 반품·무상 입고는 정상적인 0원 원가다. 금액 집계에서만 빼고 확인 대상에는 넣지 않는다.
    private static final String EXCLUDED = """
            x.created_by IS NULL OR x.supply_amount<0 OR
            (x.supply_amount=0 AND (x.category<>'MATERIAL' OR x.order_item_id IS NULL OR x.paid_amount<>0))
            """;

    private static Site site(Project p, BillingLedger.Account account, BigInteger actual, BigInteger paid, RepairReport.Totals repairs) {
        boolean review = account!=null && (!account.managed() || !account.reliable());
        boolean valid = account!=null && !review;
        return new Site(p.id,p.name,review,valid?valueOf(account.total()):ZERO,valid?valueOf(account.paid()):ZERO,
                actual,paid,p.target,p.budget,repairs);
    }

    private long excluded(long company, long project) {
        return jdbc.sql("SELECT COUNT(*) " + COST_SCOPE +
                " WHERE x.company_id=:company AND p.id=:project AND x.voided_at IS NULL AND (" + EXCLUDED + ")")
                .param("company",company).param("project",project).query(Long.class).single();
    }

    public Profit profit(long company,long project) {
        var budget=budgets.budget(company,project);
        var costs=jdbc.sql("SELECT COALESCE(NULLIF(TRIM(x.process_name),''),'미지정') AS trade,SUM(x.supply_amount),SUM(x.paid_amount) "
                + COST_SCOPE + " WHERE x.company_id=:company AND x.voided_at IS NULL AND " + ACTIVE
                + " AND p.id=:project GROUP BY COALESCE(NULLIF(TRIM(x.process_name),''),'미지정') ORDER BY trade")
                .param("company",company).param("project",project)
                .query((r,n) -> new Cost(r.getString(1),r.getBigDecimal(2).toBigIntegerExact(),r.getBigDecimal(3).toBigIntegerExact())).list();
        var site=site(new Project(project,"",budget==null ? null : budget.rate(),budget==null ? null : budget.total()),
                ledger.find(company,project).orElse(null),costs.stream().map(Cost::amount).reduce(ZERO,BigInteger::add),
                costs.stream().map(Cost::paid).reduce(ZERO,BigInteger::add),
                RepairReport.totals(repairs.read(company,project,YearMonth.now(java.time.ZoneId.of("Asia/Seoul")))));
        var planned=budget==null ? Map.<String,Long>of() : budget.items();
        var names=new LinkedHashSet<>(planned.keySet());
        var actual=new LinkedHashMap<String,BigInteger>();
        for (var cost:costs) { names.add(cost.process); actual.put(cost.process,cost.amount); }
        var lines=names.stream().map(name -> new Comparison(name,planned.containsKey(name)?valueOf(planned.get(name)):null,
                actual.getOrDefault(name,ZERO))).toList();
        return new Profit(site,budget,lines,excluded(company,project));
    }

    private List<ProjectTotals> projectTotals(long company, YearMonth month) {
        // 분할 지급과 공종별 예산을 각각 먼저 합산해야 원가 행이 중복되지 않는다.
        return jdbc.sql("""
                SELECT p.id,c.name,p.name,b.target_rate,i.budget_total,
                       COALESCE(k.actual,0),COALESCE(k.paid,0),COALESCE(k.incurred,0),
                       COALESCE(k.payments,0),COALESCE(k.excluded_count,0)
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN interior_cms.project_budgets b ON b.company_id=p.company_id AND b.project_id=p.id
                LEFT JOIN (
                    SELECT company_id,budget_id,SUM(amount) AS budget_total
                    FROM interior_cms.project_budget_items WHERE company_id=:company
                    GROUP BY company_id,budget_id
                ) i ON i.company_id=b.company_id AND i.budget_id=b.id
                LEFT JOIN (
                    SELECT x.company_id,x.project_id,
                           SUM(x.supply_amount) FILTER (WHERE %1$s) AS actual,
                           SUM(x.paid_amount) FILTER (WHERE %1$s) AS paid,
                           SUM(x.supply_amount) FILTER (WHERE %1$s AND x.incurred_date BETWEEN :start AND :end) AS incurred,
                           SUM(t.paid_month) FILTER (WHERE %1$s) AS payments,
                           COUNT(*) FILTER (WHERE %2$s) AS excluded_count
                    FROM interior_cms.project_costs x
                    LEFT JOIN (
                        SELECT company_id,cost_id,SUM(amount) AS paid_month
                        FROM interior_cms.cost_payments
                        WHERE company_id=:company AND cancelled_at IS NULL AND paid_date BETWEEN :start AND :end
                        GROUP BY company_id,cost_id
                    ) t ON t.company_id=x.company_id AND t.cost_id=x.id
                    WHERE x.company_id=:company AND x.voided_at IS NULL
                    GROUP BY x.company_id,x.project_id
                ) k ON k.company_id=p.company_id AND k.project_id=p.id
                WHERE p.company_id=:company ORDER BY p.id DESC
                """.formatted(ACTIVE,EXCLUDED)).param("company",company)
                .param("start",month.atDay(1)).param("end",month.atEndOfMonth())
                .query((r,n) -> {
                    var budget=r.getBigDecimal(5);
                    var project=new Project(r.getLong(1),r.getString(2)+" · "+r.getString(3),r.getBigDecimal(4),
                            budget==null ? null : budget.toBigIntegerExact());
                    return new ProjectTotals(project,r.getBigDecimal(6).toBigIntegerExact(),r.getBigDecimal(7).toBigIntegerExact(),
                            r.getBigDecimal(8).toBigIntegerExact(),r.getBigDecimal(9).toBigIntegerExact(),r.getLong(10));
                }).list();
    }

    public Summary summary(long company, YearMonth month) {
        var projects=projectTotals(company,month);
        if (projects.isEmpty()) return emptySummary(company, month);
        Map<Long,BillingLedger.Account> contracts=accounts.read(company);
        List<RepairReport.Line> care=repairs.read(company,null,month);
        var bySite=care.stream().collect(java.util.stream.Collectors.groupingBy(RepairReport.Line::project));

        // 검증을 통과한 계약만 같은 기준으로 집계한다. 분석 화면도 이 결과를 사용해 월별로 원장을 다시 읽지 않는다.
        var monthly=new HashMap<YearMonth,ContractMonth>();
        var firstMonth=YearMonth.of(month.getYear()-1,1);
        BigInteger due=ZERO, unpaid=ZERO, total=ZERO, base=ZERO, profit=ZERO, incurred=ZERO, payments=ZERO;
        long excluded=0;
        var sites=new ArrayList<Site>();
        for (var amounts:projects) {
            var p=amounts.project;
            incurred=incurred.add(amounts.incurred);
            payments=payments.add(amounts.payments);
            excluded+=amounts.excluded;
            var account=contracts.get(p.id);
            if (account==null && amounts.actual.signum()==0 && p.target==null && !bySite.containsKey(p.id)) continue;
            var row=site(p,account,amounts.actual,amounts.paid,
                    RepairReport.totals(bySite.getOrDefault(p.id,List.of())));
            sites.add(row);
            unpaid=unpaid.add(row.payable());
            if (!row.contracted()) continue;
            total=total.add(row.revenue);
            if (row.costed()) {
                base=base.add(row.profitBase());
                profit=profit.add(row.profit());
            }
            due=due.add(row.due());
            var original=YearMonth.from(account.contract().consentedAt());
            if (!original.isBefore(firstMonth) && !original.isAfter(month))
                monthly.merge(original,new ContractMonth(valueOf(account.contract().original()),ZERO,ZERO),ContractMonth::plus);
            for (var change:account.changes()) {
                var date=YearMonth.from(change.consentedAt());
                if (!date.isBefore(firstMonth) && !date.isAfter(month))
                    monthly.merge(date,new ContractMonth(ZERO,valueOf(change.delta()),ZERO),ContractMonth::plus);
            }
            for (var entry:account.entries()) {
                var date=YearMonth.from(entry.date());
                if (!date.isBefore(firstMonth) && !date.isAfter(month))
                    monthly.merge(date,new ContractMonth(ZERO,ZERO,valueOf(entry.signed())),ContractMonth::plus);
            }
        }
        sites.sort(Comparator.comparing(Site::below).reversed());
        var current=monthly.getOrDefault(month,ContractMonth.EMPTY);
        return new Summary(month,current.original,current.changes,current.receipts,payments,incurred,due,unpaid,total,base,
                profit,List.copyOf(sites),excluded,RepairReport.totals(care),company,Map.copyOf(monthly));
    }

    // 홈에서 같은 업체의 비보관 현장 전체를 이미 조회한 경우 추가 거래 조회가 필요 없다.
    public static Summary emptySummary(long company, YearMonth month) {
        return new Summary(month, ZERO, ZERO, ZERO, ZERO, ZERO, ZERO, ZERO, ZERO, ZERO, ZERO,
                List.of(), 0, RepairReport.totals(List.of()), company, Map.of());
    }
}
