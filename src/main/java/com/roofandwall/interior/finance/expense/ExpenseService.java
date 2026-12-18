package com.roofandwall.interior.finance.expense;

import com.roofandwall.interior.operations.OperationsSite;
import com.roofandwall.interior.finance.repair.RepairFinanceService;
import com.roofandwall.interior.operations.schedule.Schedule;
import com.roofandwall.interior.operations.schedule.ScheduleService;
import com.roofandwall.interior.photo.PhotoProcessor.Reencoded;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class ExpenseService {
    private final JdbcClient jdbc;
    private final OperationsSite sites;
    private final ScheduleService schedules;
    private final Clock clock;
    private final RepairFinanceService repairs;

    public ExpenseService(JdbcClient jdbc, OperationsSite sites, ScheduleService schedules, Clock clock, RepairFinanceService repairs) {
        this.repairs = repairs;
        this.jdbc = jdbc;
        this.sites = sites;
        this.schedules = schedules;
        this.clock = clock;
    }

    LocalDate today() { return LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul"))); }
    void forRepair(long company,long project,Long repairId,ExpenseForm form) {
        if (repairId == null) return;
        var repair = repairs.require(company,project,repairId);
        form.setRepairId(repairId);
        form.setRepairVersion(repair.version());
        if (form.getScheduleId() == null) form.setProcessName("A/S");
    }
    public record Log(long id, long version, long scheduleId, LocalDate date, String type) {}
    public record Source(List<Schedule> schedules, List<Log> logs, Schedule schedule, Log log,
                         Map<String,Schedule.Person> crew, List<Schedule.Person> partners) {
        public LocalDate first() { return schedule.startsAt().toLocalDate(); }
        public LocalDate last() { return schedule.endsAt().minusNanos(1).toLocalDate(); }
    }
    private record Rate(long amount, long version) {}
    private record Cost(String payee, String title, long amount, String worker, Long rate, Boolean half, Long overtime) {}

    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
    private static OptimisticLockingFailureException stale() {
        return new OptimisticLockingFailureException("원본 정보가 변경되었습니다.");
    }

    public Source source(long company, long project, Long scheduleId, Long logId) {
        var list = schedules.forProject(company,project).stream()
                .filter(s -> !s.cancelled() && !s.startsAt().toLocalDate().isAfter(today())).toList();
        var logs = jdbc.sql("""
                SELECT l.id,l.version,l.schedule_id,l.work_date,s.type FROM interior_cms.work_logs l
                JOIN interior_cms.work_schedules s ON s.company_id=l.company_id AND s.id=l.schedule_id
                JOIN interior_cms.construction_projects p ON p.company_id=s.company_id AND p.id=s.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                WHERE l.company_id=:company AND s.project_id=:project AND s.status<>'CANCELLED' AND l.work_date<=:today
                ORDER BY l.work_date DESC,l.id DESC
                """).param("company",company).param("project",project).param("today",today())
                .query((r,i) -> new Log(r.getLong("id"),r.getLong("version"),r.getLong("schedule_id"),
                        r.getObject("work_date",LocalDate.class),r.getString("type"))).list();
        var log = logId == null ? null : logs.stream().filter(l -> l.id() == logId).findFirst().orElseThrow(ExpenseService::missing);
        if (log != null && scheduleId != null && log.scheduleId() != scheduleId) throw missing();
        Long selected = log == null ? scheduleId : Long.valueOf(log.scheduleId());
        var schedule = selected == null ? null : list.stream().filter(s -> s.id() == selected).findFirst().orElseThrow(ExpenseService::missing);
        Map<String,Schedule.Person> crew = new LinkedHashMap<>();
        if (schedule != null) schedule.workers().forEach(p -> crew.put(p.code(),p));
        var partners = schedules.directory(company).stream().filter(w -> w.active() && w.code().startsWith("P")).toList();
        return new Source(list,logs,schedule,log,crew,partners);
    }

    private Map<String,Rate> rates(long company, Set<String> codes) {
        Map<String,Rate> rates = new HashMap<>();
        if (!codes.isEmpty()) jdbc.sql("""
                SELECT worker_code,daily_rate,version FROM interior_cms.worker_daily_rates
                WHERE company_id=:company AND worker_code IN (:codes)
                """).param("company",company).param("codes",new ArrayList<>(codes)).query(r -> {
            rates.put(r.getString("worker_code"),new Rate(r.getLong("daily_rate"),r.getLong("version")));
        });
        return rates;
    }

    public ExpenseForm create(long company,String kind,Source source) {
        var form = new ExpenseForm();
        form.setKind(kind);
        form.setRequestKey(UUID.randomUUID().toString());
        form.setIncurredDate(today());
        form.setProcessName("현장 공통");
        if (source.schedule() != null) {
            form.setScheduleId(source.schedule().id());
            form.setScheduleVersion(source.schedule().version());
            form.setProcessName(source.schedule().type());
            if (source.last().isBefore(today())) form.setIncurredDate(source.last());
        }
        if (source.log() != null) {
            form.setLogId(source.log().id());
            form.setLogVersion(source.log().version());
            form.setIncurredDate(source.log().date());
        }
        if ("LABOR".equals(kind)) {
            var rates = rates(company,source.crew().keySet());
            for (var code : source.crew().keySet()) {
                var rate = rates.get(code);
                var row = new ExpenseForm.Row();
                row.setCode(code);
                row.setRateVersion(rate == null ? null : rate.version());
                row.setDailyRate(rate == null ? null : String.valueOf(rate.amount()));
                form.getRows().add(row);
            }
        }
        return form;
    }

    private static void text(String value,int max,String field) {
        if (value == null || value.isBlank() || value.length() > max)
            throw new IllegalArgumentException(field + " 항목을 1~" + max + "자로 입력해 주세요.");
    }

    private static long amount(String value, String field, boolean optional) {
        if (optional && value == null) return 0;
        if (value != null && value.matches("[0-9]{1,18}|[0-9]{1,3}(?:,[0-9]{3}){1,5}")) {
            long parsed = Long.parseLong(value.replace(",",""));
            if (optional || parsed > 0) return parsed;
        }
        throw new IllegalArgumentException(field + "은 " + (optional ? "0" : "1") + "원 이상 원 단위로 입력해 주세요.");
    }

    private static void add(MessageDigest digest,Object... fields) {
        for (Object field : fields) {
            String value = field == null ? "" : field.toString();
            digest.update((value.length() + ":" + value).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String digest(long staff,ExpenseForm form,Reencoded photo) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            if (form.getRepairId()!=null) add(digest,form.getRepairId(),form.getRepairVersion());
            add(digest,staff,form.getKind(),form.getIncurredDate(),form.getDueDate(),form.getMemo(),form.getProcessName(),
                    form.getScheduleId(),form.getScheduleVersion(),form.getLogId(),form.getLogVersion(),
                    form.getTitle(),form.getPayee(),form.getPartner(),form.getAmount());
            for (var row : form.getRows()) if (row.isSelected())
                add(digest,row.getCode(),row.getDailyRate(),row.getOvertime(),row.isHalfDay(),row.isSaveRate(),row.getRateVersion());
            if (photo != null) digest.update(photo.bytes());
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    @Transactional
    public long save(long company,long project,long staff,ExpenseForm form,Reencoded photo) {
        sites.lock(company,project);
        var key = form.getRequestKey();
        if (key == null || !key.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw stale();
        var digest = digest(staff,form,photo);
        var saved = jdbc.sql("""
                SELECT id,batch_digest FROM interior_cms.project_costs
                WHERE company_id=:company AND project_id=:project AND request_key=:key
                """).param("company",company).param("project",project).param("key",key)
                .query((r,i) -> {
                    if (!digest.equals(r.getString("batch_digest"))) throw stale();
                    return r.getLong("id");
                }).optional();
        if (saved.isPresent()) return saved.get();
        Source source = source(company,project,form.getScheduleId(),form.getLogId());
        LocalDate date = form.getIncurredDate();
        if (date == null || date.getYear() < 1 || date.isAfter(today()))
            throw new IllegalArgumentException("비용 발생일은 오늘 또는 과거 날짜를 입력해 주세요.");
        if (form.getDueDate() != null && (form.getDueDate().isBefore(date) || form.getDueDate().getYear() > 9999))
            throw new IllegalArgumentException("지급 예정일은 비용 발생일과 같거나 이후여야 합니다.");
        if (form.getMemo() != null && form.getMemo().length() > 1000) throw new IllegalArgumentException("메모는 1,000자까지 입력할 수 있습니다.");
        text(form.getProcessName(),50,"공정명");
        if (source.schedule() != null) {
            if (!Objects.equals(form.getScheduleId(),source.schedule().id()) ||
                    !Objects.equals(form.getScheduleVersion(),source.schedule().version())) throw stale();
            if (date.isBefore(source.first()) || date.isAfter(source.last()))
                throw new IllegalArgumentException("공정 일정 기간 안의 날짜를 입력해 주세요.");
        }
        if (source.log() != null) {
            if (!Objects.equals(form.getLogVersion(),source.log().version())) throw stale();
            if (!date.equals(source.log().date())) throw new IllegalArgumentException("작업일지의 날짜와 일치해야 합니다.");
        }
        var costs = switch (form.getKind()) {
            case "LABOR" -> labor(company,staff,form,source);
            case "EXPENSE","OUTSOURCE" -> List.of(single(form,source));
            default -> throw new IllegalArgumentException("비용 구분을 확인해 주세요.");
        };
        long first = 0;
        for (Cost cost : costs) {
            long id = insert(company,project,staff,form,cost,photo,first == 0,digest);
            if (first == 0) first = id;
        }
        if (form.getRepairId()!=null) repairs.attachBatch(company,project,form.getRepairId(),form.getRepairVersion(),key,costs.size());
        return first;
    }

    private Cost single(ExpenseForm form,Source source) {
        String payee = form.getPayee();
        String partner = form.getPartner();
        if (partner != null) {
            if (!"OUTSOURCE".equals(form.getKind())) throw stale();
            var worker = source.partners().stream().filter(p -> p.code().equals(partner)).findFirst().orElseThrow(ExpenseService::stale);
            payee = worker.info() + " · " + worker.name();
        }
        text(payee,200,"지급처");
        text(form.getTitle(),200,"비용명");
        return new Cost(payee,form.getTitle(),amount(form.getAmount(),"공급가액",false),partner,null,null,null);
    }

    private List<Cost> labor(long company,long staff,ExpenseForm form,Source source) {
        if (source.schedule() == null) throw new IllegalArgumentException("공정 일정이나 작업일지를 먼저 선택해 주세요.");
        var selected = form.getRows().stream().filter(ExpenseForm.Row::isSelected).toList();
        if (selected.isEmpty()) throw new IllegalArgumentException("실제로 출근한 작업자를 선택해 주세요.");
        Set<String> codes = new HashSet<>();
        for (var row : selected) {
            if (!source.crew().containsKey(row.getCode()) || !codes.add(row.getCode()))
                throw new IllegalArgumentException("이 일정에 배정된 작업자만 한 번씩 선택해 주세요.");
        }
        // 다른 현장의 동시 입력도 같은 직원·협력 인력 행에서 직렬화한다.
        for (String kind : List.of("S","P")) {
            var ids = codes.stream().filter(k -> k.startsWith(kind)).map(k -> Long.valueOf(k.substring(1))).sorted().toList();
            if (ids.isEmpty()) continue;
            var table = kind.equals("S") ? "staff_accounts" : "partner_workers";
            var found = jdbc.sql("SELECT id FROM interior_cms." + table + " WHERE company_id=:company AND id IN (:ids) ORDER BY id FOR UPDATE")
                    .param("company",company).param("ids",ids).query(Long.class).list();
            if (!found.equals(ids)) throw stale();
        }
        Map<String,Integer> worked = new HashMap<>();
        jdbc.sql("""
                SELECT worker_code,half_day,schedule_id FROM interior_cms.project_costs
                WHERE company_id=:company AND worker_code IN (:codes) AND category='LABOR'
                  AND incurred_date=:day AND voided_at IS NULL
                """).param("company",company).param("codes",new ArrayList<>(codes)).param("day",form.getIncurredDate())
                .query(r -> {
                    int units = r.getLong("schedule_id") == form.getScheduleId() || !r.getBoolean("half_day") ? 2 : 1;
                    worked.merge(r.getString("worker_code"),units,Integer::sum);
                });
        Map<String,Rate> rates = rates(company,codes);
        var result = new ArrayList<Cost>();
        long total = 0;
        for (var row : selected) {
            var person = source.crew().get(row.getCode());
            if (worked.getOrDefault(row.getCode(),0) + (row.isHalfDay() ? 1 : 2) > 2)
                throw new IllegalArgumentException(person.name() + " 님의 같은 일정·날짜에 이미 인건비가 있거나 당일 총 근무가 1일을 초과합니다.");
            var rate = rates.get(row.getCode());
            if (!Objects.equals(row.getRateVersion(),rate == null ? null : rate.version())) throw stale();
            long daily = amount(row.getDailyRate(),person.name()+" 일당",false);
            long extra = amount(row.getOvertime(),person.name()+" 연장 금액",true);
            long pay = (row.isHalfDay() ? (daily + 1) / 2 : daily) + extra;
            if (Long.MAX_VALUE - total < pay) throw new IllegalArgumentException("인건비 합계가 저장 범위를 초과했습니다.");
            total += pay;
            result.add(new Cost(person.name(),row.isHalfDay() ? "인건비 · 반일" : "인건비 · 전일",pay,row.getCode(),daily,row.isHalfDay(),extra));
            if (row.isSaveRate() && (rate == null || rate.amount() != daily)) saveRate(company,staff,row.getCode(),daily,rate);
        }
        return result;
    }

    private void saveRate(long company,long staff,String code,long amount,Rate old) {
        var query = jdbc.sql(old == null ? """
                INSERT INTO interior_cms.worker_daily_rates (company_id,worker_code,daily_rate,updated_at,updated_by)
                VALUES (:company,:code,:amount,CURRENT_TIMESTAMP,:staff)
                """ : """
                UPDATE interior_cms.worker_daily_rates SET daily_rate=:amount,version=version+1,updated_at=CURRENT_TIMESTAMP,updated_by=:staff
                WHERE company_id=:company AND worker_code=:code AND version=:version
                """).param("company",company).param("staff",staff).param("code",code).param("amount",amount);
        if (old != null) query.param("version",old.version());
        if (query.update() != 1) throw stale();
    }

    private long insert(long company,long project,long staff,ExpenseForm f,Cost c,Reencoded receipt,boolean first,String digest) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO interior_cms.project_costs
                    (company_id,project_id,created_at,updated_at,incurred_date,category,supply_amount,payment_status,memo,
                     payee,title,process_name,due_date,created_by,request_key,batch_key,batch_digest,schedule_id,log_id,
                     worker_code,daily_rate,half_day,overtime_amount,receipt_type,receipt_bytes)
                VALUES (:company,:project,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,:day,:kind,:amount,'UNPAID',:memo,
                        :payee,:title,:process,:due,:staff,:key,:batch,:digest,:schedule,:log,:code,:rate,:half,:extra,:mime,:image)
                """).param("company",company).param("project",project).param("day",f.getIncurredDate()).param("kind",f.getKind())
                .param("amount",c.amount()).param("memo",f.getMemo()).param("payee",c.payee()).param("title",c.title())
                .param("process",f.getProcessName()).param("due",f.getDueDate()).param("staff",staff)
                .param("key",first ? f.getRequestKey() : UUID.randomUUID().toString()).param("batch",f.getRequestKey())
                .param("digest",digest).param("schedule",f.getScheduleId()).param("log",f.getLogId()).param("code",c.worker())
                .param("rate",c.rate()).param("half",c.half()).param("extra",c.overtime())
                .param("mime",receipt == null ? null : receipt.type()).param("image",first && receipt != null ? receipt.bytes() : null)
                .update(keys,"id");
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    public Reencoded receipt(long company,long project,long cost) {
        return jdbc.sql("""
                SELECT r.receipt_type,r.receipt_bytes FROM interior_cms.project_costs x
                JOIN interior_cms.project_costs r ON r.company_id=x.company_id AND r.project_id=x.project_id
                    AND r.request_key=x.batch_key AND r.batch_key=x.batch_key AND r.receipt_type=x.receipt_type
                JOIN interior_cms.construction_projects p ON p.company_id=x.company_id AND p.id=x.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                WHERE x.company_id=:company AND x.project_id=:project AND x.id=:id AND r.receipt_bytes IS NOT NULL
                  AND r.receipt_type IN ('image/jpeg','image/png')
                """).param("company",company).param("project",project).param("id",cost)
                .query((r,i) -> new Reencoded(r.getString("receipt_type"),r.getBytes("receipt_bytes")))
                .optional().orElseThrow(ExpenseService::missing);
    }
}
