package com.roofandwall.interior.assignment;

import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;

@Service
@Transactional(readOnly = true)
public class AssignmentService {
    private static final DateTimeFormatter DISPLAY_TIME =
            DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(ZoneId.of("Asia/Seoul"));
    private final JdbcClient jdbc;
    private final WorkDirectory directory;

    public AssignmentService(JdbcClient jdbc, WorkDirectory directory) {
        this.jdbc = jdbc;
        this.directory = directory;
    }

    public record Assignment(long customerId, String customerName, String projectName,
                             Long salesId, String salesName, Long siteManagerId, String siteManagerName,
                             long customerVersion, long assignmentVersion) {}

    public record Change(String role, String action, String previous, String next, String actor, String time) {}

    record Target(Long projectId, Long inquiryId) {
        boolean inquiry() { return inquiryId != null; }
        long id() { return inquiry() ? inquiryId : projectId; }
    }

    public Assignment forProject(long companyId, long projectId) {
        if (!directory.ready()) return null;
        return current(companyId, new Target(projectId, null), false);
    }

    private static final String PROJECT = """
            FROM interior_cms.construction_projects t
            JOIN interior_cms.customers c ON c.company_id = t.company_id AND c.id = t.customer_id
            """;
    private static final String INQUIRY = """
            FROM interior_cms.quick_inquiries t
            JOIN interior_cms.customers c ON c.company_id = t.company_id AND c.id = t.customer_id
                                        AND t.project_id IS NULL
            """;
    private static final String SCOPE = """
            WHERE t.company_id = :company AND t.id = :id AND c.archived = FALSE
            """;

