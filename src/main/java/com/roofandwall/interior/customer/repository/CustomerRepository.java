package com.roofandwall.interior.customer.repository;

import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.history.HistorySchema;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.springframework.jdbc.support.GeneratedKeyHolder;

/** 기존 Supabase 테이블의 고객 조회와 등록을 담당한다. */
@Repository
public class CustomerRepository {

    private final JdbcClient jdbcClient;
    private final HistorySchema schema;
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter
            .ofPattern("yyyy.MM.dd HH:mm").withZone(ZoneId.of("Asia/Seoul"));


    public CustomerRepository(JdbcClient jdbcClient, HistorySchema schema) {
        this.jdbcClient = jdbcClient;
        this.schema = schema;
    }

    public List<CustomerItem> findAll(long companyId) {
        return search(companyId, "", "");
    }

    private static final int PAGE_SIZE = 30;
    private static final String COLUMNS = """
                SELECT p.id, p.customer_id, p.name AS project_name, p.on_hold,
                       c.name AS customer_name, c.phone AS customer_phone,
                       TRIM(CONCAT(p.address, ' ', COALESCE(p.detail_address, ''))) AS site_address,
                       p.status
                """;
    private static final String VISIBLE_PROJECTS = """
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c
                  ON c.id = p.customer_id AND c.company_id = p.company_id
                WHERE p.company_id = :companyId AND c.archived = FALSE
                """;
    // POSITION은 %, _ 등의 문자를 검색어 그대로 처리한다.
    private static final String KEYWORD = """
                  AND (POSITION(LOWER(:q) IN LOWER(c.name)) > 0
                       OR POSITION(LOWER(:q) IN LOWER(p.name)) > 0
                       OR POSITION(LOWER(:q) IN LOWER(CONCAT(p.address, ' ', COALESCE(p.detail_address, '')))) > 0
                """;

    private JdbcClient.StatementSpec filtered(long companyId, String query, String status,
                                              String projection, String suffix) {
        String phone = query.matches("[0-9 +().-]+") ? query.replaceAll("[^0-9]", "") : "";
        String where = VISIBLE_PROJECTS;
        if ("ON_HOLD".equals(status)) where += " AND p.on_hold";
        else if (!status.isEmpty()) where += " AND p.status = :status AND NOT p.on_hold";
        if (!query.isEmpty()) {
            where += KEYWORD;
            if (!phone.isEmpty()) where += " OR POSITION(:phone IN REGEXP_REPLACE(c.phone, '[^0-9]', '', 'g')) > 0";
            where += ")";
        }
        var sql = jdbcClient.sql(projection + where + suffix).param("companyId", companyId);
        if (!status.isEmpty() && !"ON_HOLD".equals(status)) sql.param("status", status);
        if (!query.isEmpty()) sql.param("q", query);
        if (!phone.isEmpty()) sql.param("phone", phone);
        return sql;
    }

    public List<CustomerItem> search(long companyId, String query, String status) {
        return rows(companyId, query, status, 0);
    }

    public record ProjectPage(List<CustomerItem> rows, int page, int pages, int projects, int customers) {}

    public ProjectPage searchPage(long companyId, String query, String status, int page, Long projectId) {
        // 첫 페이지에 결과가 모두 들어오면 별도 집계 쿼리가 필요 없다.
        List<CustomerItem> first = page <= 1 && projectId == null ? rows(companyId, query, status, 1) : null;
        if (first != null && first.size() <= PAGE_SIZE) {
            int customers = (int) first.stream().map(CustomerItem::getCustomerId).distinct().count();
            return new ProjectPage(first, 1, 1, first.size(), customers);
        }
        // 알림 등에서 현장 번호만 가지고 이동해도 그 현장이 속한 페이지를 연다.
        record Totals(int projects, int customers, int newer) {}
        var totals = filtered(companyId, query, status, """
                SELECT COUNT(*), COUNT(DISTINCT p.customer_id), COUNT(CASE WHEN p.id > :selected THEN 1 END)
                """, "").param("selected", projectId == null ? Long.MAX_VALUE : projectId)
                .query((rs, n) -> new Totals(rs.getInt(1), rs.getInt(2), rs.getInt(3))).single();
        int pages = Math.max(1, Math.ceilDiv(totals.projects(), PAGE_SIZE));
        if (projectId != null) page = totals.newer() / PAGE_SIZE + 1;
        page = Math.clamp(page, 1, pages);
        var result = first != null && page == 1 ? first : rows(companyId, query, status, page);
        return new ProjectPage(result.subList(0, Math.min(result.size(), PAGE_SIZE)), page, pages,
                totals.projects(), totals.customers());
    }

