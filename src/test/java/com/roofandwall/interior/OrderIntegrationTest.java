package com.roofandwall.interior;

import com.roofandwall.interior.finance.CostLedger;
import com.roofandwall.interior.finance.FinancePermissions;
import com.roofandwall.interior.finance.FinanceSchema;
import com.roofandwall.interior.finance.material.MaterialCostService;
import com.roofandwall.interior.finance.report.FinanceReportService;
import com.roofandwall.interior.operations.OperationsSchema;
import com.roofandwall.interior.operations.OperationsSite;
import com.roofandwall.interior.operations.order.OrderService;
import com.roofandwall.interior.operations.order.PurchaseOrder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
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
class OrderIntegrationTest {
    private static final String ROOT = "/customers/101/orders";
    private static final String MATERIAL = ROOT + "/materials/new";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired OrderService service;
    @Autowired FinanceReportService reports;

    @BeforeEach
    void setup() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,password_hash,display_name,role,active)
                VALUES (1,1,'order-user','unused','발주 담당','OFFICE',true)
                """);
        db.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,archived)
                VALUES (11,1,'고객','01012340001',false),(12,2,'타사','01012340002',false)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status)
                VALUES (101,1,11,'첫 현장','서울','IN_PROGRESS'),(102,1,11,'다른 현장','부산','ESTIMATING'),
                       (103,2,12,'타사 현장','제주','ESTIMATING')
                """);
        db.update("""
                INSERT INTO interior_cms.materials
                    (id,company_id,created_at,updated_at,category,name,unit,selling_price,active)
                VALUES (201,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'도배','기존 벽지','롤',30000,true),
                       (202,2,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'도배','타사 벽지','롤',30000,true),
                       (203,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'도배','단종 벽지','롤',30000,false)
                """);
        db.update("""
                INSERT INTO interior_cms.estimates
                    (id,company_id,project_id,revision,status,created_at,updated_at,supply_amount,tax_rate,tax_amount,total_amount,discount)
                VALUES (301,1,101,1,'DRAFT',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,500,0,0,500,0),
                       (302,1,102,1,'DRAFT',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,600,0,0,600,0)
                """);
        db.update("""
                INSERT INTO interior_cms.estimate_items
                    (id,company_id,estimate_id,created_at,updated_at,category,name,unit,quantity,unit_price,amount)
                VALUES (401,1,301,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'도배','거실 벽지','㎡',5,100,500),
                       (402,1,302,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'도배','욕실 천장','㎡',6,100,600)
                """);
    }

    @Test
    void supportsSharedMaterialsAndProjectScopedEstimateImport() throws Exception {
        mvc.perform(get(MATERIAL).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("_csrf")));
        mvc.perform(post(MATERIAL).with(TestStaff.signedIn()).with(csrf())
                .param("requestKey",key()).param("category","마루").param("name","강마루").param("unit","박스")
                .param("brand","브랜드").param("sellingPrice","10,000").param("companyId","2"))
                .andExpect(redirectedUrl(ROOT+"#materials"));
        var page = mvc.perform(get(ROOT+"/new").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).contains("기존 벽지","강마루","거실 벽지","data-quantity=\"5\"","items[0].quantity")
                .doesNotContain("욕실 천장","타사 벽지","단종 벽지");
        assertThat(service.catalog(1)).hasSize(2);
    }

    @Test
    void createsMultipleItemsRoundsPerLineAndRejectsReplayWithoutCreatingMoreMaterials() throws Exception {
        String key = key();
        mvc.perform(batch(key)).andExpect(status().is3xxRedirection());
        mvc.perform(batch(key)).andExpect(model().attributeHasErrors("draft"));
        assertThat(service.orders(1,101)).hasSize(1);
        var order = current();
        assertThat(order.total()).isEqualTo("303원");
        assertThat(order.late()).isTrue();
        assertThat(order.items()).hasSize(2);
        assertThat(order.items().getFirst().material().price()).isZero();
        assertThat(service.catalog(1)).hasSize(2);
        String html = mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"order-"+order.id()+"\"","303원","거실 벽지","입고 지연","공급업체");
        db.update("DELETE FROM interior_cms.estimate_items WHERE id=401");
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("원본 견적 품목 조회 불가")));
        assertThat(current().items().getFirst().ordered()).isEqualByComparingTo("1.25");
    }

    @Test
    void recordsPartialThenRemainingItemsAndRejectsStaleOversizedAndClosedUpdates() throws Exception {
        var order = create();
        mvc.perform(receive(order,"2")).andExpect(flash().attributeExists("warning"));
        mvc.perform(receive(order,"0.123")).andExpect(flash().attributeExists("warning"));
        mvc.perform(receive(order,"0.25")).andExpect(flash().attributeExists("message"));
        mvc.perform(receive(order,"0.25")).andExpect(flash().attributeExists("warning"));
        var partial = current();
        assertThat(partial.status()).isEqualTo("PARTIAL");
        assertThat(partial.items().getFirst().received()).isEqualByComparingTo("0.25");
        assertThat(partial.events()).hasSize(1);
        mvc.perform(action(partial,"receive").param("complete","true")).andExpect(flash().attributeExists("message"));
        var done = current();
        assertThat(done.status()).isEqualTo("RECEIVED");
        assertThat(done.late()).isFalse();
        assertThat(done.events()).hasSize(3);
        assertThat(done.receivedTotal()).isEqualTo(done.total());
        mvc.perform(action(done,"cancel").param("reason","종료 후")).andExpect(flash().attributeExists("warning"));
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(content().string(containsString("입고 완료")));
    }

    @Test
    void cancelsOnlyUnreceivedBalanceAndRequiresReason() throws Exception {
        var order = create();
        mvc.perform(receive(order,"0.50")).andExpect(flash().attributeExists("message"));
        var partial = current();
        mvc.perform(action(partial,"cancel")).andExpect(flash().attributeExists("warning"));
        mvc.perform(action(partial,"cancel").param("reason","사양 변경")).andExpect(flash().attributeExists("message"));
        var cancelled = current();
        assertThat(cancelled.status()).isEqualTo("CANCELLED");
        assertThat(cancelled.receivedTotal()).isEqualTo("41원");
        assertThat(cancelled.items().getFirst().remaining()).isEqualByComparingTo("0.75");
        assertThat(cancelled.events()).hasSize(2);
        assertThat(cancelled.late()).isFalse();
        mvc.perform(receive(cancelled,"0.25")).andExpect(flash().attributeExists("warning"));
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(content().string(containsString("잔량 취소")))
                .andExpect(content().string(containsString("사양 변경")));
    }

    @Test
    void legacyInstallationStillReceivesWithoutCreatingCosts(@Autowired JdbcClient jdbc, @Autowired OperationsSchema ops,
                                                             @Autowired OperationsSite sites, @Autowired Clock clock) throws Exception {
        var offline = new FinanceSchema(jdbc,ops) {
            @Override public boolean ready() { return false; }
        };
        var integration = new MaterialCostService(jdbc,offline,new FinancePermissions(jdbc,offline),clock);
        var legacy = new OrderService(jdbc,sites,clock,integration);
        var order = create();
        legacy.receive(1,101,1,order.id(),order.version(),null,"",true,"기존 입고");
        var done = legacy.orders(1,101).getFirst();
        assertThat(done.receivedTotal()).isEqualTo("303원");
        assertThat(done.events()).hasSize(2);
        assertThat(integration.links(1,101,1)).isEmpty();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.project_costs WHERE project_id=101",Integer.class)).isZero();
    }

    @Test
    void linksNetReceiptsToOneCostPerItemPreservingPaymentsAndDueDate(@Autowired CostLedger ledger) throws Exception {
        var order = create();
        long item = order.items().getFirst().id();
        mvc.perform(receive(order,"0.25")).andExpect(flash().attributeExists("message"));
        mvc.perform(receive(order,"0.25")).andExpect(flash().attributeExists("warning"));
        assertCost(item,21,"UNPAID");
        var first = db.queryForMap("""
                SELECT id,payee,title,process_name,created_by FROM interior_cms.project_costs
                WHERE company_id=1 AND project_id=101 AND source_key=? AND category='MATERIAL'
                ""","order-item:"+item);
        assertThat(first.get("payee")).isEqualTo("공급업체");
        assertThat(first.get("title")).isEqualTo("부직포");
        assertThat(first.get("process_name")).isEqualTo("도배");
        assertThat(first.get("created_by")).isEqualTo(1L);
        makeAdmin();
        long costId = (Long)first.get("id");
        var due = ledger.today().plusDays(7);
        ledger.due(1,101,costId,0,due);
        ledger.pay(1,101,1,costId,1,ledger.today(),21,"선지급",key());
        db.update("UPDATE interior_cms.staff_accounts SET role='OFFICE' WHERE company_id=1 AND id=1");
        mvc.perform(receive(current(),"0.25")).andExpect(flash().attributeExists("message"));
        assertCost(item,41,"PARTIAL");
        assertThat(db.queryForObject("""
                SELECT id FROM interior_cms.project_costs WHERE order_item_id=? AND paid_amount=21
                AND due_date=? AND memo LIKE '%순입고 0.5㎡%'
                """,Long.class,item,due)).isEqualTo(first.get("id"));
        var half = current();
        mvc.perform(returnItem(half,"0.25")).andExpect(status().isForbidden());
        assertThat(page()).doesNotContain("자재원가 보기","품목 반품","/costs#cost-");
        makeAdmin();
        assertThat(page()).contains("자재원가 보기","품목 반품","/costs#cost-"+first.get("id"));
        mvc.perform(returnItem(half,"0.26")).andExpect(flash().attribute("warning",containsString("이미 지급")));
        assertThat(current().events()).hasSize(2);
        assertCost(item,41,"PARTIAL");
        mvc.perform(returnItem(half,"0.25")).andExpect(flash().attributeExists("message"));
        mvc.perform(returnItem(half,"0.25")).andExpect(flash().attributeExists("warning"));
        var returned = current();
        assertCost(item,21,"PAID");
        assertThat(returned.items().getFirst().received()).isEqualByComparingTo("0.25");
        assertThat(returned.items().getFirst().returned()).isEqualByComparingTo("0.25");
        assertThat(returned.items().getFirst().remaining()).isEqualByComparingTo("0.75");
        mvc.perform(action(returned,"receive").param("complete","true")).andExpect(flash().attributeExists("message"));
        assertCost(item,82,"PARTIAL");
        assertCost(order.items().getLast().id(),200,"UNPAID");
        assertThat(current().receivedTotal()).isEqualTo("282원");
        assertThat(page()).contains("순입고액 282원","파손 반품","0.25 반품");
    }

    @Test
    void fullyReturnedMaterialIsNotFlaggedAsAnInvalidLegacyCost() throws Exception {
        var order=create();
        makeAdmin();
        mvc.perform(receive(order,"0.25")).andExpect(flash().attributeExists("message"));
        mvc.perform(returnItem(current(),"0.25")).andExpect(flash().attributeExists("message"));
        assertCost(order.items().getFirst().id(),0,"UNPAID");
        var profit=reports.profit(1,101);
        assertThat(profit.site().actual()).isZero();
        assertThat(profit.excluded()).isZero();
    }

    @Test
    void returnsAfterCompletionDoNotReopenOrAllowWrongSiteExcessOrMissingReasons() throws Exception {
        var order = create();
        makeAdmin();
        mvc.perform(action(order,"receive").param("complete","true")).andExpect(flash().attributeExists("message"));
        var done = current();
        long item = done.items().getFirst().id();
        mvc.perform(post(ROOT+"/"+order.id()+"/return").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(post("/customers/102/orders/"+order.id()+"/return").with(TestStaff.signedIn()).with(csrf())
                .param("itemId",""+item).param("version",""+done.version()).param("quantity","1").param("reason","파손"))
                .andExpect(status().isNotFound());
        mvc.perform(action(done,"return").param("itemId",""+item).param("quantity","1"))
                .andExpect(flash().attributeExists("warning"));
        for (String q : new String[]{"0","1.26","-1","1.001"}) {
            mvc.perform(returnItem(done,q)).andExpect(flash().attributeExists("warning"));
        }
        assertCost(item,103,"UNPAID");
        mvc.perform(returnItem(done,"1.25")).andExpect(flash().attributeExists("message"));
        assertCost(item,0,"UNPAID");
        var returned = current();
        assertThat(returned.open()).isFalse();
        assertThat(returned.late()).isFalse();
        assertThat(returned.items().getFirst().remaining()).isEqualByComparingTo("0");
        assertThat(returned.events()).hasSize(3);
        mvc.perform(receive(returned,"1")).andExpect(flash().attributeExists("warning"));
        assertThat(page()).contains("입고 종료 · 반품 포함","1.25 반품");
    }

    @Test
    void preservesCancellationAndAllowsReturnsOfZeroValueStock() throws Exception {
        mvc.perform(single("2","0").param("requestKey",key()).param("items[0].materialId","201"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(receive(current(),"1")).andExpect(flash().attributeExists("message"));
        mvc.perform(action(current(),"cancel").param("reason","주문 변경")).andExpect(flash().attributeExists("message"));
        makeAdmin();
        mvc.perform(returnItem(current(),"1")).andExpect(flash().attributeExists("message"));
        var returned = current();
        assertThat(returned.status()).isEqualTo("CANCELLED");
        assertThat(returned.reason()).isEqualTo("주문 변경");
        assertThat(returned.items().getFirst().remaining()).isEqualByComparingTo("1");
        assertCost(returned.items().getFirst().id(),0,"UNPAID");
    }

    private void assertCost(long item, long amount, String status) {
        var row = db.queryForMap("""
                SELECT supply_amount,payment_status FROM interior_cms.project_costs
                WHERE company_id=1 AND project_id=101 AND order_item_id=? AND voided_at IS NULL
                """,item);
        assertThat(row.get("supply_amount")).isEqualTo(amount);
        assertThat(row.get("payment_status")).isEqualTo(status);
    }

    private String page() throws Exception {
        return mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private void makeAdmin() {
        db.update("UPDATE interior_cms.staff_accounts SET role='ADMIN' WHERE company_id=1 AND id=1");
    }

    private MockHttpServletRequestBuilder returnItem(PurchaseOrder order,String quantity) {
        return action(order,"return").param("itemId",""+order.items().getFirst().id())
                .param("quantity",quantity).param("reason","파손 반품");
    }

    @Test
    void preventsForeignOrInactiveMaterialsInvalidSourcesAndOutOfRangeAmounts() throws Exception {
        for (var request : new MockHttpServletRequestBuilder[]{
                single("0","7").param("items[0].materialId","201"),
                single("1","-7").param("items[0].materialId","201"),
                single("2","9223372036854775807").param("items[0].materialId","201"),
                single("1","7").param("items[0].materialId","202"),
                single("1","7").param("items[0].materialId","203"),
                single("1","7").param("items[0].materialId","201").param("items[0].estimateItemId","402")}) {
            mvc.perform(request.param("requestKey",key())).andExpect(model().attributeHasErrors("draft"));
        }
        assertThat(service.orders(1,101)).isEmpty();
        assertThat(service.catalog(1)).hasSize(1);
    }

    @Test
    void protectsAgainstCrossProjectRequestsMissingCsrfAndArchiving() throws Exception {
        var order = create();
        mvc.perform(post(ROOT+"/new").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(post(ROOT+"/"+order.id()+"/receive").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(get("/customers/103/orders").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(post("/customers/102/orders/"+order.id()+"/cancel").with(TestStaff.signedIn()).with(csrf())
                .param("version","0").param("reason","다른 현장")).andExpect(status().isNotFound());
        assertThat(current().events()).isEmpty();
        db.update("UPDATE interior_cms.customers SET archived=true WHERE id=11");
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(receive(order,"1")).andExpect(status().isNotFound());
    }

    private static String key() { return UUID.randomUUID().toString(); }
    private PurchaseOrder current() { return service.orders(1,101).getFirst(); }

    private PurchaseOrder create() throws Exception {
        mvc.perform(batch(key())).andExpect(status().is3xxRedirection());
        return current();
    }

    private MockHttpServletRequestBuilder single(String quantity, String unitCost) {
        return post(ROOT+"/new").with(TestStaff.signedIn()).with(csrf()).param("supplierName","공급업체")
                .param("expectedDate","2024-01-01").param("items[0].quantity",quantity)
                .param("items[0].requiredQuantity","1").param("items[0].unitCost",unitCost);
    }

    private MockHttpServletRequestBuilder batch(String key) {
        return single("1.25","82").param("requestKey",key).param("items[0].estimateItemId","401")
                .param("items[0].name","부직포").param("items[0].category","도배").param("items[0].unit","㎡")
                .param("items[1].materialId","201").param("items[1].quantity","2")
                .param("items[1].requiredQuantity","2.5").param("items[1].unitCost","100")
                .param("status","RECEIVED").param("items[0].receivedQuantity","1");
    }

    private MockHttpServletRequestBuilder action(PurchaseOrder order,String action) {
        return post(ROOT+"/"+order.id()+"/"+action).with(TestStaff.signedIn()).with(csrf())
                .param("version",Long.toString(order.version()));
    }

    private MockHttpServletRequestBuilder receive(PurchaseOrder order,String quantity) {
        return action(order,"receive").param("itemId",Long.toString(order.items().getFirst().id()))
                .param("quantity",quantity).param("note","첫 입고");
    }
}
