package com.roofandwall.interior.finance.analytics;

import com.roofandwall.interior.finance.report.FinanceReportService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
public class OperationsAnalysis {
    private static final ZoneId SEOUL=ZoneId.of("Asia/Seoul");
    private final JdbcClient jdbc;

    public OperationsAnalysis(JdbcClient jdbc) { this.jdbc=jdbc; }

    public record Report(YearMonth month, Funnel funnel, List<Employee> employees, Quality quality) {}

    public record Funnel(int contacts, long quick, long pending, long quoted, long contracts, long review,
                         BigInteger revenue) {
        public String toQuote() { return rate(quoted,contacts); }
        public String toContract() { return rate(contracts,quoted); }
        public String overall() { return rate(contracts,contacts); }
    }

    public record Lead(LocalDate date, Long project, Long inquiry, String name, boolean quote,
                       boolean review, BigInteger revenue) {
        public boolean contracted() { return revenue.signum()>0; }
        public String stage() {
            if (review) return "계약 검토 필요";
            if (contracted()) return "계약";
            if (quote) return "견적 확정";
            return project==null ? "현장 미전환" : "현장 접수";
        }
        public String path() {
            if (project==null) return "/inquiries/"+inquiry;
            if (contracted() || review) return "/customers/"+project+"/contract";
            return quote ? "/customers/"+project+"/estimates" : "/customers?projectId="+project;
        }
    }

    public record Site(long id, String name) {}
    public record Employee(long id, String name, Funnel funnel, List<Lead> leads, List<Site> sites) {}
    private record Work(long id, String name, List<Lead> leads, List<Site> sites) {
        Work(long id,String name) { this(id,name,new ArrayList<>(),new ArrayList<>()); }
        Employee result() { return new Employee(id,name,summarize(leads),List.copyOf(leads),List.copyOf(sites)); }
    }

    public record Completion(long id, String name, LocalDate date, boolean affected) {}
    public record Repair(long id, long project, String name, String category, LocalDate received,
                         boolean repeat, boolean closed, Long days) {}
    public record Category(String name, int count, long repeat, long open) {}
    public record Quality(List<Completion> completions, long affected, List<Repair> repairs, long repeat,
                          long open, long timed, String averageDays, List<Category> categories) {
        public String defectRate() { return rate(affected,completions.size()); }
        public String repeatRate() { return rate(repeat,repairs.size()); }
    }

    private static String rate(long part,long total) {
        return total==0 ? "—" : BigDecimal.valueOf(part).movePointRight(2)
                .divide(BigDecimal.valueOf(total),1,RoundingMode.HALF_UP).toPlainString()+"%";
    }

    private static Funnel summarize(List<Lead> leads) {
        return new Funnel(leads.size(),leads.stream().filter(l -> l.inquiry!=null).count(),
                leads.stream().filter(l -> l.project==null).count(),leads.stream().filter(Lead::quote).count(),
                leads.stream().filter(Lead::contracted).count(),leads.stream().filter(Lead::review).count(),
                leads.stream().map(Lead::revenue).reduce(BigInteger.ZERO,BigInteger::add));
    }

    private static LocalDate day(OffsetDateTime time) {
        return time==null ? null : time.atZoneSameInstant(SEOUL).toLocalDate();
    }

    public Report read(long company, YearMonth month, FinanceReportService.Summary summary) {
        if (summary.companyId()!=company || !summary.month().equals(month))
            throw new IllegalArgumentException("업체와 조회 월이 일치하지 않습니다.");
        var start=month.atDay(1).atStartOfDay(SEOUL).toOffsetDateTime();
        var end=start.plusMonths(1);
        var accounts=new HashMap<Long,FinanceReportService.Site>();
        summary.sites().forEach(s -> accounts.put(s.id(),s));
        var people=new HashMap<Long,Work>();
        var unassigned=new Work(0,"미지정");
        people.put(null,unassigned);
        jdbc.sql("""
                SELECT id,display_name,active FROM interior_cms.staff_accounts WHERE company_id=:company
                """).param("company",company).query(r -> {
            long id=r.getLong(1);
            people.put(id,new Work(id,r.getString(2)+(r.getBoolean(3)?"":" · 비활성")));
        });
        // 전환된 빠른 상담은 원접수일로만 계산한다. 미전환 건과 현장 접수를 서로 배타적으로 합친다.
        var leads=new ArrayList<Lead>();
        jdbc.sql("""
                SELECT COALESCE(q.created_at,p.created_at) AS opened,p.id,q.id,c.name,p.name,c.manager_id,
                    e.project_id IS NOT NULL AS quoted
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN interior_cms.quick_inquiries q ON q.company_id=p.company_id AND q.project_id=p.id
                    AND q.customer_id=c.id
                LEFT JOIN (SELECT DISTINCT project_id FROM interior_cms.estimates
                           WHERE company_id=:company AND NOT archived AND confirmed_at IS NOT NULL
                             AND status IN ('CONFIRMED','SENT','ACCEPTED','CHANGES_REQUESTED','DECLINED')) e ON e.project_id=p.id
                WHERE p.company_id=:company AND COALESCE(q.created_at,p.created_at)>=:start
                      AND COALESCE(q.created_at,p.created_at)<:end
                UNION ALL
                SELECT q.created_at,NULL,q.id,c.name,NULL,c.manager_id,FALSE
                FROM interior_cms.quick_inquiries q
                JOIN interior_cms.customers c ON c.company_id=q.company_id AND c.id=q.customer_id AND NOT c.archived
                WHERE q.company_id=:company AND q.project_id IS NULL AND q.created_at>=:start AND q.created_at<:end
                ORDER BY 1 DESC,2,3
                """).param("company",company).param("start",start).param("end",end).query(r -> {
            Long project=r.getObject(2,Long.class);
            var site=accounts.get(project);
            boolean valid=site!=null && site.contracted();
            var lead=new Lead(day(r.getObject(1,OffsetDateTime.class)),project,r.getObject(3,Long.class),
                    r.getString(4)+(project==null?"":" · "+r.getString(5)),valid || r.getBoolean(7),
                    site!=null && site.review(),valid ? site.revenue() : BigInteger.ZERO);
            leads.add(lead);
            people.getOrDefault(r.getObject(6,Long.class),unassigned).leads.add(lead);
        });
        jdbc.sql("""
                SELECT p.id,c.name,p.name,a.manager_id FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN interior_cms.project_assignments a ON a.company_id=p.company_id AND a.project_id=p.id
                WHERE p.company_id=:company AND p.status NOT IN ('COMPLETED','CANCELLED') AND NOT p.on_hold
                ORDER BY p.id DESC
                """).param("company",company).query(r -> {
            var owner=people.getOrDefault(r.getObject(4,Long.class),unassigned);
            owner.sites.add(new Site(r.getLong(1),r.getString(2)+" · "+r.getString(3)));
        });
        var employees=people.values().stream().filter(w -> !w.leads.isEmpty() || !w.sites.isEmpty())
                .map(Work::result).sorted(Comparator.comparing((Employee e) -> e.id==0)
                        .thenComparing(e -> -e.funnel.contacts).thenComparing(Employee::name)
                        .thenComparingLong(Employee::id)).toList();
        return new Report(month,summarize(leads),employees,quality(company,start,end));
    }

