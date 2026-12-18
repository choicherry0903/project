package com.roofandwall.interior.finance.repair;

import com.roofandwall.interior.care.CareSchema;
import com.roofandwall.interior.operations.OperationsSite;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigInteger;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@Service
@Transactional(readOnly=true)
public class RepairFinanceService {
    static final List<String> METHODS = List.of("계좌이체","현금","카드","기타");
    private final JdbcClient jdbc;
    private final OperationsSite sites;
    private final CareSchema schema;
    private final Clock clock;

    public RepairFinanceService(JdbcClient jdbc,OperationsSite sites,CareSchema schema,Clock clock) {
        this.jdbc=jdbc;
        this.sites=sites;
        this.schema=schema;
        this.clock=clock;
    }

    public record Repair(long id,long version,LocalDate opened,String issue,String type,long billed,
                         LocalDate chargeDate,String chargeReason,String issuer) {
        public boolean paid() { return "PAID".equals(type); }
        public String label() { return paid() ? "유상" : "FREE".equals(type) ? "무상" : "유무상 검토 중"; }
    }
    public record Receipt(long id,LocalDate date,long amount,String method,String reason,String author,
                          String cancellation,String cancelledBy) {}
    public record Cost(long id,long version,Long repairId,LocalDate date,String title,String payee,long amount) {}
    public record Statement(Repair repair,List<Receipt> entries,List<Cost> linked,List<Cost> available,
                            long received,BigInteger cost) {
        public long due() { return repair.billed-received; }
        public BigInteger difference() { return BigInteger.valueOf(repair.billed).subtract(cost); }
        public String key() { return UUID.randomUUID().toString(); }
    }

