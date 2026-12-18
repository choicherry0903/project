package com.roofandwall.interior;

import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.finance.report.FinanceReportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

class PaymentRaceIT extends StaffRaceSupport {
    @Autowired BillingLedger ledger;
    @Autowired FinanceReportService reports;

    private String contract() { return "/customers/" + projectId + "/contract"; }
    private String payments() { return "/customers/" + projectId + "/payments"; }

    private void acceptedEstimate() {
        db.update("""
                INSERT INTO interior_cms.estimates
                    (id,company_id,project_id,revision,status,confirmed_at,created_at,updated_at,
                     supply_amount,tax_rate,tax_amount,total_amount,discount)
                VALUES (301,1,?,1,'ACCEPTED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,
                        10000,0,0,10000,0)
                """, projectId);
    }

    private MockHttpServletRequestBuilder registration(MockHttpSession staff, int amount) {
        return post(contract()+"/new").session(staff).with(csrf())
                .param("requestKey", UUID.randomUUID().toString()).param("estimateId","301")
                .param("customerVersion","0").param("projectVersion","0").param("amount",String.valueOf(amount))
                .param("consentedAt","2025-01-01T10:00").param("consentMethod","서면")
                .param("startDate","2025-01-02").param("endDate","2025-01-12")
                .param("scope","거실 도배").param("issuer","지붕과벽");
    }

    private long schedule() throws Exception {
        acceptedEstimate();
        mvc.perform(registration(alice,10000)).andExpect(redirectedUrl(contract()));
        mvc.perform(post(payments()+"/plans").session(alice).with(csrf()).param("version","0")
                .param("rows[0].name","일시납").param("rows[0].amount","10000")
                .param("rows[0].dueDate","2025-01-03")).andExpect(redirectedUrl(payments()));
        return ledger.require(1,projectId).plans().getFirst().id();
    }

    private MockHttpServletRequestBuilder transaction(MockHttpSession staff, long plan, int version, String type, int amount) {
        return post(payments()+"/receipts").session(staff).with(csrf())
                .param("version",String.valueOf(version)).param("requestKey",UUID.randomUUID().toString())
                .param("type",type).param("planId",String.valueOf(plan)).param("amount",String.valueOf(amount))
                .param("transactionDate","2025-01-03").param("method","계좌이체");
    }

    // DB 오류나 폼 검증 오류를 동시 수정 충돌로 오인하지 않는다.
    private MvcResult oneCommit(List<MvcResult> results) {
        assertThat(results).extracting(r -> r.getResponse().getStatus()).containsExactlyInAnyOrder(302,200);
        var rejected = results.stream().filter(r -> r.getResponse().getStatus()==200).findFirst().orElseThrow();
        assertThat(rejected.getModelAndView().getModel()).containsEntry("conflict",true);
        if (!rejected.getRequest().getRequestURI().equals(contract()+"/new")) {
            // 충돌 화면의 '현재 계약 잔액'도 상대방이 저장한 거래를 반영해야 한다.
            var displayed = (BillingLedger.Account) rejected.getModelAndView().getModel().get("account");
            var latest = ledger.require(1,projectId);
            assertThat(displayed.remaining()).isEqualTo(latest.remaining());
            assertThat(displayed.contract().version()).isEqualTo(latest.contract().version());
        }
        return results.stream().filter(r -> r.getResponse().getStatus()==302).findFirst().orElseThrow();
    }

    private BillingLedger.Account reconciled(long version) {
        var account = ledger.require(1,projectId);
        assertThat(account.contract().version()).isEqualTo(version);
        assertThat(account.reliable()).isTrue();
        assertThat(account.planned()).isEqualTo(account.total());
        var report = reports.summary(1,YearMonth.of(2025,1));
        assertThat(report.receipts()).isEqualTo(account.paid());
        assertThat(report.contracted()).isEqualTo(account.total());
        assertThat(report.receivable()).isEqualTo(account.remaining());
        return account;
    }

    @Test
    void competingOriginalContractsRecordOneAgreedAmountAndItsAuthor() throws Exception {
        acceptedEstimate();
        var saved = oneCommit(race(registration(alice,10000),registration(bob,9000)));
        assertThat(saved.getResponse().getRedirectedUrl()).isEqualTo(contract());
        long amount = Long.parseLong(saved.getRequest().getParameter("amount"));
        assertThat(ledger.require(1,projectId).contract().original()).isEqualTo(amount);
        assertThat(db.queryForObject("SELECT created_by FROM interior_cms.construction_contracts WHERE project_id=?",
                Long.class,projectId)).isEqualTo(amount==10000 ? 1L : 2L);
    }

    @Test
    void concurrentDepositsAgainstTheSameInstallmentCannotOvercollect() throws Exception {
        long plan = schedule();
        var saved = oneCommit(race(transaction(alice,plan,1,"RECEIPT",8000),transaction(bob,plan,1,"RECEIPT",7000)));
        assertThat(saved.getResponse().getRedirectedUrl()).isEqualTo(payments());
        long amount = Long.parseLong(saved.getRequest().getParameter("amount"));
        var account = reconciled(2);
        assertThat(account.entries()).hasSize(1);
        assertThat(account.paid()).isEqualTo(amount);
        assertThat(db.queryForObject("SELECT created_by FROM interior_cms.payment_transactions WHERE plan_id=?",
                Long.class,plan)).isEqualTo(amount==8000 ? 1L : 2L);
    }

