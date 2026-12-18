package com.roofandwall.interior;

import com.roofandwall.interior.finance.CostLedger;
import com.roofandwall.interior.finance.report.FinanceReportService;
import com.roofandwall.interior.auth.service.StaffPrincipal;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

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

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
class CostLedgerIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired CostLedger ledger;
    @Autowired FinanceReportService reports;
    static final String SITE="/customers/201/costs";
    static final String ROW=SITE+"/401";
    final LocalDate day=LocalDate.now(ZoneId.of("Asia/Seoul"));

    @BeforeEach
    void seed() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'mgr','관리자','ADMIN','x',true),(2,1,'office','사무','OFFICE','x',true),
                      (3,2,'other','타사','ADMIN','x',true)
                """);
        db.update("INSERT INTO interior_cms.customers(id,company_id,name,phone,archived) VALUES(101,1,'고객','01000000000',false)");
        db.update("INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status) VALUES(201,1,101,'마포','서울','IN_PROGRESS'), (202,1,101,'상암','서울','IN_PROGRESS')");
        db.update("""
                INSERT INTO interior_cms.project_costs(id,company_id,created_at,updated_at,project_id,incurred_date,
                         category,supply_amount,payment_status,title,process_name,payee,created_by)
                VALUES (401,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,?,'EXPENSE',80000,'UNPAID','운반비','철거','서울물류',1)
                """,day.minusDays(3));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder pay(int version,String amount) {
        return post(ROW+"/payments").with(TestStaff.signedIn()).with(csrf()).param("amount",amount)
                .param("paidDate",day.toString()).param("version",String.valueOf(version))
                .param("requestKey",UUID.randomUUID().toString());
    }

    private CostLedger.Cost row() { return ledger.list(1,201L).getFirst(); }

    @Test
    void partialAndFinalPaymentsChangeTheOutstandingBalanceButNotCost() throws Exception {
        mvc.perform(get(SITE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("서울물류")));
        mvc.perform(post(ROW+"/due").with(TestStaff.signedIn()).with(csrf())
                .param("version","0").param("dueDate",day.minusDays(1).toString()))
                .andExpect(flash().attributeExists("success"));
        mvc.perform(pay(1,"20,000")).andExpect(flash().attributeExists("success"));
        mvc.perform(pay(1,"20,000")).andExpect(flash().attributeExists("problem"));
        mvc.perform(pay(2,"60001")).andExpect(flash().attributeExists("problem"));
        mvc.perform(post(ROW+"/payments").with(TestStaff.signedIn()).with(csrf()).param("version","2")
                .param("requestKey",UUID.randomUUID().toString()).param("amount","60000").param("paidDate",day.plusDays(1).toString()))
                .andExpect(flash().attributeExists("problem"));
        assertThat(row().remaining()).isEqualTo(60000);
        assertThat(row().payments()).hasSize(1);
        mvc.perform(get("/finance/settlements?q=물류&late=true").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("60,000원")))
                .andExpect(content().string(containsString(SITE+"#cost-401")));
        mvc.perform(pay(2,"60000")).andExpect(flash().attributeExists("success"));
        assertThat(row().remaining()).isZero();
        assertThat(row().amount()).isEqualTo(80000);
        assertThat(ledger.list(1,null)).isEmpty();
        var report=reports.summary(1,java.time.YearMonth.from(day));
        assertThat(report.payments()).isEqualTo(80000);
        assertThat(report.payable()).isZero();
    }

    @Test
    void correctingPaymentKeepsAuditTrailAndReopensBalance() throws Exception {
        mvc.perform(pay(0,"20000")).andExpect(flash().attributeExists("success"));
        long payment=row().payments().getFirst().id();
        mvc.perform(post(ROW+"/cancel").with(TestStaff.signedIn()).with(csrf())
                .param("version","1").param("reason","중복")).andExpect(flash().attributeExists("problem"));
        mvc.perform(post(ROW+"/cancel").with(TestStaff.signedIn()).with(csrf())
                .param("version","1").param("reason","오입력").param("paymentId",String.valueOf(payment)))
                .andExpect(flash().attributeExists("success"));
        assertThat(row().remaining()).isEqualTo(80000);
        assertThat(row().payments().getFirst().cancelled()).isTrue();
        assertThat(reports.summary(1,java.time.YearMonth.from(day)).payments()).isZero();
        mvc.perform(post(ROW+"/cancel").with(TestStaff.signedIn()).with(csrf())
                .param("version","2").param("reason","교통비와 중복")).andExpect(flash().attributeExists("success"));
        assertThat(row().voided()).isTrue();
        assertThat(ledger.totals(ledger.list(1,201L)).amount()).isZero();
        mvc.perform(get(SITE).with(TestStaff.signedIn())).andExpect(content().string(containsString("교통비와 중복")));
    }

    @Test
    void stalePaymentFormReturnsToTheVoidedExpenseWithAConflictWarning() throws Exception {
        mvc.perform(post(ROW+"/cancel").with(TestStaff.signedIn()).with(csrf())
                .param("version","0").param("reason","물류비 중복")).andExpect(flash().attributeExists("success"));
        mvc.perform(pay(0,"20000")).andExpect(redirectedUrl(SITE+"#cost-401"))
                .andExpect(flash().attributeExists("problem"));
        assertThat(row().voidReason()).isEqualTo("물류비 중복");
        assertThat(row().payments()).isEmpty();
        assertThat(row().version()).isEqualTo(1);
    }

    @Test
    void roleIsCheckedOnEveryRequestAndOnlyAdminCanDelegate() throws Exception {
        var office=user(new StaffPrincipal(2,1,"office","x","담당","OFFICE",true));
        mvc.perform(get("/home").with(office)).andExpect(content().string(not(containsString("경영 현황"))));
        for (String url:new String[]{SITE, SITE+"/new","/finance","/finance/settlements","/finance/permissions"})
            mvc.perform(get(url).with(office)).andExpect(status().isForbidden());
        mvc.perform(post("/finance/permissions/2").with(TestStaff.signedIn()).with(csrf())
                .param("version","-1").param("enabled","true")).andExpect(flash().attributeExists("success"));
        mvc.perform(get(SITE).with(office)).andExpect(status().isOk());
        mvc.perform(get("/home").with(office)).andExpect(content().string(containsString("경영 현황")));
        mvc.perform(get("/finance/permissions").with(office)).andExpect(status().isForbidden());
        mvc.perform(post("/finance/permissions/2").with(TestStaff.signedIn()).with(csrf())
                .param("version","0").param("enabled","false")).andExpect(flash().attributeExists("success"));
        mvc.perform(get(SITE).with(office)).andExpect(status().isForbidden());
    }

    @Test
    void protectsOtherCompaniesArchivedSitesAndOldRecords() throws Exception {
        var other=user(new StaffPrincipal(3,2,"other","x","타사","ADMIN",true));
        mvc.perform(get(SITE).with(other)).andExpect(status().isNotFound());
        mvc.perform(get("/finance/settlements").with(other)).andExpect(content().string(not(containsString("서울물류"))));
        mvc.perform(post("/finance/permissions/2").with(other).with(csrf()).param("version","-1")
                .param("enabled","true")).andExpect(status().isNotFound());
        db.update("UPDATE interior_cms.project_costs SET created_by=null");
        mvc.perform(get(SITE).with(TestStaff.signedIn())).andExpect(content().string(containsString("이전 자료")));
        mvc.perform(pay(0,"1")).andExpect(status().isNotFound());
        db.update("UPDATE interior_cms.customers SET archived=true");
        mvc.perform(get(SITE).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        assertThat(ledger.list(1,null)).isEmpty();
    }
}
