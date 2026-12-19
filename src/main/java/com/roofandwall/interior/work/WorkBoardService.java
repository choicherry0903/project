package com.roofandwall.interior.work;

import com.roofandwall.interior.billing.CollectionBoard;
import com.roofandwall.interior.care.CareBoard;
import com.roofandwall.interior.operations.OperationsBoard;
import com.roofandwall.interior.tasks.TaskItem;
import com.roofandwall.interior.tasks.TaskService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

@Service
public class WorkBoardService {
    public static final int FOLLOW_UP_DAYS = 3;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy년 M월 d일 EEEE", Locale.KOREAN);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("MM.dd HH:mm");
    private static final Set<String> FOLLOW_UP_STATUSES = Set.of("CONSULTATION", "SURVEY_SCHEDULED", "ESTIMATING");
    private final WorkRepository repository;
    private final TaskService tasks;
    private final Clock clock;
    private final CollectionBoard collections;
    private final OperationsBoard operations;
    private final CareBoard care;

    public WorkBoardService(WorkRepository repository, TaskService tasks, CollectionBoard collections,
                            OperationsBoard operations, CareBoard care, Clock clock) {
        this.care = care;
        this.repository = repository;
        this.tasks = tasks;
        this.clock = clock;
        this.collections = collections;
        this.operations = operations;
    }

    public record Alert(String key, String label, String subject, String path, String detail, boolean read) {
        private Alert(String key, String label, String subject, String path, String detail) {
            this(key, label, subject, path, detail, false);
        }

        private Alert asRead() { return new Alert(key, label, subject, path, detail, true); }

        public boolean urgent() {
            return switch (label) {
                case "기한 초과", "입금 지연", "공사 지연", "입고 지연", "미해결 문제", "긴급 A/S", "A/S 기한 초과" -> true;
                default -> false;
            };
        }
    }

    public record Board(String day, List<TaskItem> work, long today, long overdue, List<WorkCase> incoming,
                        List<WorkCase> unassigned, List<Alert> alerts, CollectionBoard.Summary collections,
                        OperationsBoard.Report operations, CareBoard.Report care,
                        LocalDateTime asOf, List<WorkCase> cases) {
        public long unread() { return alerts.stream().filter(a -> !a.read()).count(); }
        public long incomingCount() { return incoming.size(); }
        public long unassignedCount() { return unassigned.size(); }
        public boolean hasProjects() { return WorkBoardService.hasProjects(cases); }
    }

    public String todayLabel() {
        return DAY.format(java.time.LocalDate.now(clock));
    }

    // 미전환 상담은 현장이 아니다. 보류·완료·담당 미지정 현장은 모두 수금과 경영 집계에 포함한다.
    private static boolean hasProjects(List<WorkCase> cases) {
        return cases.stream().anyMatch(site -> site.projectId() != null);
    }

    // 업무 탭은 표시할 목록만 가져오고, 나머지는 건수만 집계한다.
    public record WorkList(List<TaskItem> work, long today, long overdue, List<WorkCase> incoming,
                           List<WorkCase> unassigned, long incomingCount, long unassignedCount,
                           boolean noVisibleCases) {}

    @Transactional(readOnly = true)
    public WorkList workList(long company, long staff, boolean mine, String view) {
        var now = LocalDateTime.now(clock);
        Long assignee = mine ? staff : null;
        if ("new".equals(view) || "unassigned".equals(view)) {
            var cases = repository.listCases(company, now.toLocalDate());
            var counts = tasks.dashboardCounts(company, assignee, now);
            return withCases(List.of(), counts.today(), counts.overdue(), cases, now);
        }
        var counts = repository.caseCounts(company, now.toLocalDate());
        // VISIBLE_TASKS always belongs to a visible project or an unconverted inquiry.
        if (counts.total() == 0) return new WorkList(List.of(), 0, 0, List.of(), List.of(), 0, 0, true);
        var all = tasks.forDashboard(company, "done".equals(view), assignee);
        var selected = selectTasks(all, view, now);
        return new WorkList(selected.work(), selected.today(), selected.overdue(), List.of(), List.of(),
                counts.incoming(), counts.unassigned(), false);
    }

    @Transactional(readOnly = true)
    public CollectionBoard.Summary collections(long company, long staff) {
        return collections.summary(company, staff, java.time.LocalDate.now(clock));
    }

    @Transactional(readOnly = true)
    public OperationsBoard.Report operations(long company, long staff) {
        return operations.summary(company, staff, java.time.OffsetDateTime.now(clock), repository.projects(company));
    }