    @Test
    void refundAndCancellationCannotBothReverseTheSameReceipt() throws Exception {
        long plan = schedule();
        mvc.perform(transaction(alice,plan,1,"RECEIPT",10000)).andExpect(redirectedUrl(payments()));
        long original = ledger.require(1,projectId).entries().getFirst().id();
        var saved = oneCommit(race(
                transaction(alice,plan,2,"REFUND",4000).param("originalId",""+original).param("reason","부분 환불"),
                transaction(bob,plan,2,"CANCEL",10000).param("originalId",""+original).param("reason","오입력 정정")));
        var account = reconciled(3);
        assertThat(account.entries()).hasSize(2);
        assertThat(account.entries().getFirst().originalId()).isEqualTo(original);
        assertThat(account.paid()).isEqualTo("REFUND".equals(saved.getRequest().getParameter("type")) ? 6000 : 0);
    }

    @Test
    void contractDeductionAndFullPaymentShareOneVersionAndOneLimit() throws Exception {
        long plan = schedule();
        var deduction = post(contract()+"/changes/new").session(bob).with(csrf())
                .param("version","1").param("requestKey",UUID.randomUUID().toString()).param("estimateId","301")
                .param("direction","DEDUCT").param("amount","3000").param("reason","시공 범위 축소")
                .param("consentedAt","2025-01-02T13:30").param("consentMethod","서면").param("planId",""+plan);
        var saved = oneCommit(race(transaction(alice,plan,1,"RECEIPT",10000),deduction));
        boolean paid = payments().equals(saved.getResponse().getRedirectedUrl());
        var account = reconciled(2);
        assertThat(account.total()).isEqualTo(paid ? 10000 : 7000);
        assertThat(account.paid()).isEqualTo(paid ? 10000 : 0);
        assertThat(account.changes()).hasSize(paid ? 0 : 1);
        assertThat(account.entries()).hasSize(paid ? 1 : 0);
    }

    private void expense() {
        db.update("""
                INSERT INTO interior_cms.project_costs(id,company_id,created_at,updated_at,project_id,incurred_date,
                        category,supply_amount,payment_status,title,process_name,payee,created_by)
                VALUES (401,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,DATE '2025-01-02',
                        'EXPENSE',10000,'UNPAID','운반비','철거','테스트 물류',1)
                """,projectId);
    }

    @Test
    void concurrentExpensePaymentsUpdateTheBalanceAndCashReportExactlyOnce() throws Exception {
        expense();
        var results = race(payout(alice,8000),payout(bob,7000));
        assertThat(results).allSatisfy(r -> assertThat(r.getResponse().getStatus()).isEqualTo(302));
        assertThat(results).filteredOn(r -> r.getFlashMap().containsKey("problem")).hasSize(1);
        var saved = results.stream().filter(r -> r.getFlashMap().containsKey("success")).findFirst().orElseThrow();
        long paid = Long.parseLong(saved.getRequest().getParameter("amount"));
        assertThat(db.queryForObject("SELECT paid_amount FROM interior_cms.project_costs WHERE id=401 AND version=1",
                Long.class)).isEqualTo(paid);
        assertThat(db.queryForObject("SELECT amount FROM interior_cms.cost_payments WHERE cost_id=401",
                Long.class)).isEqualTo(paid);
        assertThat(reports.summary(1,YearMonth.of(2025,1)).payments()).isEqualTo(paid);
    }

    @Test
    void concurrentExpenseCancellationsKeepTheWinningReasonAndWarnTheOtherEmployee() throws Exception {
        expense();
        String path = "/customers/"+projectId+"/costs/401/cancel";
        var results = race(
                post(path).session(alice).with(csrf()).param("version","0").param("reason","계약 변경"),
                post(path).session(bob).with(csrf()).param("version","0").param("reason","중복 확인"));
        assertThat(results).allSatisfy(r -> assertThat(r.getResponse().getRedirectedUrl())
                .isEqualTo("/customers/"+projectId+"/costs#cost-401"));
        assertThat(results).filteredOn(r -> r.getFlashMap().containsKey("problem")).hasSize(1);
        var saved = results.stream().filter(r -> r.getFlashMap().containsKey("success")).findFirst().orElseThrow();
        String reason = saved.getRequest().getParameter("reason");
        assertThat(db.queryForObject("""
                SELECT void_reason FROM interior_cms.project_costs
                WHERE id=401 AND version=1 AND voided_at IS NOT NULL AND voided_by=? AND paid_amount=0
                """, String.class, "계약 변경".equals(reason) ? 1 : 2)).isEqualTo(reason);
    }

    private MockHttpServletRequestBuilder payout(MockHttpSession staff, int amount) {
        return post("/customers/"+projectId+"/costs/401/payments").session(staff).with(csrf())
                .param("version","0").param("requestKey",UUID.randomUUID().toString())
                .param("amount",String.valueOf(amount)).param("paidDate","2025-01-03");
    }
}
