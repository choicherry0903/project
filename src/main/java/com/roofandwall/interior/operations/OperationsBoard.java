package com.roofandwall.interior.operations;

import com.roofandwall.interior.work.WorkCase;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class OperationsBoard {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM.dd HH:mm").withZone(SEOUL);
    private final JdbcClient jdbc;
    private final OperationsSchema schema;
    private final WorkDirectory directory;

    public OperationsBoard(JdbcClient jdbc, OperationsSchema schema, WorkDirectory directory) {
        this.jdbc = jdbc;
        this.schema = schema;
        this.directory = directory;
    }

    public enum Group {
        TODAY("sites", "오늘 시공 현장", "오늘 일정이 있는 현장입니다. 여러 공정이 있어도 한 번만 셉니다."),
        START("start", "내일 착공", "취소한 일정을 제외하고 첫 공정이 내일 시작하는 현장입니다."),
        DELAY("delay", "공사 지연", "지연으로 표시했거나 종료 예정 시각이 지난 미완료 공정입니다."),
        CREW("crew", "작업자 미배정", "활동 중인 직원이나 협력 인력이 없는 미완료 공정입니다."),
        SUPPLY("supply", "입고 지연", "예정일이 지난 발주 중 아직 입고가 끝나지 않은 건입니다."),
        ISSUE("issue", "미해결 문제", "작업일지에서 아직 해결 처리하지 않은 문제입니다.");

        public final String key, label, hint;
        Group(String key, String label, String hint) {
            this.key = key;
            this.label = label;
            this.hint = hint;
        }
        public boolean urgent() { return this == DELAY || this == SUPPLY || this == ISSUE; }
    }

    public record Entry(Group group, WorkCase site, long id, long version, String detail) {
        public String path() {
            return "/customers/" + site.projectId() + switch (group) {
                case SUPPLY -> "/orders#order-" + id;
                case ISSUE -> "/logs#log-" + id;
                default -> "/schedules#schedule-" + id;
            };
        }
        public String key() { return group.key + ":" + id + ":" + version; }
        public boolean notify(long staff) {
            Long owner = site.managerId() != null ? site.managerId() : site.salesId();
            return group != Group.TODAY && (owner == null || owner == staff);
        }
    }

    public record Report(Map<Group,List<Entry>> groups) {
        public Group[] filters() { return Group.values(); }
        public Group selected(String key) {
            return Arrays.stream(filters()).filter(g -> g.key.equals(key)).findFirst().orElse(null);
        }
        public List<Entry> rows(Group group) { return groups.getOrDefault(group, List.of()); }
    }

    private record Slot(long project, long id, long version, String type, String status, OffsetDateTime start,
                        OffsetDateTime end, boolean assigned, boolean first) {}

    // 홈의 현장과 동일한 업체·보관·담당자 범위를 사용한다. 0시 종료 일정은 다음 날에 포함하지 않는다.
    public Report summary(long company, long staff, OffsetDateTime now, List<WorkCase> cases) {
        var groups = new EnumMap<Group,List<Entry>>(Group.class);
        var report = new Report(groups);
        if (!schema.ready() || !directory.active(company,staff)) return report;
        var sites = new HashMap<Long,WorkCase>();
        for (var site : cases) if (site.projectId()!=null) sites.put(site.projectId(), site);
        if (sites.isEmpty()) return report;
        for (var group : Group.values()) groups.put(group,new ArrayList<>());
        LocalDate today = now.atZoneSameInstant(SEOUL).toLocalDate();
        var day = today.atStartOfDay(SEOUL).toOffsetDateTime();
        var tomorrow = day.plusDays(1);
        var seen = new HashSet<Long>();
        var schedules = jdbc.sql("""
                SELECT s.project_id, s.id, s.version, s.type, s.status, s.starts_at, s.ends_at,
                       (EXISTS (SELECT 1 FROM interior_cms.worker_assignments a
                          JOIN interior_cms.staff_accounts w ON w.company_id=a.company_id AND w.id=a.worker_id
                          WHERE a.company_id=s.company_id AND a.schedule_id=s.id AND w.active
                            AND (w.email IS NULL OR w.email_verified_at IS NOT NULL))
                        OR EXISTS (SELECT 1 FROM interior_cms.partner_assignments a
                          JOIN interior_cms.partner_workers w ON w.company_id=a.company_id AND w.id=a.worker_id
                          WHERE a.company_id=s.company_id AND a.schedule_id=s.id AND w.active)) AS assigned,
                       NOT EXISTS (SELECT 1 FROM interior_cms.work_schedules prev
                         WHERE prev.company_id=s.company_id AND prev.project_id=s.project_id AND prev.status<>'CANCELLED'
                           AND (prev.starts_at<s.starts_at OR (prev.starts_at=s.starts_at AND prev.id<s.id))) AS first_slot
                FROM interior_cms.work_schedules s
                WHERE s.company_id=:company AND s.status<>'CANCELLED'
                  AND (s.status<>'COMPLETED' OR (s.starts_at<:tomorrow AND s.ends_at>:day))
                ORDER BY s.starts_at,s.id
                """).param("company",company).param("day",day).param("tomorrow",tomorrow)
                .query((rs,i) -> new Slot(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getString(4),
                        rs.getString(5),rs.getObject(6,OffsetDateTime.class),rs.getObject(7,OffsetDateTime.class),
                        rs.getBoolean(8),rs.getBoolean(9))).list();
        for (var slot : schedules) {
            WorkCase site = sites.get(slot.project);
            if (site == null) continue;
            String detail = slot.type + " · " + TIME.format(slot.start) + " ~ " + TIME.format(slot.end);
            if (slot.start.isBefore(tomorrow) && slot.end.isAfter(day) && seen.add(slot.project))
                groups.get(Group.TODAY).add(new Entry(Group.TODAY,site,slot.id,slot.version,detail));
            if ("COMPLETED".equals(slot.status)) continue;
            if (slot.first && !slot.start.isBefore(tomorrow) && slot.start.isBefore(tomorrow.plusDays(1)))
                groups.get(Group.START).add(new Entry(Group.START,site,slot.id,slot.version,detail));
            if ("DELAYED".equals(slot.status) || !slot.end.isAfter(now))
                groups.get(Group.DELAY).add(new Entry(Group.DELAY,site,slot.id,slot.version,detail));
            if (!slot.assigned)
                groups.get(Group.CREW).add(new Entry(Group.CREW,site,slot.id,slot.version,detail));
        }
        jdbc.sql("""
                SELECT project_id,id,version,expected_date,supplier_name FROM interior_cms.purchase_orders
                WHERE company_id=:company AND status IN ('ORDERED','PARTIAL') AND expected_date<:today
                ORDER BY expected_date,id
                """).param("company",company).param("today",today).query(rs -> {
            WorkCase site = sites.get(rs.getLong(1));
            if (site != null) groups.get(Group.SUPPLY).add(new Entry(Group.SUPPLY,site,rs.getLong(2),
                    rs.getLong(3),rs.getString(4)+" 입고 예정 · "+rs.getString(5)));
        });
        jdbc.sql("""
                SELECT s.project_id,l.id,l.version,l.work_date,s.type FROM interior_cms.work_logs l
                JOIN interior_cms.work_schedules s ON s.company_id=l.company_id AND s.id=l.schedule_id
                WHERE l.company_id=:company AND NOT l.resolved AND LENGTH(TRIM(l.issue))>0
                ORDER BY l.work_date,l.id
                """).param("company",company).query(rs -> {
            WorkCase site = sites.get(rs.getLong(1));
            if (site != null) groups.get(Group.ISSUE).add(new Entry(Group.ISSUE,site,rs.getLong(2),
                    rs.getLong(3),rs.getString(4)+" · "+rs.getString(5)+" 작업일지"));
        });
        return report;
    }
}
