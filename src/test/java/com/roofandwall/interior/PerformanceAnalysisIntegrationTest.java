package com.roofandwall.interior;

import com.roofandwall.interior.finance.report.FinanceReportService;
import com.roofandwall.interior.finance.analytics.PerformanceAnalysis;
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

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static java.math.BigInteger.valueOf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
class PerformanceAnalysisIntegrationTest {
    private static final YearMonth MONTH=YearMonth.of(2026,2);
    @Autowired PerformanceAnalysis analysis;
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
                INSERT INTO interior_cms.construction_contracts(id,company_id,project_id,estimate_id,created_at,updated_at,
                    consented_at,consent_method,scope_snapshot,total_amount,start_date,end_date,customer_name,customer_phone,
                    site_name,site_address,issuer,quoted_amount,created_by)
                VALUES(401,1,201,301,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'대면','도배',1000,
                    CURRENT_DATE,CURRENT_DATE,'고객명','01000000000','상암 주택','서울','시공사',1100,1)
                """,OffsetDateTime.parse("2025-01-31T15:00:00Z"));
        db.update("""
                INSERT INTO interior_cms.contract_changes(company_id,created_at,updated_at,contract_id,estimate_id,
                         delta_amount,reason,consented_at,consent_method,created_by)
                VALUES(1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,301,-100,'감액',?,'전화',1),
                      (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,301,200,'추가',?,'전화',1)
                """,OffsetDateTime.parse("2026-01-31T14:59:59Z"),OffsetDateTime.parse("2026-01-31T15:00:00Z"));
        db.update("""
                INSERT INTO interior_cms.payment_plans(id,company_id,created_at,updated_at,contract_id,name,due_date,amount)
                VALUES(501,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,'계약금',CURRENT_DATE,1100)
                """);
        db.update("""
                INSERT INTO interior_cms.payment_transactions(id,company_id,created_at,updated_at,contract_id,plan_id,
                       original_transaction_id,type,transaction_date,amount,method,request_key,created_by)
                VALUES(601,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,501,NULL,'RECEIPT',DATE '2025-02-15',300,'현금','a',1),
                      (602,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,501,NULL,'RECEIPT',DATE '2026-01-15',200,'현금','b',1),
                      (603,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,501,602,'REFUND',DATE '2026-02-01',50,'현금','c',1)
                """);
        db.update("""
                INSERT INTO interior_cms.project_costs(id,company_id,created_at,updated_at,project_id,incurred_date,category,
                    supply_amount,payment_status,process_name,created_by,paid_amount)
                VALUES(701,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,DATE '2026-02-20','MATERIAL',900,'UNPAID','도배',1,0),
                      (702,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,202,DATE '2026-02-20','LABOR',80,'UNPAID','도배',1,0),
                      (703,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,203,DATE '2026-01-20','LABOR',70,'UNPAID','철거',1,0),
                      (704,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,DATE '2026-01-20','OLD',100,'UNPAID','목공',NULL,0),
                      (705,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,DATE '2025-02-20','LABOR',100,'UNPAID','도배',1,0),
                      (706,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,DATE '2026-01-20','LABOR',150,'UNPAID','도배',1,0)
                """);
        db.update("INSERT INTO interior_cms.project_budgets(id,company_id,project_id,estimate_id,target_rate,updated_by) VALUES(1,1,201,301,20,1)");
        db.update("INSERT INTO interior_cms.project_budget_items(company_id,budget_id,process_name,amount) VALUES(1,1,'도배',1000),(1,1,'목공',300)");
        db.update("""
                INSERT INTO interior_cms.estimate_items(company_id,created_at,updated_at,estimate_id,category,name,unit,quantity,unit_price,amount)
                VALUES (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,301,'도배','벽지','롤',1,900,900),
                       (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,301,'도배','풀','포',1,100,100),
                       (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,301,'목공','합판','장',1,100,100)
                """);
    }

    @Test
    void quoteMarginRequiresExactTradeAndValidConfirmation() {
        var summary=reports.summary(1,MONTH);
        var trades=analysis.read(1,MONTH,summary).trades();
        var quote=trades.get(0).quote();
        assertThat(quote.count()).isOne();
        assertThat(quote.amount()).isEqualTo(valueOf(1000));
        assertThat(quote.cost()).isEqualTo(valueOf(1150));
        assertThat(quote.margin()).isEqualTo("-15.00%");
        assertThat(trades.get(1).quote()).isNull();
        db.update("UPDATE interior_cms.estimate_items SET category='도배공사' WHERE estimate_id=301 AND category='도배'");
        assertThat(analysis.read(1,MONTH,summary).trades().get(0).quote()).isNull();
        db.update("UPDATE interior_cms.estimate_items SET category='도배' WHERE estimate_id=301 AND category='도배공사'");
        db.update("UPDATE interior_cms.estimates SET status='DECLINED' WHERE id=301");
        assertThat(analysis.read(1,MONTH,summary).trades().get(0).quote()).isNull();
    }

    @Test
    void receiptsRespectRefundsAndChangesUseSeoulBoundaries() {
        var summary=reports.summary(1,MONTH);
        var report=analysis.read(1,MONTH,summary);
        var contract=report.metrics().get(0);
        assertThat(contract.value()).isEqualTo(summary.contracted()).isEqualTo(valueOf(200));
        assertThat(contract.previous()).isEqualTo(valueOf(-100));
        assertThat(contract.yearAgo()).isEqualTo(valueOf(1000));
        assertThat(contract.cumulative()).isEqualTo(valueOf(100));
        assertThat(contract.priorCumulative()).isEqualTo(valueOf(1000));
        var receipts=report.metrics().get(1);
        assertThat(receipts.value()).isEqualTo(summary.receipts()).isEqualTo(valueOf(-50));
        assertThat(receipts.cumulativeChange()).isEqualTo(valueOf(-150));
        var costs=report.metrics().get(2);
        assertThat(costs.value()).isEqualTo(summary.incurred()).isEqualTo(valueOf(980));
        assertThat(costs.previous()).isEqualTo(valueOf(150));
        assertThat(costs.cumulative()).isEqualTo(valueOf(1130));
        assertThat(costs.priorCumulative()).isEqualTo(valueOf(100));
        assertThat(report.chart().columns()).hasSize(12);
        assertThat(report.chart().columns().get(0).month()).isEqualTo(MONTH.minusMonths(11));
        assertThat(report.chart().low()).isEqualTo(valueOf(-100));
        assertThat(report.chart().high()).isEqualTo(valueOf(980));
    }

    @Test
    void costComparisonMatchesSameProjectAndTradeOnly() {
        var report=analysis.read(1,MONTH,reports.summary(1,MONTH));
        assertThat(report.eligible()).isOne();
        assertThat(report.losses()).isOne();
        assertThat(report.sites().get(0).below()).isTrue();
        assertThat(report.sites().get(0).profit()).isEqualTo(valueOf(-50));
        assertThat(report.totalCost()).isEqualTo(valueOf(1230));
        assertThat(report.unmatched()).isEqualTo(valueOf(80));
        assertThat(report.trades()).hasSize(2);
        var trade=report.trades().get(0);
        assertThat(trade.comparable()).isEqualTo(valueOf(1150));
        assertThat(trade.difference()).isEqualTo(valueOf(-150));
        assertThat(trade.execution()).isEqualTo("115.0%");
        assertThat(trade.over()).isOne();
        assertThat(report.trades().get(1).unused()).isEqualTo(valueOf(300));
        assertThat(report.trades().get(1).execution()).isEqualTo("비교 자료 없음");
    }

    @Test
    void emptyTenantAndMismatchedReports() {
        var empty=reports.summary(2,MONTH);
        var report=analysis.read(2,MONTH,empty);
        assertThat(report.chart().empty()).isTrue();
        assertThat(report.trades()).isEmpty();
        assertThat(report.sites()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(()->analysis.read(1,MONTH,empty));
        assertThatIllegalArgumentException().isThrownBy(()->analysis.read(2,MONTH.minusMonths(1),empty));
    }

    @Test
    void dashboardRendersNegativeColumnsAndProfitLinks() throws Exception {
        String html=mvc.perform(get("/finance/analytics?month=2026-02").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"performance\"","최근 12개월 추이","perf-minus","/customers/201/profit",
                "적자","목표 미달","115.0%","예산 미설정 원가 80원","예상 차액 -150원 (-15.00%)","견적 비교 불가").doesNotContain("보관 주택");
    }
}
