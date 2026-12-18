package com.roofandwall.interior.draft;

import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.estimate.EstimateBook;
import com.roofandwall.interior.history.HistoryEntry;
import com.roofandwall.interior.history.ProjectHistoryService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
public class DraftComposer {
    static final String PAYMENT_HEADING = "회차별 예정일과 잔액";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(SEOUL);
    private static final String GREETING = "안녕하세요. 지붕과벽입니다.\n";
    private final JdbcClient jdbc;
    private final Clock clock;
    private final ProjectHistoryService history;
    private final EstimateBook estimates;
    private final BillingLedger ledger;

    public DraftComposer(JdbcClient jdbc,Clock clock,ProjectHistoryService history,EstimateBook estimates,BillingLedger ledger) {
        this.jdbc=jdbc;
        this.clock=clock.withZone(SEOUL);
        this.history=history;
        this.estimates=estimates;
        this.ledger=ledger;
    }

    public record Option(long id,String label) {}
    public record Document(String text,String evidence,String path,String review,Long recordId,List<Option> options) {
        public boolean available() { return !text.isBlank(); }
    }

    private static Document missing(String path,String message) {
        return new Document("",message,path,"",null,List.of());
    }

    private static String clean(String text,int limit) {
        if (text==null) return "";
        var value=text.strip().replaceAll("\\s+"," ");
        return value.codePointCount(0,value.length())<=limit ? value : value.substring(0,value.offsetByCodePoints(0,limit))+"…";
    }

