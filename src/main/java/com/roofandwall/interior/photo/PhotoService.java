package com.roofandwall.interior.photo;

import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class PhotoService {
    static final int PAGE_SIZE = 24;
    private static final DateTimeFormatter DISPLAY_TIME =
            DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(ZoneId.of("Asia/Seoul"));
    private static final String SCOPE = """
            FROM interior_cms.site_photos s
            JOIN interior_cms.attachments a ON a.company_id = s.company_id AND a.id = s.attachment_id
                AND a.project_id = s.project_id AND a.record_type = 'SITE_PHOTO' AND a.record_id = s.project_id
            JOIN interior_cms.construction_projects p ON p.company_id = s.company_id AND p.id = s.project_id
            JOIN interior_cms.customers c ON c.company_id = p.company_id AND c.id = p.customer_id
            JOIN interior_cms.staff_accounts u ON u.company_id = a.company_id AND u.id = a.uploader_id
            WHERE s.company_id = :company AND s.project_id = :project AND c.archived = FALSE
            """;
    private final JdbcClient jdbc;
    private final WorkDirectory staff;

    public PhotoService(JdbcClient jdbc, WorkDirectory staff) {
        this.jdbc = jdbc;
        this.staff = staff;
    }

    public record Photo(long id, String roomName, String phase, String notes, String uploader, String created,
                        int width, int height, long version, long total) {
        public String phaseLabel() { return PhotoForm.PHASES.get(phase); }
    }
    public record Content(byte[] bytes, String type) {}

    public List<String> rooms(long company, long project) {
        return jdbc.sql("SELECT DISTINCT s.room_name " + SCOPE + " ORDER BY s.room_name")
                .param("company", company).param("project", project).query(String.class).list();
    }

    public List<Photo> gallery(long company, long project, String room, String phase, int page) {
        return metadata(company, project, null, room, phase, page);
    }

    public Photo detail(long company, long project, long photoId) {
        return metadata(company, project, photoId, "", "", 1).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    // 목록과 상세 조회에는 이미지 바이트를 포함하지 않는다.
    private List<Photo> metadata(long company, long project, Long photoId, String room, String phase, int page) {
        var sql = """
                SELECT a.id, a.version, a.created_at, u.display_name, s.room_name, s.phase, s.notes,
                       s.width, s.height, COUNT(*) OVER() AS total
                """ + SCOPE;
        if (photoId != null) sql += " AND a.id = :photo";
        if (!room.isEmpty()) sql += " AND s.room_name = :room";
        if (!phase.isEmpty()) sql += " AND s.phase = :phase";
        var statement = jdbc.sql(sql + " ORDER BY s.attachment_id DESC LIMIT :limit OFFSET :offset")
                .param("company", company).param("project", project).param("limit", PAGE_SIZE)
                .param("offset", (page - 1L) * PAGE_SIZE);
        if (photoId != null) statement.param("photo", photoId);
        if (!room.isEmpty()) statement.param("room", room);
        if (!phase.isEmpty()) statement.param("phase", phase);
        return statement.query((rs, n) -> new Photo(rs.getLong("id"), rs.getString("room_name"),
                rs.getString("phase"), rs.getString("notes"), rs.getString("display_name"),
                DISPLAY_TIME.format(rs.getObject("created_at", OffsetDateTime.class)), rs.getInt("width"),
                rs.getInt("height"), rs.getLong("version"), rs.getLong("total"))).list();
    }

    public Content content(long company, long project, long photoId, boolean thumbnail) {
        String column = thumbnail ? "s.thumbnail_bytes" : "s.image_bytes";
        return jdbc.sql("SELECT " + column + ", a.content_type " + SCOPE
                        + " AND a.id = :id AND a.content_type IN ('image/jpeg', 'image/png')")
                .param("company", company).param("project", project).param("id", photoId)
                .query((rs, n) -> new Content(rs.getBytes(1), thumbnail ? "image/jpeg" : rs.getString(2)))
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void lockCustomer(long company, long project, long uploader) {
        if (!staff.active(company, uploader)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        jdbc.sql("""
                SELECT id FROM interior_cms.customers
                WHERE company_id = :company AND archived = FALSE AND id = (
                    SELECT customer_id FROM interior_cms.construction_projects WHERE company_id = :company AND id = :project
                ) FOR UPDATE
                """).param("company", company).param("project", project).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public void save(long company, long project, long uploader, PhotoForm form, PhotoProcessor.Batch batch) {
        lockCustomer(company, project, uploader);
        var prior = jdbc.sql("SELECT a.uploader_id, s.request_digest " + SCOPE
                        + " AND s.request_key = :key AND s.file_index = 0")
                .param("company", company).param("project", project).param("key", form.getRequestKey())
                .query((rs, n) -> rs.getLong(1) == uploader && batch.digest().equals(rs.getString(2))).optional();
        if (prior.isPresent()) {
            if (!prior.get()) throw new OptimisticLockingFailureException("이미 사용한 사진 등록 요청입니다.");
            return;
        }
        int index = 0;
        for (var image : batch.images()) {
            var keys = new GeneratedKeyHolder();
            jdbc.sql("""
                    INSERT INTO interior_cms.attachments
                        (company_id, project_id, uploader_id, created_at, updated_at, record_type, record_id,
                         storage_key, original_filename, content_type, size_bytes)
                    VALUES (:company, :project, :uploader, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'SITE_PHOTO',
                            :project, :storage, :name, :type, :size)
                    """).param("company", company).param("project", project).param("uploader", uploader)
                    .param("storage", "site-photo/" + UUID.randomUUID())
                    .param("name", image.name()).param("type", image.type()).param("size", image.bytes().length)
                    .update(keys, "id");
            jdbc.sql("""
                    INSERT INTO interior_cms.site_photos
                        (company_id, project_id, attachment_id, room_name, phase, notes, width, height,
                         image_bytes, thumbnail_bytes, updated_by, request_key, request_digest, file_index)
                    VALUES (:company, :project, :attachment, :room, :phase, :notes, :width, :height,
                            :image, :thumbnail, :uploader, :key, :digest, :idx)
                    """).param("company", company).param("project", project).param("attachment", keys.getKey().longValue())
                    .param("room", form.getRoomName()).param("phase", form.getPhase()).param("notes", form.getNotes())
                    .param("width", image.width()).param("height", image.height())
                    .param("image", image.bytes()).param("thumbnail", image.thumbnail()).param("uploader", uploader)
                    .param("key", form.getRequestKey()).param("digest", batch.digest()).param("idx", index++).update();
        }
    }

    @Transactional
    public void update(long company, long project, long photoId, long editor, PhotoForm form) {
        lockCustomer(company, project, editor);
        int changed = jdbc.sql("""
                UPDATE interior_cms.attachments SET version = version + 1, updated_at = CURRENT_TIMESTAMP
                WHERE company_id = :company AND project_id = :project AND id = :id AND version = :version
                  AND record_type = 'SITE_PHOTO' AND record_id = :project
                """).param("company", company).param("project", project).param("id", photoId)
                .param("version", form.getVersion()).update();
        if (changed == 0) throw new OptimisticLockingFailureException("사진 정보가 변경되었습니다.");
        int updated = jdbc.sql("""
                UPDATE interior_cms.site_photos
                SET room_name = :room, phase = :phase, notes = :notes, updated_by = :editor
                WHERE company_id = :company AND project_id = :project AND attachment_id = :id
                """).param("room", form.getRoomName()).param("phase", form.getPhase()).param("notes", form.getNotes())
                .param("editor", editor).param("company", company).param("project", project).param("id", photoId).update();
        if (updated != 1) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