    @Transactional(readOnly = true)
    public CareBoard.Report care(long company, long staff) {
        return care.summary(company, staff, java.time.LocalDate.now(clock), repository.projects(company));
    }

    @Transactional(readOnly = true)
    public Board board(long company, long staff, boolean mine, String view) {
        return build(company, staff, mine, view, Optional.empty());
    }

    @Transactional(readOnly = true)
    public Board overview(long company, long staff, Optional<List<Alert>> taskAlerts) {
        // 현황 조각은 업무 목록을 렌더링하지 않는다. 캐시가 없을 때에도 본인 미완료 건만 필요하다.
        return build(company, staff, true, "open", taskAlerts);
    }

    private Board build(long company, long staff, boolean mine, String view, Optional<List<Alert>> cached) {
        var now = LocalDateTime.now(clock);
        var cases = repository.cases(company);
        if (cases.isEmpty()) return emptyBoard(company, staff);
        List<TaskItem> all = cached.isPresent() ? List.of() : tasks.forDashboard(company, "done".equals(view), mine ? staff : null);
        var selected = selectTasks(all, view, now);
        var list = withCases(selected.work(), selected.today(), selected.overdue(), cases, now);
        var summary = hasProjects(cases) ? collections.summary(company, staff, now.toLocalDate())
                : CollectionBoard.Summary.empty();
        var progress = operations.summary(company, staff, now.atZone(clock.getZone()).toOffsetDateTime(), cases);
        var aftercare = care.summary(company,staff,now.toLocalDate(),cases);
        var personal = cached.orElseGet(() -> taskAlerts(company, staff, now, all));
        var alerts = collect(company, staff, now, personal, cases, list.unassigned(), summary, progress, aftercare);
        return new Board(DAY.format(now), list.work(), list.today(), list.overdue(), list.incoming(), list.unassigned(), alerts,
                summary,progress,aftercare,now,cases);
    }

    // No second round trip for a workspace with no active records. Let each module
    // produce its normal empty filters and labels, without fabricating any data.
    Board emptyBoard(long company, long staff) {
        var now = LocalDateTime.now(clock);
        var progress = operations.summary(company, staff, now.atZone(clock.getZone()).toOffsetDateTime(), List.of());
        var aftercare = care.summary(company, staff, now.toLocalDate(), List.of());
        return new Board(DAY.format(now), List.of(), 0, 0, List.of(), List.of(), List.of(),
                CollectionBoard.Summary.empty(), progress, aftercare, now, List.of());
    }

    private record SelectedTasks(List<TaskItem> work, long today, long overdue) {}

    private static SelectedTasks selectTasks(List<TaskItem> all, String view, LocalDateTime now) {
        long today = 0, overdue = 0;
        var work = new ArrayList<TaskItem>();
        for (var task : all) {
            if (task.completed()) {
                if ("done".equals(view)) work.add(task);
                continue;
            }
            boolean dueToday = isToday(task.dueAt(), now);
            boolean late = task.dueAt().isBefore(now);
            if (dueToday) today++;
            if (late) overdue++;
            boolean visible = switch (view) {
                case "today" -> dueToday;
                case "late" -> late;
                case "done" -> false;
                default -> true;
            };
            if (visible) work.add(task);
        }
        if ("done".equals(view)) work.sort(Comparator.comparing(TaskItem::completedAt).reversed());
        return new SelectedTasks(List.copyOf(work), today, overdue);
    }

    private static WorkList withCases(List<TaskItem> work, long today, long overdue,
                                      List<WorkCase> cases, LocalDateTime now) {
        var incoming = cases.stream().filter(c -> isToday(c.received(), now)).toList();
        var missing = cases.stream().filter(c -> c.open() && !c.missing().isEmpty()).toList();
        return new WorkList(work, today, overdue, incoming, missing, incoming.size(), missing.size(), false);
    }

    private static boolean isToday(LocalDateTime value, LocalDateTime now) {
        return value.toLocalDate().equals(now.toLocalDate());
    }

