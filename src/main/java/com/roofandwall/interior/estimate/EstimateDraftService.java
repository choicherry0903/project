package com.roofandwall.interior.estimate;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;

@Service
@Transactional(readOnly = true)
public class EstimateDraftService {
    private final JdbcClient jdbc;

    public EstimateDraftService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private EstimateForm header(long company, long project, long id, boolean requireDraft, boolean lock) {
        var sql = """
                SELECT e.version, e.status, e.confirmed_at, e.valid_until, e.scope_of_work,
                       e.excluded_work, e.revision_reason, e.discount, e.tax_rate
                FROM interior_cms.estimates e
                JOIN interior_cms.construction_projects p ON p.company_id = e.company_id AND p.id = e.project_id
                JOIN interior_cms.customers c ON c.company_id = p.company_id AND c.id = p.customer_id
                WHERE e.company_id = :company AND e.project_id = :project AND e.id = :id
                  AND NOT e.archived AND NOT c.archived
                """;
        return jdbc.sql(lock ? sql + " FOR UPDATE" : sql)
                .param("company", company).param("project", project).param("id", id)
                .query((rs, n) -> {
                    if (requireDraft && (!"DRAFT".equals(rs.getString("status")) || rs.getObject("confirmed_at") != null))
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "초안만 수정할 수 있습니다. 새 차수로 복사해 주세요.");
                    var form = new EstimateForm();
                    form.setVersion(rs.getLong("version"));
                    form.setValidUntil(rs.getObject("valid_until", LocalDate.class));
                    form.setScopeOfWork(rs.getString("scope_of_work"));
                    form.setExcludedWork(rs.getString("excluded_work"));
                    form.setRevisionReason(rs.getString("revision_reason"));
                    form.setDiscount(rs.getString("discount"));
                    form.setTaxPercent(decimal(rs.getBigDecimal("tax_rate").movePointRight(2)));
                    return form;
                }).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private static String decimal(BigDecimal number) {
        return number.stripTrailingZeros().toPlainString();
    }

    private EstimateForm read(long company, long project, long id, boolean requireDraft) {
        var form = header(company, project, id, requireDraft, false);
        var rows = jdbc.sql("""
                SELECT id, category, name, unit, quantity, unit_price, free_item_reason,
                       quantity_missing, unit_price_missing
                FROM interior_cms.estimate_items
                WHERE company_id = :company AND estimate_id = :estimate ORDER BY id
                """).param("company", company).param("estimate", id)
                .query((rs, n) -> {
                    var row = new EstimateForm.Item();
                    row.setId(rs.getLong("id"));
                    row.setCategory(rs.getString("category"));
                    row.setName(rs.getString("name"));
                    row.setUnit(rs.getString("unit"));
                    if (!rs.getBoolean("quantity_missing")) row.setQuantity(decimal(rs.getBigDecimal("quantity")));
                    if (!rs.getBoolean("unit_price_missing")) row.setUnitPrice(rs.getString("unit_price"));
                    row.setFreeItemReason(rs.getString("free_item_reason"));
                    return row;
                }).list();
        form.setItems(new ArrayList<>(rows));
        return form;
    }

    public EstimateForm open(long company, long project, Long id, boolean copy) {
        var form = id == null ? new EstimateForm() : read(company, project, id, !copy);
        if (id == null || copy) form.renewKey();
        if (copy) {
            form.setRevisionReason(null);
            form.getItems().forEach(row -> row.setId(null));
        }
        if (form.getItems().isEmpty()) form.getItems().add(new EstimateForm.Item());
        return form;
    }

    @Transactional
    public long save(long company, long project, Long id, boolean copy, EstimateForm form) {
        // 같은 고객의 보관·현장 등록과 순서를 맞추고 현장별 차수 계산을 직렬화한다.
        jdbc.sql("""
                SELECT id FROM interior_cms.customers
                WHERE company_id = :company AND NOT archived AND id = (
                    SELECT customer_id FROM interior_cms.construction_projects WHERE company_id = :company AND id = :project
                ) FOR UPDATE
                """).param("company", company).param("project", project).query(Long.class)
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var original = id == null ? null : header(company, project, id, !copy, true);
        boolean creating = id == null || copy;
        if (creating) {
            var saved = jdbc.sql("""
                    SELECT id FROM interior_cms.estimates
                    WHERE company_id = :company AND project_id = :project AND request_key = :key AND NOT archived
                    """).param("company", company).param("project", project).param("key", form.getRequestKey())
                    .query(Long.class).optional();
            if (saved.isPresent()) {
                // 탭 복제나 뒤로 가기로 같은 키에서 내용이 달라질 수 있다.
                long savedId = saved.get();
                if (!form.sameContents(read(company, project, savedId, false), copy)) throw new ReusedRequest(savedId);
                return savedId;
            }
        }
        if (original != null && !Objects.equals(original.getVersion(), form.getVersion())) throw conflict();
        boolean keepReason = original != null && original.getRevisionReason() != null && !original.getRevisionReason().isBlank();
        var totals = form.calculate(copy || keepReason);
        verifyRows(company, creating ? null : id, form);
        long estimate = saveHeader(company, project, creating ? null : id, form, totals);
        for (var removed : form.getRemovedIds()) {
            int count = jdbc.sql("""
                    DELETE FROM interior_cms.estimate_items
                    WHERE company_id = :company AND estimate_id = :estimate AND id = :id
                    """).param("company", company).param("estimate", estimate).param("id", removed).update();
            if (count != 1) throw conflict();
        }
        for (var line : totals.lines()) saveItem(company, estimate, line);
        return estimate;
    }