    Assignment current(long companyId, Target target, boolean lock) {
        if (!directory.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        String source = target.inquiry() ? INQUIRY : PROJECT;
        if (lock) {
            // 상담 전환·후속 업무와 동일하게 고객부터 잠그고 아래 조회에서 미전환 여부를 재확인한다.
            String lookup = target.inquiry()
                    ? "SELECT customer_id FROM interior_cms.quick_inquiries WHERE company_id = :company AND id = :id AND project_id IS NULL"
                    : "SELECT customer_id FROM interior_cms.construction_projects WHERE company_id = :company AND id = :id";
            jdbc.sql("""
                    SELECT id FROM interior_cms.customers
                    WHERE company_id = :company AND archived = FALSE AND id = (%s)
                    FOR UPDATE
                    """.formatted(lookup))
                    .param("company", companyId).param("id", target.id()).query(Long.class)
                    .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        }
        String siteFields = target.inquiry() ? """
                NULL AS project_name, CAST(NULL AS BIGINT) AS site_id, NULL AS site_name, -1 AS assignment_version
                """ : """
                t.name AS project_name, a.manager_id AS site_id,
                CASE WHEN site.active AND (site.email IS NULL OR site.email_verified_at IS NOT NULL)
                     THEN site.display_name ELSE site.display_name || ' (비활성)' END AS site_name,
                COALESCE(a.version, -1) AS assignment_version
                """;
        String siteJoins = target.inquiry() ? "" : """
                LEFT JOIN interior_cms.project_assignments a ON a.company_id = t.company_id AND a.project_id = t.id
                LEFT JOIN interior_cms.staff_accounts site ON site.company_id = a.company_id AND site.id = a.manager_id
                """;
        return jdbc.sql("""
                SELECT c.id, c.name, c.version, c.manager_id,
                       CASE WHEN sales.active AND (sales.email IS NULL OR sales.email_verified_at IS NOT NULL)
                            THEN sales.display_name ELSE sales.display_name || ' (비활성)' END AS sales_name,
                       %s
                %s
                LEFT JOIN interior_cms.staff_accounts sales ON sales.company_id = c.company_id AND sales.id = c.manager_id
                %s
                %s
                """.formatted(siteFields, source, siteJoins, SCOPE))
                .param("company", companyId).param("id", target.id())
                .query((rs, row) -> new Assignment(rs.getLong("id"), rs.getString("name"), rs.getString("project_name"),
                        rs.getObject("manager_id", Long.class), rs.getString("sales_name"),
                        rs.getObject("site_id", Long.class), rs.getString("site_name"),
                        rs.getLong("version"), rs.getLong("assignment_version")))
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    List<Change> history(long companyId, long customerId, Long projectId) {
        return jdbc.sql("""
                SELECT h.project_id, h.before_manager_id, h.after_manager_id, h.changed_at,
                       prev.display_name AS previous_name, nxt.display_name AS next_name, actor.display_name AS actor
                FROM interior_cms.assignment_history h
                JOIN interior_cms.customers c ON c.company_id = h.company_id AND c.id = h.customer_id
                JOIN interior_cms.staff_accounts actor ON actor.company_id = h.company_id AND actor.id = h.changed_by
                LEFT JOIN interior_cms.staff_accounts prev ON prev.company_id = h.company_id AND prev.id = h.before_manager_id
                LEFT JOIN interior_cms.staff_accounts nxt ON nxt.company_id = h.company_id AND nxt.id = h.after_manager_id
                WHERE h.company_id = :company AND h.customer_id = :customer AND c.archived = FALSE
                  AND (h.project_id IS NULL OR h.project_id = :project)
                ORDER BY h.id DESC
                """).param("company", companyId).param("customer", customerId).param("project", projectId)
                .query((rs, row) -> new Change(rs.getObject("project_id") == null ? "영업 담당" : "현장 담당",
                        rs.getObject("before_manager_id") == null ? "배정" :
                                rs.getObject("after_manager_id") == null ? "해제" : "재배정",
                        rs.getString("previous_name"), rs.getString("next_name"), rs.getString("actor"),
                        DISPLAY_TIME.format(rs.getObject("changed_at", OffsetDateTime.class)))).list();
    }

    /** 등록 트랜잭션에서 고객에 저장한 영업 담당 이력을 남기고 첫 현장 담당을 배정한다. */
    @Transactional
    public void recordInitial(long companyId, long customerId, Long projectId, Long salesId,
                              Long siteManagerId, long staffId) {
        if (salesId == null && siteManagerId == null) return;
        if (!directory.ready()) throw new IllegalArgumentException("담당자 배정 기능을 준비한 후 다시 시도해 주세요.");
        requireActive(companyId, staffId);
        if (salesId != null) {
            requireActive(companyId, salesId);
            long found = jdbc.sql("""
                    SELECT COUNT(*) FROM interior_cms.customers
                    WHERE company_id = :company AND id = :customer AND manager_id = :manager AND archived = FALSE
                    """).param("company", companyId).param("customer", customerId).param("manager", salesId)
                    .query(Long.class).single();
            if (found == 0) throw new IllegalArgumentException("고객의 영업 담당자를 확인해 주세요.");
            logChange(companyId, customerId, null, null, salesId, staffId);
        }
        if (siteManagerId != null) {
            requireActive(companyId, siteManagerId);
            if (projectId == null) throw new IllegalArgumentException("현장을 먼저 등록해 주세요.");
            insertSite(companyId, customerId, projectId, siteManagerId);
            logChange(companyId, customerId, projectId, null, siteManagerId, staffId);
        }
    }

    @Transactional
    public boolean update(long companyId, Target target, long staffId, long customerVersion,
                          Long assignmentVersion, Long salesId, Long siteManagerId) {
        var current = current(companyId, target, true);
        if (current.customerVersion() != customerVersion ||
                (!target.inquiry() && !Objects.equals(current.assignmentVersion(), assignmentVersion))) {
            throw new OptimisticLockingFailureException("담당자 정보가 변경되었습니다.");
        }
        boolean salesChanged = !Objects.equals(salesId, current.salesId());
        boolean siteChanged = !Objects.equals(siteManagerId, current.siteManagerId());
        if (target.inquiry() && siteChanged) throw new IllegalArgumentException("현장 전환 후 현장 담당자를 지정해 주세요.");
        requireActive(companyId, staffId);
        if (salesChanged && salesId != null) requireActive(companyId, salesId);
        if (siteChanged && siteManagerId != null) requireActive(companyId, siteManagerId);
        if (salesChanged) {
            int count = jdbc.sql("""
                    UPDATE interior_cms.customers
                    SET manager_id = :manager, version = version + 1, updated_at = CURRENT_TIMESTAMP
                    WHERE company_id = :company AND id = :customer AND version = :version AND archived = FALSE
                    """).param("company", companyId).param("customer", current.customerId())
                    .param("version", customerVersion).param("manager", salesId).update();
            if (count != 1) throw new OptimisticLockingFailureException("고객 정보가 변경되었습니다.");
            logChange(companyId, current.customerId(), null, current.salesId(), salesId, staffId);
        }
        if (siteChanged) {
            if (current.assignmentVersion() == -1) {
                insertSite(companyId, current.customerId(), target.projectId(), siteManagerId);
            } else {
                int count = jdbc.sql("""
                        UPDATE interior_cms.project_assignments
                        SET manager_id = :manager, version = version + 1, updated_at = CURRENT_TIMESTAMP
                        WHERE company_id = :company AND project_id = :project AND version = :version
                        """).param("company", companyId).param("project", target.projectId())
                        .param("version", assignmentVersion).param("manager", siteManagerId).update();
                if (count != 1) throw new OptimisticLockingFailureException("현장 담당자가 변경되었습니다.");
            }
            logChange(companyId, current.customerId(), target.projectId(), current.siteManagerId(), siteManagerId, staffId);
        }
        return salesChanged || siteChanged;
    }

    private void requireActive(long companyId, long staffId) {
        if (!directory.active(companyId, staffId)) throw new IllegalArgumentException("같은 업체의 활성 직원만 지정할 수 있습니다.");
    }

    private void insertSite(long companyId, long customerId, long projectId, long managerId) {
        int count = jdbc.sql("""
                INSERT INTO interior_cms.project_assignments (company_id, project_id, manager_id)
                SELECT p.company_id, p.id, :manager FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.company_id = p.company_id AND c.id = p.customer_id
                WHERE p.company_id = :company AND p.id = :project AND p.customer_id = :customer AND c.archived = FALSE
                """).param("company", companyId).param("project", projectId)
                .param("customer", customerId).param("manager", managerId).update();
        if (count != 1) throw new IllegalArgumentException("고객과 현장 정보를 확인해 주세요.");
    }

    private void logChange(long companyId, long customerId, Long projectId, Long before, Long after, long staffId) {
        jdbc.sql("""
                INSERT INTO interior_cms.assignment_history
                    (company_id, customer_id, project_id, before_manager_id, after_manager_id, changed_by)
                VALUES (:company, :customer, :project, :previous, :next, :actor)
                """).param("company", companyId).param("customer", customerId).param("project", projectId)
                .param("previous", before).param("next", after).param("actor", staffId).update();
    }
}