    private List<CustomerItem> rows(long companyId, String query, String status, int page) {
        String order = " ORDER BY p.id DESC";
        if (page > 0) order += " LIMIT :limit OFFSET :offset";
        var sql = filtered(companyId, query, status, COLUMNS, order);
        if (page > 0) sql.param("limit", PAGE_SIZE + 1).param("offset", (page - 1L) * PAGE_SIZE);
        return sql.query((rs, rowNum) -> {
                    var item = new CustomerItem(rs.getLong("id"), rs.getString("project_name"),
                            rs.getString("customer_name"), rs.getString("customer_phone"),
                            rs.getString("site_address"), rs.getString("status"));
                    item.setCustomerId(rs.getLong("customer_id"));
                    item.setOnHold(rs.getBoolean("on_hold"));
                    return item;
                })
                .list();
    }


    public List<String> projectNames(long companyId, long customerId) {
        return jdbcClient.sql("""
                SELECT p.name FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.id = p.customer_id AND c.company_id = p.company_id
                WHERE p.company_id = :company AND p.customer_id = :customer AND NOT c.archived
                ORDER BY p.id DESC
                """).param("company", companyId).param("customer", customerId).query(String.class).list();
    }

    private static final String DETAIL = """
                SELECT p.id, p.customer_id, p.version AS project_version, c.version AS customer_version, p.name AS project_name,
                       c.name AS customer_name, c.phone AS customer_phone,
                       TRIM(CONCAT(p.address, ' ', COALESCE(p.detail_address, ''))) AS site_address,
                       p.status, p.on_hold, p.hold_reason, c.memo %s
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.id = p.customer_id AND c.company_id = p.company_id
                %s
                WHERE p.company_id = :companyId AND p.id = :projectId AND c.archived = FALSE
                """;

    public Optional<CustomerItem> findDetail(long companyId, long projectId) {
        return jdbcClient.sql(DETAIL.formatted("", ""))
                .param("companyId", companyId).param("projectId", projectId)
                .query((rs, rowNum) -> project(rs)).optional();
    }

    private static CustomerItem project(ResultSet rs) throws SQLException {
        var item = new CustomerItem(rs.getLong("id"), rs.getString("project_name"),
                rs.getString("customer_name"), rs.getString("customer_phone"),
                rs.getString("site_address"), rs.getString("status"));
        item.setCustomerId(rs.getLong("customer_id"));
        item.setCustomerVersion(rs.getLong("customer_version"));
        item.setProjectVersion(rs.getLong("project_version"));
        item.setOnHold(rs.getBoolean("on_hold"));
        item.setHoldReason(rs.getString("hold_reason"));
        item.setMemo(rs.getString("memo"));
        return item;
    }