    // 작업 변경·기한 경과·새 상담으로 상황이 달라지면 확인 상태도 독립적으로 관리한다.
    static List<Alert> taskAlerts(long company, long staff, LocalDateTime now, List<TaskItem> all) {
        String prefix = "work:" + company + ":" + staff + ":";
        var alerts = new ArrayList<Alert>();
        for (var task : all) {
            if (task.completed() || task.assigneeId() != staff) continue;
            boolean late = task.dueAt().isBefore(now);
            if (!late && !isToday(task.dueAt(), now)) continue;
            String key = prefix + (late ? "late:" : "today:") + task.id() + ":" + task.version();
            alerts.add(new Alert(key, late ? "기한 초과" : "오늘 업무", task.customerName() + " · " + task.kind(),
                    "/tasks/" + task.id() + "/edit", task.dueLabel() + "까지"));
        }
        return alerts;
    }

    private List<Alert> collect(long company, long staff, LocalDateTime now, List<Alert> personal,
                                List<WorkCase> cases, List<WorkCase> missing, CollectionBoard.Summary summary,
                                OperationsBoard.Report progress, CareBoard.Report aftercare) {
        String prefix = "work:" + company + ":" + staff + ":";
        var alerts = new ArrayList<>(personal);
        var projects = new java.util.HashMap<Long, WorkCase>();
        if (!summary.all().isEmpty()) {
            for (var c : cases) if (c.projectId()!=null) projects.put(c.projectId(),c);
        }
        for (var due : summary.all()) {
            if ("future".equals(due.status())) continue;
            var site = projects.get(due.projectId());
            if (site==null) continue;
            var owner = site.salesId()!=null ? site.salesId() : site.managerId();
            if (owner!=null && owner!=staff) continue;
            String key=prefix+"payment:"+due.key();
            String detail=due.date()==null ? "미수금 "+due.balance() : due.date()+" · "+due.name()+" · "+due.balance();
            alerts.add(new Alert(key,due.label(),due.subject(),due.path(),detail));
        }
        for (var group : progress.filters()) {
            for (var row : progress.rows(group)) {
                if (!row.notify(staff)) continue;
                String key = prefix + "site:" + row.key();
                alerts.add(new Alert(key,group.label,row.site().label(),row.path(),row.detail()));
            }
        }
        for (var group : aftercare.filters()) {
            for (var row : aftercare.rows(group)) {
                if (!row.remind()) continue;
                String key = prefix + "care:" + row.key();
                alerts.add(new Alert(key,group.label,row.site().label(),row.path(),row.detail()));
            }
        }
        var cutoff = now.minusDays(FOLLOW_UP_DAYS);
        for (var c : cases) {
            if (!c.open() || c.held()) continue;
            Long owner = c.managerId() != null ? c.managerId() : c.salesId();
            if (owner != null && owner != staff) continue;
            if (!FOLLOW_UP_STATUSES.contains(c.status())) continue;
            var last = c.contact() == null ? c.received() : c.contact();
            boolean sent = c.quoted() != null && c.quoted().isAfter(last);
            var reference = sent ? c.quoted() : last;
            if (reference.isAfter(cutoff)) continue;
            String key = prefix + (sent ? "quote:" : "contact:") + c.key() + ":" + reference;
            String detail = WHEN.format(reference) + (sent ? " 견적 발송 완료" : " 마지막 상담·접수·회신")
                    + " 이후 " + FOLLOW_UP_DAYS + "일 이상 새 상담·회신 기록 없음";
            alerts.add(new Alert(key, sent ? "견적 회신 확인" : "재연락 확인", c.label(), c.path(), detail));
        }
        for (var c : missing) {
            String key = prefix + "assign:" + c.key() + ":" + c.salesId() + ":" + c.managerId()
                    + ":" + c.lastAssignment();
            alerts.add(new Alert(key, "담당 미배정", c.label(), c.assignPath(), c.missing()));
        }
        if (!alerts.isEmpty()) {
            var read = repository.readKeys(company, staff, alerts.stream().map(Alert::key).toList());
            if (!read.isEmpty()) {
                alerts.replaceAll(alert -> read.contains(alert.key()) ? alert.asRead() : alert);
                alerts.sort(Comparator.comparing(Alert::read));
            }
        }
        return alerts;
    }

    // POST로 전달한 키가 현재 직원의 유효한 알림인지 재계산한다. 메시지와 경로는 서버에서만 만든다.
    public List<Alert> acknowledge(long company, long staff, String key) {
        var alerts = board(company, staff, true, "open").alerts();
        var alert = alerts.stream().filter(a -> a.key().equals(key))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!alert.read()) repository.markRead(company, staff, alert);
        return alerts.stream().map(a -> a.key().equals(key) ? a.asRead() : a)
                .sorted(Comparator.comparing(Alert::read)).toList();
    }
}