    // 폼에서 사라진 항목을 일괄 삭제하지 않는다. 삭제를 명시한 ID와 유지할 ID 모두 원본과 대조한다.
    private void verifyRows(long company, Long id, EstimateForm form) {
        var expected = new HashSet<Long>();
        if (id != null) expected.addAll(jdbc.sql("""
                SELECT id FROM interior_cms.estimate_items WHERE company_id = :company AND estimate_id = :estimate
                """).param("company", company).param("estimate", id).query(Long.class).list());
        for (var row : form.getItems()) {
            if (row.getId() != null && !expected.remove(row.getId())) throw conflict();
        }
        for (Long removed : form.getRemovedIds()) {
            if (!expected.remove(removed)) throw conflict();
        }
        if (!expected.isEmpty()) throw conflict();
    }

    private long saveHeader(long company, long project, Long id, EstimateForm form, EstimateForm.Calculation totals) {
        String sql = id == null ? """
                INSERT INTO interior_cms.estimates
                    (company_id, created_at, updated_at, project_id, revision, status, valid_until,
                     scope_of_work, excluded_work, revision_reason, discount, tax_rate, supply_amount,
                     tax_amount, total_amount, request_key)
                VALUES (:company, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :project,
                    (SELECT COALESCE(MAX(revision), 0) + 1 FROM interior_cms.estimates
                     WHERE company_id = :company AND project_id = :project),
                    'DRAFT', :valid, :scope, :excluded, :reason, :discount, :rate, :supply, :tax, :total, :key)
                """ : """
                UPDATE interior_cms.estimates
                SET valid_until = :valid, scope_of_work = :scope, excluded_work = :excluded,
                    revision_reason = :reason, discount = :discount, tax_rate = :rate,
                    supply_amount = :supply, tax_amount = :tax, total_amount = :total,
                    updated_at = CURRENT_TIMESTAMP, version = version + 1, draft_edit_sequence = draft_edit_sequence + 1
                WHERE company_id = :company AND project_id = :project AND id = :id AND version = :version
                  AND NOT archived AND status = 'DRAFT' AND confirmed_at IS NULL
                """;
        var query = jdbc.sql(sql).param("company", company).param("project", project)
                .param("valid", form.getValidUntil()).param("scope", form.getScopeOfWork())
                .param("excluded", form.getExcludedWork()).param("reason", form.getRevisionReason())
                .param("discount", totals.discount()).param("rate", totals.rate()).param("supply", totals.supply())
                .param("tax", totals.tax()).param("total", totals.total());
        if (id == null) {
            var keys = new GeneratedKeyHolder();
            query.param("key", form.getRequestKey()).update(keys, "id");
            return keys.getKey().longValue();
        }
        if (query.param("id", id).param("version", form.getVersion()).update() != 1) throw conflict();
        return id;
    }

    private void saveItem(long company, long estimate, EstimateForm.Line line) {
        var row = line.item();
        String sql = row.getId() == null ? """
                INSERT INTO interior_cms.estimate_items
                    (company_id, created_at, updated_at, estimate_id, category, name, unit, quantity,
                     unit_price, amount, free_item_reason, quantity_missing, unit_price_missing)
                VALUES (:company, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :estimate, :category, :name,
                        :unit, :quantity, :price, :amount, :freeReason, :missingQuantity, :missingPrice)
                """ : """
                UPDATE interior_cms.estimate_items
                SET updated_at = CURRENT_TIMESTAMP, version = version + 1, category = :category,
                    name = :name, unit = :unit, quantity = :quantity, unit_price = :price, amount = :amount,
                    free_item_reason = :freeReason, quantity_missing = :missingQuantity, unit_price_missing = :missingPrice
                WHERE company_id = :company AND estimate_id = :estimate AND id = :id
                """;
        var query = jdbc.sql(sql).param("company", company).param("estimate", estimate)
                .param("category", row.getCategory()).param("name", row.getName()).param("unit", row.getUnit())
                .param("quantity", line.quantity()).param("price", line.price()).param("amount", line.amount())
                .param("freeReason", row.getFreeItemReason()).param("missingQuantity", row.getQuantity() == null)
                .param("missingPrice", row.getUnitPrice() == null);
        if (row.getId() != null) query.param("id", row.getId());
        if (query.update() != 1) throw conflict();
    }

    static final class ReusedRequest extends RuntimeException {
        final long savedId;

        ReusedRequest(long savedId) {
            this.savedId = savedId;
        }
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("견적서가 변경되었습니다.");
    }
}
