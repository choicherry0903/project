package com.roofandwall.interior.care;

import com.roofandwall.interior.auth.service.BoardAccess;
import com.roofandwall.interior.finance.FinancePermissions;
import com.roofandwall.interior.work.WorkCase;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Component
public class CareBoard {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private final JdbcClient jdbc;
    private final CareSchema schema;
    private final BoardAccess access;

    public CareBoard(JdbcClient jdbc, CareSchema schema, BoardAccess access) {
        this.jdbc = jdbc;
        this.schema = schema;
        this.access = access;
    }

    public enum Group {
        UPCOMING("soon","준공 예정","오늘부터 7일간 마지막 공정이 끝나는 현장입니다. 일정이 없으면 계약 종료일을 적용합니다."),
        REVIEW("review","준공 승인 대기","관리자 검토를 기다리는 현장입니다."),
        HANDOVER("handover","보완·인계 대기","보완 요청을 받았거나 승인 후 고객 인수 확인이 필요한 현장입니다."),
        WARRANTY("warranty","보증 만료 예정","준공 후 오늘부터 30일 뒤까지 보증이 만료되는 공종입니다."),
        OPEN("open","미종결 A/S","고객 확인과 종결 절차가 남은 건을 포함합니다."),
        URGENT("urgent","긴급 A/S","긴급으로 접수된 건 중 아직 종결되지 않은 건입니다."),
        VISIT("visit","오늘 방문","오늘 방문 예정이거나 처리 중인 A/S입니다."),
        OVERDUE("overdue","A/S 기한 초과","처리 기한이 지났으나 종결되지 않은 A/S입니다.");

        public final String key, label, hint;
        Group(String key, String label, String hint) {
            this.key = key;
            this.label = label;
            this.hint = hint;
        }
        public boolean urgent() { return this == URGENT || this == OVERDUE; }
    }

    public record Entry(WorkCase site, String detail, String path, String key, boolean remind, LocalDate date, Long repairId) {}

    public record Report(Map<Group,List<Entry>> groups) {
        public Group[] filters() { return Group.values(); }
        public Group selected(String key) {
            return Arrays.stream(filters()).filter(g -> g.key.equals(key)).findFirst().orElse(null);
        }
        public List<Entry> rows(Group group) { return groups.getOrDefault(group,List.of()); }
        private void add(Group group, WorkCase site, String detail, String path, String key, boolean remind) {
            add(group,site,detail,path,key,remind,null,null);
        }
        private void add(Group group, WorkCase site, String detail, String path, String key, boolean remind,
                         LocalDate date, Long repairId) {
            groups.computeIfAbsent(group, g -> new ArrayList<>()).add(
                    new Entry(site, detail, "/customers/" + site.projectId() + path, group.key + ":" + key, remind,date,repairId));
        }
    }

    public Report summary(long company, long staff, LocalDate today, List<WorkCase> cases) {
        var report = new Report(new EnumMap<>(Group.class));
        if (!schema.ready()) return report;
        var sites = new HashMap<Long,WorkCase>();
        for (var site : cases) if (site.projectId()!=null) sites.put(site.projectId(),site);
        if (sites.isEmpty()) return report;
        var member = access.membership(company, staff);
        if (member == null) return report;
        inspections(company,member,today,sites,report);
        warranties(company,staff,today,sites,report);
        repairs(company,staff,today,sites,report);
        return report;
    }

    private boolean responsible(WorkCase site, long staff) {
        Long owner = site.managerId()!=null ? site.managerId() : site.salesId();
        return owner == null || owner == staff;
    }

