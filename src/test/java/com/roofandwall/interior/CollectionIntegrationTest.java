package com.roofandwall.interior;

import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.billing.CollectionBoard;
import com.roofandwall.interior.work.WorkBoardService;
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
class CollectionIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired BillingLedger ledger;
    @Autowired CollectionBoard payments;
    @Autowired WorkBoardService boards;
    private final LocalDate today=LocalDate.now(ZoneId.of("Asia/Seoul"));

    @BeforeEach
    void setup() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'one','영업 담당','OFFICE','x',true),(2,1,'two','동료','OFFICE','x',true),
                      (3,2,'other','타사 직원','OFFICE','x',true)
                """);
        db.update("INSERT INTO interior_cms.customers(id,company_id,name,phone,manager_id,archived) VALUES(101,1,'고객명','01000000000',1,false)");
        db.update("INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status) VALUES(201,1,101,'상암 주택','서울','CONTRACTED')");
        db.update("""
                INSERT INTO interior_cms.estimates (id,company_id,project_id,created_at,updated_at,revision,status,confirmed_at,
                        discount,tax_rate,supply_amount,tax_amount,total_amount)
                VALUES (301,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'ACCEPTED',CURRENT_TIMESTAMP,0,0,1100,0,1100)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_contracts(id,company_id,project_id,estimate_id,created_at,updated_at,
                    consented_at,consent_method,scope_snapshot,total_amount,start_date,end_date,customer_name,customer_phone,
                    site_name,site_address,issuer,quoted_amount,created_by)
                VALUES(401,1,201,301,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'대면','도배',1000,
                    CURRENT_DATE,CURRENT_DATE,'고객명','01000000000','상암 주택','서울','시공사',1100,1)
                """);
    }

    private void plan(int id,long amount,int days) {
        db.update("""
                INSERT INTO interior_cms.payment_plans(id,company_id,created_at,updated_at,contract_id,name,due_date,amount)
                VALUES(?,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,?,?,?)
                """,id,"회차 "+id,today.plusDays(days),amount);
    }

    private void transaction(long id,String type,Long original,long amount) {
        db.update("""
                INSERT INTO interior_cms.payment_transactions(id,company_id,created_at,updated_at,contract_id,plan_id,
                       original_transaction_id,type,transaction_date,amount,method,request_key,created_by)
                VALUES(?,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,501,?,?,?,?,'현금',?,1)
                """,id,original,type,today,amount,UUID.randomUUID().toString());
    }

    @Test
    void separatesQuotedOriginalAndAdjustedAmountsWithoutDoubleCounting() throws Exception {
        for(long delta:new long[]{400,-100}) db.update("""
                INSERT INTO interior_cms.contract_changes(company_id,created_at,updated_at,contract_id,estimate_id,
                         delta_amount,reason,consented_at,consent_method,created_by)
                VALUES(1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,301,?,'합의',CURRENT_TIMESTAMP,'전화',1)
                """,delta);
        plan(501,600,-1);
        plan(502,300,0);
        plan(503,250,6);
        plan(504,150,7);
        transaction(601,"RECEIPT",null,450);
        transaction(602,"REFUND",601L,50);
        transaction(603,"RECEIPT",null,75);
        transaction(604,"CANCEL",603L,75);
        var account=ledger.require(1,201);
        assertThat(account.reliable()).isTrue();
        assertThat(account.contract().quoted()).isEqualTo(1100);
        assertThat(account.contract().original()).isEqualTo(1000);
        assertThat(account.total()).isEqualTo(1300);
        assertThat(account.paid()).isEqualTo(400);
        assertThat(account.remaining()).isEqualTo(900);
        var board=payments.summary(1,1,today);
        assertThat(board.amount("all")).isEqualTo("900원");
        assertThat(board.amount("soon")).isEqualTo("550원");
        assertThat(board.amount("late")).isEqualTo("200원");
        assertThat(board.soon()).extracting(CollectionBoard.Due::planId).containsExactly(502L,503L);
        for(String view:new String[]{"all","soon","late"}) {
            mvc.perform(get("/home").with(TestStaff.signedIn()).param("payments",view)).andExpect(status().isOk())
                    .andExpect(content().string(containsString("/customers/201/payments")));
        }
        assertThat(payments.summary(2,3,today).all()).isEmpty();
        assertThat(payments.summary(1,3,today).all()).isEmpty();
        db.update("UPDATE interior_cms.customers SET archived=true WHERE id=101");
        assertThat(payments.summary(1,1,today).all()).isEmpty();
        assertThat(ledger.find(1,201)).isEmpty();
    }

    @Test
    void unscheduledBalancesAndReceiptAlertsAreScopedAndUpdated() {
        var initial=boards.board(1,1,false,"open");
        assertThat(initial.collections().amount("all")).isEqualTo("1,000원");
        assertThat(initial.alerts()).anyMatch(a -> a.label().equals("수금 계획 미등록"));
        plan(501,1000,-1);
        var late=boards.board(1,1,false,"open").alerts().stream().filter(a -> a.label().equals("입금 지연"))
                .findFirst().orElseThrow();
        assertThat(boards.board(1,2,false,"open").alerts()).noneMatch(a->a.label().equals("입금 지연"));
        boards.acknowledge(1,1,late.key());
        assertThat(boards.board(1,1,false,"open").alerts()).anyMatch(a->a.key().equals(late.key()) && a.read());
        transaction(601,"RECEIPT",null,800);
        assertThat(boards.board(1,1,false,"open").alerts()).anyMatch(a->a.label().equals("입금 지연") && !a.read());
        transaction(602,"RECEIPT",null,200);
        assertThat(boards.board(1,1,false,"open").collections().all()).isEmpty();
    }

    @Test
    void excludesBrokenRefundLinksEvenWhenTheNetBalanceLooksValid() {
        plan(501,1000,0);
        transaction(601,"RECEIPT",null,600);
        transaction(602,"RECEIPT",null,100);
        transaction(603,"REFUND",602L,200);
        assertThat(ledger.require(1,201).reliable()).isFalse();
        var report = payments.summary(1,1,today);
        assertThat(report.all()).isEmpty();
        assertThat(report.review()).hasSize(1);
    }

    @Test
    void protectsOldRowsAndInactiveSessions() throws Exception {
        db.update("UPDATE interior_cms.construction_contracts SET customer_name=null");
        assertThat(ledger.require(1,201).managed()).isFalse();
        assertThat(payments.summary(1,1,today).review()).hasSize(1);
        db.update("UPDATE interior_cms.staff_accounts SET active=false WHERE id=1");
        for(String url:new String[]{"/contract","/contract/new","/contract/pdf","/payments","/payments/plans"})
            mvc.perform(get("/customers/201"+url).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        assertThat(payments.summary(1,1,today).review()).isEmpty();
    }

    @Test
    void archiveWarnsOfHiddenBalancesAndRechecksContractVersion() throws Exception {
        mvc.perform(get("/customers/201/delete").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("계약 1건")));
        ledger.bump(1,401,0);
        mvc.perform(post("/customers/201/delete").with(TestStaff.signedIn()).with(csrf())
                .param("customerVersion","0").param("projectVersion","0").param("confirmed","true")
                .param("siteRevision","2")).andExpect(model().hasErrors());
    }
}
