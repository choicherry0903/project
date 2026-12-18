package com.roofandwall.interior.history;

import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.dto.CustomerItem.ConsultationItem;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@Transactional(readOnly = true)
public class ProjectHistoryService {
    private final JdbcClient jdbc;
    private final HistorySchema schema;

    public ProjectHistoryService(JdbcClient jdbc, HistorySchema schema) {
        this.jdbc = jdbc;
        this.schema = schema;
    }

    public List<HistoryEntry> timeline(long companyId, long projectId) {
        return schema.ready() ? readEntries(companyId, projectId, null) : List.of();
    }

    HistoryEntry consultation(long companyId, long projectId, long id) {
        return readEntries(companyId, projectId, id).stream()
                .filter(entry -> entry.id() == id && entry.isConsultation())
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private List<HistoryEntry> readEntries(long companyId, long projectId, Long originalId) {
        var query = """
                SELECT h.*, s.display_name, i.category, i.custom_category, i.content
                FROM interior_cms.project_history h
                JOIN interior_cms.construction_projects p ON p.company_id = h.company_id AND p.id = h.project_id
                JOIN interior_cms.customers c ON c.company_id = p.company_id AND c.id = p.customer_id
                JOIN interior_cms.staff_accounts s ON s.company_id = h.company_id AND s.id = h.author_id
                LEFT JOIN interior_cms.project_history_items i
                  ON i.company_id = h.company_id AND i.project_id = h.project_id AND i.event_id = h.id
                WHERE h.company_id = :company AND h.project_id = :project AND c.archived = FALSE
                """;
        if (originalId != null) query += " AND (h.id = :original OR h.original_id = :original)";
        var statement = jdbc.sql(query + " ORDER BY h.id, i.sort_order")
                .param("company", companyId).param("project", projectId);
        if (originalId != null) statement.param("original", originalId);
        return statement.query(this::assembleHistory);
    }

    // 원본 다음에 정정본이 저장된다. 공정 수와 무관하게 한 번의 조회로 모든 버전을 묶는다.
    private List<HistoryEntry> assembleHistory(ResultSet rows) throws SQLException {
        var entries = new LinkedHashMap<Long, HistoryEntry>();
        long previous = -1;
        while (rows.next()) {
            long id = rows.getLong("id");
            Long originalId = rows.getObject("original_id", Long.class);
            if (id != previous && originalId == null) {
                entries.put(id, new HistoryEntry(id, rows.getString("display_name"),
                        rows.getObject("created_at", OffsetDateTime.class),
                        label(rows.getString("from_status"), rows.getBoolean("from_hold")),
                        label(rows.getString("to_status"), rows.getBoolean("to_hold")),
                        rows.getString("reason"), new ArrayList<>()));
            }
            var entry = entries.get(originalId == null ? id : originalId);
            if (entry != null && "CONSULTATION".equals(rows.getString("event_type"))) {
                if (id != previous) {
                    entry.versions().add(new HistoryEntry.Version(rows.getString("display_name"),
                            rows.getObject("created_at", OffsetDateTime.class),
                            rows.getObject("consulted_at", OffsetDateTime.class),
                            rows.getString("channel"), rows.getString("reason"), new ArrayList<>()));
                }
                var item = new ConsultationItem();
                item.setCategory(rows.getString("category"));
                item.setCustomCategory(rows.getString("custom_category"));
                item.setContent(rows.getString("content"));
                entry.items().add(item);
            }
            previous = id;
        }
        return entries.values().stream().sorted(Comparator.comparing(HistoryEntry::occurredAt)
                .thenComparingLong(HistoryEntry::id).reversed()).toList();
    }

    private static String label(String status, boolean held) {
        return status == null ? null : (held ? "보류 · " : "") + CustomerItem.statusLabel(status);
    }

    private record Project(String status, boolean held, long version, String requestKey) {}

    // 보관과의 경합도 막고, 같은 현장에 동시에 들어온 요청은 순서대로 중복 여부를 판단한다.
    private Project lock(long companyId, long projectId) {
        return jdbc.sql("""
                SELECT p.status, p.on_hold, p.version, p.request_key
                FROM interior_cms.construction_projects p
                JOIN interior_cms.customers c ON c.company_id = p.company_id AND c.id = p.customer_id
                WHERE p.company_id = :company AND p.id = :project AND c.archived = FALSE FOR UPDATE
                """).param("company", companyId).param("project", projectId)
                .query((rs, n) -> new Project(rs.getString("status"), rs.getBoolean("on_hold"),
                        rs.getLong("version"), rs.getString("request_key")))
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private boolean recorded(long companyId, long projectId, long staffId, String requestKey) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM interior_cms.project_history
                WHERE company_id = :company AND project_id = :project AND author_id = :staff AND request_key = :key
                """).param("company", companyId).param("project", projectId).param("staff", staffId)
                .param("key", requestKey).query(Long.class).single() > 0;
    }

    @Transactional
    public void recordInitial(long companyId, long projectId, long staffId, List<ConsultationItem> items) {
        if (items == null || items.stream().noneMatch(ProjectHistoryService::hasContent)) return;
        var project = lock(companyId, projectId);
        if (recorded(companyId, projectId, staffId, project.requestKey())) return;
        insertConsultation(companyId, projectId, staffId, project.requestKey(), null, 0,
                OffsetDateTime.now(HistoryEntry.SEOUL), "등록 시 입력", null, items);
    }

    /** 현장 전환 전에 받은 원문은 전환 담당자와 구별해 최초 접수자와 상담 시각으로 남긴다. */
    @Transactional
    public void recordInquiry(long companyId, long projectId, long authorId, String requestKey,
                              OffsetDateTime receivedAt, String memo) {
        if (memo == null || memo.isBlank()) return;
        lock(companyId, projectId);
        if (recorded(companyId, projectId, authorId, requestKey)) return;
        var item = new ConsultationItem();
        item.setCategory("기타");
        item.setCustomCategory("빠른 상담");
        item.setContent(memo);
        insertConsultation(companyId, projectId, authorId, requestKey, null, 0,
                receivedAt, "등록 시 입력", null, List.of(item));
    }

    static boolean hasContent(ConsultationItem item) {
        return item != null && item.getContent() != null && !item.getContent().isBlank();
    }

    public static final class ReusedRequest extends OptimisticLockingFailureException {
        public ReusedRequest() { super("같은 요청으로 다른 내용이 이미 저장되었습니다."); }
    }

    // 정정 이후에 원래 POST가 재전송되더라도 당시의 이력 한 건과 항목 순서를 대조한다.
    private void verifyConsultation(long company, long project, long staff, Long original, HistoryForm form) {
        record Line(String category, String custom, String content) {}
        var stored = jdbc.sql("""
                SELECT h.original_id,h.revision,h.reason,h.channel,h.consulted_at,i.category,i.custom_category,i.content
                FROM interior_cms.project_history h
                JOIN interior_cms.project_history_items i
                  ON i.company_id=h.company_id AND i.project_id=h.project_id AND i.event_id=h.id
                WHERE h.company_id=:company AND h.project_id=:project AND h.author_id=:staff
                  AND h.request_key=:key AND h.event_type='CONSULTATION'
                ORDER BY i.sort_order
                """).param("company",company).param("project",project).param("staff",staff)
                .param("key",form.getRequestKey()).query((r,n) -> {
                    if (!Objects.equals(original,r.getObject("original_id",Long.class))
                            || (original!=null && (!Objects.equals(form.getRevision(),r.getInt("revision")-1)
                                || !Objects.equals(form.getReason(),r.getString("reason"))))
                            || !Objects.equals(form.getChannel(),r.getString("channel"))
                            || !form.getConsultedAt().atZone(HistoryEntry.SEOUL).toOffsetDateTime()
                                .isEqual(r.getObject("consulted_at",OffsetDateTime.class))) throw new ReusedRequest();
                    return new Line(r.getString("category"),r.getString("custom_category"),r.getString("content"));
                }).list();
        var submitted = form.getConsultationItems().stream().filter(ProjectHistoryService::hasContent)
                .map(i -> new Line(i.getCategory(),"기타".equals(i.getCategory()) ? i.getCustomCategory() : null,
                        i.getContent())).toList();
        if (stored.isEmpty() || !stored.equals(submitted)) throw new ReusedRequest();
    }

    @Transactional
    public boolean saveConsultation(long companyId, long projectId, long staffId, Long originalId, HistoryForm form) {
        lock(companyId, projectId);
        if (recorded(companyId, projectId, staffId, form.getRequestKey())) {
            verifyConsultation(companyId, projectId, staffId, originalId, form);
            return false;
        }
        int revision = 0;
        if (originalId != null) {
            var current = consultation(companyId, projectId, originalId);
            if (!Integer.valueOf(current.revision()).equals(form.getRevision())) {
                throw new OptimisticLockingFailureException("상담이 이미 정정되었습니다.");
            }
            revision = current.revision() + 1;
        }
        insertConsultation(companyId, projectId, staffId, form.getRequestKey(), originalId, revision,
                form.getConsultedAt().atZone(HistoryEntry.SEOUL).toOffsetDateTime(), form.getChannel(),
                originalId == null ? null : form.getReason(), form.getConsultationItems());
        return true;
    }

    private void insertConsultation(long companyId, long projectId, long staffId, String requestKey,
                                    Long originalId, int revision, OffsetDateTime time, String channel,
                                    String reason, List<ConsultationItem> items) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO interior_cms.project_history
                    (company_id, project_id, author_id, request_key, event_type,
                     original_id, revision, consulted_at, channel, reason)
                VALUES (:company, :project, :author, :key, 'CONSULTATION',
                        :original, :revision, :time, :channel, :reason)
                """).param("company", companyId).param("project", projectId).param("author", staffId)
                .param("key", requestKey).param("original", originalId).param("revision", revision)
                .param("time", time).param("channel", channel).param("reason", reason).update(keys, "id");
        long id = keys.getKey().longValue();
        int order = 0;
        for (var item : items) {
            if (!hasContent(item)) continue;
            jdbc.sql("""
                    INSERT INTO interior_cms.project_history_items
                        (company_id, project_id, event_id, sort_order, category, custom_category, content)
                    VALUES (:company, :project, :event, :position, :category, :custom, :content)
                    """).param("company", companyId).param("project", projectId).param("event", id)
                    .param("position", order++).param("category", item.getCategory())
                    .param("custom", "기타".equals(item.getCategory()) ? item.getCustomCategory() : null)
                    .param("content", item.getContent()).update();
        }
        if (order == 0) throw new IllegalArgumentException("상담 내용이 비어 있습니다.");
    }

