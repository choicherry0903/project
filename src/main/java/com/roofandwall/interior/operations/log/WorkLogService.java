package com.roofandwall.interior.operations.log;

import com.roofandwall.interior.operations.OperationsSite;
import com.roofandwall.interior.finance.FinanceSchema;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class WorkLogService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(SEOUL);
    private static final String PHOTO_JOIN = """
            FROM interior_cms.site_photos f
            JOIN interior_cms.attachments a ON a.company_id=f.company_id AND a.id=f.attachment_id
                AND a.project_id=f.project_id AND a.record_type='SITE_PHOTO' AND a.record_id=f.project_id
            """;
    private final OperationsSite sites;
    private final JdbcClient jdbc;
    private final Clock clock;

    private final FinanceSchema finance;

    public WorkLogService(OperationsSite sites, JdbcClient jdbc, Clock clock, FinanceSchema finance) {
        this.finance = finance;
        this.sites = sites;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record Schedule(long id, String type, LocalDate start, LocalDate end, String status) {
        public String label() {
            String period = start.equals(end) ? start.toString() : start + " ~ " + end;
            return type + " · " + period + " (#" + id + ")";
        }
        public boolean cancelled() { return "CANCELLED".equals(status); }
        public LocalDate suggested(LocalDate today) {
            return today.isBefore(start) ? start : today.isAfter(end) ? end : today;
        }
    }

    public record Picture(long id, String room, String phase, String notes) {
        public String label() {
            return room + " · " + switch (phase) {
                case "BEFORE" -> "시공 전";
                case "DURING" -> "시공 중";
                case "AFTER" -> "시공 후";
                default -> phase;
            };
        }
    }

    public record Entry(long id, long version, Schedule schedule, LocalDate workDate, Integer headcount,
                        String content, String nextPlan, String issue, boolean resolved, String resolution,
                        String resolvedBy, String resolvedAt, long authorId, String author, String editor,
                        String updated, List<Picture> pictures) {
        public boolean hasIssue() { return issue != null && !issue.isBlank(); }
        public boolean open() { return hasIssue() && !resolved; }
        public List<Long> photoIds() { return pictures.stream().map(Picture::id).toList(); }
        boolean sameSubmission(long staff, WorkLogForm form) {
            return authorId == staff && version == 0 && schedule.id == form.getScheduleId()
                    && workDate.equals(form.getWorkDate()) && Objects.equals(headcount, form.getHeadcount())
                    && content.equals(form.getContent()) && Objects.equals(issue, form.getIssue())
                    && Objects.equals(nextPlan, form.getNextPlan())
                    && new HashSet<>(photoIds()).equals(new HashSet<>(form.getPhotoIds()));
        }
    }

    LocalDate today() { return LocalDate.now(clock.withZone(SEOUL)); }

    private static Schedule schedule(ResultSet rs) throws SQLException {
        var start = rs.getObject("starts_at", OffsetDateTime.class).atZoneSameInstant(SEOUL);
        var end = rs.getObject("ends_at", OffsetDateTime.class).atZoneSameInstant(SEOUL);
        return new Schedule(rs.getLong("schedule_id"), rs.getString("type"), start.toLocalDate(),
                end.minusNanos(1).toLocalDate(), rs.getString("status"));
    }

    List<Schedule> schedules(long company, long project) {
        return jdbc.sql("""
                SELECT id AS schedule_id, type, status, starts_at, ends_at
                FROM interior_cms.work_schedules WHERE company_id=:company AND project_id=:project
                ORDER BY starts_at DESC, id DESC
                """).param("company", company).param("project", project)
                .query((rs,n) -> schedule(rs)).list();
    }

    private static Picture picture(ResultSet rs) throws SQLException {
        return new Picture(rs.getLong("attachment_id"), rs.getString("room_name"),
                rs.getString("phase"), rs.getString("notes"));
    }

    List<Picture> gallery(long company, long project) {
        return jdbc.sql("SELECT f.attachment_id, f.room_name, f.phase, f.notes " + PHOTO_JOIN + """
                WHERE f.company_id=:company AND f.project_id=:project ORDER BY f.attachment_id DESC
                """).param("company", company).param("project", project)
                .query((rs,n) -> picture(rs)).list();
    }

    // 첨부 파일 본문은 기존 사진 API로만 조회한다. 일지 수와 무관하게 두 쿼리로 목록을 구성한다.
    List<Entry> entries(long company, long project, Long id) {
        Map<Long,List<Picture>> photos = new HashMap<>();
        var links = jdbc.sql("SELECT l.work_log_id, f.attachment_id, f.room_name, f.phase, f.notes " + PHOTO_JOIN + """
                JOIN interior_cms.work_log_photos l ON l.company_id=f.company_id AND l.attachment_id=f.attachment_id
                WHERE f.company_id=:company AND f.project_id=:project
                """ + (id == null ? "" : " AND l.work_log_id=:id") + " ORDER BY f.attachment_id")
                .param("company", company).param("project", project);
        if (id != null) links.param("id", id);
        links.query(rs -> {
            photos.computeIfAbsent(rs.getLong("work_log_id"), k -> new ArrayList<>()).add(picture(rs));
        });
        var rows = jdbc.sql("""
                SELECT l.*, s.type, s.status, s.starts_at, s.ends_at, a.display_name AS author,
                       e.display_name AS editor, r.display_name AS resolver
                FROM interior_cms.work_logs l
                JOIN interior_cms.work_schedules s ON s.company_id=l.company_id AND s.id=l.schedule_id
                JOIN interior_cms.staff_accounts a ON a.company_id=l.company_id AND a.id=l.author_id
                LEFT JOIN interior_cms.staff_accounts e ON e.company_id=l.company_id AND e.id=l.updated_by
                LEFT JOIN interior_cms.staff_accounts r ON r.company_id=l.company_id AND r.id=l.resolved_by
                WHERE l.company_id=:company AND s.project_id=:project
                """ + (id == null ? "" : " AND l.id=:id") + " ORDER BY l.work_date DESC, l.id DESC")
                .param("company", company).param("project", project);
        if (id != null) rows.param("id", id);
        return rows.query((rs,n) -> {
            long log = rs.getLong("id");
            var resolvedAt = rs.getObject("resolved_at", OffsetDateTime.class);
            return new Entry(log, rs.getLong("version"), schedule(rs), rs.getObject("work_date", LocalDate.class),
                    rs.getObject("headcount", Integer.class), rs.getString("content"), rs.getString("next_plan"),
                    rs.getString("issue"), rs.getBoolean("resolved"), rs.getString("resolution"),
                    rs.getString("resolver"), resolvedAt == null ? null : TIME.format(resolvedAt),
                    rs.getLong("author_id"), rs.getString("author"), rs.getString("editor"),
                    TIME.format(rs.getObject("updated_at", OffsetDateTime.class)), photos.getOrDefault(log, List.of()));
        }).list();
    }

    Entry require(long company, long project, long id) {
        return entries(company, project, id).stream().findFirst().orElseThrow(WorkLogService::missing);
    }

    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("작업일지가 변경되었습니다.");
    }

    @Transactional
    public long save(long company, long project, long staff, Long id, WorkLogForm form) {
        sites.lock(company, project);
        if (id == null) {
            var prior = jdbc.sql("""
                    SELECT id FROM interior_cms.work_logs WHERE company_id=:company AND request_key=:key
                    """).param("company", company).param("key", form.getRequestKey()).query(Long.class).optional();
            if (prior.isPresent()) {
                var saved = require(company, project, prior.get());
                if (!saved.sameSubmission(staff, form)) throw conflict();
                return saved.id();
            }
        }
        Schedule selected = schedules(company, project).stream().filter(s -> s.id == form.getScheduleId())
                .findFirst().orElseThrow(WorkLogService::missing);
        if (selected.cancelled()) throw new IllegalArgumentException("취소된 일정에는 일지를 작성할 수 없습니다.");
        var day = form.getWorkDate();
        if (day.isBefore(selected.start) || day.isAfter(selected.end) || day.isAfter(today()))
            throw new IllegalArgumentException("작업일은 해당 일정 기간 중 오늘까지의 날짜로 입력해 주세요.");

        var photoIds = form.getPhotoIds();
        if (!photoIds.isEmpty()) {
            long valid = jdbc.sql("SELECT COUNT(*) " + PHOTO_JOIN + """
                    WHERE f.company_id=:company AND f.project_id=:project AND f.attachment_id IN (:ids)
                    """).param("company", company).param("project", project).param("ids", photoIds)
                    .query(Long.class).single();
            if (valid != photoIds.size())
                throw new IllegalArgumentException("현재 현장에 등록된 사진만 연결할 수 있습니다. 사진을 다시 확인해 주세요.");
        }
        if (id == null) {
            var key = new GeneratedKeyHolder();
            fields(jdbc.sql("""
                    INSERT INTO interior_cms.work_logs
                        (company_id, schedule_id, author_id, created_at, updated_at, work_date, headcount,
                         content, next_plan, issue, resolved, request_key)
                    VALUES (:company,:schedule,:staff,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:day,:count,
                            :content,:next,:issue,FALSE,:key)
                    """), company, staff, form).param("key", form.getRequestKey()).update(key, "id");
            id = key.getKey().longValue();
        } else {
            Entry current = require(company, project, id);
            if (!Objects.equals(current.version, form.getVersion())) throw conflict();
            if ((current.schedule.id!=selected.id || !current.workDate.equals(day)) && finance.ready()
                    && jdbc.sql("""
                        SELECT COUNT(*) FROM interior_cms.project_costs
                        WHERE company_id=:company AND log_id=:id AND voided_at IS NULL
                        """).param("company",company).param("id",id).query(Long.class).single()>0)
                throw new IllegalArgumentException("정산에 연결된 일지의 날짜와 공정을 변경할 수 없습니다. 정산 담당자에게 확인해 주세요.");
            if (current.hasIssue() && (form.getIssue() == null || form.getIssue().isBlank()))
                throw new IllegalArgumentException("기록한 문제는 지우지 않고 일지 목록에서 해결 처리해 주세요.");
            if (current.hasIssue() && current.resolved && !Objects.equals(current.issue, form.getIssue()))
                throw new IllegalArgumentException("해결한 문제를 수정하려면 일지 목록에서 먼저 다시 열어 주세요.");
            // 기존 일지 중 문제 없이 해결 표시만 남은 경우 새 문제는 미해결로 시작한다.
            boolean resolved = current.resolved && (current.hasIssue() || form.getIssue() == null);
            int updated = fields(jdbc.sql("""
                    UPDATE interior_cms.work_logs SET schedule_id=:schedule, work_date=:day, headcount=:count,
                        content=:content, next_plan=:next, issue=:issue, resolved=:resolved, updated_by=:staff,
                        version=version+1, updated_at=CURRENT_TIMESTAMP
                    WHERE company_id=:company AND id=:id AND version=:version
                    """), company, staff, form).param("id", id).param("resolved", resolved)
                    .param("version", form.getVersion()).update();
            if (updated != 1) throw conflict();
            jdbc.sql("DELETE FROM interior_cms.work_log_photos WHERE company_id=:company AND work_log_id=:id")
                    .param("company",company).param("id",id).update();
        }
        for (long photo : photoIds) {
            jdbc.sql("""
                    INSERT INTO interior_cms.work_log_photos (company_id,work_log_id,attachment_id)
                    VALUES (:company,:log,:photo)
                    """).param("company",company).param("log",id).param("photo",photo).update();
        }
        return id;
    }

    private JdbcClient.StatementSpec fields(JdbcClient.StatementSpec sql, long company, long staff, WorkLogForm form) {
        return sql.param("company", company).param("staff", staff).param("schedule", form.getScheduleId())
                .param("day", form.getWorkDate()).param("count", form.getHeadcount()).param("content", form.getContent())
                .param("next", form.getNextPlan()).param("issue", form.getIssue());
    }

    @Transactional
    public void status(long company, long project, long staff, long id, long version, boolean resolved, String note) {
        sites.lock(company, project);
        Entry entry = require(company, project, id);
        if (entry.version != version || !entry.hasIssue() || entry.resolved == resolved) throw conflict();
        if (resolved && (note == null || note.isBlank() || note.length() > 1000))
            throw new IllegalArgumentException("해결 내용을 1,000자 이내로 입력해 주세요.");
        // 재개 시에도 직전 해결 내용과 처리자를 남긴다.
        String solution = resolved ? ", resolution=:note, resolved_by=:staff, resolved_at=CURRENT_TIMESTAMP" : "";
        var update = jdbc.sql("""
                UPDATE interior_cms.work_logs SET version=version+1, updated_by=:staff,
                    updated_at=CURRENT_TIMESTAMP, resolved=:resolved
                """ + solution + " WHERE company_id=:company AND id=:id AND version=:version")
                .param("company",company).param("id",id).param("staff",staff).param("resolved",resolved).param("version",version);
        if (resolved) update.param("note",note.strip());
        if (update.update() != 1) throw conflict();
    }
}
