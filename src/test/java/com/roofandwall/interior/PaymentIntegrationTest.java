package com.roofandwall.interior;

import com.roofandwall.interior.billing.BillingLedger;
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
class PaymentIntegrationTest {
    private static final String BASE = "/customers/401/payments";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired BillingLedger ledger;
    @Autowired FinanceReportService reports;

    @BeforeEach
    void fixtures() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts
                    (id,company_id,username,password_hash,display_name,role,active)
                VALUES (1,1,'cashier','unused','수금 담당','OFFICE',TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,archived)
                VALUES (11,1,'고객','010-1111-1111',FALSE),(12,2,'타사','010-2222-2222',FALSE),
                       (13,1,'보관','010-3333-3333',TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status)
                VALUES (401,1,11,'현장','서울','CONTRACTED'), (402,1,11,'계약 전','서울','CONSULTATION'),
                       (403,2,12,'타사 현장','경기','CONTRACTED'), (404,1,13,'보관 현장','충남','CONTRACTED')
                """);
        jdbc.update("""
                INSERT INTO interior_cms.estimates
                    (id,company_id,created_at,updated_at,project_id,revision,status,discount,tax_rate,
                     supply_amount,tax_amount,total_amount,confirmed_at)
                VALUES (101,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,1,'ACCEPTED',0,0,10000,0,10000,CURRENT_TIMESTAMP)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_contracts
                    (id,company_id,created_at,updated_at,project_id,estimate_id,consented_at,consent_method,
                     scope_snapshot,total_amount,start_date,end_date,customer_name,customer_phone,site_name,
                     site_address,issuer,quoted_amount,created_by,request_key)
                VALUES (201,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,101,CURRENT_TIMESTAMP,'서면','도배',10000,
                        '2025-01-01','2025-02-01','고객','010-1111-1111','현장','서울','지붕과벽',10000,1,?)
                """, key());
    }

    private static String key() { return UUID.randomUUID().toString(); }
    private BillingLedger.Account current() { return ledger.require(1, 401); }
    private static MockHttpServletRequestBuilder save(long version) {
        return post(BASE + "/plans").with(TestStaff.signedIn()).with(csrf()).param("version", Long.toString(version));
    }
    private static MockHttpServletRequestBuilder row(MockHttpServletRequestBuilder request,
                                                      int index, Long id, String name, long amount) {
        String prefix = "rows[" + index + "].";
        if (id != null) request.param(prefix + "id", id.toString());
        return request.param(prefix + "name", name).param(prefix + "amount", Long.toString(amount))
                .param(prefix + "dueDate", "2025-01-0" + (index + 1));
    }
    private long plans() throws Exception {
        mvc.perform(row(row(save(0), 0, null, "계약금", 3000), 1, null, "잔금", 7000)).andExpect(redirectedUrl(BASE));
        return current().plans().getFirst().id();
    }
    private static MockHttpServletRequestBuilder transaction(long version, long plan, String type, String amount, String key) {
        return post(BASE + "/receipts").with(TestStaff.signedIn()).with(csrf()).param("version", Long.toString(version))
                .param("planId", Long.toString(plan)).param("type", type).param("amount", amount).param("requestKey", key)
                .param("transactionDate", "2025-01-02").param("method", "계좌이체");
    }
    private static MockHttpServletRequestBuilder receipt(long version, long plan, String amount) {
        return transaction(version, plan, "RECEIPT", amount, key());
    }
    private static MockHttpServletRequestBuilder reverse(long version, long plan, long original, String type, String amount) {
        return transaction(version, plan, type, amount, key()).param("originalId", Long.toString(original)).param("reason", "기록 사유");
    }

    @Test
    void schedulesOnlyTheWholeAmountAndKeepsPaidRows() throws Exception {
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("수금 계획 등록")));
        mvc.perform(get(BASE + "/plans").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("중도금"))).andExpect(content().string(containsString("_csrf")));
        mvc.perform(row(save(0), 0, null, "부족", 9999)).andExpect(model().hasErrors());
        mvc.perform(row(save(0), 0, null, "초과", 10001)).andExpect(model().hasErrors());
        long first = plans();
        long second = current().plans().getLast().id();
        mvc.perform(row(save(0), 0, null, "중복", 10000)).andExpect(model().hasErrors());
        mvc.perform(receipt(1, first, "2,000")).andExpect(redirectedUrl(BASE));
        mvc.perform(get(BASE + "/plans").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("거래 있음")));
        mvc.perform(row(save(2), 0, second, "합산", 10000).param("removedIds", Long.toString(first)))
                .andExpect(model().hasErrors());
        mvc.perform(row(save(2), 0, first, "누락", 10000)).andExpect(model().hasErrors());
        mvc.perform(row(row(save(2), 0, first, "축소", 1000), 1, second, "잔금", 9000)).andExpect(model().hasErrors());
        mvc.perform(row(row(save(2), 0, first, "입금 완료", 2000), 1, null, "중도금", 8000)
                .param("removedIds", Long.toString(second))).andExpect(redirectedUrl(BASE));
        var account = current();
        assertThat(account.contract().version()).isEqualTo(3);
        assertThat(account.planned()).isEqualTo(account.total());
        assertThat(account.plans()).hasSize(2);
        assertThat(account.plans().getFirst().id()).isEqualTo(first);
        assertThat(account.plans().getFirst().paid()).isEqualTo(2000);
        assertThat(account.entries()).singleElement().satisfies(e -> assertThat(e.planId()).isEqualTo(first));
    }

    @Test
    void deduplicatesAndChecksForConcurrentOrSimilarDeposits() throws Exception {
        long first = plans();
        mvc.perform(get(BASE + "/receipts?planId=" + first).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("_csrf")));
        String key = key();
        for (int i = 0; i < 2; i++) {
            mvc.perform(transaction(1, first, "RECEIPT", "1000", key).param("companyId", "2")
                            .param("createdBy", "99").param("reason", "<수금>"))
                    .andExpect(redirectedUrl(BASE));
        }
        mvc.perform(transaction(2, first, "RECEIPT", "900", key)).andExpect(model().hasErrors());
        mvc.perform(receipt(1, first, "100")).andExpect(model().hasErrors());
        mvc.perform(receipt(2, first, "1000")).andExpect(model().attribute("similar", true));
        mvc.perform(receipt(2, first, "1000").param("confirmDuplicate", "true")).andExpect(redirectedUrl(BASE));
        mvc.perform(receipt(3, first, "1001")).andExpect(model().hasErrors());
        mvc.perform(receipt(3, first, "-1")).andExpect(model().hasErrors());
        assertThat(current().entries()).hasSize(2);
        assertThat(current().remaining()).isEqualTo(8000);
        assertThat(current().percent()).isEqualTo(20);
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("8,000원"))).andExpect(content().string(containsString("20%")))
                .andExpect(content().string(containsString("&lt;수금&gt;"))).andExpect(content().string(containsString("수금 담당")));
    }

    @Test
    void partialRefundInLaterMonthReconcilesWithContractDeductionAndReport() throws Exception {
        jdbc.update("UPDATE interior_cms.construction_contracts SET consented_at='2024-12-20 09:00:00+09' WHERE id=201");
        long first=plans();
        mvc.perform(receipt(1,first,"3000")).andExpect(redirectedUrl(BASE));
        long original=current().entries().getFirst().id();
        mvc.perform(post(BASE+"/receipts").with(TestStaff.signedIn()).with(csrf())
                .param("version","2").param("type","REFUND").param("amount","500").param("requestKey",key())
                .param("planId",""+first).param("originalId",""+original).param("transactionDate","2025-02-01")
                .param("reason","계약금 감액").param("method","계좌이체")).andExpect(redirectedUrl(BASE));
        mvc.perform(post("/customers/401/contract/changes/new").with(TestStaff.signedIn()).with(csrf())
                .param("version","3").param("requestKey",key()).param("estimateId","101")
                .param("direction","DEDUCT").param("amount","500").param("reason","계약금 감액")
                .param("consentedAt","2025-02-01T09:30").param("consentMethod","서면")
                .param("planId",""+first)).andExpect(redirectedUrl("/customers/401/contract"));
        var account=current();
        assertThat(account.plans().getFirst().remaining()).isZero();
        assertThat(account.total()).isEqualTo(9500);
        assertThat(account.paid()).isEqualTo(2500);
        assertThat(reports.summary(1,java.time.YearMonth.of(2025,1)).receipts()).isEqualTo(3000);
        var feb=reports.summary(1,java.time.YearMonth.of(2025,2));
        assertThat(feb.receipts()).isEqualTo(-500);
        assertThat(feb.contracted()).isEqualTo(-500);
        assertThat(feb.receivable()).isEqualTo(account.remaining());
    }

    @Test
    void keepsRefundsAndCorrectionsAttachedToExactlyOneReceipt() throws Exception {
        long first = plans();
        long second = current().plans().getLast().id();
        mvc.perform(receipt(1, first, "3000")).andExpect(redirectedUrl(BASE));
        long id = current().entries().getFirst().id();
        for (String type : new String[]{"REFUND","CANCEL"}) {
            mvc.perform(get(BASE + "/receipts").with(TestStaff.signedIn()).param("type", type).param("originalId", Long.toString(id)))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("원입금 #" + id)));
        }
        mvc.perform(reverse(2, second, id, "REFUND", "100")).andExpect(model().hasErrors());
        mvc.perform(reverse(2, first, id, "CANCEL", "1")).andExpect(model().hasErrors());
        mvc.perform(transaction(2, first, "REFUND", "500", key()).param("originalId", Long.toString(id)))
                .andExpect(model().hasErrors());
        mvc.perform(reverse(2, first, id, "REFUND", "500")).andExpect(redirectedUrl(BASE));
        mvc.perform(reverse(3, first, id, "REFUND", "2501")).andExpect(model().hasErrors());
        mvc.perform(reverse(3, first, id, "CANCEL", "3000")).andExpect(model().hasErrors());
        mvc.perform(reverse(3, first, id, "REFUND", "2500")).andExpect(redirectedUrl(BASE));
        mvc.perform(receipt(4, first, "2000")).andExpect(redirectedUrl(BASE));
        long wrong = current().entries().getFirst().id();
        mvc.perform(reverse(5, first, wrong, "CANCEL", "2000")).andExpect(redirectedUrl(BASE));
        mvc.perform(reverse(6, first, wrong, "CANCEL", "2000")).andExpect(model().hasErrors());
        var account = current();
        assertThat(account.entries()).hasSize(5);
        assertThat(account.entries().getFirst().originalId()).isEqualTo(wrong);
        assertThat(account.entries().getLast().amount()).isEqualTo(3000);
        assertThat(account.remaining()).isEqualTo(10000);
        assertThat(account.reliable()).isTrue();
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("원입금 #" + id)));
    }

    @Test
    void validatesDatesAndPreservesFullyReversedInstallments() throws Exception {
        mvc.perform(save(0).param("rows[100000].name", "범위 초과")).andExpect(status().isBadRequest());
        long first = plans();
        long second = current().plans().getLast().id();
        mvc.perform(get(BASE + "/receipts?planId=99999").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(receipt(1, first, "2500")).andExpect(redirectedUrl(BASE));
        long original = current().entries().getFirst().id();
        mvc.perform(get(BASE).with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("type=REFUND&amp;originalId=" + original)))
                .andExpect(content().string(containsString("type=CANCEL&amp;originalId=" + original)));
        for (String date : new String[]{"2025-01-01","2025-02-29","2999-01-01"}) {
            mvc.perform(post(BASE + "/receipts").with(TestStaff.signedIn()).with(csrf())
                    .param("version", "2").param("planId", Long.toString(first)).param("type", "REFUND")
                    .param("transactionDate", date).param("amount", "1000").param("requestKey", key())
                    .param("reason", "날짜 확인").param("method", "계좌이체").param("originalId", Long.toString(original)))
                    .andExpect(model().hasErrors());
        }
        mvc.perform(reverse(2, first, original, "CANCEL", "2500")).andExpect(redirectedUrl(BASE));
        mvc.perform(row(row(save(3), 0, first, "거래 유지", 0), 1, second, "잔금", 10000))
                .andExpect(redirectedUrl(BASE));
        assertThat(current().entries()).hasSize(2);
        assertThat(current().plans().getFirst().amount()).isZero();
        assertThat(current().paid()).isZero();
        mvc.perform(row(save(4), 0, second, "잔금", 10000).param("removedIds", Long.toString(first)))
                .andExpect(model().hasErrors());
        assertThat(current().plans()).hasSize(2);
    }

    @Test
    void excludesOtherCompaniesAndArchivedCustomersAndPreservesLegacyContracts() throws Exception {
        mvc.perform(get("/customers/402/payments").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("/customers/402/contract")));
        for (int project : new int[]{403,404}) {
            String path = "/customers/" + project + "/payments";
            mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isNotFound());
            mvc.perform(post(path + "/plans").with(TestStaff.signedIn()).with(csrf())).andExpect(status().isNotFound());
            mvc.perform(post(path + "/receipts").with(TestStaff.signedIn()).with(csrf())).andExpect(status().isNotFound());
        }
        mvc.perform(post(BASE + "/receipts").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        jdbc.update("UPDATE interior_cms.construction_contracts SET issuer=NULL WHERE id=201");
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(content().string(containsString("기존 계약")));
        mvc.perform(row(save(0), 0, null, "차단", 10000)).andExpect(redirectedUrl(BASE));
        assertThat(current().plans()).isEmpty();
    }
}
