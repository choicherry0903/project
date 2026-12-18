package com.roofandwall.interior.customer.service;

import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.repository.CustomerRepository;
import com.roofandwall.interior.history.HistorySchema;
import com.roofandwall.interior.history.ProjectHistoryService;
import com.roofandwall.interior.tasks.TaskService;
import com.roofandwall.interior.work.RegistrationLock;
import com.roofandwall.interior.work.WorkDirectory;
import com.roofandwall.interior.work.RegistrationWork;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

@Service
@Transactional(readOnly = true)
public class ProjectRegistrationService {
    private final JdbcClient jdbc;
    private final CustomerRepository customers;
    private final ProjectHistoryService history;
    private final HistorySchema schema;
    private final WorkDirectory directory;
    private final RegistrationWork work;
    private final TaskService tasks;
    private final RegistrationLock registrations;

    public ProjectRegistrationService(JdbcClient jdbc, CustomerRepository customers, ProjectHistoryService history,
                                      HistorySchema schema, WorkDirectory directory, RegistrationWork work, TaskService tasks,
                                      RegistrationLock registrations) {
        this.jdbc = jdbc;
        this.customers = customers;
        this.history = history;
        this.schema = schema;
        this.directory = directory;
        this.work = work;
        this.tasks = tasks;
        this.registrations = registrations;
    }

    public record ExistingProject(long id, String name, String address) {}
    public record OpenInquiry(long id, String received, String source) {}
    public record ExistingCustomer(long id, String name, String phone, String manager,
                                   List<ExistingProject> projects, List<OpenInquiry> inquiries) {}

    public static String phoneDigits(String phone) {
        return phone == null ? "" : phone.replaceAll("[^0-9]", "");
    }

    public boolean canAddProject() {
        return schema.ready();
    }

    /** 빠른 상담과 고객 등록이 같은 번호를 동시에 처음 접수해도 후속 요청에는 기존 고객을 표시한다. */
    @Transactional
    public <T> T registerByPhone(long company, String phone, Function<List<ExistingCustomer>, T> submit) {
        String digits = phoneDigits(phone);
        if (!digits.isEmpty()) registrations.lock(company, "customer", digits);
        // 잠금 획득과 조회를 다른 SQL로 실행해 직전 등록 트랜잭션의 커밋을 반영한다.
        return submit.apply(findByPhone(company, phone));
    }

    /** 같은 번호를 쓰는 가족 등도 있으므로 고객별로 현장을 묶고 선택은 직원에게 맡긴다. */
    public List<ExistingCustomer> findByPhone(long companyId, String phone) {
        String digits = phoneDigits(phone);
        if (digits.isEmpty()) return List.of();
        var matches = jdbc.sql("""
                SELECT c.id AS customer_id, c.name AS customer_name, c.phone, p.id, p.name, s.display_name AS manager,
                       TRIM(CONCAT(p.address, ' ', COALESCE(p.detail_address, ''))) AS site_address
                FROM interior_cms.customers c
                LEFT JOIN interior_cms.construction_projects p ON p.company_id = c.company_id AND p.customer_id = c.id
                LEFT JOIN interior_cms.staff_accounts s ON s.company_id = c.company_id AND s.id = c.manager_id AND s.active
                  AND (s.email IS NULL OR s.email_verified_at IS NOT NULL)
                WHERE c.company_id = :companyId AND c.archived = FALSE
                  AND REGEXP_REPLACE(c.phone, '[^0-9]', '', 'g') = :digits
                ORDER BY c.id DESC, p.id DESC
                """)
                .param("companyId", companyId).param("digits", digits)
                .query(rs -> {
                    var grouped = new LinkedHashMap<Long, ExistingCustomer>();
                    while (rs.next()) {
                        long id = rs.getLong("customer_id");
                        var customer = grouped.get(id);
                        if (customer == null) {
                            customer = new ExistingCustomer(id, rs.getString("customer_name"),
                                    rs.getString("phone"), rs.getString("manager"), new ArrayList<>(), new ArrayList<>());
                            grouped.put(id, customer);
                        }
                        if (rs.getObject("id") != null) {
                            customer.projects().add(new ExistingProject(rs.getLong("id"),
                                    rs.getString("name"), rs.getString("site_address")));
                        }
                    }
                    return grouped;
                });
        if (!matches.isEmpty() && directory.ready()) {
            var date = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(ZoneId.of("Asia/Seoul"));
            jdbc.sql("""
                    SELECT id, customer_id, source, created_at FROM interior_cms.quick_inquiries
                    WHERE company_id = :company AND customer_id IN (:ids) AND project_id IS NULL
                    ORDER BY id DESC
                    """).param("company", companyId).param("ids", matches.keySet()).query(rs -> {
                var customer = matches.get(rs.getLong("customer_id"));
                customer.inquiries().add(new OpenInquiry(rs.getLong("id"),
                        date.format(rs.getObject("created_at", OffsetDateTime.class)), rs.getString("source")));
            });
        }
        return List.copyOf(matches.values());
    }

