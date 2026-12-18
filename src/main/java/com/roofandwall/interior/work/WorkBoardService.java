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
import java.util.Set;

@Service
public class WorkBoardService {
    public static final int FOLLOW_UP_DAYS = 3;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy년 M월 d일 EEEE", Locale.KOREAN);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("MM.dd HH:mm");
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
    }

    @Transactional(readOnly = true)
    public Board board(long company, long staff, boolean mine, String view) {
        var now = LocalDateTime.now(clock);
        var cases = repository.cases(company);
        var all = tasks.forDashboard(company, "done".equals(view));
        var open = all.stream().filter(t -> !t.completed()).toList();
        var scoped = open.stream().filter(t -> !mine || t.assigneeId() == staff).toList();
        var today = scoped.stream().filter(t -> isToday(t.dueAt(), now)).toList();
        var late = scoped.stream().filter(t -> t.dueAt().isBefore(now)).toList();
        var work = switch (view) {
            case "today" -> today;
            case "late" -> late;
            case "done" -> all.stream().filter(t -> t.completed() && (!mine || t.assigneeId() == staff))
                    .sorted(Comparator.comparing(TaskItem::completedAt).reversed()).toList();
            default -> scoped;
        };
        var incoming = cases.stream().filter(c -> isToday(c.received(), now)).toList();
        var missing = cases.stream().filter(c -> c.open() && !c.missing().isEmpty()).toList();
        var summary = collections.summary(company,staff,now.toLocalDate());
        var progress = operations.summary(company, staff, now.atZone(clock.getZone()).toOffsetDateTime(), cases);
        var aftercare = care.summary(company,staff,now.toLocalDate(),cases);
        var alerts = collect(company, staff, now, open, cases, repository.readKeys(company, staff),summary,progress,aftercare);
        return new Board(DAY.format(now), work, today.size(), late.size(), incoming, missing, alerts,
                summary,progress,aftercare,now,cases);
    }

    private static boolean isToday(LocalDateTime value, LocalDateTime now) {
        return value.toLocalDate().equals(now.toLocalDate());
    }

    // 작업 변경·기한 경과·새 상담으로 상황이 달라지면 확인 상태도 독립적으로 관리한다.
    private List<Alert> collect(long company, long staff, LocalDateTime now, List<TaskItem> open,
                                List<WorkCase> cases, Set<String> read, CollectionBoard.Summary summary,
                                OperationsBoard.Report progress, CareBoard.Report aftercare) {
        String prefix = "work:" + company + ":" + staff + ":";
        var alerts = new ArrayList<Alert>();
        for (var task : open) {
            boolean late = task.dueAt().isBefore(now);
            if (task.assigneeId() != staff || (!late && !isToday(task.dueAt(), now))) continue;
            String key = prefix + (late ? "late:" : "today:") + task.id() + ":" + task.version();
            alerts.add(new Alert(key, late ? "기한 초과" : "오늘 업무", task.customerName() + " · " + task.kind(),
                    "/tasks/" + task.id() + "/edit", task.dueLabel() + "까지", read.contains(key)));
        }
        var projects = new java.util.HashMap<Long, WorkCase>();
        for (var c : cases) if (c.projectId()!=null) projects.put(c.projectId(),c);
        for (var due : summary.all()) {
            if ("future".equals(due.status())) continue;
            var site = projects.get(due.projectId());
            if (site==null) continue;
            var owner = site.salesId()!=null ? site.salesId() : site.managerId();
            if (owner!=null && owner!=staff) continue;
            String key=prefix+"payment:"+due.key();
            String detail=due.date()==null ? "미수금 "+due.balance() : due.date()+" · "+due.name()+" · "+due.balance();
            alerts.add(new Alert(key,due.label(),due.subject(),due.path(),detail,read.contains(key)));
        }
        for (var group : progress.filters()) {
            for (var row : progress.rows(group)) {
                if (!row.notify(staff)) continue;
                String key = prefix + "site:" + row.key();
                alerts.add(new Alert(key,group.label,row.site().label(),row.path(),row.detail(),read.contains(key)));
            }
        }
        for (var group : aftercare.filters()) {
            for (var row : aftercare.rows(group)) {
                if (!row.remind()) continue;
                String key = prefix + "care:" + row.key();
                alerts.add(new Alert(key,group.label,row.site().label(),row.path(),row.detail(),read.contains(key)));
            }
        }
        var cutoff = now.minusDays(FOLLOW_UP_DAYS);
        for (var c : cases) {
            if (!c.open() || c.held()) continue;
            Long owner = c.managerId() != null ? c.managerId() : c.salesId();
            if (owner != null && owner != staff) continue;
            if (!Set.of("CONSULTATION", "SURVEY_SCHEDULED", "ESTIMATING").contains(c.status())) continue;
            var last = c.contact() == null ? c.received() : c.contact();
            boolean sent = c.quoted() != null && c.quoted().isAfter(last);
            var reference = sent ? c.quoted() : last;
            if (reference.isAfter(cutoff)) continue;
            String key = prefix + (sent ? "quote:" : "contact:") + c.key() + ":" + reference;
            String detail = WHEN.format(reference) + (sent ? " 견적 발송 완료" : " 마지막 상담·접수·회신")
                    + " 이후 " + FOLLOW_UP_DAYS + "일 이상 새 상담·회신 기록 없음";
            alerts.add(new Alert(key, sent ? "견적 회신 확인" : "재연락 확인", c.label(), c.path(), detail, read.contains(key)));
        }
        for (var c : cases) {
            if (!c.open() || c.missing().isEmpty()) continue;
            String key = prefix + "assign:" + c.key() + ":" + c.salesId() + ":" + c.managerId()
                    + ":" + c.lastAssignment();
            alerts.add(new Alert(key, "담당 미배정", c.label(), c.assignPath(), c.missing(), read.contains(key)));
        }
        alerts.sort(Comparator.comparing(Alert::read));
        return alerts;
    }

    // POST로 전달한 키가 현재 직원의 유효한 알림인지 재계산한다. 메시지와 경로는 서버에서만 만든다.
    public void acknowledge(long company, long staff, String key) {
        var alert = board(company, staff, true, "open").alerts().stream().filter(a -> a.key().equals(key))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!alert.read()) repository.markRead(company, staff, alert);
    }
}
