package com.roofandwall.interior.care.completion;

import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.finance.FinancePermissions;
import com.roofandwall.interior.history.HistoryForm;
import com.roofandwall.interior.history.ProjectHistoryService;
import com.roofandwall.interior.operations.OperationsSite;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@Transactional(readOnly=true)
public class CompletionService {
    static final int PHOTO_LIMIT=24;
    private static final ZoneId SEOUL=ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(SEOUL);
    private static final String PHOTOS="""
            FROM interior_cms.site_photos f
            JOIN interior_cms.attachments a ON a.company_id=f.company_id AND a.id=f.attachment_id
                AND a.project_id=f.project_id AND a.record_type='SITE_PHOTO' AND a.record_id=f.project_id
            WHERE f.company_id=:company AND f.project_id=:project AND f.phase IN ('BEFORE','AFTER')
            """;
    private final JdbcClient jdbc;
    private final OperationsSite sites;
    private final FinancePermissions permissions;
    private final ProjectHistoryService history;
    private final BillingLedger billing;
    private final Clock clock;

    public CompletionService(JdbcClient jdbc, OperationsSite sites, FinancePermissions permissions,
                             ProjectHistoryService history, BillingLedger billing, Clock clock) {
        this.jdbc=jdbc;
        this.sites=sites;
        this.permissions=permissions;
        this.history=history;
        this.billing=billing;
        this.clock=clock;
    }

    public record Inspection(long id, long version, String status, long requesterId, String requester,
                             String requested, String key, String note, boolean checked, String feedback,
                             String reviewer, OffsetDateTime approvedAt, String updated,
                             OffsetDateTime completedAt, String confirmedBy, String customer, String phone,
                             String site, String address, String issuer, String method, String handover) {
        public boolean done() { return "COMPLETED".equals(status); }
        public boolean approved() { return "APPROVED".equals(status); }
        public boolean pending() { return "REQUESTED".equals(status); }
        public boolean canRequest() { return status==null || "REVISION".equals(status); }
        public String approval() { return approvedAt==null ? "" : TIME.format(approvedAt); }
        public String completion() { return completedAt==null ? "" : TIME.format(completedAt); }
        public String label() {
            if (done()) return "준공 완료";
            if (approved()) return "승인 완료";
            if (pending()) return "승인 대기";
            if ("REVISION".equals(status)) return "보완 요청";
            return "이전 점검 기록";
        }
    }
    public record Warranty(long id, String process, LocalDate start, LocalDate end, String terms) {}
    public record Picture(long id, String room, String phase, byte[] bytes) {}
    public record PhotoOption(long id, String room, String phase, boolean later) {
        public String label() {
            return room+" · "+("BEFORE".equals(phase)?"시공 전":"시공 후")+(later?" · 준공 후 등록":"");
        }
    }
    public record Gallery(List<PhotoOption> photos, List<Long> defaults) {}
    public record Checks(long schedules, long issues, long after, String balance, String issuer) {}

    LocalDateTime now() { return LocalDateTime.now(clock.withZone(SEOUL)).truncatedTo(ChronoUnit.MINUTES); }

    List<Inspection> inspections(long company, long project) {
        return jdbc.sql("""
                SELECT i.*,a.display_name AS requester,r.display_name AS reviewer,h.display_name AS confirmer
                FROM interior_cms.completion_inspections i
                JOIN interior_cms.staff_accounts a ON a.company_id=i.company_id AND a.id=i.requester_id
                LEFT JOIN interior_cms.staff_accounts r ON r.company_id=i.company_id AND r.id=i.approver_id
                LEFT JOIN interior_cms.staff_accounts h ON h.company_id=i.company_id AND h.id=i.confirmed_by
                WHERE i.company_id=:company AND i.project_id=:project ORDER BY i.id DESC
                """).param("company",company).param("project",project).query((r,n) ->
                new Inspection(r.getLong("id"),r.getLong("version"),r.getString("status"),r.getLong("requester_id"),
                        r.getString("requester"),TIME.format(r.getObject("created_at",OffsetDateTime.class)),
                        r.getString("request_key"),r.getString("note"),r.getBoolean("scope_checked")
                        && r.getBoolean("finish_checked") && r.getBoolean("cleanup_checked") && r.getBoolean("utilities_checked"),
                        r.getString("feedback"),r.getString("reviewer"),r.getObject("approved_at",OffsetDateTime.class),
                        TIME.format(r.getObject("updated_at",OffsetDateTime.class)),r.getObject("completed_at",OffsetDateTime.class),
                        r.getString("confirmer"),r.getString("customer_name"),r.getString("customer_phone"),r.getString("site_name"),
                        r.getString("site_address"),r.getString("issuer"),r.getString("confirmation_method"),r.getString("handover_note"))).list();
    }

    List<Warranty> warranties(long company,long inspection) {
        return jdbc.sql("""
                SELECT * FROM interior_cms.completion_warranties
                WHERE company_id=:company AND inspection_id=:id ORDER BY ends_on,id
                """).param("company",company).param("id",inspection).query((r,n) ->
                new Warranty(r.getLong("id"),r.getString("process_name"),r.getObject("starts_on",LocalDate.class),
                        r.getObject("ends_on",LocalDate.class),r.getString("terms"))).list();
    }

