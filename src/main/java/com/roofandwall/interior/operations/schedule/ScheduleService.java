package com.roofandwall.interior.operations.schedule;

import com.roofandwall.interior.operations.OperationsSite;
import com.roofandwall.interior.finance.FinanceSchema;
import com.roofandwall.interior.operations.schedule.Schedule.Person;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class ScheduleService {
    private final JdbcClient jdbc;
    private final OperationsSite sites;
    private static final String STAFF_ACTIVE = "active AND (email IS NULL OR email_verified_at IS NOT NULL)";

    private final FinanceSchema finance;

    public ScheduleService(JdbcClient jdbc, OperationsSite sites, FinanceSchema finance) {
        this.jdbc = jdbc;
        this.sites = sites;
        this.finance = finance;
    }

    private static final String PEOPLE = """
                SELECT 'S' AS kind,id,display_name AS name,'직원' AS info,
                       active AND (email IS NULL OR email_verified_at IS NOT NULL) AS available
                FROM interior_cms.staff_accounts WHERE company_id=:company
                UNION ALL
                SELECT 'P',id,name,COALESCE(company_name,trade,'외부 인력'),active
                FROM interior_cms.partner_workers WHERE company_id=:company
                """;

    private static Person person(ResultSet rs) throws SQLException {
        return new Person(rs.getString("kind") + rs.getLong("id"), rs.getString("name"),
                rs.getString("info"), rs.getBoolean("available"), false);
    }

    public List<Person> directory(long company) {
        return jdbc.sql(PEOPLE + " ORDER BY kind DESC, name, id")
                .param("company", company).query((rs,i) -> person(rs)).list();
    }

    public record ProjectChoice(long id, String projectName, String customerName) {}
    public record CalendarFilters(List<ProjectChoice> projects, List<Person> people) {}

    // 기간만 바꾸면 선택한 현장·작업자의 소속만 확인한다. 첫 화면도 전화번호나 상담 정보는 읽지 않는다.
    public CalendarFilters calendarFilters(long company, Long project, String worker, boolean gridOnly) {
        if (gridOnly && project == null && worker.isEmpty()) return new CalendarFilters(List.of(), List.of());
        var projects = new ArrayList<ProjectChoice>();
        var people = new ArrayList<Person>();
        String limit = gridOnly ? " WHERE (kind='C' AND id=:project) OR (kind=:kind AND id=:worker)" : "";
        var query = jdbc.sql("""
                SELECT kind,id,name,info,available FROM (
                """ + PEOPLE + """
                UNION ALL
                SELECT 'C',p.id,p.name,c.name,TRUE
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id
                WHERE p.company_id=:company AND NOT c.archived
                ) choices
                """ + limit + " ORDER BY kind DESC, CASE WHEN kind='C' THEN id END DESC, name, id")
                .param("company", company);
        if (gridOnly) {
            query.param("project", project)
                    .param("kind", worker.isEmpty() ? "" : worker.substring(0,1))
                    .param("worker", worker.isEmpty() ? null : workerId(worker));
        }
        query.query(rs -> {
            if ("C".equals(rs.getString("kind")))
                projects.add(new ProjectChoice(rs.getLong("id"), rs.getString("name"), rs.getString("info")));
            else people.add(person(rs));
        });
        if (project != null && projects.stream().noneMatch(p -> p.id() == project)
                || !worker.isEmpty() && people.stream().noneMatch(p -> p.code().equals(worker)))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return new CalendarFilters(projects, people);
    }

    private static long workerId(String worker) {
        try {
            if (worker.startsWith("S") || worker.startsWith("P")) return Long.parseLong(worker.substring(1));
        } catch (NumberFormatException invalid) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    public List<Schedule> forProject(long company, long project) {
        return read(company, project, null, null, null, "");
    }

    public String contract(long company, long project) {
        return jdbc.sql("""
                SELECT k.start_date,k.end_date FROM interior_cms.construction_contracts k
                JOIN interior_cms.construction_projects p ON p.company_id=k.company_id AND p.id=k.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                WHERE k.company_id=:company AND k.project_id=:project AND k.start_date IS NOT NULL AND k.end_date IS NOT NULL
                """).param("company",company).param("project",project)
                .query((r,i) -> r.getDate("start_date") + " ~ " + r.getDate("end_date")).optional().orElse(null);
    }

    public Schedule require(long company, long project, long id) {
        return read(company, project, id, null, null, "").stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public List<Schedule> period(long company, Long project, LocalDate start, LocalDate end, String worker) {
        return read(company, project, null, start.atStartOfDay(), end.atStartOfDay(), worker);
    }

    private static OffsetDateTime at(LocalDateTime date) { return date.atZone(Schedule.SEOUL).toOffsetDateTime(); }
    private static LocalDateTime local(ResultSet rs, String key) throws SQLException {
        return rs.getObject(key, OffsetDateTime.class).atZoneSameInstant(Schedule.SEOUL).toLocalDateTime();
    }

    private List<Schedule> read(long company, Long project, Long id, LocalDateTime from, LocalDateTime until, String worker) {
        boolean calendar = from != null;
        String detail = calendar ? "" : """
                    ,s.notes,
                    (SELECT MIN(l.work_date) FROM interior_cms.work_logs l WHERE l.company_id=s.company_id AND l.schedule_id=s.id) AS first_log,
                    (SELECT MAX(l.work_date) FROM interior_cms.work_logs l WHERE l.company_id=s.company_id AND l.schedule_id=s.id) AS last_log
                """;
        // 필터는 일정에만 적용한다. 해당 공정의 팀장과 동료는 모두 표시한다.
        String assignment = worker.startsWith("S") ? "worker_assignments" : "partner_assignments";
        String assigned = worker.isEmpty() ? "" : """
                AND EXISTS (SELECT 1 FROM interior_cms.%s a
                            WHERE a.company_id=s.company_id AND a.schedule_id=s.id AND a.worker_id=:worker)
                """.formatted(assignment);
        String sql = """
                SELECT s.id,s.version,s.project_id,s.type,s.starts_at,s.ends_at,s.status,s.delay_reason,
                       p.name AS site,c.name AS customer %s
                FROM interior_cms.work_schedules s
                JOIN interior_cms.construction_projects p ON p.company_id=s.company_id AND p.id=s.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                WHERE s.company_id=:company
                """.formatted(detail) + assigned
                + (project == null ? "" : " AND s.project_id=:project") + (id == null ? "" : " AND s.id=:id")
                + (from == null ? "" : " AND s.status <> 'CANCELLED' AND s.starts_at < :until AND s.ends_at > :fromDate")
                + " ORDER BY s.starts_at, s.id";
        var query = jdbc.sql(sql).param("company",company);
        if (!worker.isEmpty()) query.param("worker", workerId(worker));
        if (project != null) query.param("project",project);
        if (id != null) query.param("id",id);
        if (from != null) query.param("fromDate", at(from)).param("until", at(until));
        var items = query.query((rs,i) -> new Schedule(rs.getLong("id"),rs.getLong("version"),rs.getLong("project_id"),
                rs.getString("site"),rs.getString("customer"),rs.getString("type"),local(rs,"starts_at"),local(rs,"ends_at"),
                rs.getString("status"),calendar ? null : rs.getString("notes"),rs.getString("delay_reason"),
                calendar ? null : rs.getObject("first_log", LocalDate.class),
                calendar ? null : rs.getObject("last_log",LocalDate.class),new ArrayList<>())).list();
        if (items.isEmpty()) return items;
        Map<Long,Schedule> byId = new HashMap<>();
        items.forEach(e -> byId.put(e.id(),e));
        jdbc.sql("""
                SELECT a.schedule_id,'S' AS kind,a.worker_id,a.team_leader,w.display_name AS name,'직원' AS info,
                       w.active AND (w.email IS NULL OR w.email_verified_at IS NOT NULL) AS available
                FROM interior_cms.worker_assignments a
                JOIN interior_cms.staff_accounts w ON w.company_id=a.company_id AND w.id=a.worker_id
                WHERE a.company_id=:company AND a.schedule_id IN (:ids)
                UNION ALL
                SELECT a.schedule_id,'P',a.worker_id,a.team_leader,w.name,COALESCE(w.company_name,w.trade,'외부 인력'),w.active
                FROM interior_cms.partner_assignments a
                JOIN interior_cms.partner_workers w ON w.company_id=a.company_id AND w.id=a.worker_id
                WHERE a.company_id=:company AND a.schedule_id IN (:ids)
                ORDER BY team_leader DESC, name, worker_id
                """).param("company",company).param("ids",new ArrayList<>(byId.keySet())).query(rs -> {
            byId.get(rs.getLong("schedule_id")).workers().add(new Person(rs.getString("kind") + rs.getLong("worker_id"),
                    rs.getString("name"),rs.getString("info"),rs.getBoolean("available"),rs.getBoolean("team_leader")));
        });
        return items;
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("일정이 변경되었습니다.");
    }

    private static void check(Schedule current, Long version) {
        if (current.cancelled() || version == null || current.version() != version) throw conflict();
    }

    @Transactional
    public long save(long company, long project, Long id, ScheduleForm form) {
        sites.lock(company,project);
        Schedule old = null;
        if (id == null) {
            var previous = jdbc.sql("""
                    SELECT id FROM interior_cms.work_schedules
                    WHERE company_id=:company AND project_id=:project AND request_key=:key
                    """).param("company",company).param("project",project).param("key",form.getRequestKey()).query(Long.class).optional();
            if (previous.isPresent()) {
                var saved = require(company,project,previous.get());
                var crew = ScheduleForm.from(saved,null);
                if (!saved.type().equals(form.getType()) || !saved.status().equals(form.getStatus())
                        || !Objects.equals(saved.notes(),form.getNotes()) || !Objects.equals(saved.delayReason(),form.getDelayReason())
                        || !saved.startsAt().equals(form.getStartsAt()) || !saved.endsAt().equals(form.getEndsAt())
                        || !Objects.equals(crew.getLeader(),form.getLeader())
                        || !new HashSet<>(crew.getWorkers()).equals(new HashSet<>(form.getWorkers()))) throw conflict();
                return saved.id();
            }
        } else {
            old = require(company,project,id);
            check(old,form.getVersion());
            protectRecords(company,id,form);
            if (old.firstLog() != null && (old.firstLog().isBefore(form.getStartsAt().toLocalDate())
                    || !old.lastLog().atStartOfDay().isBefore(form.getEndsAt())))
                throw new IllegalArgumentException("작업일지가 작성된 날짜를 포함하도록 일정을 설정해 주세요.");
        }
        verifyCrew(company, old, form);
        var query = jdbc.sql(id == null ? """
                INSERT INTO interior_cms.work_schedules
                    (company_id,project_id,created_at,updated_at,type,starts_at,ends_at,status,notes,delay_reason,request_key)
                VALUES (:company,:project,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:type,:start,:finish,:status,:notes,:reason,:key)
                """ : """
                UPDATE interior_cms.work_schedules SET type=:type,starts_at=:start,ends_at=:finish,
                    status=:status,notes=:notes,delay_reason=:reason,version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version
                """).param("company",company).param("project",project).param("type",form.getType()).param("start",at(form.getStartsAt()))
                .param("finish",at(form.getEndsAt())).param("status",form.getStatus()).param("notes",form.getNotes())
                .param("reason",form.getDelayReason());
        if (id == null) {
            var keys = new GeneratedKeyHolder();
            query.param("key",form.getRequestKey()).update(keys,"id");
            id = Objects.requireNonNull(keys.getKey()).longValue();
        } else if (query.param("id",id).param("version",form.getVersion()).update() != 1) throw conflict();
        assign(company,id,old,form);
        return id;
    }

    // 고객 잠금만으로는 다른 현장에서 같은 사람을 동시에 예약할 수 있다.
    // 직원 → 협력 인력 순으로 번호를 정렬해 잠근 뒤, 같은 트랜잭션에서 겹치는 시간을 재확인한다.
    private void verifyCrew(long company, Schedule old, ScheduleForm form) {
        if (form.getWorkers().isEmpty()) return;
        Set<String> selected = new HashSet<>(form.getWorkers());
        // 정산 후 작업자가 비활성화되어도 기존 배정 그대로 완료 처리할 수 있어야 한다.
        Set<String> retained = new HashSet<>();
        if (old != null && old.startsAt().equals(form.getStartsAt()) && old.endsAt().equals(form.getEndsAt())
                && old.type().equals(form.getType())) {
            for (var person : old.workers())
                if (person.leader() || !person.code().equals(form.getLeader())) retained.add(person.code());
        }
        for (String kind : List.of("S","P")) {
            List<Long> ids;
            try {
                ids = selected.stream().filter(v -> v.startsWith(kind)).map(v -> Long.valueOf(v.substring(1))).sorted().toList();
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("배정 인력을 확인해 주세요.");
            }
            if (ids.isEmpty()) continue;
            String table = kind.equals("S") ? "staff_accounts" : "partner_workers";
            String available = kind.equals("S") ? STAFF_ACTIVE : "active";
            var found = jdbc.sql("SELECT id," + available + " AS available FROM interior_cms." + table
                    + " WHERE company_id=:company AND id IN (:ids) ORDER BY id FOR UPDATE")
                    .param("company",company).param("ids",ids).query((r,n) -> {
                        long worker = r.getLong("id");
                        if (!r.getBoolean("available") && !retained.contains(kind+worker))
                            throw new IllegalArgumentException("비활성 작업자는 기존 공정과 시간의 배정만 유지할 수 있습니다.");
                        return worker;
                    }).list();
            if (!found.equals(ids)) throw new IllegalArgumentException("현재 업체의 활성 직원 또는 협력 인력만 배정할 수 있습니다.");
        }
        for (var other : read(company,null,null,form.getStartsAt(),form.getEndsAt(),"")) {
            if (old != null && old.id() == other.id()) continue;
            for (var person : other.workers()) {
                if (selected.contains(person.code())) throw new IllegalArgumentException(
                        person.name() + " 님은 " + other.period() + " " + other.site() + " · " + other.type()
                                + "에 이미 배정되어 있습니다. 시간이나 인력을 변경해 주세요.");
            }
        }
    }

    private void assign(long company, long schedule, Schedule old, ScheduleForm form) {
        var selected = new HashSet<>(form.getWorkers());
        var existing = new HashSet<String>();
        if (old != null) for (var person : old.workers()) {
            existing.add(person.code());
            boolean leader = person.code().equals(form.getLeader());
            boolean keep = selected.contains(person.code());
            if (keep && leader == person.leader()) continue;
            String table = table(person.code());
            var statement = jdbc.sql((keep ? "UPDATE " + table + " SET team_leader=:leader,version=version+1,updated_at=CURRENT_TIMESTAMP"
                    : "DELETE FROM " + table) + " WHERE company_id=:company AND schedule_id=:schedule AND worker_id=:person")
                    .param("company",company).param("schedule",schedule).param("person",Long.valueOf(person.code().substring(1)));
            if (keep) statement.param("leader",leader);
            if (statement.update() != 1) throw conflict();
        }
        for (String code : selected) {
            if (existing.contains(code)) continue;
            jdbc.sql("INSERT INTO " + table(code) + """
                     (company_id,created_at,updated_at,schedule_id,worker_id,team_leader)
                     VALUES (:company,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:schedule,:person,:leader)
                     """).param("company",company).param("schedule",schedule).param("person",Long.valueOf(code.substring(1)))
                    .param("leader",code.equals(form.getLeader())).update();
        }
    }

    private static String table(String code) {
        return code.startsWith("S") ? "interior_cms.worker_assignments" : "interior_cms.partner_assignments";
    }

    // 인건비와 연결된 날짜와 인력을 다른 공정으로 덮어쓰지 않는다.
    private void protectRecords(long company, long id, ScheduleForm edit) {
        if (!finance.ready()) return;
        jdbc.sql("""
                SELECT incurred_date,CASE WHEN category='LABOR' THEN worker_code END FROM interior_cms.project_costs
                WHERE company_id=:company AND schedule_id=:id AND voided_at IS NULL AND created_by IS NOT NULL
                """).param("company",company).param("id",id).query(rs -> {
            var date = rs.getObject(1,LocalDate.class);
            var worker = rs.getString(2);
            if (edit==null || date.isBefore(edit.getStartsAt().toLocalDate())
                    || !date.atStartOfDay().isBefore(edit.getEndsAt())
                    || (worker!=null && !edit.getWorkers().contains(worker)))
                throw new IllegalArgumentException("정산 기록에 연결된 일정입니다. 작업일과 작업자 배정을 유지하거나 정산 담당자에게 확인해 주세요.");
        });
    }

    @Transactional
    public void cancel(long company, long project, long id, Long version) {
        sites.lock(company,project);
        var current = require(company,project,id);
        check(current,version);
        if (current.firstLog() != null) throw new IllegalArgumentException("작업일지가 등록된 일정은 취소할 수 없습니다.");
        protectRecords(company,id,null);
        if (jdbc.sql("""
                UPDATE interior_cms.work_schedules SET status='CANCELLED',version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version
                """).param("company",company).param("project",project).param("id",id).param("version",version).update() != 1)
            throw conflict();
    }
}
