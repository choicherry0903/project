package com.roofandwall.interior;

import com.roofandwall.interior.draft.WritingAssistant;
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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;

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
class BriefingIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired WritingAssistant assistant;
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
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'owner','직원','OFFICE','x',true),(2,2,'else','타사','OFFICE','x',true)
                """);
        db.update("""
                INSERT INTO interior_cms.customers(id,company_id,name,phone,archived)
                VALUES(11,1,'홍길동','01012345678',false),(12,1,'보관고객','01012345679',true),
                      (13,2,'타사고객','01012345670',false)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status)
                VALUES (101,1,11,'서울 매장','서울','ESTIMATING'),(102,1,12,'보관 현장','부산','CONSULTATION'),
                       (103,2,13,'타사 현장','인천','CONSULTATION')
                """);
    }

    @AfterEach
    void restore() { ReflectionTestUtils.setField(assistant,"client",original); }

    private String show(String url) throws Exception {
        return mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void checksLatestContactIncludingEstimateRepliesAndHeldSites() throws Exception {
        var now=java.time.OffsetDateTime.now();
        db.update("UPDATE interior_cms.construction_projects SET created_at=?",now.minusDays(7));
        assertThat(show("/briefing?filter=contact")).contains("서울 매장","7일 경과").doesNotContain("보관 현장","타사 현장");
        db.update("""
                INSERT INTO interior_cms.estimates(id,company_id,project_id,created_at,updated_at,revision,status,
                        confirmed_at,discount,tax_rate,supply_amount,tax_amount,total_amount)
                VALUES(301,1,101,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'SENT',CURRENT_TIMESTAMP,0,0,100,0,100)
                """);
        db.update("INSERT INTO interior_cms.estimate_events(company_id,estimate_id,actor_id,event_type,created_at) VALUES(1,301,1,'SENT',?)",now.minusDays(5));
        assertThat(show("/briefing?filter=quote")).contains("5일 경과","kind=ESTIMATE").doesNotContain("7일 경과");
        db.update("UPDATE interior_cms.construction_projects SET on_hold=TRUE WHERE id=101");
        assertThat(show("/briefing")).doesNotContain("서울 매장");
        db.update("UPDATE interior_cms.construction_projects SET on_hold=FALSE WHERE id=101");
        db.update("INSERT INTO interior_cms.estimate_events(company_id,estimate_id,actor_id,event_type) VALUES(1,301,1,'CHANGES_REQUESTED')");
        assertThat(show("/briefing")).contains("현재 해당하는 항목이 없습니다.");
        mvc.perform(get("/briefing?filter=unknown").with(TestStaff.signedIn())).andExpect(status().isBadRequest());
        db.update("UPDATE interior_cms.staff_accounts SET active=FALSE WHERE id=1");
        mvc.perform(get("/briefing").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(post("/briefing").with(csrf()).with(TestStaff.signedIn())).andExpect(status().isForbidden());
    }

    @Test
    void recurrenceRequiresAnEarlierClosedCaseOnTheSameSite() throws Exception {
        var today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        db.update("""
                INSERT INTO interior_cms.after_service_requests(id,company_id,project_id,created_at,updated_at,
                    received_date,symptom,urgency,status,created_by,request_key,category)
                VALUES(71,1,101,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'기존 건','NORMAL','IN_PROGRESS',1,'a','도배'),
                      (72,1,101,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'연결 건','NORMAL','RECEIVED',1,'b','도배')
                """,today.minusDays(3),today.minusDays(1));
        db.update("UPDATE interior_cms.after_service_requests SET previous_request_id=71 WHERE id=72");
        String filter = "/briefing?filter=repeat";
        assertThat(show(filter)).doesNotContain("최근 90일 재접수");
        db.update("UPDATE interior_cms.after_service_requests SET status='CLOSED', received_date=? WHERE id=71",today);
        assertThat(show(filter)).doesNotContain("최근 90일 재접수");
        db.update("UPDATE interior_cms.after_service_requests SET received_date=? WHERE id=71",today.minusDays(3));
        assertThat(show(filter)).contains("최근 90일 재접수 1건");
        db.update("UPDATE interior_cms.after_service_requests SET request_key=NULL WHERE id=72");
        assertThat(show(filter)).doesNotContain("최근 90일 재접수");
        db.update("UPDATE interior_cms.after_service_requests SET previous_request_id=NULL WHERE id=72");
        db.update("UPDATE interior_cms.after_service_requests SET previous_request_id=71 WHERE id=71");
        assertThat(show(filter)).doesNotContain("최근 90일 재접수");
    }

    @Test
    void aiUsesOnlyServerCountsAndFallbackPreservesLinksToTheCorrectRepair() throws Exception {
        var day=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        db.update("""
                INSERT INTO interior_cms.after_service_requests(id,company_id,project_id,created_at,updated_at,
                    received_date,symptom,urgency,status,created_by,request_key,category)
                VALUES(71,1,101,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'비공개 증상','NORMAL','CLOSED',1,'a','주방'),
                      (72,1,101,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'비공개 증상','URGENT','RECEIVED',1,'b','주방'),
                      (73,1,102,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'보관','URGENT','RECEIVED',1,'c','주방')
                """,day.minusDays(100),day.minusDays(89),day);
        db.update("UPDATE interior_cms.after_service_requests SET previous_request_id=71 WHERE id=72");
        assertThat(show("/home")).contains("오늘의 브리핑","긴급 A/S","하자 재발").doesNotContain("보관 현장");
        assertThat(show("/briefing")).contains("recordId=72","/customers/101/repairs/72","최근 90일 재접수 1건");
        mvc.perform(post("/briefing").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        server.expect(requestTo(API)).andExpect(MockRestRequestMatchers.content().json(
                "{\"kind\":\"BRIEFING\",\"source\":\"긴급 A/S 1건\\n하자 재발 1건\"}",JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"answer\":\"방문 일정을 확인하세요. <script>잘못된 태그</script>\"}",MediaType.APPLICATION_JSON));
        server.expect(requestTo(API)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        mvc.perform(post("/briefing").with(csrf()).with(TestStaff.signedIn()).param("source","사용자 조작"))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;")));
        mvc.perform(post("/briefing").with(csrf()).with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(model().attribute("unavailable",true))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/customers/101/repairs/72")));
        server.verify();
        db.update("UPDATE interior_cms.after_service_requests SET received_date=? WHERE id=72",day.minusDays(90));
        assertThat(show("/briefing?filter=repeat")).contains("현재 해당하는 항목이 없습니다.");
    }
}
