package com.roofandwall.interior.briefing;

import com.roofandwall.interior.care.CareBoard;
import com.roofandwall.interior.finance.report.FinanceReportService;
import com.roofandwall.interior.operations.OperationsBoard;
import com.roofandwall.interior.work.WorkBoardService.Board;
import com.roofandwall.interior.work.WorkCase;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class BriefingService {
    private final JdbcClient jdbc;

    public BriefingService(JdbcClient jdbc) { this.jdbc = jdbc; }

    // 순서가 홈의 우선순위다. 금액과 날짜는 업무 원장에서 계산하며 모델 응답으로 대체하지 않는다.
    public enum Topic {
        URGENT("긴급 A/S","긴급 건의 담당자와 방문 일정을 먼저 확인하세요.",true,"REPAIR"),
        REPAIR_LATE("A/S 기한 초과","처리 결과를 확인하고 고객과 후속 일정을 조율하세요.",true,"REPAIR"),
        TASK_LATE("내 업무 기한 초과","기한이 지난 업무의 진행 상황을 기록하세요.",true,null),
        LONG_DUE("장기 미수금","미수 내역을 대조하고 고객과 입금 일정을 확인하세요.",true,"RECEIVABLE"),
        DELAY("공사 지연","지연 공정과 다음 공정의 일정을 확인하세요.",true,"WORK_LOG"),
        REPEAT("하자 재발","이전 조치 내용과 재접수 사유를 함께 점검하세요.",true,"REPAIR"),
        OVER_BUDGET("원가 초과","공종별 예산과 실제 비용을 대조하세요.",true,null),
        MARGIN("목표 이익률 미달","예상 이익에 영향을 준 원가와 변경 계약을 확인하세요.",true,null),
        LOSS("예상 적자","등록한 계약·추가 공사·원가 내역을 확인하세요.",true,null),
        DUE("입금 지연","미수 회차와 실제 입금 여부를 확인하세요.",true,"RECEIVABLE"),
        QUOTE("견적 회신 대기","발송한 견적에 대해 고객 의견을 확인하세요.",true,"ESTIMATE"),
        CONTACT("연락 누락 가능성","최근 상담 기록을 읽고 다음 연락을 계획하세요.",true,"CONSULTATION"),
        VISIT("오늘 A/S 방문","방문 시간과 준비할 자재를 확인하세요.",false,"REPAIR"),
        FINISH("오늘 준공 예정","마지막 공정과 인수인계 준비 사항을 확인하세요.",false,"COMPLETION"),
        REVIEW("준공 승인 대기","점검표를 검토하고 보완 또는 승인을 기록하세요.",false,null),
        TASK("내 오늘 업무","오늘 처리할 업무를 기한 순서로 확인하세요.",false,null);

        public final String label, suggestion, draft;
        public final boolean risk;
        Topic(String label, String suggestion, boolean risk, String draft) {
            this.label=label;
            this.suggestion=suggestion;
            this.risk=risk;
            this.draft=draft;
        }
        public String key() { return name().toLowerCase(Locale.ROOT); }
    }

    public record Action(Topic topic, String subject, String detail, String path, Long project, Long recordId) {
        Action(Topic topic,String subject,String detail,String path,Long project) {
            this(topic,subject,detail,path,project,null);
        }
        public String draftPath() {
            if (project==null || topic.draft==null || ("REPAIR".equals(topic.draft) && recordId==null)) return null;
            return "/drafts?projectId="+project+"&kind="+topic.draft+(recordId==null ? "" : "&recordId="+recordId);
        }
    }
    public record Bucket(Topic topic, List<Action> rows) {
        public int count() { return rows.size(); }
    }
    public record Digest(List<Bucket> groups) {
        public List<Bucket> highlights() { return groups.stream().limit(3).toList(); }
        public boolean hasRisks() { return groups.stream().anyMatch(g -> g.topic.risk); }
        public List<Bucket> select(String filter) {
            return groups.stream().filter(g -> "all".equals(filter) || g.topic.key().equals(filter)
                    || ("risk".equals(filter) && g.topic.risk)).toList();
        }
        public String recommendation() {
            return groups.isEmpty() ? "지금 확인할 항목이 없습니다. 오늘 일정을 살펴보세요."
                    : groups.getFirst().topic.suggestion;
        }
        // AI 요청에는 고정된 분류명과 개수만 전송한다. 현장명, 고객 입력과 금액은 포함하지 않는다.
        public String counts() {
            return groups.stream().map(g -> g.topic.label+" "+g.count()+"건").collect(Collectors.joining("\n"));
        }
    }

    public Digest build(long company, Board board, FinanceReportService.Summary finance, boolean admin) {
        var rows = new ArrayList<Action>();
        LocalDate today = board.asOf().toLocalDate();
        var sites = new HashMap<Long,WorkCase>();
        for (var site : board.cases()) if (site.projectId()!=null) sites.put(site.projectId(),site);
        for (var alert : board.alerts()) {
            if ("기한 초과".equals(alert.label()) || "오늘 업무".equals(alert.label())) {
                var type="기한 초과".equals(alert.label()) ? Topic.TASK_LATE : Topic.TASK;
                rows.add(new Action(type,alert.subject(),alert.detail(),alert.path(),null));
            }
        }
        care(rows,board.care(),today,admin);
        for (var row : board.operations().rows(OperationsBoard.Group.DELAY)) {
            if (row.site().open() && !row.site().held())
                rows.add(new Action(Topic.DELAY,row.site().label(),row.detail(),row.path(),row.site().projectId()));
        }
        // 같은 현장의 미납 회차가 여러 건이면 가장 이른 회차 하나로 안내한다.
        var seen = new HashSet<Long>();
        for (var due : board.collections().late()) {
            if (!seen.add(due.projectId())) continue;
            long days = ChronoUnit.DAYS.between(due.date(),today);
            rows.add(new Action(days>=30 ? Topic.LONG_DUE : Topic.DUE,due.subject(),
                    due.name()+" · "+days+"일 지연 · 해당 회차 "+due.balance(),due.path(),due.projectId()));
        }
        contact(rows,board);
        if (!sites.isEmpty()) recurrences(rows,company,today,sites);
        if (finance!=null && finance.companyId()==company) costs(rows,company,finance);
        var groups = rows.stream().collect(Collectors.groupingBy(Action::topic,
                () -> new EnumMap<>(Topic.class),Collectors.toList()));
        return new Digest(groups.entrySet().stream().map(g -> new Bucket(g.getKey(),g.getValue())).toList());
    }

    private void care(List<Action> rows, CareBoard.Report report, LocalDate today, boolean admin) {
        addCare(rows,report,CareBoard.Group.URGENT,Topic.URGENT);
        addCare(rows,report,CareBoard.Group.OVERDUE,Topic.REPAIR_LATE);
        addCare(rows,report,CareBoard.Group.VISIT,Topic.VISIT);
        if (admin) addCare(rows,report,CareBoard.Group.REVIEW,Topic.REVIEW);
        for (var item : report.rows(CareBoard.Group.UPCOMING)) {
            if (today.equals(item.date())) rows.add(new Action(Topic.FINISH,item.site().label(),item.detail(),
                    item.path(),item.site().projectId()));
        }
    }

    private void addCare(List<Action> rows, CareBoard.Report report, CareBoard.Group group, Topic topic) {
        for (var item : report.rows(group))
            rows.add(new Action(topic,item.site().label(),item.detail(),item.path(),item.site().projectId(),item.repairId()));
    }

    private void contact(List<Action> rows, Board board) {
        for (var c : board.cases()) {
            if (c.held() || !Set.of("CONSULTATION","SURVEY_SCHEDULED","ESTIMATING").contains(c.status())) continue;
            var latest = c.contact()==null || c.received().isAfter(c.contact()) ? c.received() : c.contact();
            boolean awaiting = c.quoted()!=null && c.quoted().isAfter(latest);
            var reference = awaiting ? c.quoted() : latest;
            long days = ChronoUnit.DAYS.between(reference,board.asOf());
            if (days < (awaiting ? 5 : 7)) continue;
            rows.add(new Action(awaiting ? Topic.QUOTE : Topic.CONTACT,c.label(),
                    reference.toLocalDate()+(awaiting ? " 견적 발송" : " 마지막 접수·상담·회신")+" · "+days+"일 경과",
                    c.path(),c.projectId()));
        }
    }

    private void recurrences(List<Action> rows, long company, LocalDate today, Map<Long,WorkCase> sites) {
        jdbc.sql("""
                SELECT r.project_id,COUNT(*) AS occurrences,MAX(r.received_date) AS latest
                FROM interior_cms.after_service_requests r
                JOIN interior_cms.after_service_requests prior ON prior.company_id=r.company_id
                    AND prior.project_id=r.project_id AND prior.id=r.previous_request_id
                    AND prior.status='CLOSED' AND prior.id<>r.id AND prior.received_date<=r.received_date
                WHERE r.company_id=:company AND r.received_date BETWEEN :start AND :today
                    AND r.created_by IS NOT NULL AND r.request_key IS NOT NULL
                GROUP BY r.project_id ORDER BY latest DESC,r.project_id
                """).param("company",company).param("start",today.minusDays(89)).param("today",today)
                .query(r -> {
                    var site=sites.get(r.getLong(1));
                    if (site!=null) rows.add(new Action(Topic.REPEAT,site.label(),"최근 90일 재접수 "+r.getLong(2)
                            +"건 · 최근 "+r.getString(3),"/customers/"+site.projectId()+"/repairs",site.projectId()));
                });
    }

    private void costs(List<Action> rows, long company, FinanceReportService.Summary finance) {
        var budgets = new HashMap<Long,BigInteger>();
        jdbc.sql("""
                SELECT b.project_id,SUM(i.amount)
                FROM interior_cms.project_budgets b JOIN interior_cms.project_budget_items i
                    ON i.company_id=b.company_id AND i.budget_id=b.id
                WHERE b.company_id=:company GROUP BY b.project_id
                """).param("company",company).query(r -> {
                    budgets.put(r.getLong(1),r.getBigDecimal(2).toBigIntegerExact());
                });
        for (var site : finance.sites()) {
            var path="/customers/"+site.id()+"/profit";
            var budget=budgets.get(site.id());
            if (budget!=null && site.actual().compareTo(budget)>0)
                rows.add(new Action(Topic.OVER_BUDGET,site.name(),
                        "예산 대비 %,d원 초과".formatted(site.actual().subtract(budget)),path,site.id()));
            if (site.below()) rows.add(new Action(Topic.MARGIN,site.name(),
                    "목표 "+site.target().stripTrailingZeros().toPlainString()+"% · 현재 "+site.margin(),path,site.id()));
            else if (site.costed() && site.profit().signum()<0)
                rows.add(new Action(Topic.LOSS,site.name(),"예상 이익률 "+site.margin(),path,site.id()));
        }
    }
}
