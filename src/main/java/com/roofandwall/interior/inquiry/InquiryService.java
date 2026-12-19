package com.roofandwall.interior.inquiry;

import com.roofandwall.interior.assignment.AssignmentService;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.repository.CustomerRepository;
import com.roofandwall.interior.customer.service.ProjectRegistrationService;
import com.roofandwall.interior.history.ProjectHistoryService;
import com.roofandwall.interior.tasks.TaskService;
import com.roofandwall.interior.work.RegistrationWork;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class InquiryService {
    private static final DateTimeFormatter DISPLAY_TIME =
            DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(ZoneId.of("Asia/Seoul"));
    private final JdbcClient jdbc;
    private final WorkDirectory directory;
    private final CustomerRepository customers;
    private final ProjectHistoryService history;
    private final AssignmentService assignments;
    private final TaskService tasks;
    private final RegistrationWork work;

    public InquiryService(JdbcClient jdbc, WorkDirectory directory, CustomerRepository customers,
                          ProjectHistoryService history, AssignmentService assignments, TaskService tasks, RegistrationWork work) {
        this.jdbc = jdbc;
        this.directory = directory;
        this.customers = customers;
        this.history = history;
        this.assignments = assignments;
        this.tasks = tasks;
        this.work = work;
    }

    public record Entry(long id, String name, String phone, String source, String memo, String author,
                        String received, String manager, Long projectId, String projectName) {
        public String digits() { return ProjectRegistrationService.phoneDigits(phone); }
    }

    private static final int PAGE_SIZE = 30;
    public record Page(List<Entry> entries, long total) {
        public long pages() { return (total + PAGE_SIZE - 1) / PAGE_SIZE; }
    }

    public Page page(long companyId, String query, String state, int page) {
        if (page < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return read(companyId, null, query, state, page);
    }

    public Entry detail(long companyId, long id) {
        return read(companyId, id, "", "", 1).entries().stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private Page read(long companyId, Long id, String query, String state, int page) {
        var sql = """
                SELECT i.id, c.name, c.phone, i.source, i.memo, i.created_at, i.project_id,
                       a.display_name AS author, s.display_name AS manager, p.name AS project_name,
                       COUNT(*) OVER () AS total
                FROM interior_cms.quick_inquiries i
                JOIN interior_cms.customers c ON c.company_id = i.company_id AND c.id = i.customer_id
                JOIN interior_cms.staff_accounts a ON a.company_id = i.company_id AND a.id = i.author_id
                LEFT JOIN interior_cms.staff_accounts s ON s.company_id = c.company_id AND s.id = c.manager_id
                LEFT JOIN interior_cms.construction_projects p
                    ON p.company_id = i.company_id AND p.id = i.project_id AND p.customer_id = i.customer_id
                WHERE i.company_id = :company AND c.archived = FALSE
                """;
        if (id != null) sql += " AND i.id = :id";
        if ("open".equals(state)) sql += " AND i.project_id IS NULL";
        if ("converted".equals(state)) sql += " AND i.project_id IS NOT NULL";
        if (!query.isBlank()) sql += """
                 AND (POSITION(LOWER(:query) IN LOWER(c.name)) > 0
                   OR POSITION(LOWER(:query) IN LOWER(i.memo)) > 0
                   OR (:phone <> '' AND POSITION(:phone IN REGEXP_REPLACE(c.phone, '[^0-9]', '', 'g')) > 0))
                """;
        var statement = jdbc.sql(sql + " ORDER BY CASE WHEN i.project_id IS NULL THEN 0 ELSE 1 END, i.id DESC"
                        + " LIMIT :limit OFFSET :offset")
                .param("company", companyId).param("limit", PAGE_SIZE).param("offset", (long) (page - 1) * PAGE_SIZE);
        if (id != null) statement.param("id", id);
        if (!query.isBlank()) statement.param("query", query).param("phone",
                query.matches("[0-9+(). -]+") ? ProjectRegistrationService.phoneDigits(query) : "");
        return statement.query(rs -> {
            var entries = new java.util.ArrayList<Entry>();
            long total = 0;
            while (rs.next()) {
                total = rs.getLong("total");
                entries.add(new Entry(rs.getLong("id"), rs.getString("name"),
                rs.getString("phone"), rs.getString("source"), rs.getString("memo"), rs.getString("author"),
                DISPLAY_TIME.format(rs.getObject("created_at", OffsetDateTime.class)), rs.getString("manager"),
                rs.getObject("project_id", Long.class), rs.getString("project_name")));
            }
            return new Page(entries, total);
        });
    }

    record Replay(long id, boolean same) {}

    Optional<Replay> registered(long companyId, long staffId, InquiryForm form, String choice) {
        var key=form.getRequestKey();
        return jdbc.sql("""
                SELECT i.id,i.source,i.memo,c.id,c.name,c.phone,c.request_key,c.manager_id,t.due_at
                FROM interior_cms.quick_inquiries i JOIN interior_cms.customers c
                  ON c.company_id = i.company_id AND c.id = i.customer_id
                LEFT JOIN interior_cms.followup_tasks t ON t.company_id=i.company_id AND t.customer_id=i.customer_id
                  AND t.request_key=i.request_key AND (t.inquiry_id=i.id OR t.project_id=i.project_id)
                WHERE i.company_id = :company AND i.request_key = :key AND i.author_id = :author AND c.archived = FALSE
                """).param("company", companyId).param("author", staffId).param("key", key)
                .query((r,n) -> {
                    boolean newCustomer=key.equals(r.getString(7));
                    boolean customerMatches=newCustomer
                            ? (choice.isEmpty() || "new".equals(choice)) && Objects.equals(form.getCustomerName(),r.getString(5))
                                && Objects.equals(form.getSalesId(),r.getObject(8,Long.class))
                            : choice.equals(Long.toString(r.getLong(4)));
                    var due=r.getObject(9,OffsetDateTime.class);
                    return new Replay(r.getLong(1),customerMatches
                            && ProjectRegistrationService.phoneDigits(form.getCustomerPhone())
                                .equals(ProjectRegistrationService.phoneDigits(r.getString(6)))
                            && Objects.equals(form.getSource(),r.getString(2)) && Objects.equals(form.getMemo(),r.getString(3))
                            && Objects.equals(form.getDueAt(),due==null ? null : due.atZoneSameInstant(ZoneId.of("Asia/Seoul")).toLocalDateTime()));
                }).optional();
    }

    @Transactional
    public long register(long companyId, long staffId, InquiryForm form, Long existingCustomerId) {
        requireAvailable(companyId, staffId);
        long customerId;
        Long salesId;
        if (existingCustomerId == null) {
            salesId = form.getSalesId();
            if (salesId != null && !directory.active(companyId, salesId))
                throw new IllegalArgumentException("같은 업체의 활성 영업 담당자를 선택해 주세요.");
            var keys = new GeneratedKeyHolder();
            jdbc.sql("""
                    INSERT INTO interior_cms.customers
                        (company_id, version, created_at, updated_at, name, phone, source, manager_id, request_key, archived)
                    VALUES (:company, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :name, :phone, :source, :sales, :key, FALSE)
                    """).param("company", companyId).param("name", form.getCustomerName())
                    .param("phone", form.getCustomerPhone()).param("source", form.getSource())
                    .param("sales", salesId).param("key", form.getRequestKey()).update(keys, "id");
            customerId = keys.getKey().longValue();
            if (salesId != null) assignments.recordInitial(companyId, customerId, null, salesId, null, staffId);
        } else {
            customerId = existingCustomerId;
            // 기존 고객의 이름·번호·영업 담당자는 바꾸지 않는다. 변경된 연락처도 잠금 안에서 다시 확인한다.
            salesId = jdbc.sql("""
                    SELECT COALESCE(manager_id, 0) FROM interior_cms.customers
                    WHERE company_id = :company AND id = :customer AND archived = FALSE
                      AND REGEXP_REPLACE(phone, '[^0-9]', '', 'g') = :digits FOR UPDATE
                    """).param("company", companyId).param("customer", customerId)
                    .param("digits", ProjectRegistrationService.phoneDigits(form.getCustomerPhone()))
                    .query(Long.class).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if (salesId == 0 || !directory.active(companyId, salesId)) salesId = null;
            bumpCustomerVersion(companyId, customerId);
        }
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO interior_cms.quick_inquiries (company_id, customer_id, author_id, request_key, source, memo)
                VALUES (:company, :customer, :author, :key, :source, :memo)
                """).param("company", companyId).param("customer", customerId).param("author", staffId)
                .param("key", form.getRequestKey()).param("source", form.getSource()).param("memo", form.getMemo())
                .update(keys, "id");
        long inquiryId = keys.getKey().longValue();
        if (form.getDueAt() != null) {
            tasks.createForInquiry(companyId, customerId, inquiryId, staffId, salesId == null ? staffId : salesId,
                    form.getDueAt(), form.getRequestKey());
        }
        return inquiryId;
    }

    private record Source(Long projectId, String memo, long author, String key, OffsetDateTime at) {}

    // 현장 등록 키를 접수·작성자·입력값에 묶는다. 같은 양식을 수정한 뒤 보낸 경우도 재전송과 구분한다.
    private static String conversionKey(long companyId, long staffId, long id, CustomerItem form) {
        var data = new StringBuilder("inquiry-v1");
        appendFields(data, companyId, staffId, id, form.getProjectName(), form.getSiteAddress(),
                form.getSiteManagerId(), form.isAddTask());
        if (form.isAddTask()) {
            var task = form.getTask();
            appendFields(data, task.getKind(), task.getAssigneeId(), task.getDueAt(), task.getDescription());
        }
        for (var item : form.getConsultationItems()) {
            appendFields(data, item.getCategory(), item.getCustomCategory(), item.getContent());
        }
        return UUID.nameUUIDFromBytes(data.toString().getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static void appendFields(StringBuilder data, Object... fields) {
        for (var field : fields) {
            String text = field == null ? "" : field.toString();
            data.append(text.length()).append(':').append(text);
        }
    }

    /** 다른 입력으로 이미 전환됐다면 빈 결과를 반환해 현재 편집 내용을 보존한다. */
    @Transactional
    public Optional<Long> convert(long companyId, long staffId, long id, CustomerItem form) {
        requireAvailable(companyId, staffId);
        // 후속 업무와 같은 순서로 고객을 먼저 잠근 다음 상담을 재조회한다.
        long customerId = jdbc.sql("""
                SELECT id FROM interior_cms.customers
                WHERE company_id = :company AND archived = FALSE AND id = (
                    SELECT customer_id FROM interior_cms.quick_inquiries WHERE company_id = :company AND id = :id
                ) FOR UPDATE
                """).param("company", companyId).param("id", id).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var source = jdbc.sql("""
                SELECT project_id, memo, author_id, request_key, created_at
                FROM interior_cms.quick_inquiries
                WHERE company_id = :company AND id = :id AND customer_id = :customer FOR UPDATE
                """).param("company", companyId).param("id", id).param("customer", customerId)
                .query((rs, n) -> new Source(rs.getObject("project_id", Long.class),
                        rs.getString("memo"), rs.getLong("author_id"), rs.getString("request_key"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        form.setRequestKey(conversionKey(companyId, staffId, id, form));
        if (source.projectId() != null) {
            return jdbc.sql("""
                    SELECT id FROM interior_cms.construction_projects
                    WHERE company_id = :company AND customer_id = :customer AND id = :project AND request_key = :key
                    """).param("company", companyId).param("customer", customerId)
                    .param("project", source.projectId()).param("key", form.getRequestKey()).query(Long.class).optional();
        }
        long projectId = customers.insertProject(companyId, customerId, form);
        work.record(companyId, customerId, projectId, staffId, form, false);
        history.recordInquiry(companyId, projectId, source.author(), source.key(), source.at(), source.memo());
        history.recordInitial(companyId, projectId, staffId, form.getConsultationItems());
        jdbc.sql("""
                UPDATE interior_cms.quick_inquiries SET project_id = :project, updated_at = CURRENT_TIMESTAMP
                WHERE company_id = :company AND id = :id AND customer_id = :customer
                """).param("project", projectId).param("company", companyId).param("id", id)
                .param("customer", customerId).update();
        jdbc.sql("""
                UPDATE interior_cms.followup_tasks
                SET project_id = :project, inquiry_id = NULL, version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE company_id = :company AND customer_id = :customer AND inquiry_id = :id
                """).param("project", projectId).param("company", companyId)
                .param("customer", customerId).param("id", id).update();
        bumpCustomerVersion(companyId, customerId);
        return Optional.of(projectId);
    }

    private void requireAvailable(long companyId, long staffId) {
        if (!directory.ready()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        if (!directory.active(companyId, staffId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private void bumpCustomerVersion(long companyId, long customerId) {
        jdbc.sql("""
                UPDATE interior_cms.customers SET version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE company_id = :company AND id = :id
                """).param("company", companyId).param("id", customerId).update();
    }
}
