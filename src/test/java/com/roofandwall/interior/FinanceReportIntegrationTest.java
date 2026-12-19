package com.roofandwall.interior;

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

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
class FinanceReportIntegrationTest {
    private static final String SITE="/customers/201/profit";
    private static final String BUDGET=SITE+"/budget";
    private static final YearMonth MONTH=YearMonth.of(2026,7);
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired FinanceReportService reports;

    @BeforeEach
    void setup() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'admin','관리자','ADMIN','x',true)
                """);
        db.update("""
                INSERT INTO interior_cms.customers(id,company_id,name,phone,archived)
                VALUES(101,1,'고객명','01000000000',false),(102,1,'보관 고객','01000000001',true)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status)
                VALUES(201,1,101,'상암 주택','서울','CONTRACTED'),(202,1,101,'미계약 현장','서울','ESTIMATING'),
                      (203,1,102,'보관 주택','서울','CONTRACTED')
                """);
        db.update("""
                INSERT INTO interior_cms.estimates(id,company_id,project_id,created_at,updated_at,revision,status,
                        confirmed_at,discount,tax_rate,supply_amount,tax_amount,total_amount)
                VALUES(301,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'ACCEPTED',CURRENT_TIMESTAMP,0,0,1100,0,1100)
                """);
        db.update("""
                INSERT INTO interior_cms.estimate_items(company_id,created_at,updated_at,estimate_id,category,name,unit,quantity,unit_price,amount)
                VALUES (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,301,'도배','벽지','롤',1,900,900),
                       (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,301,'도배','풀','포',1,200,200)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_contracts(id,company_id,project_id,estimate_id,created_at,updated_at,
                    consented_at,consent_method,scope_snapshot,total_amount,start_date,end_date,customer_name,customer_phone,
                    site_name,site_address,issuer,quoted_amount,created_by)
                VALUES(401,1,201,301,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'대면','도배',1000,
                    CURRENT_DATE,CURRENT_DATE,'고객명','01000000000','상암 주택','서울','시공사',1100,1)
                """,OffsetDateTime.parse("2026-06-30T15:00:00Z"));
        db.update("""
                INSERT INTO interior_cms.contract_changes(company_id,created_at,updated_at,contract_id,estimate_id,
                         delta_amount,reason,consented_at,consent_method,created_by)
                VALUES(1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,301,200,'추가',?,'전화',1)
                """,OffsetDateTime.parse("2026-07-31T15:00:00Z"));
        db.update("""
                INSERT INTO interior_cms.payment_plans(id,company_id,created_at,updated_at,contract_id,name,due_date,amount)
                VALUES(501,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,'계약금',CURRENT_DATE,1200)
                """);
        db.update("""
                INSERT INTO interior_cms.payment_transactions(id,company_id,created_at,updated_at,contract_id,plan_id,
                       original_transaction_id,type,transaction_date,amount,method,request_key,created_by)
                VALUES(601,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,501,NULL,'RECEIPT',DATE '2026-07-13',600,'현금','a',1),
                      (602,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,501,601,'REFUND',DATE '2026-07-15',50,'현금','b',1)
                """);
        db.update("""
                INSERT INTO interior_cms.project_costs(id,company_id,created_at,updated_at,project_id,incurred_date,category,
                    supply_amount,payment_status,process_name,created_by,paid_amount)
                VALUES(701,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,DATE '2026-07-20','MATERIAL',900,'PARTIAL','도배',1,200),
                      (702,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,202,DATE '2026-07-20','LABOR',60,'UNPAID','철거',1,0),
                      (703,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,203,DATE '2026-07-20','LABOR',70,'UNPAID','철거',1,0),
                      (704,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,DATE '2026-07-20','OLD',100,'UNPAID','목공',NULL,0)
                """);
        db.update("""
                INSERT INTO interior_cms.cost_payments(company_id,cost_id,paid_date,amount,created_by,request_key,cancelled_at)
                VALUES(1,701,DATE '2026-07-22',200,1,'p',NULL),(1,701,DATE '2026-07-22',100,1,'q',CURRENT_TIMESTAMP)
                """);
    }

    private String page(String url) throws Exception {
        return mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private MockHttpServletRequestBuilder budget(long version, String process, String target) {
        return post(BUDGET).with(csrf()).with(TestStaff.signedIn()).param("version",Long.toString(version))
                .param("estimateId","301").param("processes[0]",process).param("amounts[0]","800").param("targetRate",target);
    }

    @Test
    void analyticsIsAdminOnlyAndBriefingRespectsCurrentProfitPermissions() throws Exception {
        mvc.perform(budget(-1,"도배","30")).andExpect(redirectedUrl(SITE));
        var today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        db.update("UPDATE interior_cms.payment_plans SET due_date=? WHERE id=501",today.minusDays(30));
        assertThat(page("/briefing?filter=risk")).contains("원가 초과","목표 이익률 미달","예산 대비 100원 초과",
                "장기 미수금","해당 회차 650원","/customers/201/profit","/finance/analytics")
                .doesNotContain("보관 주택");
        assertThat(page("/finance/analytics?month=2026-07")).contains("경영 분석","영업 전환","/customers/201/profit");
        mvc.perform(get("/finance/analytics?month=2026-13").with(TestStaff.signedIn())).andExpect(status().isBadRequest());
        db.update("UPDATE interior_cms.staff_accounts SET role='OFFICE' WHERE id=1");
        db.update("INSERT INTO interior_cms.finance_members(company_id,staff_id,enabled,updated_by) VALUES (1,1,true,1)");
        mvc.perform(get("/finance/analytics").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        assertThat(page("/finance")).doesNotContain("/finance/analytics");
        assertThat(page("/briefing")).contains("원가 초과").doesNotContain("/finance/analytics");
        db.update("UPDATE interior_cms.finance_members SET enabled=FALSE");
        db.update("UPDATE interior_cms.payment_plans SET due_date=? WHERE id=501",today.minusDays(29));
        assertThat(page("/briefing")).contains("입금 지연","29일 지연")
                .doesNotContain("목표 이익률","원가 초과","장기 미수금 <","/profit","/finance/analytics");
        assertThat(page("/home")).doesNotContain("목표 이익률","원가 초과","/finance/analytics");
    }

    @Test
    void monthUsesKoreanConsentDatesAndActualTransfersWhileProfitUsesContractedSitesOnly() throws Exception {
        var summary=reports.summary(1,MONTH);
        assertThat(summary.contracted()).isEqualTo(java.math.BigInteger.valueOf(1000));
        assertThat(summary.receipts()).isEqualTo(java.math.BigInteger.valueOf(550));
        assertThat(summary.payments()).isEqualTo(java.math.BigInteger.valueOf(200));
        assertThat(summary.incurred()).isEqualTo(java.math.BigInteger.valueOf(960));
        assertThat(summary.receivable()).isEqualTo(java.math.BigInteger.valueOf(650));
        assertThat(summary.payable()).isEqualTo(java.math.BigInteger.valueOf(760));
        assertThat(summary.profit()).isEqualTo(java.math.BigInteger.valueOf(300));
        assertThat(summary.margin()).isEqualTo("25.00%");
        assertThat(summary.excluded()).isEqualTo(1);
        assertThat(reports.summary(1,MONTH.plusMonths(1)).contracted()).isEqualTo(java.math.BigInteger.valueOf(200));
        assertThat(page("/finance?month=2026-07")).contains("상암 주택","미계약 현장","25.00%","지급 관리").doesNotContain("보관 주택");
        assertThat(page("/home")).contains("계약 순증액");
        assertThat(page("/customers/202/profit")).contains("미계약 현장","철거");
    }

    @Test
    void splitPaymentsAndBudgetLinesDoNotMultiplyProjectCosts() {
        db.update("INSERT INTO interior_cms.project_budgets(id,company_id,project_id,estimate_id,target_rate,updated_by) VALUES(1,1,201,301,20,1)");
        db.update("INSERT INTO interior_cms.project_budget_items(company_id,budget_id,process_name,amount) VALUES(1,1,'도배',650),(1,1,'목공',150)");
        db.update("""
                INSERT INTO interior_cms.cost_payments(company_id,cost_id,paid_date,amount,created_by,request_key)
                VALUES(1,701,DATE '2026-07-31',75,1,'july'),(1,701,DATE '2026-08-01',125,1,'august')
                """);
        db.update("UPDATE interior_cms.project_costs SET paid_amount=400 WHERE id=701");

        var july=reports.summary(1,MONTH);
        var site=july.sites().stream().filter(s -> s.id()==201).findFirst().orElseThrow();
        assertThat(site.budget()).isEqualTo(java.math.BigInteger.valueOf(800));
        assertThat(site.actual()).isEqualTo(java.math.BigInteger.valueOf(900));
        assertThat(site.paid()).isEqualTo(java.math.BigInteger.valueOf(400));
        assertThat(july.incurred()).isEqualTo(java.math.BigInteger.valueOf(960));
        assertThat(july.payments()).isEqualTo(java.math.BigInteger.valueOf(275));
        assertThat(reports.summary(1,MONTH.plusMonths(1)).payments()).isEqualTo(java.math.BigInteger.valueOf(125));
    }

    @Test
    void groupsQuoteItemsAndRejectsStaleAndTamperedBudgetChanges() throws Exception {
        assertThat(page(BUDGET)).contains("1,100원","도배","목표 이익률","_csrf");
        mvc.perform(budget(-1,"철거","20")).andExpect(model().attributeHasErrors("budgetForm"));
        mvc.perform(budget(-1,"도배","100.01")).andExpect(model().attributeHasErrors("budgetForm"));
        mvc.perform(budget(-1,"도배","30")).andExpect(redirectedUrl(SITE));
        assertThat(page(SITE)).contains("목표 미달","-100원","800원","900원");
        assertThat(reports.summary(1,MONTH).below()).isEqualTo(1);
        mvc.perform(budget(-1,"도배","20")).andExpect(model().attributeHasErrors("budgetForm"));
        mvc.perform(budget(0,"도배","25")).andExpect(redirectedUrl(SITE));
        assertThat(reports.summary(1,MONTH).below()).isZero();
    }

    @Test
    void missingCostsDoNotCreateAHundredPercentMarginOrEraseReceivables() throws Exception {
        db.update("UPDATE interior_cms.project_costs SET created_by=NULL WHERE id=701");
        var report=reports.summary(1,MONTH);
        assertThat(report.revenue()).isEqualTo(java.math.BigInteger.valueOf(1200));
        assertThat(report.receivable()).isEqualTo(java.math.BigInteger.valueOf(650));
        assertThat(report.profitBase()).isZero();
        assertThat(report.withoutCost()).isEqualTo(1);
        assertThat(page(SITE)).contains("원가 미등록").doesNotContain("100.00%");
        assertThat(page("/finance")).contains("원가 미등록").doesNotContain("100.00%");

        db.update("""
                INSERT INTO interior_cms.estimates(id,company_id,project_id,created_at,updated_at,revision,status,
                        confirmed_at,discount,tax_rate,supply_amount,tax_amount,total_amount)
                VALUES(302,1,202,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'ACCEPTED',CURRENT_TIMESTAMP,0,0,120,0,120)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_contracts(id,company_id,project_id,estimate_id,created_at,updated_at,
                    consented_at,consent_method,scope_snapshot,total_amount,start_date,end_date,customer_name,customer_phone,
                    site_name,site_address,issuer,quoted_amount,created_by)
                VALUES(402,1,202,302,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'대면','철거',120,
                    CURRENT_DATE,CURRENT_DATE,'고객명','01000000000','현장','서울','시공사',120,1)
                """);
        var mixed=reports.summary(1,MONTH);
        assertThat(mixed.revenue()).isEqualTo(java.math.BigInteger.valueOf(1320));
        assertThat(mixed.profitBase()).isEqualTo(java.math.BigInteger.valueOf(120));
        assertThat(mixed.margin()).isEqualTo("50.00%");
    }

    @Test
    void excludesUnreliableContractsWithoutHidingValidCosts() throws Exception {
        db.update("UPDATE interior_cms.payment_plans SET amount=500 WHERE id=501");
        var summary=reports.summary(1,MONTH);
        assertThat(summary.review()).isEqualTo(1);
        assertThat(summary.contracted()).isZero();
        assertThat(summary.receivable()).isZero();
        assertThat(summary.receipts()).isZero();
        assertThat(summary.payable()).isEqualTo(java.math.BigInteger.valueOf(760));
        assertThat(page(SITE)).contains("계약과 수금 정보를 확인");
    }

    @Test
    void restrictsScopeAndPermissionAndRejectsInvalidMonth() throws Exception {
        for (String path : new String[]{"/customers/203/profit","/customers/202/profit/budget?estimateId=301"})
            mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(get("/finance?month=2026-13").with(TestStaff.signedIn())).andExpect(status().isBadRequest());
        mvc.perform(post(BUDGET).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        db.update("UPDATE interior_cms.staff_accounts SET role='OFFICE' WHERE id=1");
        for (String path : new String[]{"/finance",SITE,BUDGET})
            mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(budget(-1,"도배","20")).andExpect(status().isForbidden());
        assertThat(page("/home")).doesNotContain("계약 순증액");
    }
}
