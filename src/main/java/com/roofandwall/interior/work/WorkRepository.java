package com.roofandwall.interior.work;

import com.roofandwall.interior.site.SiteSchema;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Repository
public class WorkRepository {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final JdbcClient jdbc;
    private final SiteSchema site;

    public WorkRepository(JdbcClient jdbc, SiteSchema site) {
        this.jdbc = jdbc;
        this.site = site;
    }

    private static final String ESTIMATE_CONTACTS = """
            SELECT e.project_id,
                   MAX(CASE WHEN v.event_type='SENT' THEN v.created_at END) AS last_sent,
                   MAX(CASE WHEN v.event_type IN ('ACCEPTED','CHANGES_REQUESTED','DECLINED')
                       THEN v.created_at END) AS last_reply
            FROM interior_cms.estimates e JOIN interior_cms.estimate_events v
              ON v.company_id=e.company_id AND v.estimate_id=e.id
            WHERE e.company_id=:company AND NOT e.archived GROUP BY e.project_id
            """;
    private static final String NO_ESTIMATES = """
            SELECT id AS project_id, created_at AS last_sent, created_at AS last_reply
            FROM interior_cms.construction_projects WHERE FALSE
            """;

    private static final String ALERT_HISTORY = """
                WITH estimate_contacts AS (%s), contacts AS (
                    SELECT h.project_id, MAX(h.consulted_at) AS last_call
                    FROM interior_cms.project_history h
                    WHERE h.company_id=:company AND h.event_type='CONSULTATION'
                      AND NOT EXISTS (
                        SELECT 1 FROM interior_cms.project_history newer
                        WHERE newer.company_id=h.company_id AND newer.project_id=h.project_id
                        AND newer.original_id=COALESCE(h.original_id,h.id) AND newer.revision>h.revision
                      )
                    GROUP BY h.project_id
                ), quotes AS (
                    SELECT project_id, inquiry_id, MAX(completed_at) AS sent
                    FROM interior_cms.followup_tasks
                    WHERE company_id=:company AND kind='견적 발송' AND completed_at IS NOT NULL
                    GROUP BY project_id, inquiry_id
                ), changes AS (
                    SELECT customer_id, project_id, MAX(id) AS last_id
                    FROM interior_cms.assignment_history WHERE company_id=:company
                    GROUP BY customer_id, project_id
                )
                """;

    // 전환된 빠른 상담은 최초 접수일을 유지하며 현장과 중복 집계하지 않는다.
    // 홈 전체와 업무 필터가 같은 업체·보관·담당자 조건을 사용하되, 알림용 이력은 홈 전체에만 결합한다.
    private static final String PROJECTS = """
                SELECT c.id AS customer_id, p.id AS project_id, q.id AS inquiry_id,
                       c.name AS customer, p.name AS site, s.id AS sales, m.id AS manager,
                       p.status, p.on_hold, COALESCE(q.created_at, p.created_at) AS received %s
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON p.company_id=c.company_id AND p.customer_id=c.id
                LEFT JOIN interior_cms.quick_inquiries q
                  ON q.company_id=p.company_id AND q.customer_id=c.id AND q.project_id=p.id
                LEFT JOIN interior_cms.project_assignments a ON a.company_id=p.company_id AND a.project_id=p.id
                LEFT JOIN interior_cms.staff_accounts s ON s.company_id=c.company_id AND s.id=c.manager_id
                  AND s.active AND (s.email IS NULL OR s.email_verified_at IS NOT NULL)
                LEFT JOIN interior_cms.staff_accounts m ON m.company_id=p.company_id AND m.id=a.manager_id
                  AND m.active AND (m.email IS NULL OR m.email_verified_at IS NOT NULL)
                %s
                WHERE p.company_id=:company AND NOT c.archived
                """;
    private static final String INQUIRIES = """
                SELECT c.id, NULL, q.id, c.name, NULL, s.id, NULL, 'CONSULTATION', FALSE,
                       q.created_at %s
                FROM interior_cms.quick_inquiries q
                JOIN interior_cms.customers c ON c.company_id=q.company_id AND c.id=q.customer_id
                LEFT JOIN interior_cms.staff_accounts s ON s.company_id=c.company_id AND s.id=c.manager_id
                  AND s.active AND (s.email IS NULL OR s.email_verified_at IS NOT NULL)
                %s
                WHERE q.company_id=:company AND q.project_id IS NULL AND NOT c.archived
                """;
    private static final String ALL_CASES = PROJECTS.formatted("""
                , GREATEST(k.last_call,ec.last_reply) AS last_call, GREATEST(f.sent,ec.last_sent) AS sent,
                  GREATEST(COALESCE(sales_change.last_id,0),COALESCE(site_change.last_id,0)) AS last_assignment
                """, """
                LEFT JOIN contacts k ON k.project_id=p.id
                LEFT JOIN estimate_contacts ec ON ec.project_id=p.id
                LEFT JOIN quotes f ON f.project_id=p.id
                LEFT JOIN changes sales_change ON sales_change.customer_id=c.id AND sales_change.project_id IS NULL
                LEFT JOIN changes site_change ON site_change.customer_id=c.id AND site_change.project_id=p.id
                """) + " UNION ALL " + INQUIRIES.formatted(", q.created_at, f.sent, COALESCE(sales_change.last_id,0)", """
                LEFT JOIN quotes f ON f.inquiry_id=q.id
                LEFT JOIN changes sales_change ON sales_change.customer_id=c.id AND sales_change.project_id IS NULL
                """) + " ORDER BY received DESC";