    public static final class ReusedRegistration extends RuntimeException {}

    // 신규 고객과 기존 고객의 현장 추가는 같은 양식에서 분기한다. 키뿐 아니라 선택한 경로도 구분한다.
    public Optional<Long> replay(long company, long staff, Long existingCustomer, CustomerItem form) {
        var key = form.getRequestKey();
        var found = jdbc.sql("""
                SELECT p.id,p.customer_id,p.name,p.address,c.name,c.phone,c.memo,c.manager_id,c.request_key,c.archived
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id
                WHERE p.company_id=:company AND p.request_key=:key
                """).param("company",company).param("key",key).query((r,n) -> {
            boolean newCustomer = existingCustomer==null;
            if (r.getBoolean(10) || newCustomer!=key.equals(r.getString(9))
                    || !Objects.equals(form.getProjectName(),r.getString(3))
                    || !Objects.equals(form.getSiteAddress(),r.getString(4))
                    || (!newCustomer && existingCustomer!=r.getLong(2))
                    || (newCustomer && (!Objects.equals(form.getCustomerName(),r.getString(5))
                        || !Objects.equals(form.getCustomerPhone(),r.getString(6))
                        || !Objects.equals(form.getMemo(),r.getString(7))
                        || !Objects.equals(form.getSalesId(),r.getObject(8,Long.class))))) throw new ReusedRegistration();
            return r.getLong(1);
        }).optional();
        if (found.isEmpty()) return found;
        long project=found.get();
        record Line(long author, String category, String custom, String text) {}
        var expected=form.getConsultationItems().stream().filter(i -> i.getContent()!=null && !i.getContent().isBlank())
                .map(i -> new Line(staff,i.getCategory(),"기타".equals(i.getCategory()) ? i.getCustomCategory() : null,
                        i.getContent())).toList();
        var historySql=schema.ready() ? """
                SELECT h.author_id,i.category,i.custom_category,i.content
                FROM interior_cms.project_history h
                JOIN interior_cms.project_history_items i
                  ON i.company_id=h.company_id AND i.project_id=h.project_id AND i.event_id=h.id
                WHERE h.company_id=:company AND h.project_id=:project AND h.request_key=:key ORDER BY i.sort_order
                """ : """
                SELECT i.author_id,i.category,i.custom_category,i.content
                FROM interior_cms.customer_consultation_items i
                JOIN interior_cms.construction_projects p ON p.company_id=i.company_id AND p.customer_id=i.customer_id
                WHERE p.company_id=:company AND p.id=:project AND p.request_key=:key ORDER BY i.sort_order
                """;
        var stored=jdbc.sql(historySql).param("company",company).param("project",project).param("key",key)
                .query((r,n) -> new Line(r.getLong(1),r.getString(2),r.getString(3),r.getString(4))).list();
        if (!expected.equals(stored)) throw new ReusedRegistration();
        if (directory.ready()) {
            var manager=jdbc.sql("""
                    SELECT manager_id FROM interior_cms.project_assignments
                    WHERE company_id=:company AND project_id=:project AND manager_id IS NOT NULL
                    """).param("company",company).param("project",project).query(Long.class).optional().orElse(null);
            if (!Objects.equals(manager,form.getSiteManagerId()) || !tasks.matchesRegistration(company,project,staff,form))
                throw new ReusedRegistration();
        }
        return found;
    }

    @Transactional
    public long addProject(long companyId, long sourceProjectId, long staffId, CustomerItem form) {
        if (!canAddProject()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "현장별 상담 이력을 설정한 뒤 새 현장을 추가할 수 있습니다.");
        }
        // 고객 보관 및 같은 요청의 동시 제출과 직렬화한다. 고객 ID는 요청 본문에서 받지 않는다.
        long customerId = jdbc.sql("""
                SELECT id FROM interior_cms.customers
                WHERE company_id = :companyId AND archived = FALSE AND id = (
                    SELECT customer_id FROM interior_cms.construction_projects
                    WHERE company_id = :companyId AND id = :sourceProjectId
                )
                FOR UPDATE
                """)
                .param("companyId", companyId).param("sourceProjectId", sourceProjectId)
                .query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var existing = replay(companyId, staffId, customerId, form);
        if (existing.isPresent()) return existing.get();

        long projectId = customers.insertProject(companyId, customerId, form);
        // 다른 직원이 현장을 추가하기 전에 연 고객 전체 보관 확인서는 다시 확인해야 한다.
        jdbc.sql("""
                UPDATE interior_cms.customers SET version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE company_id = :companyId AND id = :customerId
                """).param("companyId", companyId).param("customerId", customerId).update();
        history.recordInitial(companyId, projectId, staffId, form.getConsultationItems());
        work.record(companyId, customerId, projectId, staffId, form, false);
        return projectId;
    }
}