    private static long select(List<Option> options,Long recordId) {
        if (recordId==null) return options.getFirst().id();
        if (options.stream().noneMatch(row -> row.id()==recordId)) throw notFound();
        return recordId;
    }

    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }

    public Document compose(long company,CustomerItem project,DraftKind kind,Long recordId) {
        long id=project.getId();
        String path="/customers/"+id;
        var doc=switch (kind) {
            case CONSULTATION -> consultation(company,project);
            case ESTIMATE, CONTRACT -> estimate(company,project,path,recordId,kind==DraftKind.CONTRACT);
            case RECEIVABLE -> receivable(company,id,path+"/payments");
            case WORK_LOG -> log(company,id,path+"/logs",recordId);
            case COMPLETION -> completion(company,id,path+"/completion");
            case REPAIR -> repair(company,id,path+"/repairs",recordId);
        };
        if (recordId!=null && !recordId.equals(doc.recordId())) throw notFound();
        return doc;
    }

    private Document consultation(long company,CustomerItem project) {
        String path="/customers/detail?projectId="+project.getId()+"#history-title";
        var entries=history.timeline(company,project.getId()).stream().filter(HistoryEntry::isConsultation)
                .sorted(Comparator.comparing(HistoryEntry::occurredAt).reversed()).limit(3).toList();
        if (entries.isEmpty()) return missing(path,"선택한 현장의 상담이 없습니다. 현장 상담을 먼저 기록하세요.");
        var lines=new ArrayList<String>();
        lines.add("현재 단계 · "+project.statusLabel());
        for (var entry : entries) {
            lines.add("\n"+entry.whenLabel()+" · "+clean(entry.channel(),40));
            for (var item : entry.items().stream().limit(4).toList()) {
                String category="기타".equals(item.getCategory()) ? item.getCustomCategory() : item.getCategory();
                lines.add("• "+clean(category,45)+" · "+clean(item.getContent(),200));
            }
            if (entry.items().size()>4) lines.add("그 외 "+(entry.items().size()-4)+"개 항목은 상담 원문 참조");
        }
        return new Document(String.join("\n",lines),"최근 현장 상담 "+entries.size()+"건 · 정정 후 내용",path,
                "현장 미지정 공통 상담은 제외했습니다. 고객의 요청과 합의한 내용을 구분하세요.",null,List.of());
    }

    private Document estimate(long company,CustomerItem project,String path,Long requested,boolean contract) {
        long projectId=project.getId();
        var headers=estimates.list(company,projectId);
        if (requested!=null && headers.stream().noneMatch(h -> h.id()==requested)) throw notFound();
        if (contract && ledger.exists(company,projectId))
            return new Document("","이미 계약이 있습니다. 계약 변경 여부를 계약 관리에서 확인하세요.",
                    path+"/contract","",requested,List.of());
        var today=LocalDate.now(clock);
        var options=headers.stream()
                .filter(h -> h.contractEligible() && (h.until()==null || !h.until().isBefore(today)))
                .map(h -> new Option(h.id(),h.revision()+"차 · "+h.state()+" · "+h.amount()+"원")).toList();
        // 편집 중 만료되거나 수정 요청을 받은 차수는 다른 견적으로 대체하지 않는다.
        // 같은 현장의 기존 차수라면 편집 원문을 유지하고 전송만 중지한다.
        if (requested!=null && options.stream().noneMatch(o -> o.id()==requested))
            return new Document("","선택한 견적의 상태나 유효일을 확인한 후 초안을 새로 불러오세요.",
                    path+"/estimates/"+requested,"",requested,options);
        if (options.isEmpty()) return missing(path+"/estimates","유효 기간이 남은 확정 견적을 확인하세요. 작성 중·수정 요청·거절 건은 제외합니다.");
        long id=select(options,requested);
        var doc=estimates.document(company,project,id);
        var h=doc.header();
        String record=path+"/estimates/"+id;
        if (!doc.hasSnapshot() || doc.issue()!=null)
            return new Document("","견적 확정 당시 자료 또는 품목별 금액을 먼저 확인하세요.",record,"",id,options);
        String amount=h.amount()+"원";
        String scope=h.scope()==null || h.scope().isBlank() ? "견적서의 공정별 품목" : clean(h.scope(),540);
        var lines=new ArrayList<String>();
        lines.add(GREETING+(contract ? "계약 전에 아래 내용을 함께 확인 부탁드립니다." : "공사 견적 내용을 안내드립니다."));
        lines.add("\n"+h.revision()+"차 견적 총액 "+amount+" (부가세 "+BillingLedger.money(h.tax())+"원 포함)");
        lines.add("공사 범위 · "+scope);
        if (h.excluded()!=null && !h.excluded().isBlank()) lines.add("제외 항목 · "+clean(h.excluded(),460));
        if (h.until()!=null) lines.add("견적 유효일 · "+h.until());
        lines.add(contract ? "\n공사 범위와 금액에 변경할 점이 있는지 알려 주세요. 희망 착공일과 완료일, 대금 지급 일정도 함께 조율하겠습니다."
                : "\n공사 범위나 금액에 대해 궁금하신 점이 있으면 말씀해 주세요. 감사합니다.");
        return new Document(String.join("\n",lines),h.revision()+"차 견적 · "+h.confirmed()+" 확정 · "+h.state(),record,
                contract ? "견적 총액과 실제 합의할 계약 금액은 다를 수 있습니다. 공사 기간과 특약을 별도로 확인하세요."
                        : "차수와 금액을 대조하고, 전달할 견적서를 직접 첨부하세요. 발송 이력은 별도로 기록합니다.",id,options);
    }

    private Document receivable(long company,long project,String path) {
        var account=ledger.find(company,project).orElse(null);
        if (account==null) return missing(path,"계약이 없습니다. 계약과 수금 계획을 먼저 확인하세요.");
        if (!account.managed() || !account.reliable()) return missing(path,"계약과 수금 내역의 일치 여부를 먼저 확인하세요.");
        if (account.remaining()<=0) return missing(path,"현재 공사 계약의 미수금이 없습니다.");
        if (account.plans().isEmpty()) return missing(path,"수금 계획을 먼저 등록하세요. 납부 기한과 금액이 확인된 회차만 안내합니다.");
        var today=LocalDate.now(clock);
        var open=account.plans().stream().filter(p -> p.remaining()>0).toList();
        long late=open.stream().filter(p -> p.dueDate().isBefore(today)).mapToLong(BillingLedger.Plan::remaining).sum();
        var lines=new ArrayList<String>();
        lines.add(GREETING+today+" 기준 공사대금 잔액을 안내드립니다.");
        lines.add("남은 금액은 총 "+BillingLedger.money(account.remaining())+"원입니다.");
        if (late>0) lines.add("이 중 예정일이 지난 잔액은 "+BillingLedger.money(late)+"원입니다.");
        lines.add("\n"+PAYMENT_HEADING);
        for (var p : open.stream().limit(6).toList()) {
            lines.add("• "+clean(p.name(),80)+" · "+p.dueDate()+" · "+BillingLedger.money(p.remaining())+"원");
        }
        if (open.size()>6) lines.add("그 외 "+(open.size()-6)+"회차 포함");
        lines.add("\n이미 입금하셨다면 확인을 위해 입금일을 알려 주세요. 감사합니다.");
        return new Document(String.join("\n",lines),"공사 수금 계획 · 잔액이 있는 "+open.size()+"개 회차",path,
                "A/S 정산은 제외했습니다. 최근 입금·취소·환불이 모두 반영됐는지 확인하세요.",null,List.of());
    }

    private Document log(long company,long project,String path,Long requested) {
        var options=jdbc.sql("""
                SELECT l.id,l.work_date,s.type FROM interior_cms.work_logs l
                JOIN interior_cms.work_schedules s ON s.company_id=l.company_id AND s.id=l.schedule_id
                WHERE s.company_id=:company AND s.project_id=:project ORDER BY l.work_date DESC,l.id DESC
                """).param("company",company).param("project",project)
                .query((r,n) -> new Option(r.getLong(1),r.getString(2)+" · "+r.getString(3)+" #"+r.getLong(1))).list();
        if (options.isEmpty()) return missing(path,"작업일지가 없습니다. 현장 작업일지를 먼저 작성하세요.");
        long id=select(options,requested);
        return jdbc.sql("""
                SELECT l.work_date,s.type,l.headcount,l.content,l.issue,l.resolved,l.resolution,l.next_plan
                FROM interior_cms.work_logs l JOIN interior_cms.work_schedules s ON s.company_id=l.company_id AND s.id=l.schedule_id
                WHERE s.company_id=:company AND s.project_id=:project AND l.id=:id
                """).param("company",company).param("project",project).param("id",id).query((r,n) -> {
            var lines=new ArrayList<String>();
            String heading=r.getString(1)+" · "+r.getString(2);
            lines.add(heading+(r.getObject(3)==null ? "" : " · "+r.getInt(3)+"명"));
            lines.add("작업 내용 · "+clean(r.getString(4),1300));
            if (r.getString(5)!=null && !r.getString(5).isBlank()) {
                boolean resolved=r.getBoolean(6);
                lines.add((resolved ? "해결한 문제 · " : "미해결 문제 · ")+clean(r.getString(5),640));
                if (resolved && r.getString(7)!=null) lines.add("조치 · "+clean(r.getString(7),600));
            }
            if (r.getString(8)!=null) lines.add("다음 계획 · "+clean(r.getString(8),480));
            return new Document(String.join("\n",lines),heading+" 작업일지 #"+id,path+"#log-"+id,
                    "문제 해결 여부와 다음 작업 계획을 확인하세요. 일지를 수정해도 이 초안은 자동으로 갱신되지 않습니다.",id,options);
        }).optional().orElseThrow(DraftComposer::notFound);
    }

    private Document completion(long company,long project,String path) {
        return jdbc.sql("""
                SELECT id,status,completed_at FROM interior_cms.completion_inspections
                WHERE company_id=:company AND project_id=:project ORDER BY id DESC LIMIT 1
                """).param("company",company).param("project",project).query((r,n) -> {
            String status=r.getString("status");
            var date=r.getObject("completed_at",OffsetDateTime.class);
            String text, evidence;
            if ("COMPLETED".equals(status) && date!=null) {
                text="공사 완료와 인수인계 확인을 마쳤습니다. 확인 일시는 "+WHEN.format(date)+"입니다.\n"
                        +"공사 내용과 관련해 궁금하신 점이 있으시면 연락 부탁드립니다. 감사합니다.";
                evidence="준공 완료";
            } else if ("APPROVED".equals(status)) {
                text="내부 준공 점검을 마쳤습니다. 현장에서 함께 마감 상태를 확인하고 인수인계를 진행하고자 합니다.\n"
                        +"확인 가능한 날짜와 시간을 알려 주시면 일정을 조율하겠습니다.";
                evidence="점검 승인 · 고객 확인 전";
            } else if ("REQUESTED".equals(status) || "REVISION".equals(status)) {
                text="현재 준공 전 점검 절차를 진행 중입니다. 점검을 마치면 인수인계 일정을 함께 조율하겠습니다.";
                evidence="REQUESTED".equals(status) ? "점검 승인 대기" : "보완 요청";
            } else return missing(path,"준공 점검 이력을 확인하세요. 고객 확인이 끝난 사실을 확인할 수 없습니다.");
            return new Document(GREETING+text,"준공 점검 #"+r.getLong("id")+" · "+evidence,path,
                    "준공 단계와 인수인계 여부를 확인하세요. 보증 기간은 공종별로 별도 확인합니다.",null,List.of());
        }).optional().orElseGet(() -> missing(path,"준공 점검 기록이 없습니다. 점검 상태를 먼저 확인하세요."));
    }

    private Document repair(long company,long project,String path,Long requested) {
        var options=jdbc.sql("""
                SELECT id,category,received_date FROM interior_cms.after_service_requests
                WHERE company_id=:company AND project_id=:project AND request_key IS NOT NULL AND created_by IS NOT NULL
                ORDER BY CASE WHEN status='CLOSED' THEN 1 ELSE 0 END,received_date DESC,id DESC
                """).param("company",company).param("project",project)
                .query((r,n) -> new Option(r.getLong(1),r.getString(3)+" · "+r.getString(2)+" #"+r.getLong(1))).list();
        if (options.isEmpty()) return missing(path,"이 현장에서 안내할 수 있는 하자·A/S 접수 내역이 없습니다.");
        long id=select(options,requested);
        return jdbc.sql("""
                SELECT received_date,category,status,charge_type,visit_at,resolution,confirmed_at,closed_at
                FROM interior_cms.after_service_requests WHERE company_id=:company AND project_id=:project AND id=:id
                """).param("company",company).param("project",project).param("id",id).query((r,n) -> {
            var status=r.getString("status");
            var visit=r.getObject("visit_at",OffsetDateTime.class);
            String subject=r.getString("received_date")+" 접수 · "+r.getString("category");
            String info=switch(status) {
                case "RECEIVED" -> "요청하신 내용을 접수했습니다.";
                case "ASSIGNED" -> "처리 담당자를 배정했습니다.";
                case "SCHEDULED" -> visit==null || visit.isBefore(OffsetDateTime.now(clock))
                        ? null : "방문 예정 일시는 "+WHEN.format(visit)+"입니다. 일정 조정이 필요하면 알려 주세요.";
                case "IN_PROGRESS" -> "접수하신 사항을 처리 중입니다.";
                case "RESOLVED" -> "조치를 마쳤습니다. 처리 결과를 확인해 주시면 감사하겠습니다.";
                case "CONFIRMED" -> r.getObject("confirmed_at")==null ? null : "처리 결과를 확인해 주셔서 감사합니다.";
                case "CLOSED" -> r.getObject("closed_at")==null ? null : "접수 건의 처리와 확인을 마쳐 종결했습니다.";
                default -> null;
            };
            if (info==null) return new Document("","방문 일정과 처리 단계를 갱신한 후 다시 확인하세요.",path+"/"+id,"",id,options);
            var lines=new ArrayList<String>();
            lines.add(GREETING+subject+" A/S 관련 안내입니다.");
            lines.add(info);
            if (Set.of("RESOLVED","CONFIRMED","CLOSED").contains(status) && r.getString("resolution")!=null)
                lines.add("처리 결과 · "+clean(r.getString("resolution"),700));
            lines.add(switch (Objects.toString(r.getString("charge_type"),"")) {
                case "FREE" -> "무상 처리 건입니다.";
                case "PAID" -> "유상 처리 건입니다. 비용은 별도로 확인 부탁드립니다.";
                default -> "유상·무상 여부는 검토 중입니다.";
            });
            return new Document(String.join("\n",lines),"A/S #"+id+" · "+subject,path+"/"+id,
                    "방문 일시와 처리 단계, 유상·무상 판정을 확인하세요. 청구·수금 금액은 포함하지 않았습니다.",id,options);
        }).optional().orElseThrow(DraftComposer::notFound);
    }
}
