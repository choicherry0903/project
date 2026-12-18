package com.roofandwall.interior;

import com.roofandwall.interior.finance.repair.RepairFinanceService;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
@Transactional
class RepairFinanceIntegrationTest {
    private static final String SITE="/customers/201";
    private static final String BASE=SITE+"/repairs/801/finance";
    private static final String FREE=SITE+"/repairs/802/finance";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired RepairFinanceService service;
    @Autowired FinanceReportService reports;

    @BeforeEach
    void setup() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'repair-admin','관리자','ADMIN','x',true)
                """);
        db.update("""
                INSERT INTO interior_cms.customers(id,company_id,name,phone,archived)
                VALUES(101,1,'고객','010',false),(102,1,'보관','011',true),(103,2,'타사','012',false)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status)
                VALUES(201,1,101,'자택','서울','COMPLETED'),(202,1,101,'가게','서울','IN_PROGRESS'),
                      (203,1,102,'보관 현장','경기','COMPLETED'),(204,2,103,'타사 현장','서울','IN_PROGRESS')
                """);
        db.update("""
                INSERT INTO interior_cms.estimates(id,company_id,project_id,created_at,updated_at,revision,status,confirmed_at,
                        discount,tax_rate,supply_amount,tax_amount,total_amount)
                VALUES(301,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'ACCEPTED',CURRENT_TIMESTAMP,0,0,1000,0,1000)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_contracts(id,company_id,project_id,estimate_id,created_at,updated_at,
                        consented_at,consent_method,scope_snapshot,total_amount,start_date,end_date,customer_name,customer_phone,
                        site_name,site_address,issuer,quoted_amount,created_by)
                VALUES(401,1,201,301,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'대면','목공',1000,
                        CURRENT_DATE,CURRENT_DATE,'고객','010','자택','서울','시공사',1000,1)
                """);
        db.update("""
                INSERT INTO interior_cms.project_costs(id,company_id,created_at,updated_at,project_id,incurred_date,category,
                     supply_amount,payment_status,process_name,created_by,title,payee)
                VALUES(701,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,CURRENT_DATE,'MATERIAL',200,'UNPAID','목공',1,'목재','자재업체'),
                      (702,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,CURRENT_DATE,'LABOR',100,'UNPAID','목공',1,'시공','작업자'),
                      (703,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,202,CURRENT_DATE,'EXPENSE',90,'UNPAID','운반',1,'운반비','업체')
                """);
        db.update("""
                INSERT INTO interior_cms.after_service_requests(id,company_id,project_id,created_at,updated_at,received_date,
                        symptom,urgency,status,charge_type,created_by,request_key)
                VALUES(801,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'2025-01-01','수납장','NORMAL','CLOSED','PAID',1,?),
                      (802,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'2025-01-01','벽지','NORMAL','ASSIGNED','FREE',1,?)
                """,key(),key());
    }
    private static String key() { return UUID.randomUUID().toString(); }
    private static MockHttpServletRequestBuilder send(String path,int version) {
        return post(path).with(TestStaff.signedIn()).with(csrf()).param("version",String.valueOf(version));
    }
    private static MockHttpServletRequestBuilder receive(int version,String amount) {
        return send(BASE+"/receipts",version).param("amount",amount).param("requestKey",key())
                .param("receivedDate","2025-02-11").param("method","현금");
    }
    private static MockHttpServletRequestBuilder link(String path,int version,int id,int revision,boolean attach) {
        return send(path+"/costs",version).param("costId",String.valueOf(id)).param("costVersion",String.valueOf(revision))
                .param("attach",String.valueOf(attach));
    }
    private RepairFinanceService.Statement read() { return service.statement(1,201,801); }

    @Test
    void chargesCollectsAndReversesOutsideTheOriginalContract() throws Exception {
        db.update("""
                INSERT INTO interior_cms.project_costs(company_id,created_at,updated_at,project_id,incurred_date,category,
                     supply_amount,payment_status,process_name,created_by,title,payee)
                VALUES(1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,CURRENT_DATE,'LABOR',50,'UNPAID','목공',1,'본공사','작업자')
                """);
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("유상 청구")));
        mvc.perform(send(BASE+"/charge",0).param("amount","300")).andExpect(flash().attributeExists("success"));
        mvc.perform(receive(1,"150")).andExpect(flash().attributeExists("success"));
        mvc.perform(receive(1,"30")).andExpect(flash().attributeExists("problem"));
        mvc.perform(receive(2,"151")).andExpect(flash().attributeExists("problem"));
        mvc.perform(send(BASE+"/charge",2).param("amount","100").param("reason","수정")).andExpect(flash().attributeExists("problem"));
        mvc.perform(receive(2,"50")).andExpect(flash().attributeExists("success"));
        mvc.perform(link(BASE,3,701,0,true)).andExpect(flash().attributeExists("success"));
        mvc.perform(link(FREE,0,702,0,true)).andExpect(flash().attributeExists("success"));
        var summary=reports.summary(1,YearMonth.of(2025,2));
        assertThat(summary.revenue()).isEqualTo(java.math.BigInteger.valueOf(1000));
        assertThat(summary.receipts()).isZero();
        assertThat(summary.receivable()).isEqualTo(java.math.BigInteger.valueOf(1000));
        assertThat(summary.repairs().monthReceipts()).isEqualTo(java.math.BigInteger.valueOf(200));
        assertThat(summary.repairs().due()).isEqualTo(java.math.BigInteger.valueOf(100));
        assertThat(summary.repairs().paidCost()).isEqualTo(java.math.BigInteger.valueOf(200));
        assertThat(summary.repairs().freeCost()).isEqualTo(java.math.BigInteger.valueOf(100));
        assertThat(summary.profit()).isEqualTo(java.math.BigInteger.valueOf(950));
        assertThat(summary.profitBase()).isEqualTo(java.math.BigInteger.valueOf(1300));
        assertThat(reports.profit(1,201).site().actual()).isEqualTo(java.math.BigInteger.valueOf(350));
        for (String url:new String[]{BASE,FREE,SITE+"/costs",SITE+"/profit","/finance?month=2025-02"})
            mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isOk()).andExpect(content().string(containsString("A/S")));
        String original=String.valueOf(read().entries().getFirst().id());
        mvc.perform(send(BASE+"/receipts",4).param("originalId",original).param("requestKey",key()).param("reason","오입력"))
                .andExpect(flash().attributeExists("success"));
        mvc.perform(send(BASE+"/receipts",5).param("originalId",original).param("requestKey",key()).param("reason","재시도"))
                .andExpect(flash().attributeExists("problem"));
        assertThat(read().due()).isEqualTo(150);
        assertThat(reports.summary(1,YearMonth.of(2025,2)).repairs().monthReceipts()).isEqualTo(java.math.BigInteger.valueOf(150));
    }

    @Test
    void repairCostsAloneDoNotQualifyAContractForProfit() throws Exception {
        db.update("UPDATE interior_cms.construction_contracts SET total_amount=10000000,quoted_amount=10000000 WHERE id=401");
        db.update("UPDATE interior_cms.project_costs SET supply_amount=100000 WHERE id=701");
        db.update("UPDATE interior_cms.project_costs SET voided_at=CURRENT_TIMESTAMP WHERE id=702");
        mvc.perform(link(FREE,0,701,0,true)).andExpect(flash().attributeExists("success"));
        var site=reports.profit(1,201).site();
        assertThat(site.contracted()).isTrue();
        assertThat(site.costed()).isFalse();
        assertThat(site.constructionCost()).isZero();
        assertThat(site.actual()).isEqualTo(java.math.BigInteger.valueOf(100000));
        assertThat(site.payable()).isEqualTo(site.actual());
        assertThat(site.repairs().freeCost()).isEqualTo(site.actual());
        assertThat(site.repairs().effect()).isEqualTo(site.actual().negate());
        assertThat(site.profit()).isZero();
        assertThat(site.beforeRepairs()).isZero();
        var summary=reports.summary(1,YearMonth.of(2025,2));
        assertThat(summary.withoutCost()).isEqualTo(1);
        assertThat(summary.profitBase()).isZero();
        assertThat(summary.profit()).isZero();
        assertThat(summary.receivable()).isEqualTo(java.math.BigInteger.valueOf(10000000));
        assertThat(summary.repairs().cost()).isEqualTo(site.actual());
        for (String url:new String[]{SITE+"/profit","/finance?month=2025-02"}) {
            var body=mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(body).contains("공사 원가 미등록","100,000원","무상 원가 100,000원")
                    .doesNotContain("99.00%","9,900,000원","A/S 제외 이익");
            if (url.endsWith("/profit"))
                assertThat(body).contains("실제 원가</span><strong>100,000원","현재 등록된 원가는 모두 A/S 비용입니다.");
        }
        mvc.perform(link(FREE,1,701,1,false)).andExpect(flash().attributeExists("success"));
        assertThat(reports.profit(1,201).site().margin()).isEqualTo("99.00%");
    }

    @Test
    void freeRepairsLinkOnlyOnceAndDetachWithoutDeletingTheCost() throws Exception {
        mvc.perform(send(FREE+"/charge",0).param("amount","100")).andExpect(flash().attributeExists("problem"));
        mvc.perform(link(FREE,0,703,0,true)).andExpect(flash().attributeExists("problem"));
        mvc.perform(link(FREE,0,701,0,true)).andExpect(flash().attributeExists("success"));
        mvc.perform(link(BASE,0,701,1,true)).andExpect(flash().attributeExists("problem"));
        assertThat(service.statement(1,201,802).difference()).isEqualTo(java.math.BigInteger.valueOf(-200));
        mvc.perform(link(FREE,1,701,1,false)).andExpect(flash().attributeExists("success"));
        assertThat(service.statement(1,201,802).cost()).isZero();
        assertThat(reports.profit(1,201).site().profit()).isEqualTo(java.math.BigInteger.valueOf(700));
    }

    @Test
    void directlyAddsAnExpenseAndGuardsFinancialAccess() throws Exception {
        String path=SITE+"/costs/new";
        mvc.perform(get(path+"?repairId=801").with(TestStaff.signedIn())).andExpect(content().string(containsString("A/S #801")));
        String request=key();
        for (int i=0;i<2;i++) mvc.perform(post(path).with(TestStaff.signedIn()).with(csrf())
                .param("kind","EXPENSE").param("title","운임").param("amount","100").param("incurredDate","2025-02-01")
                .param("payee","운송").param("processName","A/S").param("requestKey",request)
                .param("repairId","801").param("repairVersion","0")).andExpect(redirectedUrl(BASE));
        assertThat(read().linked()).hasSize(1);
        assertThat(reports.profit(1,201).site().profit()).isEqualTo(java.math.BigInteger.valueOf(600));
        for (int project:new int[]{202,203,204})
            mvc.perform(get("/customers/"+project+"/repairs/801/finance").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(post(BASE+"/charge").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        db.update("UPDATE interior_cms.staff_accounts SET role='OFFICE' WHERE id=1");
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(send(BASE+"/charge",1).param("amount","100")).andExpect(status().isForbidden());
    }
}