    Gallery gallery(long company,long project,OffsetDateTime completedAt) {
        // 고객 확인은 분 단위로 기록한다. 이후 A/S 연결이나 사진 설명 수정과 무관하게 최초 업로드 시각으로 판단한다.
        var until=completedAt==null ? null : completedAt.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
        var photos=jdbc.sql("SELECT f.attachment_id,f.room_name,f.phase,a.created_at "+PHOTOS+
                " ORDER BY f.room_name, f.phase DESC, f.attachment_id")
                .param("company",company).param("project",project)
                .query((r,n) -> new PhotoOption(r.getLong(1),r.getString(2),r.getString(3),
                        until==null || !r.getObject(4,OffsetDateTime.class).isBefore(until))).list();
        var defaults=photos.stream().filter(p -> !p.later()).limit(PHOTO_LIMIT).map(PhotoOption::id).toList();
        return new Gallery(photos,defaults);
    }

    List<Picture> selected(long company,long project,OffsetDateTime completedAt,List<Long> ids) {
        if (ids==null || ids.isEmpty()) ids=gallery(company,project,completedAt).defaults();
        if (ids.isEmpty() || ids.size()>PHOTO_LIMIT || new HashSet<>(ids).size()!=ids.size())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"시공 전후 사진을 1~24장 선택해 주세요.");
        var photos=jdbc.sql("SELECT f.attachment_id,f.room_name,f.phase,f.thumbnail_bytes "+PHOTOS+
                " AND f.attachment_id IN (:ids) ORDER BY f.room_name, f.phase DESC, f.attachment_id")
                .param("company",company).param("project",project).param("ids",ids)
                .query((r,n) -> new Picture(r.getLong(1),r.getString(2),r.getString(3),r.getBytes(4))).list();
        if (photos.size()!=ids.size()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return photos;
    }

    Checks checks(long company,long project) {
        var account=billing.find(company,project).orElse(null);
        String balance=account==null?"미계약":account.managed() && account.reliable()
                ? BillingLedger.money(account.remaining())+"원":"내역 확인 필요";
        return jdbc.sql("""
                SELECT
                  (SELECT COUNT(*) FROM interior_cms.work_schedules
                    WHERE company_id=:company AND project_id=:project AND status NOT IN ('COMPLETED','CANCELLED')),
                  (SELECT COUNT(*) FROM interior_cms.work_logs l JOIN interior_cms.work_schedules s
                      ON s.company_id=l.company_id AND s.id=l.schedule_id
                    WHERE l.company_id=:company AND s.project_id=:project AND NOT l.resolved AND LENGTH(TRIM(l.issue))>0),
                  (SELECT COUNT(*) FROM interior_cms.site_photos
                    WHERE company_id=:company AND project_id=:project AND phase='AFTER')
                """).param("company",company).param("project",project).query((r,n) ->
                new Checks(r.getLong(1),r.getLong(2),r.getLong(3),balance,account==null?null:account.contract().issuer())).single();
    }

    private static String text(String value, int limit, String name, boolean required) {
        if (value==null || value.isBlank()) {
            if (required) throw new IllegalArgumentException(name+" 항목을 입력해 주세요.");
            return null;
        }
        if (value.length()>limit) throw new IllegalArgumentException(name+" 항목은 "+limit+"자까지 입력해 주세요.");
        return value.strip();
    }