    public List<WorkCase> cases(long company) {
        return jdbc.sql(ALERT_HISTORY.formatted(site.ready() ? ESTIMATE_CONTACTS : NO_ESTIMATES) + ALL_CASES)
                .param("company", company).query((rs, n) -> workCase(rs, true)).list();
    }

    List<WorkCase> projects(long company) {
        return jdbc.sql(PROJECTS.formatted("", "")).param("company", company)
                .query((rs, n) -> workCase(rs, false)).list();
    }

    private static final String CASE_ROWS = PROJECTS.formatted("", "") + " UNION ALL " + INQUIRIES.formatted("", "");
    private static final String INCOMING = "received >= :dayStart AND received < :dayEnd";
    private static final String UNASSIGNED = """
            status NOT IN ('COMPLETED','CANCELLED')
            AND (sales IS NULL OR (project_id IS NOT NULL AND manager IS NULL))
            """;

    record CaseCounts(long incoming, long unassigned, long total) {}

    CaseCounts caseCounts(long company, LocalDate day) {
        return queryToday("""
                SELECT COUNT(CASE WHEN %s THEN 1 END), COUNT(CASE WHEN %s THEN 1 END), COUNT(*)
                FROM (%s) entries
                """.formatted(INCOMING, UNASSIGNED, CASE_ROWS), company, day)
                .query((rs, n) -> new CaseCounts(rs.getLong(1), rs.getLong(2), rs.getLong(3))).single();
    }

    List<WorkCase> listCases(long company, LocalDate day) {
        return queryToday("""
                SELECT * FROM (%s) entries WHERE (%s) OR (%s)
                ORDER BY received DESC
                """.formatted(CASE_ROWS, INCOMING, UNASSIGNED), company, day)
                .query((rs, n) -> workCase(rs, false)).list();
    }

    private JdbcClient.StatementSpec queryToday(String sql, long company, LocalDate day) {
        return jdbc.sql(sql).param("company", company)
                .param("dayStart", day.atStartOfDay(SEOUL).toOffsetDateTime())
                .param("dayEnd", day.plusDays(1).atStartOfDay(SEOUL).toOffsetDateTime());
    }

    private static WorkCase workCase(ResultSet rs, boolean history) throws SQLException {
        return new WorkCase(
                rs.getLong("customer_id"), rs.getObject("project_id", Long.class), rs.getObject("inquiry_id", Long.class),
                rs.getString("customer"), rs.getString("site"), rs.getObject("sales", Long.class),
                rs.getObject("manager", Long.class), rs.getString("status"), rs.getBoolean("on_hold"),
                localTime(rs, "received"), history ? localTime(rs, "last_call") : null,
                history ? localTime(rs, "sent") : null, history ? rs.getLong("last_assignment") : 0);
    }

    private static LocalDateTime localTime(ResultSet result, String key) throws SQLException {
        var value = result.getObject(key, OffsetDateTime.class);
        return value == null ? null : value.atZoneSameInstant(SEOUL).toLocalDateTime();
    }

    public Set<String> readKeys(long company, long staff) {
        return new HashSet<>(jdbc.sql("""
                SELECT event_key FROM interior_cms.notifications
                WHERE company_id=:company AND recipient_id=:staff AND read_at IS NOT NULL
                  AND event_key LIKE 'work:%'
                """).param("company", company).param("staff", staff).query(String.class).list());
    }

    // 현재 유효한 알림만 조회한다. 키가 많은 업체에서도 JDBC 바인딩 개수를 제한한다.
    Set<String> readKeys(long company, long staff, List<String> keys) {
        var read = new HashSet<String>();
        int batch = 1000;
        for (int start = 0; start < keys.size(); start += batch) {
            read.addAll(jdbc.sql("""
                    SELECT event_key FROM interior_cms.notifications
                    WHERE company_id=:company AND recipient_id=:staff AND read_at IS NOT NULL
                      AND event_key IN (:keys)
                    """).param("company", company).param("staff", staff)
                    .param("keys", keys.subList(start, Math.min(start + batch, keys.size())))
                    .query(String.class).list());
        }
        return read;
    }

    public void markRead(long company, long staff, WorkBoardService.Alert alert) {
        try {
            jdbc.sql("""
                    INSERT INTO interior_cms.notifications
                        (company_id, recipient_id, created_at, updated_at, event_key, message, target_path, read_at)
                    VALUES (:company,:staff,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:key,:label,:path,CURRENT_TIMESTAMP)
                    """).param("company", company).param("staff", staff).param("key", alert.key())
                    .param("label", alert.label()).param("path", alert.path()).update();
        } catch (DuplicateKeyException concurrentRead) {
            if (!readKeys(company, staff, List.of(alert.key())).contains(alert.key())) throw concurrentRead;
        }
    }
}
