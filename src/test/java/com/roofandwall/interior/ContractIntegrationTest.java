package com.roofandwall.interior;

import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.contract.ContractForm;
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
import java.time.LocalDateTime;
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
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
@Transactional
class ContractIntegrationTest {
    private static final String ROOT = "/customers/101/contract";
    private static final String NEW = ROOT + "/new";
    private static final String CHANGE = ROOT + "/changes/new";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired BillingLedger ledger;

    @BeforeEach
    void seed() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,password_hash,display_name,role,active)
                VALUES (1,1,'contract-user','unused','담당 직원','OFFICE',true)
                """);
        db.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,archived)
                VALUES (11,1,'계약 고객','01012340001',false),(12,2,'타사 고객','01012340002',false)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status)
                VALUES (101,1,11,'본 현장','서울','ESTIMATING'),(102,1,11,'다른 현장','부산','ESTIMATING'),
                       (103,2,12,'타사 현장','제주','ESTIMATING')
                """);
        int revision = 1;
        for (var state : new String[]{"CONFIRMED", "SENT", "ACCEPTED", "DRAFT", "CHANGES_REQUESTED",
                "DECLINED", "CONFIRMED", "CONFIRMED"}) {
            estimate(300 + revision, 1, 101, revision, state);
            revision++;
        }
        db.update("UPDATE interior_cms.estimates SET archived=true WHERE id=307");
        db.update("UPDATE interior_cms.estimates SET confirmed_at=NULL WHERE id IN (304,308)");
        estimate(309, 1, 102, 1, "ACCEPTED");
        estimate(310, 2, 103, 1, "CONFIRMED");
    }

    private void estimate(int id, int company, int project, int revision, String state) {
        db.update("""
                INSERT INTO interior_cms.estimates
                    (id,company_id,project_id,revision,status,confirmed_at,created_at,updated_at,
                     supply_amount,tax_rate,tax_amount,total_amount,discount,scope_of_work,excluded_work)
                VALUES (?,?,?,?,?,TIMESTAMP '2024-01-01 00:00:00',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,
                        1000,0.1,100,1100,0,'견적 범위','견적 제외')
                """, id, company, project, revision, state);
    }

    @Test
    void onlyConfirmedCurrentSiteQuotesCanStartAContract() throws Exception {
        String html = mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("estimateId=301", "estimateId=302", "estimateId=303")
                .doesNotContain("estimateId=304", "estimateId=305", "estimateId=306", "estimateId=307",
                        "estimateId=308", "estimateId=309", "estimateId=310");
        var page = mvc.perform(get(NEW).param("estimateId", "301").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(content().string(containsString("_csrf"))).andReturn();
        var form = (ContractForm) page.getModelAndView().getModel().get("draft");
        assertThat(form.getAmount()).isEqualTo("1100");
        assertThat(form.getScope()).isEqualTo("견적 범위");
        assertThat(form.getExcludedWork()).isEqualTo("견적 제외");
        for (int id : new int[]{304,305,306,308})
            mvc.perform(registration(id, "1000")).andExpect(status().isConflict());
        for (int id : new int[]{307,309,310})
            mvc.perform(registration(id, "1000")).andExpect(status().isNotFound());
        mvc.perform(get("/customers/103/contract").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(post(NEW).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(post(CHANGE).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        assertThat(ledger.find(1,101)).isEmpty();
    }

    @Test
    void storesAgreedAmountAndOriginalPartiesWithoutChangingQuoteOrProjectStage() throws Exception {
        mvc.perform(registration(301, "1000").param("companyId", "2").param("quotedAmount", "7")
                        .param("createdBy", "9").param("customerName", "다른 고객"))
                .andExpect(redirectedUrl(ROOT));
        mvc.perform(registration(302, "2000")).andExpect(model().attributeExists("conflict"));
        db.update("UPDATE interior_cms.customers SET name='변경 고객' WHERE id=11");
        db.update("UPDATE interior_cms.construction_projects SET address='변경 주소' WHERE id=101");
        var account = ledger.require(1,101);
        var contract = account.contract();
        assertThat(account.managed()).isTrue();
        assertThat(contract.quoted()).isEqualTo(1100);
        assertThat(contract.original()).isEqualTo(1000);
        assertThat(contract.customer()).isEqualTo("계약 고객");
        assertThat(contract.address()).isEqualTo("서울");
        assertThat(contract.author()).isEqualTo("담당 직원");
        assertThat(contract.consentedAt()).isEqualTo(LocalDateTime.of(2024,2,10,9,30));
        assertThat(db.queryForObject("SELECT total_amount FROM interior_cms.estimates WHERE id=301", Long.class)).isEqualTo(1100L);
        assertThat(db.queryForObject("SELECT status FROM interior_cms.construction_projects WHERE id=101", String.class))
                .isEqualTo("ESTIMATING");
        var page = mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).contains("계약 고객", "서울", "1,100원", "1,000원", "2024.02.10 09:30",
                "철거 제외", "특약 내용", ROOT+"/pdf", "/customers/101/stage", "/customers/101/payments/plans",
                "/customers/101/estimates/301");
        db.update("UPDATE interior_cms.estimates SET archived=true WHERE id=301");
        String archived = mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(archived).contains("원본 조회 불가", "1,100원", "1,000원").doesNotContain("/customers/101/estimates/301");
    }

    @Test
    void rejectsInvalidTermsMissingConsentAndChangedCustomer() throws Exception {
        for (String value : new String[]{"0", "-1", "1.1", "9223372036854775808"})
            mvc.perform(registration(301, value)).andExpect(model().attributeHasErrors("draft"));
        mvc.perform(base(NEW,301,"1000").param("scope","도배").param("issuer","시공사")
                        .param("startDate","2024-02-20").param("endDate","2024-02-19"))
                .andExpect(model().attributeHasErrors("draft"));
        mvc.perform(post(NEW).with(TestStaff.signedIn()).with(csrf()).param("estimateId","301")
                        .param("requestKey",UUID.randomUUID().toString()).param("amount","1000"))
                .andExpect(model().attributeHasErrors("draft"));
        db.update("UPDATE interior_cms.customers SET version=version+1 WHERE id=11");
        mvc.perform(registration(301, "1000")).andExpect(model().attributeExists("conflict"));
        assertThat(ledger.find(1,101)).isEmpty();
    }

    @Test
    void rejectsChangesBeforeContractConsentWithoutTouchingThePaymentPlan() throws Exception {
        register();
        plans();
        mvc.perform(post(CHANGE).with(TestStaff.signedIn()).with(csrf())
                        .param("requestKey",UUID.randomUUID().toString()).param("estimateId","301")
                        .param("amount","100").param("consentedAt","2024-01-31T23:59").param("consentMethod","서면")
                        .param("version","0").param("direction","DEDUCT").param("reason","물량 변경")
                        .param("planId",""+plan("잔금")))
                .andExpect(model().attributeHasErrors("draft"));
        var account=ledger.require(1,101);
        assertThat(account.contract().version()).isZero();
        assertThat(account.changes()).isEmpty();
        assertThat(account.planned()).isEqualTo(1000);
    }

    @Test
    void changesKeepOriginalQuoteAfterLaterReplyAndRejectStaleOrInvalidSubmissions() throws Exception {
        register();
        db.update("UPDATE interior_cms.estimates SET status='DECLINED' WHERE id=301");
        String html = mvc.perform(get(CHANGE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("value=\"301\"", "value=\"303\"").doesNotContain("value=\"306\"");
        mvc.perform(change(305,0,"ADD","300")).andExpect(model().attributeHasErrors("draft"));
        mvc.perform(change(309,0,"ADD","300")).andExpect(status().isNotFound());
        mvc.perform(change(301,0,"ADD","9223372036854775807")).andExpect(model().attributeHasErrors("draft"));
        mvc.perform(change(301,0,"DEDUCT","1000")).andExpect(model().attributeHasErrors("draft"));
        mvc.perform(change(301,0,"ADD","300")).andExpect(redirectedUrl(ROOT));
        mvc.perform(change(301,0,"ADD","300")).andExpect(model().attributeExists("conflict"));
        mvc.perform(change(303,1,"DEDUCT","100")).andExpect(redirectedUrl(ROOT));
        var account = ledger.require(1,101);
        assertThat(account.contract().original()).isEqualTo(1000);
        assertThat(account.contract().version()).isEqualTo(2);
        assertThat(account.total()).isEqualTo(1200);
        assertThat(account.changes()).extracting(BillingLedger.Change::delta).containsExactly(300L,-100L);
        assertThat(account.changes().getLast().before()).isEqualTo(1300);
        assertThat(account.plans()).isEmpty();
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("1,200원")))
                .andExpect(content().string(containsString("변경 합의서 PDF")));
    }

    @Test
    void adjustsOnePlanOrAddsOneAndNeverReducesBelowNetReceipts() throws Exception {
        register();
        long contract = plans();
        long paidPlan = plan("계약금");
        receipt(contract, paidPlan);
        mvc.perform(get(CHANGE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("수금 계획 반영")));
        mvc.perform(change(301,0,"ADD","1")).andExpect(model().attributeHasErrors("draft"));
        mvc.perform(change(301,0,"ADD","1").param("planId","0")).andExpect(model().attributeHasErrors("draft"));
        mvc.perform(change(301,0,"DEDUCT","101").param("planId",""+paidPlan))
                .andExpect(model().attributeHasErrors("draft"));
        mvc.perform(change(301,0,"DEDUCT","801").param("planId",""+plan("잔금")))
                .andExpect(model().attributeHasErrors("draft"));
        mvc.perform(change(301,0,"ADD","1").param("planId","99999")).andExpect(model().attributeExists("conflict"));
        assertThat(ledger.require(1,101).changes()).isEmpty();
        mvc.perform(change(301,0,"DEDUCT","100").param("planId",""+paidPlan)).andExpect(redirectedUrl(ROOT));
        mvc.perform(change(301,1,"ADD","50").param("planId","0").param("dueDate","2024-04-01"))
                .andExpect(redirectedUrl(ROOT));
        var account = ledger.require(1,101);
        assertThat(account.paid()).isEqualTo(200);
        assertThat(account.planned()).isEqualTo(950).isEqualTo(account.total());
        assertThat(account.plans()).hasSize(3);
        mvc.perform(change(301,2,"DEDUCT","50").param("planId",""+plan("추가금 1"))).andExpect(redirectedUrl(ROOT));
        assertThat(ledger.require(1,101).plans()).hasSize(2);
    }

    @Test
    void keepsZeroPlanWithReversedTransactions() throws Exception {
        register();
        long contract = plans();
        long planId = plan("계약금");
        receipt(contract, planId);
        db.update("""
                INSERT INTO interior_cms.payment_transactions
                    (company_id,created_at,updated_at,contract_id,plan_id,original_transaction_id,type,transaction_date,
                     amount,method,reason,request_key)
                SELECT company_id,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,contract_id,plan_id,id,'CANCEL',transaction_date,
                       amount,method,'입력 취소',? FROM interior_cms.payment_transactions WHERE plan_id=?
                """, UUID.randomUUID().toString(), planId);
        mvc.perform(change(301,0,"DEDUCT","300").param("planId",""+planId)).andExpect(redirectedUrl(ROOT));
        var account = ledger.require(1,101);
        assertThat(account.entries()).hasSize(2);
        assertThat(account.plans()).hasSize(2);
        assertThat(account.plans().getFirst().amount()).isZero();
        assertThat(account.total()).isEqualTo(700);
    }

    @Test
    void legacyContractsReadOnlyAndArchivedOrInactiveAccessDenied() throws Exception {
        db.update("""
                INSERT INTO interior_cms.construction_contracts
                    (company_id,project_id,estimate_id,created_at,updated_at,consented_at,consent_method,scope_snapshot,total_amount)
                VALUES (1,101,301,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'서면','이전 공사',1000)
                """);
        String page = mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).contains("이전 공사", "조회만").doesNotContain(ROOT+"/pdf", CHANGE);
        mvc.perform(get(CHANGE).with(TestStaff.signedIn())).andExpect(status().isConflict());
        mvc.perform(change(301,0,"ADD","300")).andExpect(model().attributeExists("conflict"));
        assertThat(ledger.require(1,101).changes()).isEmpty();
        db.update("UPDATE interior_cms.customers SET archived=true WHERE id=11");
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(change(301,0,"ADD","300")).andExpect(status().isNotFound());
        db.update("UPDATE interior_cms.staff_accounts SET active=false WHERE id=1");
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isForbidden());
    }

    private long plans() {
        long contract = ledger.require(1,101).contract().id();
        db.update("""
                INSERT INTO interior_cms.payment_plans (company_id,contract_id,created_at,updated_at,name,due_date,amount)
                VALUES (1,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'계약금',DATE '2024-02-11',300),
                       (1,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'잔금',DATE '2024-03-01',700)
                """, contract, contract);
        return contract;
    }

    private long plan(String name) {
        return db.queryForObject("SELECT id FROM interior_cms.payment_plans WHERE name=?", Long.class, name);
    }

    private void receipt(long contract, long plan) {
        db.update("""
                INSERT INTO interior_cms.payment_transactions
                    (company_id,created_at,updated_at,contract_id,plan_id,type,transaction_date,amount,method,request_key)
                VALUES (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,?,'RECEIPT',DATE '2024-02-11',200,'이체',?)
                """, contract, plan, UUID.randomUUID().toString());
    }

    private void register() throws Exception {
        mvc.perform(registration(301,"1000")).andExpect(redirectedUrl(ROOT));
    }

    private MockHttpServletRequestBuilder base(String path, int estimate, String amount) {
        return post(path).with(TestStaff.signedIn()).with(csrf())
                .param("requestKey",UUID.randomUUID().toString()).param("estimateId",""+estimate)
                .param("amount",amount).param("consentedAt","2024-02-10T09:30").param("consentMethod","서면");
    }

    private MockHttpServletRequestBuilder registration(int estimate, String amount) {
        return base(NEW,estimate,amount).param("customerVersion","0").param("projectVersion","0")
                .param("startDate","2024-02-20").param("endDate","2024-02-28")
                .param("issuer","지붕과벽 02-123-4567").param("scope","실제 공사 범위")
                .param("excludedWork","철거 제외").param("specialTerms","특약 내용");
    }

    private MockHttpServletRequestBuilder change(int estimate, long version, String direction, String amount) {
        return base(CHANGE,estimate,amount).param("version",""+version).param("direction",direction).param("reason","물량 변경");
    }
}