    @Transactional
    public void save(long company,long project,long staff,String action,CompletionForm form) {
        var site=sites.lock(company,project);
        if ("review".equals(action)) {
            var member=permissions.membership(company,staff);
            if (member==null || !member.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (!"warranty".equals(action) && (site.isOnHold() || "CANCELLED".equals(site.getStatus())))
            throw new IllegalArgumentException("보류 또는 취소된 현장입니다. 진행 단계를 먼저 확인해 주세요.");
        var rows=inspections(company,project);
        var current=rows.isEmpty()?null:rows.getFirst();
        if ("request".equals(action)) {
            if (!form.checked()) throw new IllegalArgumentException("네 가지 점검 항목을 모두 확인해 주세요.");
            String note=text(form.note(),1000,"점검 메모",false);
            if (form.requestKey()==null || !form.requestKey().matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
                throw conflict();
            if (current!=null && form.requestKey().equals(current.key)) {
                if (current.requesterId==staff && Objects.equals(note,current.note)) return;
                throw conflict();
            }
            if (current!=null && (!current.canRequest() || !matches(current,form))) throw conflict();
            if (current==null && form.inspectionId()!=null) throw conflict();
            jdbc.sql("""
                    INSERT INTO interior_cms.completion_inspections
                        (company_id,project_id,created_at,updated_at,requester_id,status,request_key,note,
                         scope_checked,finish_checked,cleanup_checked,utilities_checked)
                    VALUES (:company,:project,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:staff,'REQUESTED',:key,:note,
                            TRUE,TRUE,TRUE,TRUE)
                    """).param("company",company).param("project",project).param("staff",staff)
                    .param("key",form.requestKey()).param("note",note).update();
            return;
        }
        if (current==null || !matches(current,form)) throw conflict();
        String change=switch (action) {
            case "review" -> "status=:status,feedback=:feedback,approver_id=:staff,approved_at=:approved,";
            case "finish" -> """
                    status='COMPLETED',confirmed_by=:staff,completed_at=:completed,customer_name=:customer,
                    customer_phone=:phone,site_name=:site,site_address=:address,issuer=:issuer,
                    confirmation_method=:method,handover_note=:handover,
                    """;
            case "warranty" -> "";
            default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        };
        var update=jdbc.sql("UPDATE interior_cms.completion_inspections SET "+change+"""
                version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version
                """).param("company",company).param("project",project).param("id",current.id).param("version",current.version);
        if ("review".equals(action)) {
            if (!current.pending() || !current.checked) throw conflict();
            boolean approve="APPROVED".equals(form.decision());
            if (!approve && !"REVISION".equals(form.decision())) throw new IllegalArgumentException("검토 결과를 선택해 주세요.");
            update.param("status",form.decision()).param("staff",staff)
                    .param("feedback",text(form.feedback(),1000,"검토 의견",!approve))
                    .param("approved",approve ? OffsetDateTime.now(clock) : null);
        } else if ("finish".equals(action)) {
            if (!current.approved() || current.approvedAt==null || !current.checked
                    || !Objects.equals(site.getProjectVersion(),form.projectVersion())
                    || !Objects.equals(site.getCustomerVersion(),form.customerVersion())) throw conflict();
            if (!Boolean.TRUE.equals(form.confirmed())) throw new IllegalArgumentException("고객 확인과 인수인계를 마쳤는지 확인해 주세요.");
            var completed=form.completedAt();
            if (completed==null || completed.isAfter(now().plusMinutes(1).minusNanos(1))
                    || completed.isBefore(current.approvedAt.atZoneSameInstant(SEOUL).toLocalDateTime().truncatedTo(ChronoUnit.MINUTES)))
                throw new IllegalArgumentException("고객 확인 일시는 관리자 승인 시각부터 현재까지로 입력해 주세요.");
            update.param("staff",staff).param("completed",completed.atZone(SEOUL).toOffsetDateTime())
                    .param("customer",site.getCustomerName()).param("phone",site.getCustomerPhone())
                    .param("site",site.getProjectName()).param("address",site.getSiteAddress())
                    .param("issuer",text(form.issuer(),2000,"시공사와 연락처",true))
                    .param("method",text(form.confirmationMethod(),100,"고객 확인 방법",true))
                    .param("handover",text(form.handoverNote(),2000,"인수인계 내용",true));
            if (!"COMPLETED".equals(site.getStatus())) completeStage(company,staff,site);
        } else {
            if (!current.approved() && !current.done()) throw conflict();
            saveWarranty(company,current.id,form);
        }
        if (update.update()!=1) throw conflict();
    }

    private void completeStage(long company,long staff,CustomerItem site) {
        var transition=new HistoryForm();
        transition.setProjectVersion(site.getProjectVersion());
        transition.setTarget("COMPLETED");
        transition.setRequestKey(UUID.randomUUID().toString());
        transition.setReason("준공 점검 승인 및 고객 인수인계 확인");
        history.changeStage(company,site.getId(),staff,transition);
    }

    private void saveWarranty(long company,long inspection,CompletionForm form) {
        String process=text(form.processName(),50,"공종",true);
        String terms=text(form.terms(),1000,"보증 내용",true);
        if (form.startsOn()==null || form.endsOn()==null || form.startsOn().getYear()<1 ||
                form.endsOn().getYear()>9999 || form.endsOn().isBefore(form.startsOn()))
            throw new IllegalArgumentException("보증 시작일과 만료일을 순서대로 입력해 주세요.");
        if (warranties(company,inspection).stream().anyMatch(w -> w.process.equals(process) && !Objects.equals(w.id,form.warrantyId())))
            throw new IllegalArgumentException("이미 등록한 공종입니다. 기존 보증 내용을 수정해 주세요.");
        var sql=jdbc.sql(form.warrantyId()==null ? """
                INSERT INTO interior_cms.completion_warranties
                    (company_id,inspection_id,process_name,starts_on,ends_on,terms)
                VALUES (:company,:inspection,:process,:start,:end,:terms)
                """ : """
                UPDATE interior_cms.completion_warranties SET process_name=:process,starts_on=:start,ends_on=:end,terms=:terms
                WHERE company_id=:company AND inspection_id=:inspection AND id=:id
                """).param("company",company).param("inspection",inspection).param("process",process)
                .param("start",form.startsOn()).param("end",form.endsOn()).param("terms",terms);
        if (form.warrantyId()!=null) sql.param("id",form.warrantyId());
        if (sql.update()!=1) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    private static boolean matches(Inspection item,CompletionForm form) {
        return Objects.equals(form.inspectionId(),item.id) && Objects.equals(form.version(),item.version);
    }
    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("점검 정보가 변경되었습니다.");
    }
}