    static Map<String, String> stageOptions(String current, boolean held) {
        var choices = new LinkedHashMap<String, String>();
        if (held) {
            choices.put("RESUME", "보류 해제 · " + CustomerItem.statusLabel(current) + " 재개");
        } else {
            for (String status : CustomerItem.STEPS) {
                if (!status.equals(current)) choices.put(status, CustomerItem.statusLabel(status));
            }
            if (!"CANCELLED".equals(current)) choices.put("HOLD", "현재 단계 보류");
        }
        if (!"CANCELLED".equals(current)) choices.put("CANCELLED", "현장 취소");
        return choices;
    }

    @Transactional
    public void changeStage(long companyId, long projectId, long staffId, HistoryForm form) {
        var project = lock(companyId, projectId);
        var target = form.getTarget();
        if (recorded(companyId, projectId, staffId, form.getRequestKey())) {
            boolean same = jdbc.sql("""
                    SELECT COUNT(*) FROM interior_cms.project_history
                    WHERE company_id=:company AND project_id=:project AND author_id=:staff AND request_key=:key
                      AND event_type='STAGE' AND reason=:reason
                      AND (CASE WHEN to_hold THEN 'HOLD' WHEN from_hold AND from_status=to_status THEN 'RESUME'
                                ELSE to_status END)=:target
                    """).param("company",companyId).param("project",projectId).param("staff",staffId)
                    .param("key",form.getRequestKey()).param("reason",form.getReason()).param("target",target)
                    .query(Long.class).single()>0;
            if (!same) throw new ReusedRequest();
            return;
        }
        if (!Long.valueOf(project.version()).equals(form.getProjectVersion())
                || !stageOptions(project.status(), project.held()).containsKey(target)) {
            throw new OptimisticLockingFailureException("현장 단계가 변경되었습니다.");
        }
        boolean held = "HOLD".equals(target);
        String status = held || "RESUME".equals(target) ? project.status() : target;
        jdbc.sql("""
                UPDATE interior_cms.construction_projects
                SET status = :status, on_hold = :held, hold_reason = :reason,
                    updated_at = CURRENT_TIMESTAMP, version = version + 1
                WHERE company_id = :company AND id = :project
                """).param("status", status).param("held", held).param("reason", held ? form.getReason() : null)
                .param("company", companyId).param("project", projectId).update();
        jdbc.sql("""
                INSERT INTO interior_cms.project_history
                    (company_id, project_id, author_id, request_key, event_type,
                     from_status, to_status, from_hold, to_hold, reason)
                VALUES (:company, :project, :author, :key, 'STAGE',
                        :before, :after, :fromHold, :toHold, :reason)
                """).param("company", companyId).param("project", projectId).param("author", staffId)
                .param("key", form.getRequestKey()).param("before", project.status()).param("after", status)
                .param("fromHold", project.held()).param("toHold", held).param("reason", form.getReason()).update();
    }
}
