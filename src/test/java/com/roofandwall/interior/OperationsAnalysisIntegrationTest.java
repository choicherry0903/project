package com.roofandwall.interior;

import com.roofandwall.interior.finance.analytics.OperationsAnalysis;
import com.roofandwall.interior.finance.report.FinanceReportService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
class OperationsAnalysisIntegrationTest {
    private static final YearMonth JULY=YearMonth.of(2026,7);
    @Autowired JdbcTemplate db;
    @Autowired OperationsAnalysis operations;
    @Autowired FinanceReportService reports;
    @Autowired MockMvc mvc;

    @BeforeEach
    void setup() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'admin','현장 직원','ADMIN','x',TRUE),(2,1,'sales','영업 직원','STAFF','x',TRUE),
                      (3,2,'other','다른 업체','ADMIN','x',TRUE)
                """);
        db.update("""
                INSERT INTO interior_cms.customers(id,company_id,name,phone,manager_id,archived)
                VALUES(101,1,'김하늘','01000000001',2,FALSE),(102,1,'보관 고객','01000000002',1,TRUE),
                      (103,2,'외부 고객','01000000003',3,FALSE),(104,1,'이바다','01000000004',NULL,FALSE)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status,on_hold,created_at)
                VALUES(201,1,101,'상암 주택','서울','CONTRACTED',FALSE,?),(202,1,101,'성산 주택','서울','ESTIMATING',TRUE,?),
                      (203,1,104,'취소 현장','서울','CANCELLED',FALSE,?),(204,1,102,'보관 현장','서울','COMPLETED',FALSE,?),
                      (205,2,103,'외부 현장','서울','COMPLETED',FALSE,?),(206,1,104,'바다 주택','부산','COMPLETED',FALSE,?),
                      (207,1,104,'이전 상담','부산','ESTIMATING',FALSE,?)
                """,time("2026-07-31T15:00:00Z"),time("2026-07-31T14:59:59Z"),time("2026-06-30T14:59:59Z"),
                time("2026-07-04T00:00:00Z"),time("2026-07-04T00:00:00Z"),time("2026-07-04T00:00:00Z"),
                time("2026-07-04T00:00:00Z"));
        db.update("INSERT INTO interior_cms.project_assignments(company_id,project_id,manager_id) VALUES(1,201,1),(1,202,1)");
        db.update("""
                INSERT INTO interior_cms.quick_inquiries(id,company_id,customer_id,project_id,author_id,request_key,created_at)
                VALUES(501,1,101,201,1,'one',?),(502,1,101,NULL,1,'two',?),(503,1,101,NULL,1,'three',?),
                      (504,1,104,207,1,'four',?),(505,1,102,NULL,1,'five',?),(506,2,103,NULL,3,'six',?)
                """,time("2026-06-30T15:00:00Z"),time("2026-07-31T14:59:59Z"),time("2026-07-31T15:00:00Z"),
                time("2026-06-30T14:59:59Z"),time("2026-07-15T00:00:00Z"),time("2026-07-15T00:00:00Z"));
        db.update("""
                INSERT INTO interior_cms.estimates(id,company_id,project_id,created_at,updated_at,revision,status,
                    confirmed_at,discount,tax_rate,supply_amount,tax_amount,total_amount)
                VALUES(301,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'ACCEPTED',CURRENT_TIMESTAMP,0,0,900,0,900),
                      (302,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,2,'SENT',CURRENT_TIMESTAMP,0,0,950,0,950),
                      (303,1,202,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'CONFIRMED',CURRENT_TIMESTAMP,0,0,600,0,600),
                      (304,1,206,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'DRAFT',NULL,0,0,600,0,600)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_contracts(id,company_id,project_id,estimate_id,created_at,updated_at,
                    consented_at,consent_method,scope_snapshot,total_amount,start_date,end_date,customer_name,customer_phone,
                    site_name,site_address,issuer,quoted_amount,created_by)
                VALUES(401,1,201,301,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'대면','도배',900,
                    CURRENT_DATE,CURRENT_DATE,'김하늘','01000000001','상암 주택','서울','시공사',900,1)
                """,time("2026-08-03T00:00:00Z"));
    }

    private static OffsetDateTime time(String value) { return OffsetDateTime.parse(value); }
    private OperationsAnalysis.Report report(YearMonth period) {
        return operations.read(1,period,reports.summary(1,period));
    }
    private String page() throws Exception {
        return mvc.perform(get("/finance/analytics").param("month",JULY.toString()).with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void rejectsSummaryFromAnotherCompanyOrPeriod() {
        var summary=reports.summary(1,JULY);
        assertThatIllegalArgumentException().isThrownBy(() -> operations.read(2,JULY,summary));
        assertThatIllegalArgumentException().isThrownBy(() -> operations.read(1,JULY.plusMonths(1),summary));
    }

    @Test
    void countsEachLeadOnceAcrossKoreanMonthBoundariesAndCreditsCurrentOwners() throws Exception {
        var data=report(JULY);
        var f=data.funnel();
        assertThat(f.contacts()).isEqualTo(4);
        assertThat(f.quick()).isEqualTo(2);
        assertThat(f.pending()).isEqualTo(1);
        assertThat(f.quoted()).isEqualTo(2);
        assertThat(f.contracts()).isOne();
        assertThat(f.overall()).isEqualTo("25.0%");
        assertThat(f.toQuote()).isEqualTo("50.0%");
        assertThat(f.toContract()).isEqualTo("50.0%");
        assertThat(f.revenue()).isEqualTo(BigInteger.valueOf(900));
        var sales=data.employees().stream().filter(e -> e.id()==2).findFirst().orElseThrow();
        assertThat(sales.funnel().contacts()).isEqualTo(3);
        assertThat(sales.funnel().contracts()).isOne();
        assertThat(sales.sites()).isEmpty();
        var manager=data.employees().stream().filter(e -> e.id()==1).findFirst().orElseThrow();
        assertThat(manager.sites()).extracting(OperationsAnalysis.Site::id).containsExactly(201L);
        assertThat(manager.leads()).isEmpty();
        assertThat(report(JULY.plusMonths(1)).funnel().contacts()).isEqualTo(1);
        assertThat(page()).contains("상담에서 계약까지","직원별 실적","/inquiries/502","/customers/201/contract",
                "/customers/202/estimates","영업 직원","미지정").doesNotContain("보관 현장","외부 현장","외부 고객");

        db.update("UPDATE interior_cms.construction_contracts SET quoted_amount=NULL WHERE id=401");
        db.update("UPDATE interior_cms.customers SET manager_id=1 WHERE id=101");
        var changed=report(JULY);
        assertThat(changed.funnel().contracts()).isZero();
        assertThat(changed.funnel().review()).isOne();
        assertThat(changed.employees().stream().filter(e -> e.id()==1).findFirst().orElseThrow()
                .funnel().contacts()).isEqualTo(3);
    }

    @Test
    void measuresDistinctCompletedSitesSeparatelyFromRepairsReceivedThatMonth() throws Exception {
        db.update("""
                INSERT INTO interior_cms.completion_inspections(company_id,project_id,requester_id,created_at,updated_at,
                    approver_id,approved_at,status,completed_at,scope_checked,finish_checked,cleanup_checked,utilities_checked)
                SELECT company_id,id,CASE WHEN company_id=1 THEN 1 ELSE 3 END,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,
                    CASE WHEN company_id=1 THEN 1 ELSE 3 END,?,'COMPLETED',?,TRUE,TRUE,TRUE,TRUE
                FROM interior_cms.construction_projects WHERE id IN (201,202,204,205)
                """,time("2026-06-30T14:00:00Z"),time("2026-06-30T15:00:00Z"));
        db.update("""
                INSERT INTO interior_cms.after_service_requests(id,company_id,project_id,created_at,updated_at,received_date,
                    symptom,urgency,status,created_by,request_key,category,closed_at)
                VALUES(701,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,DATE '2026-07-02','들뜸','NORMAL','CLOSED',1,'a','도배',?),
                      (702,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,DATE '2026-07-04','들뜸','NORMAL','CLOSED',1,'b','도배',?),
                      (703,1,206,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,DATE '2026-07-15','찍힘','NORMAL','RECEIVED',1,'c','도장',NULL),
                      (704,1,202,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,DATE '2026-06-30','마감','NORMAL','RECEIVED',1,'d','마감',NULL),
                      (705,1,204,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,DATE '2026-07-15','마감','NORMAL','RECEIVED',1,'e','마감',NULL),
                      (706,1,202,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,DATE '2026-07-10','과거','NORMAL','RECEIVED',NULL,NULL,NULL,NULL),
                      (707,1,206,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,DATE '2026-07-31','찍힘','NORMAL','CLOSED',1,'f','도장',?),
                      (708,2,205,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,DATE '2026-07-15','마감','NORMAL','RECEIVED',3,'g','마감',NULL)
                """,time("2026-07-03T15:00:00Z"),time("2026-07-04T07:00:00Z"),time("2026-08-02T15:00:00Z"));
        db.update("UPDATE interior_cms.after_service_requests SET previous_request_id=701 WHERE id=702");
        var q=report(JULY).quality();
        assertThat(q.completions()).hasSize(2);
        assertThat(q.affected()).isOne();
        assertThat(q.defectRate()).isEqualTo("50.0%");
        assertThat(q.repairs()).hasSize(4);
        assertThat(q.repeatRate()).isEqualTo("25.0%");
        assertThat(q.open()).isOne();
        assertThat(q.timed()).isEqualTo(3);
        assertThat(q.averageDays()).isEqualTo("1.7일");
        assertThat(q.categories()).contains(new OperationsAnalysis.Category("도배",2,1,0));
        assertThat(page()).contains("하자 발생률","1.7일","/customers/201/repairs/702","/customers/202/completion");
        db.update("UPDATE interior_cms.after_service_requests SET received_date=DATE '2026-08-01' WHERE id=704");
        assertThat(report(JULY).quality().defectRate()).isEqualTo("100.0%");
        var empty=report(JULY.minusYears(1));
        assertThat(empty.funnel().overall()).isEqualTo("—");
        assertThat(empty.quality().defectRate()).isEqualTo("—");
        assertThat(empty.quality().averageDays()).isEqualTo("—");
    }
}