    public long insertCustomer(long companyId, CustomerItem form) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcClient.sql("""
                INSERT INTO interior_cms.customers
                    (company_id, version, created_at, updated_at, name, phone, memo, manager_id, request_key, archived)
                VALUES
                    (:companyId, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP,
                     :customerName, :customerPhone, :memo, :salesId, :requestKey, FALSE)
                """)
                .param("companyId", companyId)
                .param("customerName", form.getCustomerName())
                .param("customerPhone", form.getCustomerPhone())
                .param("salesId", form.getSalesId())
                .param("memo", form.getMemo())
                .param("requestKey", form.getRequestKey())
                .update(keyHolder, "id");
        return keyHolder.getKey().longValue();
    }

    public long insertProject(long companyId, long customerId, CustomerItem form) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcClient.sql("""
                INSERT INTO interior_cms.construction_projects
                    (company_id, version, created_at, updated_at, customer_id, name, address,
                     construction_type, occupied, status, on_hold, request_key)
                VALUES (:companyId, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :customerId,
                        :name, :address, '미정', FALSE, 'CONSULTATION', FALSE, :requestKey)
                """)
                .param("companyId", companyId).param("customerId", customerId)
                .param("name", form.getProjectName()).param("address", form.getSiteAddress())
                .param("requestKey", form.getRequestKey()).update(keyHolder, "id");
        return keyHolder.getKey().longValue();
    }

    public void insertConsultation(long companyId, long customerId, long authorId, int sortOrder,
                                   CustomerItem.ConsultationItem item) {
        jdbcClient.sql("""
                INSERT INTO interior_cms.customer_consultation_items
                    (company_id, version, created_at, updated_at, customer_id, author_id,
                     sort_order, category, custom_category, content)
                VALUES (:companyId, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :customerId, :authorId,
                        :sortOrder, :category, :customCategory, :content)
                """)
                .param("companyId", companyId).param("customerId", customerId)
                .param("authorId", authorId).param("sortOrder", sortOrder)
                .param("category", item.getCategory())
                .param("customCategory", "기타".equals(item.getCategory()) ? item.getCustomCategory() : null)
                .param("content", item.getContent()).update();
    }

    private static String consultationFields(boolean ready) {
        return "i.id AS item_id, i.created_at, a.display_name, " + (ready ? """
                CASE WHEN r.id IS NULL THEN i.category ELSE r.category END AS category,
                CASE WHEN r.id IS NULL THEN i.custom_category ELSE r.custom_category END AS custom_category,
                CASE WHEN r.id IS NULL THEN i.content ELSE r.content END AS content,
                r.id AS revision_id, r.removed
                """ : "i.category, i.custom_category, i.content");
    }

    private static String latestChange(boolean ready) {
        return ready ? """
                LEFT JOIN interior_cms.common_item_changes r ON r.id = (
                    SELECT MAX(h.id) FROM interior_cms.common_item_changes h
                    WHERE h.company_id = i.company_id AND h.customer_id = i.customer_id AND h.item_id = i.id)
                """ : "";
    }

    private static CustomerItem.ConsultationItem consultation(ResultSet rs) throws SQLException {
        var item = new CustomerItem.ConsultationItem();
        item.setId(rs.getLong("item_id"));
        item.setAuthor(rs.getString("display_name"));
        item.setCreatedLabel(DISPLAY_TIME.format(rs.getObject("created_at", OffsetDateTime.class).toInstant()));
        item.setCategory(rs.getString("category"));
        item.setCustomCategory(rs.getString("custom_category"));
        item.setContent(rs.getString("content"));
        return item;
    }

    public record ProjectDetails(CustomerItem form, boolean changed) {}

    // 현장과 공통 상담을 한 번에 읽는다. 모든 상담이 삭제되어도 현장과 정정 이력은 남겨야 한다.
    public Optional<ProjectDetails> detailsWithConsultations(long companyId, long projectId) {
        boolean ready = schema.ready();
        String joins = """
                LEFT JOIN interior_cms.customer_consultation_items i ON i.company_id = c.company_id AND i.customer_id = c.id
                LEFT JOIN interior_cms.staff_accounts a ON a.company_id = i.company_id AND a.id = i.author_id
                """ + latestChange(ready);
        String columns = ", a.id AS author_id, " + consultationFields(ready);
        return jdbcClient.sql(DETAIL.formatted(columns, joins) + " ORDER BY i.sort_order, i.id")
                .param("companyId", companyId).param("projectId", projectId)
                .query(rs -> {
                    if (!rs.next()) return Optional.empty();
                    CustomerItem form = project(rs);
                    boolean changed = false;
                    do {
                        if (ready && rs.getObject("revision_id") != null) changed = true;
                        if (rs.getObject("author_id") != null && !(ready && rs.getBoolean("removed")))
                            form.getConsultationItems().add(consultation(rs));
                    } while (rs.next());
                    return Optional.of(new ProjectDetails(form, changed));
                });
    }

    public List<CustomerItem.ConsultationItem> findConsultationItems(long companyId, long customerId) {
        boolean ready = schema.ready();
        return jdbcClient.sql("""
                SELECT %s
                FROM interior_cms.customer_consultation_items i
                JOIN interior_cms.customers c ON c.company_id = i.company_id AND c.id = i.customer_id
                JOIN interior_cms.staff_accounts a ON a.company_id = i.company_id AND a.id = i.author_id
                %s
                WHERE c.company_id = :companyId AND c.id = :customerId AND c.archived = FALSE %s
                ORDER BY i.sort_order, i.id
                """.formatted(consultationFields(ready), latestChange(ready), ready ? "AND COALESCE(r.removed, FALSE) = FALSE" : ""))
                .param("companyId", companyId).param("customerId", customerId)
                .query((rs, rowNum) -> consultation(rs)).list();
    }

    public boolean registrationExists(long companyId, String requestKey) {
        return jdbcClient.sql("""
                SELECT COUNT(*) FROM interior_cms.construction_projects
                WHERE company_id = :companyId AND request_key = :requestKey
                """)
                .param("companyId", companyId).param("requestKey", requestKey)
                .query(Long.class).single() > 0;
    }

    public int updateCustomer(long companyId, CustomerItem current, CustomerItem form, boolean archive) {
        return jdbcClient.sql("""
                UPDATE interior_cms.customers
                SET name = :name, phone = :phone, memo = :memo, archived = :archived,
                    version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE company_id = :companyId AND id = :customerId AND archived = FALSE AND version = :version
                """)
                .param("companyId", companyId).param("customerId", current.getCustomerId())
                .param("version", form.getCustomerVersion()).param("archived", archive)
                .param("memo", form.getMemo())
                .param("name", form.getCustomerName()).param("phone", form.getCustomerPhone()).update();
    }

    public int updateProject(long companyId, long projectId, CustomerItem form) {
        return jdbcClient.sql("""
                UPDATE interior_cms.construction_projects
                SET name = :name, address = :address, detail_address = NULL,
                    version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE company_id = :companyId AND id = :projectId AND version = :version
                """)
                .param("companyId", companyId).param("projectId", projectId)
                .param("version", form.getProjectVersion()).param("name", form.getProjectName())
                .param("address", form.getSiteAddress()).update();
    }

    public int nextCommonOrder(long companyId, long customerId) {
        return jdbcClient.sql("""
                SELECT COALESCE(MAX(sort_order), -1) + 1 FROM interior_cms.customer_consultation_items
                WHERE company_id = :companyId AND customer_id = :customerId
                """).param("companyId", companyId).param("customerId", customerId).query(Integer.class).single();
    }

    public void recordCommonChange(long companyId, long customerId, long itemId, long authorId,
                                   String reason, CustomerItem.ConsultationItem change) {
        jdbcClient.sql("""
                INSERT INTO interior_cms.common_item_changes
                  (company_id, customer_id, item_id, author_id, reason, removed, category, custom_category, content)
                SELECT company_id, customer_id, id, :author, :reason, :removed, :category, :custom, :content
                FROM interior_cms.customer_consultation_items
                WHERE company_id=:company AND customer_id=:customer AND id=:item
                """).param("company", companyId).param("customer", customerId).param("item", itemId)
                .param("author", authorId).param("reason", reason).param("removed", change == null)
                .param("category", change == null ? null : change.getCategory())
                .param("custom", change != null && "기타".equals(change.getCategory()) ? change.getCustomCategory() : null)
                .param("content", change == null ? null : change.getContent()).update();
    }

    public record CommonChange(String original, String originalAuthor, String originalTime,
                               String change, String editor, String time, String reason) {}

    public List<CommonChange> commonChanges(long companyId, long customerId) {
        if (!schema.ready()) return List.of();
        return jdbcClient.sql("""
                SELECT i.content AS original, i.created_at AS original_at, a.display_name AS writer,
                       COALESCE(i.custom_category, i.category) AS original_category,
                       r.content, r.created_at, b.display_name AS editor, r.reason, r.removed,
                       COALESCE(r.custom_category, r.category) AS category
                FROM interior_cms.common_item_changes r
                JOIN interior_cms.customer_consultation_items i
                  ON (i.company_id = r.company_id AND i.customer_id = r.customer_id AND i.id = r.item_id)
                JOIN interior_cms.customers c ON c.id = i.customer_id AND c.company_id = i.company_id
                JOIN interior_cms.staff_accounts a ON a.company_id = i.company_id AND a.id = i.author_id
                JOIN interior_cms.staff_accounts b ON b.company_id = r.company_id AND b.id = r.author_id
                WHERE c.company_id=:company AND c.id=:customer AND NOT c.archived
                ORDER BY r.id DESC
                """).param("company", companyId).param("customer", customerId)
                .query((rs, n) -> new CommonChange(rs.getString("original_category")+" · "+rs.getString("original"),
                        rs.getString("writer"), DISPLAY_TIME.format(rs.getObject("original_at", OffsetDateTime.class).toInstant()),
                        rs.getBoolean("removed") ? "목록에서 제외" : rs.getString("category")+" · "+rs.getString("content"),
                        rs.getString("editor"), DISPLAY_TIME.format(rs.getObject("created_at", OffsetDateTime.class).toInstant()),
                        rs.getString("reason"))).list();
    }
}