    private Quality quality(long company,OffsetDateTime start,OffsetDateTime end) {
        var completed=new LinkedHashMap<Long,Completion>();
        var repairs=new ArrayList<Repair>();
        // 준공한 달의 현장과 접수한 달의 A/S는 서로 다른 모집단이다. A/S가 없는 준공 현장도 남긴다.
        jdbc.sql("""
                SELECT p.id,c.name,p.name,i.finished,r.id,r.category,r.received_date,r.status,r.closed_at,b.id
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN (SELECT project_id,MIN(completed_at) AS finished FROM interior_cms.completion_inspections
                           WHERE company_id=:company AND status='COMPLETED' AND approved_at IS NOT NULL
                           GROUP BY project_id) i ON i.project_id=p.id
                LEFT JOIN interior_cms.after_service_requests r ON r.company_id=p.company_id AND r.project_id=p.id
                    AND r.created_by IS NOT NULL AND r.request_key IS NOT NULL
                LEFT JOIN interior_cms.after_service_requests b ON b.company_id=r.company_id AND b.project_id=r.project_id
                    AND b.id=r.previous_request_id AND b.status='CLOSED' AND b.id<>r.id AND b.received_date<=r.received_date
                WHERE p.company_id=:company AND ((i.finished>=:start AND i.finished<:end)
                    OR (r.received_date>=:first AND r.received_date<:next))
                ORDER BY r.received_date DESC NULLS LAST,r.id DESC,p.id
                """).param("company",company).param("start",start).param("end",end)
                .param("first",start.toLocalDate()).param("next",end.toLocalDate()).query(r -> {
            long project=r.getLong(1);
            String name=r.getString(2)+" · "+r.getString(3);
            LocalDate finish=day(r.getObject(4,OffsetDateTime.class));
            LocalDate received=r.getObject(7,LocalDate.class);
            if (within(finish,start,end)) {
                var prior=completed.get(project);
                boolean affected=received!=null && !received.isBefore(finish);
                if (prior==null || (!prior.affected && affected))
                    completed.put(project,new Completion(project,name,finish,affected));
            }
            if (!within(received,start,end)) return;
            String category=r.getString(6);
            boolean closed="CLOSED".equals(r.getString(8));
            LocalDate closedOn=day(r.getObject(9,OffsetDateTime.class));
            Long days=closed && closedOn!=null && !closedOn.isBefore(received)
                    ? ChronoUnit.DAYS.between(received,closedOn) : null;
            repairs.add(new Repair(r.getLong(5),project,name,category==null || category.isBlank()?"미분류":category.strip(),
                    received,r.getObject(10)!=null,closed,days));
        });
        var categories=repairs.stream().collect(Collectors.groupingBy(Repair::category)).entrySet().stream()
                .map(e -> new Category(e.getKey(),e.getValue().size(),e.getValue().stream().filter(Repair::repeat).count(),
                        e.getValue().stream().filter(r -> !r.closed).count()))
                .sorted(Comparator.comparingInt(Category::count).reversed().thenComparing(Category::name)).toList();
        var times=repairs.stream().filter(r -> r.days!=null).mapToLong(Repair::days).summaryStatistics();
        String average=times.getCount()==0 ? "—" : BigDecimal.valueOf(times.getSum())
                .divide(BigDecimal.valueOf(times.getCount()),1,RoundingMode.HALF_UP).toPlainString()+"일";
        return new Quality(List.copyOf(completed.values()),completed.values().stream().filter(Completion::affected).count(),
                List.copyOf(repairs),repairs.stream().filter(Repair::repeat).count(),repairs.stream().filter(r -> !r.closed).count(),
                times.getCount(),average,categories);
    }

    private static boolean within(LocalDate date, OffsetDateTime start, OffsetDateTime end) {
        return date!=null && !date.isBefore(start.toLocalDate()) && date.isBefore(end.toLocalDate());
    }
}
