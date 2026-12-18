package com.roofandwall.interior.care.repair;

import com.roofandwall.interior.operations.OperationsSite;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class RepairService {
    private final JdbcClient jdbc;
    private final OperationsSite sites;
    private final WorkDirectory directory;
    private final Clock clock;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm");
    static final Map<String,String> STATES = Map.of("RECEIVED","접수", "ASSIGNED","담당 배정",
            "SCHEDULED","방문 예정", "IN_PROGRESS","처리 중", "RESOLVED","처리 완료",
            "CONFIRMED","고객 확인", "CLOSED","종결");
    static final Map<String,String> CHARGES = Map.of("REVIEW","검토 중", "FREE","무상", "PAID","유상");

    public RepairService(JdbcClient jdbc, OperationsSite sites, WorkDirectory directory, Clock clock) {
        this.jdbc = jdbc;
        this.sites = sites;
        this.directory = directory;
        this.clock = clock.withZone(SEOUL);
    }

    LocalDate today() { return LocalDate.now(clock); }
    private static LocalDateTime local(OffsetDateTime time) {
        return time == null ? null : time.atZoneSameInstant(SEOUL).toLocalDateTime();
    }
    private static OffsetDateTime offset(LocalDateTime time) {
        return time == null ? null : time.atZone(SEOUL).toOffsetDateTime();
    }
    private static String stamp(LocalDateTime date) { return date == null ? "미정" : TIME.format(date); }

    public record Picture(long id, String room, String phase) {
        public String label() {
            return room + " · " + switch (phase) {
                case "BEFORE" -> "시공 전";
                case "DURING" -> "시공 중";
                case "AFTER" -> "시공 후";
                default -> phase;
            };
        }
    }
    public record Warranty(String process, LocalDate start, LocalDate end, String terms) {
        public boolean covers(LocalDate day) {
            return day != null && !day.isBefore(start) && !day.isAfter(end);
        }
    }
    public record Event(String state, String note, String actor, String time) {}
    public record Repair(long id, long version, Long previousId, LocalDate receivedDate, String category,
                         String location, String symptom, String urgency, String status, String chargeType,
                         Long assigneeId, String assignee, LocalDateTime visitAt, LocalDate dueDate, String resolution,
                         LocalDateTime confirmedAt, LocalDateTime closedAt, boolean managed, boolean late) {
        public String state() { return STATES.getOrDefault(status,status); }
        public String charge() { return chargeType == null ? "미기록" : CHARGES.getOrDefault(chargeType,chargeType); }
        public String visitLabel() { return stamp(visitAt); }
        public String confirmedLabel() { return stamp(confirmedAt); }
        public String closedLabel() { return stamp(closedAt); }
        public boolean closed() { return "CLOSED".equals(status); }
        public boolean editable() { return managed && !closed(); }
        public List<String> choices() {
            return switch (status) {
                case "RECEIVED" -> List.of(status,"ASSIGNED","SCHEDULED");
                case "ASSIGNED" -> List.of(status,"SCHEDULED","IN_PROGRESS");
                case "SCHEDULED" -> List.of(status,"ASSIGNED","IN_PROGRESS");
                case "IN_PROGRESS" -> List.of(status,"SCHEDULED","RESOLVED");
                case "RESOLVED" -> List.of(status,"CONFIRMED","IN_PROGRESS");
                case "CONFIRMED" -> List.of(status,"CLOSED","IN_PROGRESS");
                default -> List.of();
            };
        }
    }

    List<Repair> list(long company, long project) { return query(company,project,null); }

    Repair require(long company, long project, long id) {
        return query(company,project,id).stream().findFirst().orElseThrow(RepairService::missing);
    }

    private List<Repair> query(long company, long project, Long id) {
        var sql = jdbc.sql("""
                SELECT r.*, a.display_name AS assignee, prev.id AS prior
                FROM interior_cms.after_service_requests r
                JOIN interior_cms.construction_projects p ON p.company_id=r.company_id AND p.id=r.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN interior_cms.staff_accounts a ON a.company_id=r.company_id AND a.id=r.assignee_id
                LEFT JOIN interior_cms.after_service_requests prev ON prev.company_id=r.company_id
                    AND prev.project_id=r.project_id AND prev.id=r.previous_request_id
                WHERE r.company_id=:company AND r.project_id=:project
                """ + (id == null ? "" : " AND r.id=:id") + """
                 ORDER BY CASE WHEN r.status='CLOSED' THEN 1 ELSE 0 END,
                    CASE WHEN r.urgency='URGENT' THEN 0 ELSE 1 END, r.due_date NULLS LAST,r.id DESC
                """).param("company",company).param("project",project);
        if (id != null) sql.param("id",id);
        var today = today();
        return sql.query((rs,n) -> {
            String status = rs.getString("status");
            LocalDate due = rs.getObject("due_date",LocalDate.class);
            return new Repair(rs.getLong("id"),rs.getLong("version"),rs.getObject("prior",Long.class),
                    rs.getObject("received_date",LocalDate.class),rs.getString("category"),rs.getString("location"),
                    rs.getString("symptom"),rs.getString("urgency"),status,rs.getString("charge_type"),
                    rs.getObject("assignee_id",Long.class),rs.getString("assignee"),
                    local(rs.getObject("visit_at",OffsetDateTime.class)),due,rs.getString("resolution"),
                    local(rs.getObject("confirmed_at",OffsetDateTime.class)),local(rs.getObject("closed_at",OffsetDateTime.class)),
                    rs.getObject("request_key") != null && rs.getObject("created_by") != null && STATES.containsKey(status),
                    !"CLOSED".equals(status) && due != null && due.isBefore(today));
        }).list();
    }

    List<Event> events(long company, long project, long id) {
        return jdbc.sql("""
                SELECT e.status,e.note,e.created_at,s.display_name
                FROM interior_cms.repair_events e
                JOIN interior_cms.after_service_requests r ON r.company_id=e.company_id AND r.id=e.repair_id
                JOIN interior_cms.staff_accounts s ON s.company_id=e.company_id AND s.id=e.actor_id
                WHERE r.company_id=:company AND r.project_id=:project AND r.id=:id ORDER BY e.id DESC
                """).param("company",company).param("project",project).param("id",id)
                .query((r,n) -> new Event(STATES.getOrDefault(r.getString(1),r.getString(1)),r.getString(2),
                        r.getString(4),stamp(local(r.getObject(3,OffsetDateTime.class))))).list();
    }

    List<Warranty> warranties(long company, long project) {
        return jdbc.sql("""
                SELECT w.process_name,w.starts_on,w.ends_on,w.terms FROM interior_cms.completion_warranties w
                JOIN interior_cms.completion_inspections i ON i.company_id=w.company_id AND i.id=w.inspection_id
                WHERE i.company_id=:company AND i.project_id=:project AND i.status='COMPLETED'
                ORDER BY w.ends_on DESC,w.id DESC
                """).param("company",company).param("project",project)
                .query((r,n) -> new Warranty(r.getString(1),r.getObject(2,LocalDate.class),
                        r.getObject(3,LocalDate.class),r.getString(4))).list();
    }

    List<Picture> gallery(long company, long project) {
        return jdbc.sql("""
                SELECT f.attachment_id, f.room_name, f.phase FROM interior_cms.site_photos f
                JOIN interior_cms.attachments a ON a.company_id=f.company_id AND a.id=f.attachment_id
                    AND a.project_id=f.project_id AND a.record_type='SITE_PHOTO' AND a.record_id=f.project_id
                WHERE f.company_id=:company AND f.project_id=:project ORDER BY f.attachment_id DESC
                """).param("company",company).param("project",project)
                .query((r,n) -> new Picture(r.getLong(1),r.getString(2),r.getString(3))).list();
    }

    List<Long> linked(long company, long project, long id) {
        return jdbc.sql("""
                SELECT l.attachment_id FROM interior_cms.repair_photos l
                JOIN interior_cms.after_service_requests r ON r.company_id=l.company_id AND r.id=l.repair_id
                JOIN interior_cms.site_photos f ON f.company_id=r.company_id AND f.project_id=r.project_id
                    AND f.attachment_id=l.attachment_id
                WHERE r.company_id=:company AND r.project_id=:project AND r.id=:id ORDER BY l.attachment_id
                """).param("company",company).param("project",project).param("id",id).query(Long.class).list();
    }

    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
    private static OptimisticLockingFailureException stale() {
        return new OptimisticLockingFailureException("이미 처리된 요청이거나 변경된 접수 내역입니다.");
    }

    private static void check(boolean allowed, String message) {
        if (!allowed) throw new IllegalArgumentException(message);
    }
    private static void text(String value, int limit, String field) {
        check(value != null && !value.isBlank() && value.length() <= limit,field+" 항목은 1~"+limit+"자로 입력해 주세요.");
    }

    private String validate(long company, long project, RepairForm f, Repair prior, Repair existing) {
        LocalDate received = existing == null ? f.getReceivedDate() : existing.receivedDate();
        if (existing == null) {
            check(f.getRequestKey() != null && f.getRequestKey().matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"),
                    "접수 화면을 다시 열어 주세요.");
            check(received != null && received.getYear() > 0 && !received.isAfter(today()),"접수일은 오늘 또는 이전 날짜로 입력해 주세요.");
            if (prior != null) {
                check(prior.closed(),"종결된 건만 다시 접수할 수 있습니다.");
                check(!received.isBefore(prior.receivedDate()),"재접수일은 이전 접수일보다 빠를 수 없습니다.");
                check(prior.closedAt()==null || !received.isBefore(prior.closedAt().toLocalDate()),
                        "재접수일은 이전 건의 종결일 또는 그 이후 날짜로 입력해 주세요.");
            }
            text(f.getLocation(),200,"위치");
            text(f.getCategory(),50,"하자 유형");
            text(f.getSymptom(),2000,"증상");
        }
        check("NORMAL".equals(f.getUrgency()) || "URGENT".equals(f.getUrgency()),"긴급도를 선택해 주세요.");
        check(f.getChargeType() != null && CHARGES.containsKey(f.getChargeType()),"비용 구분을 확인해 주세요.");
        check(f.getDueDate() != null && !f.getDueDate().isBefore(received) && f.getDueDate().getYear() <= 9999,
                "처리 기한은 접수일 또는 그 이후 날짜로 입력해 주세요.");
        if (f.getVisitAt() != null) {
            check(!f.getVisitAt().toLocalDate().isBefore(received) && f.getVisitAt().getYear() <= 9999,
                    "방문 예정 일시는 접수일 이후로 지정해 주세요.");
            check(f.getAssigneeId() != null,"방문을 예약하려면 담당자를 지정해 주세요.");
        }
        if (f.getAssigneeId() != null)
            check(directory.active(company,f.getAssigneeId()),"현재 업체의 활성 직원을 선택해 주세요.");
        var photos = f.getPhotoIds();
        check(photos != null && photos.stream().noneMatch(Objects::isNull) && new HashSet<>(photos).size() == photos.size(),
                "사진을 다시 선택해 주세요.");
        if (!photos.isEmpty()) {
            var available = new HashSet<Long>();
            gallery(company,project).forEach(p -> available.add(p.id()));
            check(available.containsAll(photos),"같은 현장에 등록된 사진만 연결할 수 있습니다.");
        }
        if (existing == null)
            return f.getVisitAt()!=null ? "SCHEDULED" : f.getAssigneeId()!=null ? "ASSIGNED" : "RECEIVED";

        String next = f.getStatus();
        check(next != null && existing.choices().contains(next),"현재 단계에서 이동할 수 없는 처리 상태입니다.");
        if ("RECEIVED".equals(next) && f.getAssigneeId()!=null) next = "ASSIGNED";
        if ("ASSIGNED".equals(next) && f.getVisitAt()!=null) {
            check(!"SCHEDULED".equals(existing.status()),"방문 예약을 해제하려면 방문 예정 일시를 비워 주세요.");
            next = "SCHEDULED";
        }
        check("RECEIVED".equals(next) || f.getAssigneeId()!=null,"처리 담당자를 지정해 주세요.");
        check(!"SCHEDULED".equals(next) || f.getVisitAt()!=null,"방문 예정 일시를 입력해 주세요.");
        if (f.getNote()!=null) text(f.getNote(),1500,"처리 메모");
        if (f.getResolution()!=null || Set.of("RESOLVED","CONFIRMED","CLOSED").contains(next))
            text(f.getResolution(),2000,"처리 결과");
        if ("CONFIRMED".equals(next) && !"CONFIRMED".equals(existing.status()))
            text(f.getNote(),1500,"고객 확인 방법과 내용");
        if ("CONFIRMED".equals(existing.status()) && !"IN_PROGRESS".equals(next)) {
            check(Objects.equals(existing.resolution(),f.getResolution()),
                    "고객 확인 후 결과를 수정하려면 처리 중으로 되돌려 다시 확인받아 주세요.");
        }
        if ("CLOSED".equals(next)) {
            check(existing.confirmedAt()!=null,"먼저 고객 확인을 기록해 주세요.");
            check(!"REVIEW".equals(f.getChargeType()),"종결 전 유상 또는 무상 여부를 결정해 주세요.");
        }
        return next;
    }

    @Transactional
    public long save(long company, long project, long actor, Long id, RepairForm f) {
        sites.lock(company,project);
        Repair existing = null;
        Repair prior = null;
        if (id == null) {
            if (f.getPreviousId()!=null) prior = require(company,project,f.getPreviousId());
        } else {
            long charge = jdbc.sql("""
                    SELECT charge_amount FROM interior_cms.after_service_requests
                    WHERE company_id=:company AND project_id=:project AND id=:id FOR UPDATE
                    """).param("company",company).param("project",project).param("id",id)
                    .query(Long.class).optional().orElseThrow(RepairService::missing);
            existing = require(company,project,id);
            if (!existing.editable() || !Objects.equals(f.getVersion(),existing.version())) throw stale();
            check(charge == 0 || "PAID".equals(f.getChargeType()),"청구가 등록되어 비용 구분을 변경할 수 없습니다.");
        }
        String status = validate(company,project,f,prior,existing);
        if (id == null) {
            var duplicate = jdbc.sql("""
                    SELECT id FROM interior_cms.after_service_requests WHERE company_id=:company AND request_key=:key
                    """).param("company",company).param("key",f.getRequestKey()).query(Long.class).optional();
            if (duplicate.isPresent()) throw stale();
            if (prior != null) {
                int active = jdbc.sql("""
                        SELECT COUNT(*) FROM interior_cms.after_service_requests
                        WHERE company_id=:company AND project_id=:project AND previous_request_id=:prior AND status<>'CLOSED'
                        """).param("company",company).param("project",project).param("prior",prior.id()).query(Integer.class).single();
                check(active == 0,"이미 처리 중인 재접수 건이 있습니다. 기존 건을 확인해 주세요.");
            }
            var keys = new GeneratedKeyHolder();
            jdbc.sql("""
                    INSERT INTO interior_cms.after_service_requests
                        (company_id,created_at,updated_at,project_id,previous_request_id,received_date,category,
                         location,symptom,urgency,status,charge_type,assignee_id,visit_at,due_date,created_by,request_key)
                    VALUES (:company,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:project,:prior,:received,:category,
                            :location,:symptom,:urgency,:status,:charge,:assignee,:visit,:due,:actor,:key)
                    """).param("company",company).param("project",project).param("prior",f.getPreviousId())
                    .param("received",f.getReceivedDate()).param("category",f.getCategory()).param("location",f.getLocation())
                    .param("symptom",f.getSymptom()).param("urgency",f.getUrgency()).param("status",status)
                    .param("charge",f.getChargeType()).param("assignee",f.getAssigneeId()).param("visit",offset(f.getVisitAt()))
                    .param("due",f.getDueDate()).param("actor",actor).param("key",f.getRequestKey()).update(keys,"id");
            id = Objects.requireNonNull(keys.getKey()).longValue();
        } else {
            OffsetDateTime confirmation = offset(existing.confirmedAt());
            if ("CONFIRMED".equals(status) && confirmation == null) confirmation = OffsetDateTime.now(clock);
            if ("IN_PROGRESS".equals(status)) confirmation = null;
            var closed = "CLOSED".equals(status) ? OffsetDateTime.now(clock) : null;
            int changed = jdbc.sql("""
                    UPDATE interior_cms.after_service_requests
                    SET status=:status,urgency=:urgency,charge_type=:charge,assignee_id=:assignee,
                        visit_at=:visit,due_date=:due,resolution=:resolution,confirmed_at=:confirmed,closed_at=:closed,
                        updated_at=CURRENT_TIMESTAMP,version=version+1
                    WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version
                    """).param("company",company).param("project",project).param("id",id).param("version",f.getVersion())
                    .param("status",status).param("urgency",f.getUrgency()).param("charge",f.getChargeType())
                    .param("assignee",f.getAssigneeId()).param("visit",offset(f.getVisitAt())).param("due",f.getDueDate())
                    .param("resolution",f.getResolution()).param("confirmed",confirmation).param("closed",closed).update();
            if (changed != 1) throw stale();
            jdbc.sql("DELETE FROM interior_cms.repair_photos WHERE company_id=:company AND repair_id=:id")
                    .param("company",company).param("id",id).update();
        }
        for (long picture : f.getPhotoIds()) {
            jdbc.sql("""
                    INSERT INTO interior_cms.repair_photos(company_id,repair_id,attachment_id) VALUES (:company,:id,:photo)
                    """).param("company",company).param("id",id).param("photo",picture).update();
        }
        var saved = require(company,project,id);
        var lines = new ArrayList<String>();
        if (existing == null) lines.add(prior == null ? "신규 접수" : "재접수 · 이전 접수 #"+prior.id());
        lines.add("담당 "+Objects.toString(saved.assignee(),"미배정")+" · 방문 "+saved.visitLabel()
                +" · 기한 "+saved.dueDate()+" · "+("URGENT".equals(saved.urgency()) ? "긴급" : "일반")
                +" · "+saved.charge()+" · 사진 "+f.getPhotoIds().size()+"장");
        if (existing != null && !Objects.equals(existing.resolution(),saved.resolution()))
            lines.add("처리 결과 · "+Objects.toString(saved.resolution(),"삭제"));
        if (existing != null && f.getNote()!=null)
            lines.add(("CONFIRMED".equals(status) && !"CONFIRMED".equals(existing.status()) ? "고객 확인 · " : "메모 · ")+f.getNote());
        jdbc.sql("""
                INSERT INTO interior_cms.repair_events(company_id,repair_id,actor_id,status,note)
                VALUES (:company,:id,:actor,:status,:note)
                """).param("company",company).param("id",id).param("actor",actor)
                .param("status",status).param("note",String.join("\n",lines)).update();
        return id;
    }
}
