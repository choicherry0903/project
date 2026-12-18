package com.roofandwall.interior.measurement;

import com.roofandwall.interior.site.SiteSchema;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class MeasurementService {
    private final JdbcClient jdbc;
    private final SiteSchema schema;
    private final WorkDirectory directory;

    public MeasurementService(JdbcClient jdbc, SiteSchema schema, WorkDirectory directory) {
        this.jdbc = jdbc;
        this.schema = schema;
        this.directory = directory;
    }

    public List<Measurement> latest(long companyId, long projectId) {
        return schema.ready() ? read(companyId, projectId, true) : List.of();
    }

    public record Room(Measurement current, List<Measurement> earlier) {}

    List<Room> rooms(long companyId, long projectId) {
        return read(companyId, projectId, false).stream()
                .collect(Collectors.groupingBy(Measurement::roomKey, LinkedHashMap::new, Collectors.toList()))
                .values().stream().map(rows -> new Room(rows.getFirst(), rows.subList(1, rows.size()))).toList();
    }

    private List<Measurement> read(long companyId, long projectId, boolean latestOnly) {
        String sql = """
                SELECT m.*, s.display_name
                FROM interior_cms.room_measurements m
                JOIN interior_cms.construction_projects p ON p.company_id = m.company_id AND p.id = m.project_id
                JOIN interior_cms.customers c ON c.company_id = p.company_id AND c.id = p.customer_id
                JOIN interior_cms.staff_accounts s ON s.company_id = m.company_id AND s.id = m.surveyor_id
                WHERE m.company_id = :company AND m.project_id = :project AND c.archived = FALSE
                """;
        if (latestOnly) sql += """
                AND NOT EXISTS (
                    SELECT 1 FROM interior_cms.room_measurements newer
                    WHERE newer.company_id = m.company_id AND newer.project_id = m.project_id
                      AND newer.room_key = m.room_key AND newer.revision > m.revision
                )
                """;
        return jdbc.sql(sql + " ORDER BY m.revision DESC, m.id DESC")
                .param("company", companyId).param("project", projectId)
                .query((rs, n) -> new Measurement(rs.getLong("id"), rs.getString("room_key"),
                        rs.getString("room_name"), rs.getInt("revision"), rs.getBigDecimal("width_m"),
                        rs.getBigDecimal("depth_m"), rs.getBigDecimal("perimeter"), rs.getBigDecimal("height"),
                        rs.getBigDecimal("opening_area"), rs.getBigDecimal("ceiling_area"),
                        rs.getBoolean("include_ceiling"), rs.getString("surface_condition"),
                        rs.getString("display_name"), rs.getObject("created_at", OffsetDateTime.class))).list();
    }

    static Measurement current(List<Room> rooms, Long id) {
        if (id == null) return null;
        return rooms.stream().filter(room -> room.current().id() == id ||
                        room.earlier().stream().anyMatch(old -> old.id() == id))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)).current();
    }

    /** 수정도 INSERT만 사용한다. 방 이름이 바뀌어도 같은 room_key로 연결한다. */
    @Transactional
    public boolean save(long companyId, long projectId, long staffId, Long id, MeasurementForm form,
                        MeasurementForm.Dimensions values) {
        if (!directory.active(companyId, staffId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        jdbc.sql("""
                SELECT id FROM interior_cms.customers
                WHERE company_id = :company AND archived = FALSE AND id = (
                    SELECT customer_id FROM interior_cms.construction_projects
                    WHERE company_id = :company AND id = :project
                ) FOR UPDATE
                """).param("company", companyId).param("project", projectId).query(Long.class)
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));

        var latest = latest(companyId, projectId);
        String key = form.getRequestKey();
        int revision = 1;
        if (id != null) {
            var current = latest.stream().filter(item -> item.id() == id).findFirst()
                    .orElseThrow(MeasurementService::conflict);
            if (!Integer.valueOf(current.revision()).equals(form.getRevision())) throw conflict();
            if (same(current, form, values)) return false;
            key = current.roomKey();
            revision = current.revision() + 1;
        } else {
            for (var item : latest) {
                if (same(item, form, values)) return false;
                if (item.roomKey().equals(key)) throw conflict();
            }
        }
        jdbc.sql("""
                INSERT INTO interior_cms.room_measurements
                    (company_id, project_id, surveyor_id, room_key, revision, version, created_at, updated_at,
                     room_name, width_m, depth_m, perimeter, height, opening_area, ceiling_area,
                     include_ceiling, surface_condition)
                VALUES (:company, :project, :staff, :key, :revision, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP,
                        :name, :width, :depth, :perimeter, :height, :opening, :ceiling, :include, :notes)
                """).param("company", companyId).param("project", projectId).param("staff", staffId)
                .param("key", key).param("revision", revision).param("name", form.getRoomName())
                .param("width", values.width()).param("depth", values.depth())
                .param("perimeter", values.perimeter()).param("height", values.height())
                .param("opening", values.opening()).param("ceiling", values.ceiling())
                .param("include", form.isIncludeCeiling()).param("notes", form.getSurfaceCondition()).update();
        return true;
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("실측 기록이 변경되었습니다.");
    }

    private static boolean same(Measurement row, MeasurementForm form, MeasurementForm.Dimensions values) {
        return row.roomName().equals(form.getRoomName()) && row.includeCeiling() == form.isIncludeCeiling()
                && Objects.equals(row.surfaceCondition(), form.getSurfaceCondition())
                && equal(row.widthM(), values.width()) && equal(row.depthM(), values.depth())
                && equal(row.height(), values.height()) && equal(row.perimeter(), values.perimeter())
                && equal(row.openingArea(), values.opening()) && equal(row.ceilingArea(), values.ceiling());
    }

    private static boolean equal(BigDecimal first, BigDecimal second) {
        return first == null ? second == null : second != null && first.compareTo(second) == 0;
    }
}
