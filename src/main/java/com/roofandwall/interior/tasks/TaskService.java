package com.roofandwall.interior.tasks;

import com.roofandwall.interior.history.HistoryForm;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.history.ProjectHistoryService;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.Errors;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;

@Service
@Transactional(readOnly = true)
public class TaskService {
    public static final List<String> KINDS = List.of("고객 재연락", "현장 방문", "실측", "견적 작성", "견적 발송", "계약 상담", "기타");
    private final JdbcClient jdbc;
    private final WorkDirectory directory;
    private final ProjectHistoryService history;

    public TaskService(JdbcClient jdbc, WorkDirectory directory, ProjectHistoryService history) {
        this.jdbc = jdbc;
        this.directory = directory;
        this.history = history;
    }

    public List<TaskItem> forProject(long companyId, long projectId) {
        return directory.ready() ? find(companyId, "AND t.project_id = :id", projectId) : List.of();
    }

    public List<TaskItem> forInquiry(long companyId, long inquiryId) {
        return directory.ready() ? find(companyId, "AND t.inquiry_id = :id", inquiryId) : List.of();
    }

    record InquiryTarget(long id, long customerId, String name, Long managerId, Long projectId) {}

    InquiryTarget inquiry(long companyId, long inquiryId) {
        return jdbc.sql("""
                SELECT q.id, q.customer_id, c.name, s.id AS manager_id, q.project_id
                FROM interior_cms.quick_inquiries q
                JOIN interior_cms.customers c ON c.company_id = q.company_id AND c.id = q.customer_id
                LEFT JOIN interior_cms.staff_accounts s ON s.company_id = c.company_id AND s.id = c.manager_id
                    AND s.active AND (s.email IS NULL OR s.email_verified_at IS NOT NULL)
                WHERE q.company_id = :company AND q.id = :inquiry AND c.archived = FALSE
                """).param("company", companyId).param("inquiry", inquiryId)
                .query((rs, n) -> new InquiryTarget(rs.getLong("id"), rs.getLong("customer_id"),
                        rs.getString("name"), rs.getObject("manager_id", Long.class),
                        rs.getObject("project_id", Long.class)))
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public List<TaskItem> forDashboard(long companyId, boolean includeCompleted) {
        return forDashboard(companyId, includeCompleted, null);
    }

    public List<TaskItem> forDashboard(long companyId, boolean includeCompleted, Long assigneeId) {
        String filter = includeCompleted ? "" : "AND t.completed_at IS NULL";
        if (assigneeId != null) filter += " AND t.assignee_id = :id";
        return directory.ready() ? find(companyId, filter, assigneeId) : List.of();
    }

    TaskItem require(long companyId, long id) {
        return find(companyId, "AND t.id = :id", id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private static final String VISIBLE_TASKS = """
                FROM interior_cms.followup_tasks t
                JOIN interior_cms.customers c ON c.company_id = t.company_id AND c.id = t.customer_id
                JOIN interior_cms.staff_accounts s ON s.company_id = t.company_id AND s.id = t.assignee_id
                LEFT JOIN interior_cms.construction_projects p
                  ON p.company_id = t.company_id AND p.customer_id = t.customer_id AND p.id = t.project_id
                LEFT JOIN interior_cms.quick_inquiries q
                  ON q.company_id = t.company_id AND q.customer_id = t.customer_id AND q.id = t.inquiry_id
                 AND q.project_id IS NULL
                WHERE t.company_id = :company AND c.archived = FALSE AND (p.id IS NOT NULL OR q.id IS NOT NULL)
                """;

    public record DashboardCounts(long today, long overdue) {}

    public DashboardCounts dashboardCounts(long companyId, Long assigneeId, LocalDateTime now) {
        if (!directory.ready()) return new DashboardCounts(0, 0);
        var day = now.toLocalDate();
        var query = jdbc.sql("""
                SELECT COUNT(CASE WHEN t.due_at >= :dayStart AND t.due_at < :dayEnd THEN 1 END),
                       COUNT(CASE WHEN t.due_at < :now THEN 1 END)
                """ + VISIBLE_TASKS + " AND t.completed_at IS NULL"
                + (assigneeId != null ? " AND t.assignee_id = :assignee" : ""))
                .param("company", companyId)
                .param("dayStart", day.atStartOfDay(TaskItem.SEOUL).toOffsetDateTime())
                .param("dayEnd", day.plusDays(1).atStartOfDay(TaskItem.SEOUL).toOffsetDateTime())
                .param("now", now.atZone(TaskItem.SEOUL).toOffsetDateTime());
        if (assigneeId != null) query.param("assignee", assigneeId);
        return query.query((rs, n) -> new DashboardCounts(rs.getLong(1), rs.getLong(2))).single();
    }

    private List<TaskItem> find(long companyId, String filter, Long id) {
        var query = jdbc.sql("""
                SELECT t.id, t.project_id, t.inquiry_id, t.kind, t.assignee_id, t.due_at, t.description,
                       t.completed_at, t.version, c.name AS customer_name, p.name AS project_name, s.display_name
                """ + VISIBLE_TASKS + filter + """

                ORDER BY CASE WHEN t.completed_at IS NULL THEN 0 ELSE 1 END, t.due_at, t.id
                """).param("company", companyId);
        if (id != null) query.param("id", id);
        return query.query((rs, n) -> new TaskItem(rs.getLong("id"), rs.getObject("project_id", Long.class),
                        rs.getObject("inquiry_id", Long.class), rs.getString("customer_name"), rs.getString("project_name"),
                        rs.getString("kind"), rs.getLong("assignee_id"), rs.getString("display_name"),
                        inSeoul(rs.getObject("due_at", OffsetDateTime.class)), rs.getString("description"),
                        inSeoul(rs.getObject("completed_at", OffsetDateTime.class)), rs.getLong("version"))).list();
    }

    private static LocalDateTime inSeoul(OffsetDateTime time) {
        return time == null ? null : time.atZoneSameInstant(TaskItem.SEOUL).toLocalDateTime();
    }

    public void validate(long companyId, TaskForm task, Errors errors) {
        if (!directory.ready()) {
            errors.reject("tasks", "현재 후속 업무를 등록할 수 없습니다. 업무 추가를 해제한 후 다시 시도해 주세요.");
            return;
        }
        if (task.getKind() == null || !KINDS.contains(task.getKind())) errors.reject("kind", "업무 종류를 선택해 주세요.");
        if (task.getAssigneeId() == null || !directory.active(companyId, task.getAssigneeId()))
            errors.reject("assignee", "이 업체에서 근무 중인 업무 담당자를 선택해 주세요.");
        if (task.getDueAt() == null) errors.reject("due", "업무 기한을 입력해 주세요.");
        if (task.getDescription() != null && task.getDescription().length() > 2000)
            errors.reject("description", "업무 메모는 2,000자 이내로 입력해 주세요.");
    }

    private long lockProjectCustomer(long companyId, long projectId) {
        return jdbc.sql("""
                SELECT id FROM interior_cms.customers
                WHERE company_id = :company AND archived = FALSE AND id = (
                    SELECT customer_id FROM interior_cms.construction_projects
                    WHERE company_id = :company AND id = :project
                ) FOR UPDATE
                """).param("company", companyId).param("project", projectId).query(Long.class)
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public void createForProject(long companyId, long projectId, long staffId, long assigneeId,
                                 LocalDateTime dueAt, String kind, String description, String requestKey) {
        long customerId = lockProjectCustomer(companyId, projectId);
        insert(companyId, customerId, projectId, null, staffId, assigneeId, dueAt, kind, description, requestKey);
    }

    @Transactional
    public void createForInquiry(long companyId, long customerId, long inquiryId, long staffId,
                                 long assigneeId, LocalDateTime dueAt, String requestKey) {
        createForInquiry(companyId, customerId, inquiryId, staffId, assigneeId, dueAt, "고객 재연락", null, requestKey);
    }

    @Transactional
    public void createForInquiry(long companyId, long customerId, long inquiryId, long staffId,
                                 long assigneeId, LocalDateTime dueAt, String kind, String description, String requestKey) {
        // 전환·보관과 동일한 순서로 잠근 뒤 대상이 아직 빠른 상담인지 확인한다.
        jdbc.sql("""
                SELECT id FROM interior_cms.customers
                WHERE company_id = :company AND id = :customer AND archived = FALSE FOR UPDATE
                """).param("company", companyId).param("customer", customerId)
                .query(Long.class).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        boolean converted = jdbc.sql("""
                SELECT project_id FROM interior_cms.quick_inquiries
                WHERE company_id = :company AND customer_id = :customer AND id = :inquiry
                FOR UPDATE
                """).param("company", companyId).param("customer", customerId).param("inquiry", inquiryId)
                .query((rs, n) -> rs.getObject("project_id") != null).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (converted) throw new OptimisticLockingFailureException("이미 현장으로 전환된 상담입니다.");
        insert(companyId, customerId, null, inquiryId, staffId, assigneeId, dueAt, kind, description, requestKey);
    }

    /** 상담과 약속을 한 트랜잭션으로 저장한다. 재전송이라면 기존 상담에 업무를 뒤늦게 붙이지 않는다. */
    @Transactional
    public void saveWithConsultation(long companyId, long projectId, long staffId, HistoryForm draft) {
        boolean inserted = history.saveConsultation(companyId, projectId, staffId, null, draft);
        var task = draft.getTask();
        if (!inserted) {
            if (!matchesRegistration(companyId,projectId,staffId,draft))
                throw new ProjectHistoryService.ReusedRequest();
            return;
        }
        if (!draft.isAddTask()) return;
        createForProject(companyId, projectId, staffId, task.getAssigneeId(), task.getDueAt(),
                task.getKind(), task.getDescription(), draft.getRequestKey());
    }

    private record SavedTask(Long project, Long inquiry, long author, long assignee, LocalDateTime due,
                             String kind, String description) {}

    public boolean matchesRegistration(long company, long project, long staff, CustomerItem form) {
        var task = form.getTask();
        var expected = form.isAddTask() ? new SavedTask(project, null, staff, task.getAssigneeId(),
                task.getDueAt(), task.getKind(), task.getDescription()) : null;
        return Objects.equals(expected, savedTask(company, form.getRequestKey()));
    }

    private SavedTask savedTask(long company, String key) {
        return jdbc.sql("""
                SELECT project_id,inquiry_id,created_by,assignee_id,due_at,kind,description
                FROM interior_cms.followup_tasks WHERE company_id=:company AND request_key=:key
                """).param("company", company).param("key", key)
                .query((r,n) -> new SavedTask(r.getObject(1,Long.class), r.getObject(2,Long.class),
                        r.getLong(3), r.getLong(4), r.getObject(5,OffsetDateTime.class)
                        .atZoneSameInstant(TaskItem.SEOUL).toLocalDateTime(), r.getString(6), r.getString(7)))
                .optional().orElse(null);
    }

    static final class ReusedTask extends OptimisticLockingFailureException {
        ReusedTask() { super("같은 요청으로 다른 업무가 이미 저장되었습니다."); }
    }

    private void insert(long companyId, long customerId, Long projectId, Long inquiryId, long staffId,
                        long assigneeId, LocalDateTime dueAt, String kind, String description, String requestKey) {
        // 같은 고객에 대한 저장은 고객 잠금 이후 확인한다. 다른 대상과의 요청 키 충돌은 UNIQUE로 차단한다.
        var previous = savedTask(companyId, requestKey);
        if (previous != null) {
            if (!previous.equals(new SavedTask(projectId, inquiryId, staffId, assigneeId, dueAt, kind, description)))
                throw new ReusedTask();
            return;
        }
        requireActive(companyId, assigneeId);
        jdbc.sql("""
                INSERT INTO interior_cms.followup_tasks
                    (company_id, customer_id, project_id, inquiry_id, created_by, assignee_id,
                     due_at, kind, description, request_key)
                VALUES (:company, :customer, :project, :inquiry, :creator, :assignee, :due, :kind, :description, :key)
                """).param("company", companyId).param("customer", customerId).param("project", projectId)
                .param("inquiry", inquiryId).param("creator", staffId).param("assignee", assigneeId)
                .param("due", dueAt.atZone(TaskItem.SEOUL).toOffsetDateTime()).param("kind", kind)
                .param("description", description).param("key", requestKey).update();
    }

    private void requireActive(long companyId, long assigneeId) {
        if (!directory.active(companyId, assigneeId))
            throw new DataIntegrityViolationException("사용할 수 없는 업무 담당자입니다.");
    }

    // 빠른 상담의 현장 전환이나 고객 보관과 경합할 때 항상 고객부터 잠근다.
    private TaskItem forChange(long companyId, long id, Long version) {
        jdbc.sql("""
                SELECT id FROM interior_cms.customers WHERE company_id = :company AND archived = FALSE AND id = (
                    SELECT customer_id FROM interior_cms.followup_tasks WHERE company_id = :company AND id = :id
                ) FOR UPDATE
                """).param("company", companyId).param("id", id).query(Long.class)
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var task = require(companyId, id);
        if (version == null || task.version() != version)
            throw new OptimisticLockingFailureException("업무가 변경되었습니다.");
        return task;
    }

    @Transactional
    public TaskItem update(long companyId, long id, TaskForm form) {
        var task = forChange(companyId, id, form.getVersion());
        requireActive(companyId, form.getAssigneeId());
        int count = jdbc.sql("""
                UPDATE interior_cms.followup_tasks
                SET assignee_id = :assignee, due_at = :due, description = :description, kind = :kind,
                    version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE company_id = :company AND id = :id AND version = :version
                """).param("assignee", form.getAssigneeId()).param("kind", form.getKind())
                .param("due", form.getDueAt().atZone(TaskItem.SEOUL).toOffsetDateTime())
                .param("description", form.getDescription()).param("company", companyId)
                .param("id", id).param("version", task.version()).update();
        if (count != 1) throw new OptimisticLockingFailureException("업무가 변경되었습니다.");
        return task;
    }

    @Transactional
    public TaskItem toggle(long companyId, long id, long staffId, Long version) {
        var task = forChange(companyId, id, version);
        int count = jdbc.sql("""
                UPDATE interior_cms.followup_tasks
                SET completed_at = CASE WHEN completed_at IS NULL THEN CURRENT_TIMESTAMP ELSE NULL END,
                    completed_by = :staff, version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE company_id = :company AND id = :id AND version = :version
                """).param("staff", task.completed() ? null : staffId).param("company", companyId)
                .param("id", id).param("version", task.version()).update();
        if (count != 1) throw new OptimisticLockingFailureException("업무가 변경되었습니다.");
        return task;
    }
}
