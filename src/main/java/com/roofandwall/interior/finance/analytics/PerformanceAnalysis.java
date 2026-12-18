package com.roofandwall.interior.finance.analytics;

import com.roofandwall.interior.finance.report.FinanceReportService.ContractMonth;
import com.roofandwall.interior.finance.report.FinanceReportService.Site;
import com.roofandwall.interior.finance.report.FinanceReportService.Summary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

import static java.math.BigInteger.ZERO;

@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class PerformanceAnalysis {
    private final JdbcClient jdbc;

    public PerformanceAnalysis(JdbcClient jdbc) { this.jdbc=jdbc; }

    public record Figures(BigInteger contracts,BigInteger receipts,BigInteger costs) {
        static final Figures EMPTY=new Figures(ZERO,ZERO,ZERO);
        Figures plus(Figures other) {
            return new Figures(contracts.add(other.contracts),receipts.add(other.receipts),costs.add(other.costs));
        }
    }

    public record Metric(String code,String label,BigInteger value,BigInteger previous,BigInteger yearAgo,
                         BigInteger cumulative,BigInteger priorCumulative) {
        public BigInteger monthlyChange() { return value.subtract(previous); }
        public BigInteger annualChange() { return value.subtract(yearAgo); }
        public BigInteger cumulativeChange() { return cumulative.subtract(priorCumulative); }
    }
    public record Bar(String code,BigInteger amount,BigDecimal bottom,BigDecimal height) {}
    public record Column(YearMonth month,Figures figures,List<Bar> bars) {
        public String label() { return month.getYear()+"년 "+month.getMonthValue()+"월"; }
    }
    public record Chart(List<Column> columns,BigInteger high,BigInteger low,BigDecimal zero) {
        public boolean empty() { return high.signum()==0 && low.signum()==0; }
    }

    public record QuoteComparison(int count,BigInteger amount,BigInteger cost) {
        public BigInteger difference() { return amount.subtract(cost); }
        public String margin() {
            return new BigDecimal(difference()).movePointRight(2)
                    .divide(new BigDecimal(amount),2,RoundingMode.HALF_UP).toPlainString()+"%";
        }
        private QuoteComparison add(QuoteComparison other) {
            return new QuoteComparison(count+other.count,amount.add(other.amount),cost.add(other.cost));
        }
    }
    /** 현장과 공종이 모두 일치해야 예산 비교에 넣는다. 예산 0원과 미등록은 구별한다. */
    public record TradeSite(long id,String name,BigInteger budget,BigInteger actual,QuoteComparison quote) {
        public boolean compared() { return budget!=null && actual!=null; }
        public BigInteger difference() { return compared()?budget.subtract(actual):null; }
    }
    public record Trade(String name,List<TradeSite> sites,BigInteger actual,BigInteger comparable,BigInteger budget,
                        BigInteger unused,int count,int over,QuoteComparison quote) {
        public BigInteger difference() { return budget.subtract(comparable); }
        public BigInteger withoutBudget() { return actual.subtract(comparable); }
        public String execution() {
            if (count==0) return "비교 자료 없음";
            if (budget.signum()==0) return "예산 0원";
            return new BigDecimal(comparable).movePointRight(2)
                    .divide(new BigDecimal(budget),1,RoundingMode.HALF_UP).toPlainString()+"%";
        }
    }
    public record Report(YearMonth month,List<Metric> metrics,Chart chart,Summary summary,List<Site> sites,
                         List<Trade> trades) {
        public String won(BigInteger n) { return n==null?"—":String.format(Locale.KOREA,"%,d원",n); }
        public String change(BigInteger n) { return (n.signum()>0?"+":"")+won(n); }
        public long losses() { return sites.stream().filter(s->s.profit().signum()<0).count(); }
        public long eligible() { return sites.stream().filter(Site::costed).count(); }
        public BigInteger totalCost() { return trades.stream().map(Trade::actual).reduce(ZERO,BigInteger::add); }
        public BigInteger unmatched() { return trades.stream().map(Trade::withoutBudget).reduce(ZERO,BigInteger::add); }
        public String yearRange() { return month.getMonthValue()==1?"1월":"1~"+month.getMonthValue()+"월"; }
    }

    public Report read(long company,YearMonth month,Summary summary) {
        if (summary.companyId()!=company || !summary.month().equals(month))
            throw new IllegalArgumentException("업체와 조회 월이 일치하지 않습니다.");
        var first=YearMonth.of(month.getYear()-1,1);
        var costs=priorCosts(company,first,month);
        var months=new TreeMap<YearMonth,Figures>();
        Figures current=Figures.EMPTY, prior=Figures.EMPTY;
        for (var m=first; !m.isAfter(month); m=m.plusMonths(1)) {
            var flow=summary.contractMonths().getOrDefault(m,ContractMonth.EMPTY);
            var figures=new Figures(flow.contracted(),flow.receipts(),m.equals(month)?summary.incurred():costs.getOrDefault(m,ZERO));
            months.put(m,figures);
            if (m.getYear()==month.getYear()) current=current.plus(figures);
            else if (m.getMonthValue()<=month.getMonthValue()) prior=prior.plus(figures);
        }
        var target=months.get(month);
        var previous=months.get(month.minusMonths(1));
        var last=months.get(month.minusYears(1));
        var metrics=List.of(
                new Metric("contracts","계약 순증액",target.contracts,previous.contracts,last.contracts,current.contracts,prior.contracts),
                new Metric("receipts","계약 실입금",target.receipts,previous.receipts,last.receipts,current.receipts,prior.receipts),
                new Metric("costs","발생 원가",target.costs,previous.costs,last.costs,current.costs,prior.costs));
        var sites=summary.sites().stream().sorted(Comparator.comparingInt(PerformanceAnalysis::priority)
                .thenComparing(PerformanceAnalysis::compareMargins).thenComparingLong(Site::id)).toList();
        return new Report(month,metrics,chart(months.tailMap(month.minusMonths(11))),summary,sites,trades(company));
    }

    private static int priority(Site site) {
        if (!site.costed()) return 3;
        return site.profit().signum()<0 ? 0 : site.below()?1:2;
    }

    private static int compareMargins(Site a,Site b) {
        return a.profit().multiply(b.profitBase()).compareTo(b.profit().multiply(a.profitBase()));
    }

    private static BigDecimal percentage(BigInteger part,BigInteger total) {
        return new BigDecimal(part).movePointRight(2).divide(new BigDecimal(total),4,RoundingMode.HALF_UP);
    }

    private static Bar bar(String code,BigInteger amount,BigInteger low,BigInteger range) {
        return new Bar(code,amount,percentage(amount.min(ZERO).subtract(low),range),percentage(amount.abs(),range));
    }

    private static Chart chart(SortedMap<YearMonth,Figures> months) {
        BigInteger minimum=ZERO,maximum=ZERO;
        for (var f:months.values()) {
            minimum=minimum.min(f.contracts).min(f.receipts).min(f.costs);
            maximum=maximum.max(f.contracts).max(f.receipts).max(f.costs);
        }
        var range=maximum.subtract(minimum).max(BigInteger.ONE);
        var columns=new ArrayList<Column>();
        for (var e:months.entrySet()) {
            var f=e.getValue();
            columns.add(new Column(e.getKey(),f,List.of(bar("contracts",f.contracts,minimum,range),
                    bar("receipts",f.receipts,minimum,range),bar("costs",f.costs,minimum,range))));
        }
        return new Chart(List.copyOf(columns),maximum,minimum,percentage(minimum.negate(),range));
    }

    private static final String COST_SCOPE="""
            FROM interior_cms.project_costs x
            JOIN interior_cms.construction_projects p ON p.company_id=x.company_id AND p.id=x.project_id
            JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
            WHERE x.company_id=:company AND x.voided_at IS NULL AND x.created_by IS NOT NULL AND x.supply_amount>0
            """;

    private Map<YearMonth,BigInteger> priorCosts(long company,YearMonth first,YearMonth selected) {
        var amounts=new HashMap<YearMonth,BigInteger>();
        jdbc.sql("""
                SELECT EXTRACT(YEAR FROM x.incurred_date),EXTRACT(MONTH FROM x.incurred_date),SUM(x.supply_amount)
                """+COST_SCOPE+"""
                AND x.incurred_date>=:since AND x.incurred_date<:until
                GROUP BY EXTRACT(YEAR FROM x.incurred_date),EXTRACT(MONTH FROM x.incurred_date)
                """).param("company",company).param("since",first.atDay(1)).param("until",selected.atDay(1))
                .query(r->{amounts.put(YearMonth.of(r.getInt(1),r.getInt(2)),r.getBigDecimal(3).toBigIntegerExact());});
        return amounts;
    }

    private record TradeKey(String name,long site) {}

    private List<Trade> trades(long company) {
        var rows=new LinkedHashMap<TradeKey,TradeSite>();
        var exactCosts=new HashMap<TradeKey,BigInteger>();
        jdbc.sql("""
                SELECT COALESCE(NULLIF(TRIM(x.process_name),''),'미지정'),p.id,c.name,p.name,SUM(x.supply_amount),
                  SUM(CASE WHEN x.process_name=TRIM(x.process_name) AND x.process_name<>'' THEN x.supply_amount ELSE 0 END)
                """+COST_SCOPE+"""
                GROUP BY COALESCE(NULLIF(TRIM(x.process_name),''),'미지정'),p.id,c.name,p.name
                """).param("company",company).query(r->{
            var key=new TradeKey(r.getString(1),r.getLong(2));
            rows.put(key,new TradeSite(key.site,r.getString(3)+" · "+r.getString(4),null,r.getBigDecimal(5).toBigIntegerExact(),null));
            exactCosts.put(key,r.getBigDecimal(6).toBigIntegerExact());
        });
        // 견적 품목의 합계와 원가를 따로 집계해 품목 수만큼 원가가 중복되지 않게 한다.
        jdbc.sql("""
                SELECT i.process_name,p.id,c.name,p.name,i.amount,SUM(q.amount)
                FROM interior_cms.project_budget_items i
                JOIN interior_cms.project_budgets b ON b.company_id=i.company_id AND b.id=i.budget_id
                JOIN interior_cms.estimates e ON e.company_id=b.company_id AND e.project_id=b.project_id AND e.id=b.estimate_id
                JOIN interior_cms.construction_projects p ON p.company_id=b.company_id AND p.id=b.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN interior_cms.estimate_items q ON q.company_id=e.company_id AND q.estimate_id=e.id
                  AND q.category=i.process_name AND e.confirmed_at IS NOT NULL AND NOT e.archived
                  AND e.status IN ('CONFIRMED','SENT','ACCEPTED')
                WHERE i.company_id=:company
                GROUP BY i.process_name,p.id,c.name,p.name,i.amount
                """).param("company",company).query(r->{
            var key=new TradeKey(r.getString(1),r.getLong(2));
            var actual=rows.get(key);
            var amount=r.getBigDecimal(6);
            var cost=exactCosts.getOrDefault(key,ZERO);
            var quote=amount!=null && amount.signum()>0 && cost.signum()>0
                    ?new QuoteComparison(1,amount.toBigIntegerExact(),cost):null;
            rows.put(key,new TradeSite(key.site,r.getString(3)+" · "+r.getString(4),
                    BigInteger.valueOf(r.getLong(5)),actual==null?null:actual.actual,quote));
        });
        var groups=rows.entrySet().stream().collect(Collectors.groupingBy(e->e.getKey().name,
                Collectors.mapping(Map.Entry::getValue,Collectors.toList())));
        return groups.entrySet().stream().map(e->trade(e.getKey(),e.getValue()))
                .sorted(Comparator.comparing(Trade::actual).reversed().thenComparing(Trade::name)).toList();
    }

    private static Trade trade(String name,List<TradeSite> items) {
        var actual=ZERO;
        var comparable=ZERO;
        var budget=ZERO;
        var unused=ZERO;
        QuoteComparison quote=null;
        int count=0,over=0;
        for (var item:items) {
            if (item.quote!=null) quote=quote==null?item.quote:quote.add(item.quote);
            if (item.actual!=null) actual=actual.add(item.actual);
            if (item.compared()) {
                comparable=comparable.add(item.actual);
                budget=budget.add(item.budget);
                count++;
                if (item.difference().signum()<0) over++;
            } else if (item.budget!=null) unused=unused.add(item.budget);
        }
        items.sort(Comparator.comparing(TradeSite::difference,Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(TradeSite::id));
        return new Trade(name,List.copyOf(items),actual,comparable,budget,unused,count,over,quote);
    }
}