    private void inspections(long company, FinancePermissions.Member member, LocalDate today,
                             Map<Long,WorkCase> sites, Report report) {
        // 보완 후 재요청 시 이전 검사의 알림을 내리고 새 검사만 노출한다.
        jdbc.sql("""
                SELECT p.id,s.last_end,k.end_date,i.id,i.status,i.requester_id
                FROM interior_cms.construction_projects p
                LEFT JOIN (SELECT project_id,MAX(ends_at) AS last_end FROM interior_cms.work_schedules
                           WHERE company_id=:company AND status<>'CANCELLED' GROUP BY project_id) s ON s.project_id=p.id
                LEFT JOIN interior_cms.construction_contracts k ON k.company_id=p.company_id AND k.project_id=p.id
                LEFT JOIN interior_cms.completion_inspections i ON i.company_id=p.company_id AND i.project_id=p.id
                     AND i.id=(SELECT MAX(r.id) FROM interior_cms.completion_inspections r
                               WHERE r.company_id=p.company_id AND r.project_id=p.id)
                WHERE p.company_id=:company ORDER BY p.id
                """).param("company",company).query(rs -> {
            var site = sites.get(rs.getLong(1));
            if (site==null) return;
            var end = rs.getObject(2,OffsetDateTime.class);
            var date = end==null ? rs.getObject(3,LocalDate.class)
                    : end.minusNanos(1).atZoneSameInstant(SEOUL).toLocalDate();
            var status = rs.getString(5);
            if (site.open() && !site.held() && !"COMPLETED".equals(status) && date!=null
                    && !date.isBefore(today) && date.isBefore(today.plusDays(7))) {
                report.add(Group.UPCOMING,site,date + (end==null ? " 계약 종료" : " 마지막 공정 종료"),
                        "/completion",site.projectId()+":"+date,status==null && responsible(site,member.id()),date,null);
            }
            if (site.held() || "CANCELLED".equals(site.status())) return;
            if ("REQUESTED".equals(status)) {
                report.add(Group.REVIEW,site,"준공 검사 #"+rs.getLong(4)+" · 관리자 검토", "/completion",
                        String.valueOf(rs.getLong(4)),member.admin());
            } else if ("REVISION".equals(status) || "APPROVED".equals(status)) {
                report.add(Group.HANDOVER,site,"REVISION".equals(status) ? "보완 후 다시 요청" : "승인 완료 · 고객 인수 확인",
                        "/completion",rs.getLong(4)+":"+status,member.id()==rs.getLong(6) || responsible(site,member.id()));
            }
        });
    }

    private void warranties(long company, long staff, LocalDate today, Map<Long,WorkCase> sites, Report report) {
        jdbc.sql("""
                SELECT i.project_id,w.id,w.process_name,w.ends_on
                FROM interior_cms.completion_warranties w
                JOIN interior_cms.completion_inspections i ON i.company_id=w.company_id AND i.id=w.inspection_id
                WHERE w.company_id=:company AND i.status='COMPLETED' AND w.ends_on BETWEEN :today AND :until
                ORDER BY w.ends_on,w.id
                """).param("company",company).param("today",today).param("until",today.plusDays(30)).query(rs -> {
            var site = sites.get(rs.getLong(1));
            if (site!=null) report.add(Group.WARRANTY,site,rs.getString(3)+" · "+rs.getString(4)+" 만료",
                    "/completion",rs.getLong(2)+":"+rs.getString(4),responsible(site,staff));
        });
    }

    private void repairs(long company, long staff, LocalDate today, Map<Long,WorkCase> sites, Report report) {
        jdbc.sql("""
                SELECT r.project_id,r.id,r.category,r.urgency,r.status,r.visit_at,r.due_date,a.id,a.display_name,
                       r.request_key IS NOT NULL AND r.created_by IS NOT NULL AS managed
                FROM interior_cms.after_service_requests r
                LEFT JOIN interior_cms.staff_accounts a ON a.company_id=r.company_id AND a.id=r.assignee_id
                     AND a.active AND (a.email IS NULL OR a.email_verified_at IS NOT NULL)
                WHERE r.company_id=:company AND r.status<>'CLOSED'
                ORDER BY r.due_date NULLS LAST,r.id
                """).param("company",company).query(rs -> {
            var site = sites.get(rs.getLong(1));
            if (site==null) return;
            long id = rs.getLong(2);
            String status = rs.getString(5);
            var visit = rs.getObject(6,OffsetDateTime.class);
            var due = rs.getObject(7,LocalDate.class);
            Long assignee = rs.getObject(8,Long.class);
            boolean remind = assignee==null ? responsible(site,staff) : assignee==staff;
            String title = "#"+id+" "+Objects.toString(rs.getString(3),"A/S")+" · "
                    + Objects.toString(rs.getString(9),"담당 미배정");
            String path = "/repairs/"+id;
            // 입금 정정 등 업무와 무관한 수정은 확인한 알림을 다시 켜지 않는다.
            String key = id+":"+assignee+":"+status;
            String detail = due==null ? title : title+" · "+due+"까지";
            boolean urgent = "URGENT".equals(rs.getString(4));
            boolean late = due!=null && due.isBefore(today);
            report.add(Group.OPEN,site,detail,path,key,!urgent && !late && remind && assignee==null);
            Long repairId=rs.getBoolean("managed") ? id : null;
            if (urgent) report.add(Group.URGENT,site,detail,path,key,remind,due,repairId);
            if (late) report.add(Group.OVERDUE,site,detail,path,key+":"+due,remind,due,repairId);
            if (visit!=null && ("SCHEDULED".equals(status) || "IN_PROGRESS".equals(status))) {
                var local = visit.atZoneSameInstant(SEOUL);
                if (today.equals(local.toLocalDate())) report.add(Group.VISIT,site,TIME.format(local)+" 방문 · "+title,
                        path,key+":"+visit.toEpochSecond(),remind,today,repairId);
            }
        });
    }
}