    LocalDate today() { return LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul"))); }
    private static OptimisticLockingFailureException stale() {
        return new OptimisticLockingFailureException("정산 정보가 변경되었습니다.");
    }

    public Repair require(long company,long project,long id) {
        if (!schema.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return jdbc.sql("""
                SELECT a.id,a.version,a.received_date,a.symptom,a.charge_type,a.charge_amount,
                       a.charge_date,a.charge_reason,w.display_name
                FROM interior_cms.after_service_requests a
                JOIN interior_cms.construction_projects p ON p.company_id=a.company_id AND p.id=a.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id AND NOT c.archived
                LEFT JOIN interior_cms.staff_accounts w ON w.company_id=a.company_id AND w.id=a.charge_by
                WHERE a.company_id=:company AND a.project_id=:project AND a.id=:id
                  AND a.created_by IS NOT NULL AND a.request_key IS NOT NULL
                """).param("company",company).param("project",project).param("id",id)
                .query((r,n)->new Repair(r.getLong(1),r.getLong(2),r.getObject(3,LocalDate.class),r.getString(4),r.getString(5),
                        r.getLong(6),r.getObject(7,LocalDate.class),r.getString(8),r.getString(9)))
                .optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private List<Receipt> entries(long company,long id) {
        return jdbc.sql("""
                SELECT r.id,r.received_date,r.amount,r.method,r.reason,s.display_name,x.reason,w.display_name
                FROM interior_cms.repair_receipts r
                JOIN interior_cms.staff_accounts s ON s.company_id=r.company_id AND s.id=r.created_by
                LEFT JOIN interior_cms.repair_receipts x ON x.company_id=r.company_id AND x.repair_id=r.repair_id
                       AND x.original_id=r.id AND x.kind='CANCEL'
                LEFT JOIN interior_cms.staff_accounts w ON w.company_id=x.company_id AND w.id=x.created_by
                WHERE r.company_id=:company AND r.repair_id=:id AND r.kind='RECEIPT' ORDER BY r.id DESC
                """).param("company",company).param("id",id)
                .query((r,n)->new Receipt(r.getLong(1),r.getObject(2,LocalDate.class),r.getLong(3),r.getString(4),
                        r.getString(5),r.getString(6),r.getString(7),r.getString(8))).list();
    }

    public Map<Long,Long> links(long company,long project) {
        var links=new HashMap<Long,Long>();
        if (schema.ready()) jdbc.sql("""
                SELECT k.id,k.repair_id FROM interior_cms.project_costs k
                JOIN interior_cms.after_service_requests a ON a.company_id=k.company_id AND a.project_id=k.project_id AND a.id=k.repair_id
                WHERE k.company_id=:company AND k.project_id=:project
                """).param("company",company).param("project",project).query(r->{links.put(r.getLong(1),r.getLong(2));});
        return links;
    }

    public Statement statement(long company,long project,long id) {
        var repair=require(company,project,id);
        var receipts=entries(company,id);
        var costs=jdbc.sql("""
                SELECT id,version,repair_id,incurred_date,title,payee,supply_amount
                FROM interior_cms.project_costs WHERE company_id=:company AND project_id=:project
                AND (repair_id IS NULL OR repair_id=:id) AND voided_at IS NULL AND created_by IS NOT NULL AND supply_amount>0
                ORDER BY incurred_date DESC,id DESC
                """).param("company",company).param("project",project).param("id",id)
                .query((r,n)->new Cost(r.getLong(1),r.getLong(2),r.getObject(3,Long.class),r.getObject(4,LocalDate.class),
                        r.getString(5),r.getString(6),r.getLong(7))).list();
        var linked=costs.stream().filter(c->c.repairId!=null).toList();
        return new Statement(repair,receipts,linked,costs.stream().filter(c->c.repairId==null).toList(),
                received(receipts),linked.stream().map(c->BigInteger.valueOf(c.amount)).reduce(BigInteger.ZERO,BigInteger::add));
    }

    private static long received(List<Receipt> receipts) {
        return receipts.stream().filter(r->r.cancellation==null).mapToLong(Receipt::amount).reduce(0,Math::addExact);
    }

    private Repair lock(long company,long project,long id,long version) {
        sites.lock(company,project);
        var repair=require(company,project,id);
        if (repair.version!=version) throw stale();
        return repair;
    }

    private void bump(long company,long project,long id,long version) {
        if (jdbc.sql("""
                UPDATE interior_cms.after_service_requests SET version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version
                """).param("company",company).param("project",project).param("id",id).param("version",version).update()!=1)
            throw stale();
    }

    private static long amount(String value,boolean zero) {
        if (value!=null && value.matches("[0-9]{1,18}|[0-9]{1,3}(?:,[0-9]{3}){1,5}")) {
            long result=Long.parseLong(value.replace(",",""));
            if (result>0 || zero) return result;
        }
        throw new IllegalArgumentException("금액을 " + (zero ? "0" : "1") + "원 이상 원 단위로 입력해 주세요.");
    }

    @Transactional
    public void charge(long company,long project,long id,long staff,long version,String value,String reason) {
        var row=lock(company,project,id,version);
        if (!row.paid()) throw new IllegalArgumentException("유상 A/S에서만 청구 금액을 등록할 수 있습니다.");
        long target=amount(value,true);
        if (row.billed==target) throw new IllegalArgumentException("기존 청구액과 같습니다.");
        if (target<received(entries(company,id))) throw new IllegalArgumentException("청구액은 수금액보다 작을 수 없습니다.");
        if (reason.length()>500 || (row.billed>0 && reason.isBlank()))
            throw new IllegalArgumentException("청구액을 바꾸려면 변경 사유를 500자 이내로 입력해 주세요.");
        if (jdbc.sql("""
                UPDATE interior_cms.after_service_requests SET charge_amount=:amount,charge_date=:day,charge_by=:staff,
                       charge_reason=:reason,version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version AND charge_type='PAID'
                """).param("amount",target).param("day",today()).param("staff",staff).param("reason",reason)
                .param("company",company).param("project",project).param("id",id).param("version",version).update()!=1) throw stale();
    }

    @Transactional
    public void record(long company,long project,long id,long staff,long version,String key,Long originalId,
                       String transactionDate,String value,String method,String reason) {
        var row=lock(company,project,id,version);
        if (!row.paid()) throw new IllegalArgumentException("유상 A/S에서만 수금을 기록할 수 있습니다.");
        if (!key.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw stale();
        var existing=entries(company,id);
        if (reason.length()>1000) throw new IllegalArgumentException("메모는 1,000자 이내로 작성해 주세요.");
        long money;
        LocalDate date;
        if (originalId==null) {
            try { date=LocalDate.parse(transactionDate); }
            catch (java.time.format.DateTimeParseException invalid) {
                throw new IllegalArgumentException("입금일을 입력해 주세요.");
            }
            if (date.isBefore(row.opened) || date.isAfter(today()))
                throw new IllegalArgumentException("입금일은 접수일부터 오늘 사이로 입력해 주세요.");
            if (!METHODS.contains(method)) throw new IllegalArgumentException("결제 수단을 선택해 주세요.");
            money=amount(value,false);
            if (money>row.billed-received(existing)) throw new IllegalArgumentException("A/S 미수금보다 많이 등록할 수 없습니다.");
        } else {
            var original=existing.stream().filter(r->r.id==originalId && r.cancellation==null).findFirst().orElseThrow(RepairFinanceService::stale);
            if (reason.isBlank()) throw new IllegalArgumentException("입력 취소 사유를 입력해 주세요.");
            // 오입력 취소는 원수금일의 실적을 되돌리고 실제 정정 시각은 created_at에 남긴다.
            money=original.amount;
            method=original.method;
            date=original.date;
        }
        bump(company,project,id,version);
        jdbc.sql("""
                INSERT INTO interior_cms.repair_receipts
                    (company_id,repair_id,kind,original_id,amount,received_date,method,reason,created_at,created_by,request_key)
                VALUES (:company,:id,:kind,:original,:amount,:day,:method,:reason,CURRENT_TIMESTAMP,:staff,:key)
                """).param("company",company).param("id",id).param("kind",originalId==null?"RECEIPT":"CANCEL")
                .param("original",originalId).param("amount",money).param("day",date).param("method",method)
                .param("reason",reason).param("staff",staff).param("key",key).update();
    }

    @Transactional
    public void link(long company,long project,long id,long version,long cost,long costVersion,boolean attach) {
        lock(company,project,id,version);
        var sql=jdbc.sql("""
                UPDATE interior_cms.project_costs SET repair_id=:target,version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND project_id=:project AND id=:cost AND version=:version
                AND voided_at IS NULL AND created_by IS NOT NULL AND supply_amount>0 AND
                """ + (attach ? "repair_id IS NULL" : "repair_id=:id"))
                .param("company",company).param("project",project).param("cost",cost).param("version",costVersion)
                .param("target",attach?id:null);
        if (!attach) sql.param("id",id);
        if (sql.update()!=1) throw stale();
        bump(company,project,id,version);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void attachBatch(long company,long project,long id,Long version,String batch,int count) {
        if (version==null) throw stale();
        lock(company,project,id,version);
        if (jdbc.sql("""
                UPDATE interior_cms.project_costs SET repair_id=:id
                WHERE company_id=:company AND project_id=:project AND batch_key=:batch AND repair_id IS NULL
                """).param("company",company).param("project",project).param("batch",batch).param("id",id).update()!=count)
            throw stale();
        bump(company,project,id,version);
    }
}
