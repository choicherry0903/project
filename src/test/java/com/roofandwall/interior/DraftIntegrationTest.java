package com.roofandwall.interior;

import com.roofandwall.interior.customer.dto.CustomerItem.ConsultationItem;
import com.roofandwall.interior.draft.WritingAssistant;
import com.roofandwall.interior.history.ProjectHistoryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
@Transactional
class DraftIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired WritingAssistant assistant;
    @Autowired ProjectHistoryService history;
    private RestClient original;
    private MockRestServiceServer server;
    private static final String API = "http://draft.test/draft";

    @BeforeEach
    void setup() {
        original=(RestClient) ReflectionTestUtils.getField(assistant,"client");
        var client=RestClient.builder().baseUrl("http://draft.test");
        server=MockRestServiceServer.bindTo(client).build();
        ReflectionTestUtils.setField(assistant,"client",client.build());
        db.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,password_hash,display_name,role,active)
                VALUES (1,1,'author','unused','직원','OFFICE',TRUE)
                """);
        db.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,memo,archived)
                VALUES (11,1,'김고객','01011112222','비공개 메모',FALSE),
                       (12,2,'타사고객','01033334444',NULL,FALSE),(13,1,'보관고객','01055556666',NULL,TRUE)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status)
                VALUES (101,1,11,'성수점','서울시 성수로 7','IN_PROGRESS'),(102,1,11,'부산점','부산','ESTIMATING'),
                       (103,2,12,'타사 현장','인천','IN_PROGRESS'),(104,1,13,'보관 현장','대구','IN_PROGRESS')
                """);
        var item=new ConsultationItem();
        item.setCategory("도배");
        item.setContent("창가 도배 요청");
        history.recordInitial(1,101,1,List.of(item));
        item.setContent("다른 현장 증상");
        history.recordInitial(1,102,1,List.of(item));
    }

    @AfterEach
    void verify() {
        try { server.verify(); }
        finally { ReflectionTestUtils.setField(assistant,"client",original); }
    }

    private Map<String,Object> page(String kind) throws Exception {
        return mvc.perform(get("/drafts").with(TestStaff.signedIn()).param("projectId","101").param("kind",kind))
                .andExpect(status().isOk()).andReturn().getModelAndView().getModel();
    }

    private MockHttpServletRequestBuilder send(String action,String source,String basis) {
        return post("/drafts/"+action).with(TestStaff.signedIn()).with(csrf()).param("projectId","101")
                .param("kind","CONSULTATION").param("source",source).param("basis",basis);
    }

    @Test
    void localDocumentsAndPreviewNeverContactModelAndOnlyUseSelectedSite() throws Exception {
        String menu=mvc.perform(get("/drafts").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(menu).contains("성수점","계약 전 확인","작업일지 요약").doesNotContain("타사 현장","보관 현장");
        assertThat(page("CONSULTATION").get("source").toString()).contains("창가 도배 요청")
                .doesNotContain("비공개 메모","다른 현장 증상","김고객","성수점","01011112222","서울시");
        for (String kind : List.of("ESTIMATE","CONTRACT","RECEIVABLE","WORK_LOG","COMPLETION","REPAIR"))
            assertThat(page(kind).get("source")).isEqualTo("");
        for (String id : List.of("103","104","999")) {
            mvc.perform(get("/drafts").with(TestStaff.signedIn()).param("projectId",id)).andExpect(status().isNotFound());
            mvc.perform(post("/drafts/refine").with(TestStaff.signedIn()).with(csrf()).param("projectId",id)
                    .param("kind","CONSULTATION").param("source","타사 조회")).andExpect(status().isNotFound());
        }
        mvc.perform(get("/drafts").param("kind","BRIEFING").with(TestStaff.signedIn())).andExpect(status().isBadRequest());
        mvc.perform(post("/drafts/refine").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        db.update("UPDATE interior_cms.staff_accounts SET active=FALSE WHERE id=1");
        mvc.perform(get("/drafts").with(TestStaff.signedIn())).andExpect(status().isForbidden());
    }

    @Test
    void sendsOnlyConfirmedMaskedBodyAndRestoresTokensWithoutOverwritingEdits() throws Exception {
        var basis=page("CONSULTATION").get("basis").toString();
        String text="김고객 성수점 서울시 성수로 7 01011112222 hello@example.com 45,000원";
        String masked="[[A]] [[B]] [[C]] [[D]] [[E]] [[F]]원";
        var preview=mvc.perform(send("preview",text,basis)).andExpect(status().isOk())
                .andExpect(model().attribute("preview",masked)).andReturn();
        assertThat(preview.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("_csrf","/drafts/refine","확인하고 AI 다듬기");
        String review=preview.getModelAndView().getModel().get("review").toString();
        mvc.perform(send("refine",text,basis)).andExpect(model().attributeExists("problem"));
        mvc.perform(send("refine",text+" 변경",basis).param("reviewed",review)).andExpect(model().attributeExists("problem"));
        server.expect(requestTo(API)).andExpect(MockRestRequestMatchers.content().json(
                "{\"kind\":\"CONSULTATION\",\"source\":\""+masked+"\"}",JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"answer\":\"안내 "+masked+"\"}",MediaType.APPLICATION_JSON));
        mvc.perform(send("refine",text,basis).param("reviewed",review).param("customerName","위조"))
                .andExpect(model().attribute("source",text)).andExpect(model().attribute("suggestion","안내 "+text));
    }

    @Test
    void preservesDraftOnUpstreamFailureAlteredFactsOrStaleEvidence() throws Exception {
        String basis=page("CONSULTATION").get("basis").toString();
        String text="모서리 3곳 확인";
        String review=mvc.perform(send("preview",text,basis)).andReturn().getModelAndView().getModel().get("review").toString();
        server.expect(requestTo(API)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(API)).andRespond(withSuccess("{\"answer\":\"모서리 5곳 조치\"}",MediaType.APPLICATION_JSON));
        for (int i=0;i<2;i++) {
            mvc.perform(send("refine",text,basis).param("reviewed",review)).andExpect(status().isOk())
                    .andExpect(model().attributeExists("problem")).andExpect(model().attributeDoesNotExist("suggestion"))
                    .andExpect(model().attribute("source",text));
        }
        db.update("UPDATE interior_cms.construction_projects SET status='COMPLETED' WHERE id=101");
        mvc.perform(send("refine",text,basis).param("reviewed",review)).andExpect(model().attribute("stale",true));
    }

    @Test
    void commonBriefingReturnsNullOnFailure() {
        server.expect(requestTo(API)).andExpect(MockRestRequestMatchers.content().json(
                "{\"kind\":\"BRIEFING\",\"source\":\"긴급 A/S 2건\"}",JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"answer\":\"먼저 방문 일정을 확인하세요.\"}",MediaType.APPLICATION_JSON));
        server.expect(requestTo(API)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        assertThat(assistant.generate("BRIEFING","긴급 A/S 2건")).isEqualTo("먼저 방문 일정을 확인하세요.");
        assertThat(assistant.generate("BRIEFING","긴급 A/S 2건")).isNull();
        assertThat(assistant.generate("BRIEFING","")).isNull();
    }

    @Test
    void keepsEditsWhenSelectedEstimateBecomesIneligibleWithoutSwitchingToAnotherRevision() throws Exception {
        db.update("""
                INSERT INTO interior_cms.estimates
                    (id,company_id,project_id,revision,status,created_at,updated_at,supply_amount,tax_rate,tax_amount,
                     total_amount,discount,scope_of_work,confirmed_at)
                VALUES (601,1,101,1,'CONFIRMED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,100,0,0,100,0,'선택한 벽면',CURRENT_TIMESTAMP),
                       (602,1,101,2,'CONFIRMED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,100,0,0,100,0,'다른 차수 공사',CURRENT_TIMESTAMP),
                       (603,1,102,1,'CONFIRMED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,100,0,0,100,0,'다른 현장 내용',CURRENT_TIMESTAMP)
                """);
        db.update("""
                INSERT INTO interior_cms.estimate_items
                    (company_id,estimate_id,created_at,updated_at,category,name,unit,quantity,unit_price,amount)
                VALUES (1,601,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'도배','벽지','롤',1,100,100)
                """);
        db.update("""
                INSERT INTO interior_cms.estimate_events
                    (company_id,estimate_id,actor_id,event_type,customer_name,site_name,site_address,issuer)
                VALUES (1,601,1,'CONFIRMED','고객','현장','주소','시공사')
                """);
        var selection=mvc.perform(get("/drafts").with(TestStaff.signedIn()).param("projectId","101")
                        .param("kind","ESTIMATE").param("recordId","601"))
                .andExpect(status().isOk()).andReturn().getModelAndView().getModel();
        String body=selection.get("source")+"\n창틀은 협의 중입니다.";
        assertThat(body).contains("선택한 벽면").doesNotContain("다른 차수 공사","다른 현장 내용");
        String basis=selection.get("basis").toString();
        var preview=mvc.perform(post("/drafts/preview").with(TestStaff.signedIn()).with(csrf())
                        .param("projectId","101").param("kind","ESTIMATE").param("recordId","601")
                        .param("source",body).param("basis",basis))
                .andExpect(model().attributeExists("review")).andReturn().getModelAndView().getModel();
        db.update("UPDATE interior_cms.estimates SET status='CHANGES_REQUESTED' WHERE id=601");
        mvc.perform(post("/drafts/refine").with(TestStaff.signedIn()).with(csrf())
                        .param("projectId","101").param("kind","ESTIMATE").param("recordId","601")
                        .param("source",body).param("basis",basis).param("reviewed",preview.get("review").toString()))
                .andExpect(status().isOk()).andExpect(model().attribute("stale",true))
                .andExpect(model().attribute("source",body)).andExpect(model().attributeDoesNotExist("suggestion"));
        mvc.perform(get("/drafts").with(TestStaff.signedIn()).param("projectId","101")
                .param("kind","ESTIMATE").param("recordId","603")).andExpect(status().isNotFound());
    }

    @Test
    void usesVerifiedEstimateAndSeparatesOverdueFromFutureInstallments() throws Exception {
        db.update("""
                INSERT INTO interior_cms.estimates
                    (id,company_id,project_id,revision,status,created_at,updated_at,supply_amount,tax_rate,tax_amount,total_amount,
                     discount,scope_of_work,excluded_work,confirmed_at)
                VALUES (301,1,101,1,'CONFIRMED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,100000,0.10,10000,110000,0,
                        '거실 벽면','천장 제외',CURRENT_TIMESTAMP)
                """);
        db.update("""
                INSERT INTO interior_cms.estimate_items
                    (company_id,estimate_id,created_at,updated_at,category,name,unit,quantity,unit_price,amount)
                VALUES (1,301,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'도배','벽지','롤',10,10000,100000)
                """);
        db.update("""
                INSERT INTO interior_cms.estimate_events(company_id,estimate_id,actor_id,event_type,customer_name,site_name,site_address,issuer)
                VALUES (1,301,1,'CONFIRMED','이전 고객명','이전 현장명','이전 주소','시공사')
                """);
        assertThat(page("ESTIMATE").get("source").toString()).contains("110,000원","거실 벽면","천장 제외").doesNotContain("이전 고객명","이전 주소");
        assertThat(page("CONTRACT").get("source").toString()).contains("계약 전에","지급 일정");
        db.update("""
                INSERT INTO interior_cms.construction_contracts
                    (id,company_id,created_at,updated_at,project_id,estimate_id,consented_at,consent_method,scope_snapshot,
                     total_amount,quoted_amount,start_date,end_date,customer_name,customer_phone,site_name,site_address,issuer,created_by)
                VALUES (401,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,101,301,CURRENT_TIMESTAMP,'서면','거실',110000,110000,
                        CURRENT_DATE,CURRENT_DATE,'고객명','비공개 전화','현장명','주소','시공사',1)
                """);
        db.update("""
                INSERT INTO interior_cms.payment_plans(id,company_id,created_at,updated_at,contract_id,name,due_date,amount)
                VALUES (501,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,'계약금',DATE '2000-01-01',30000),
                       (502,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,'잔금',DATE '2099-01-01',80000)
                """);
        db.update("""
                INSERT INTO interior_cms.payment_transactions
                    (company_id,created_at,updated_at,contract_id,plan_id,type,transaction_date,amount,created_by,method,request_key)
                VALUES (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,501,'RECEIPT',CURRENT_DATE,10000,1,'비공개 수단','t1')
                """);
        assertThat(page("CONTRACT").get("source")).isEqualTo("");
        assertThat(page("RECEIVABLE").get("source").toString()).contains("총 100,000원","예정일이 지난 잔액은 20,000원","잔금")
                .doesNotContain("비공개 전화","비공개 수단");
        var receivable=page("RECEIVABLE");
        var source=receivable.get("source").toString();
        var basis=receivable.get("basis").toString();
        var preview=mvc.perform(post("/drafts/preview").with(TestStaff.signedIn()).with(csrf())
                        .param("projectId","101").param("kind","RECEIVABLE").param("source",source).param("basis",basis))
                .andExpect(status().isOk()).andExpect(model().attribute("protectedMarker","[[수금내역]]")).andReturn();
        String masked=preview.getModelAndView().getModel().get("preview").toString();
        assertThat(masked).contains("\n[[수금내역]]\n").doesNotContain("계약금","잔금","20,000","100,000");
        String review=preview.getModelAndView().getModel().get("review").toString();
        server.expect(requestTo(API)).andExpect(MockRestRequestMatchers.content().json(
                "{\"kind\":\"RECEIVABLE\",\"source\":\""+masked.replace("\n","\\n")+"\"}",JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"answer\":\"안녕하세요.\\n[[수금내역]]\\n입금일을 알려 주세요.\"}",MediaType.APPLICATION_JSON));
        var result=mvc.perform(post("/drafts/refine").with(TestStaff.signedIn()).with(csrf())
                        .param("projectId","101").param("kind","RECEIVABLE").param("source",source)
                        .param("basis",basis).param("reviewed",review))
                .andExpect(status().isOk()).andExpect(model().attribute("source",source)).andReturn();
        assertThat(result.getModelAndView().getModel().get("suggestion").toString())
                .contains(source.substring(source.indexOf('\n')+1,source.lastIndexOf("\n\n"))).doesNotContain("[[");
        db.update("UPDATE interior_cms.estimates SET status='DECLINED' WHERE id=301");
        assertThat(page("ESTIMATE").get("source")).isEqualTo("");
    }

    @Test
    void readsWorkCompletionAndSpecificRepairWithoutFinancialDetails() throws Exception {
        db.update("""
                INSERT INTO interior_cms.work_schedules(id,company_id,created_at,updated_at,project_id,type,starts_at,ends_at,status)
                VALUES (401,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,101,'도장',
                        TIMESTAMP '2025-02-10 10:00:00',TIMESTAMP '2025-02-10 11:00:00','COMPLETED')
                """);
        db.update("""
                INSERT INTO interior_cms.work_logs(company_id,created_at,updated_at,schedule_id,author_id,work_date,content,issue,resolved,next_plan)
                VALUES (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,1,DATE '2025-02-10','창틀 도장','표면 갈라짐',FALSE,'표면 재확인')
                """);
        assertThat(page("WORK_LOG").get("source").toString()).contains("창틀 도장","미해결 문제","표면 갈라짐","표면 재확인");
        db.update("""
                INSERT INTO interior_cms.completion_inspections
                    (company_id,created_at,updated_at,project_id,requester_id,scope_checked,finish_checked,cleanup_checked,status)
                VALUES (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,101,1,TRUE,TRUE,TRUE,'APPROVED')
                """);
        assertThat(page("COMPLETION").get("source").toString()).contains("내부 준공 점검","일정을 조율").doesNotContain("인수인계 확인을 마쳤습니다");
        db.update("""
                INSERT INTO interior_cms.after_service_requests
                    (id,company_id,created_at,updated_at,project_id,received_date,symptom,urgency,status,category,
                     request_key,created_by,charge_type,charge_amount)
                VALUES (501,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,101,CURRENT_DATE,'비공개 증상','NORMAL','IN_PROGRESS','들뜸','one',1,'PAID',98000),
                       (502,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,102,CURRENT_DATE,'다른 현장','NORMAL','RECEIVED','누수','two',1,'FREE',0)
                """);
        assertThat(page("REPAIR").get("source").toString()).contains("들뜸","처리 중","유상").doesNotContain("누수","비공개 증상","98000","98,000");
        mvc.perform(get("/drafts").with(TestStaff.signedIn()).param("projectId","101").param("kind","REPAIR").param("recordId","502"))
                .andExpect(status().isNotFound());
    }
}
