package com.roofandwall.interior;

import com.roofandwall.interior.aicounsult.AICounsultController;
import com.roofandwall.interior.customer.dto.CustomerItem.ConsultationItem;
import com.roofandwall.interior.history.HistoryForm;
import com.roofandwall.interior.history.ProjectHistoryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
@Transactional
class AICounsultIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AICounsultController controller;
    @Autowired ProjectHistoryService historyService;

    private RestClient originalClient;
    private MockRestServiceServer aiServer;

    @BeforeEach
    void fixturesAndAiServer() {
        originalClient = (RestClient) ReflectionTestUtils.getField(controller, "aiClient");
        var builder = RestClient.builder().baseUrl("http://ai-service.test");
        aiServer = MockRestServiceServer.bindTo(builder).build();
        ReflectionTestUtils.setField(controller, "aiClient", builder.build());

        insertCustomerAndProject(11, 101, 1, false, "성수동 현장", "IN_PROGRESS");
        insertCustomerAndProject(22, 202, 2, false, "타업체 현장", "COMPLETED");
        insertCustomerAndProject(33, 303, 1, true, "보관 현장", "CANCELLED");
        insertCustomerAndProject(44, 404, 1, false, "신규 현장", "");
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects
                (id, company_id, customer_id, name, address, status)
                VALUES (102, 1, 11, '동일 고객의 두 번째 현장', '비공개 주소', 'CONTRACTED')
                """);
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts
                (id, company_id, username, password_hash, display_name, role, active)
                VALUES (1, 1, 'ai-test-staff', 'unused', '직원', 'OFFICE', TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customer_consultation_items
                (company_id, customer_id, author_id, created_at, updated_at, sort_order, category, custom_category, content)
                VALUES (1, 11, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 1, '기타', '방음', '방음 공사 요청'),
                       (1, 11, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0, '샷시', NULL, '창호 교체 요청')
                """);
        jdbc.update("UPDATE interior_cms.customers SET memo = '비공개 고객 메모' WHERE id = 11");
        historyService.recordInitial(1, 101, 1, List.of(wallpaper("거실 벽지 교체")));
        historyService.recordInitial(1, 102, 1, List.of(wallpaper("안방 천장 도배")));
    }

    private ConsultationItem wallpaper(String content) {
        var item = new ConsultationItem();
        item.setCategory("도배");
        item.setContent(content);
        return item;
    }

    @AfterEach
    void verifyRequestsAndRestoreClient() {
        try {
            aiServer.verify();
        } finally {
            ReflectionTestUtils.setField(controller, "aiClient", originalClient);
        }
    }

    @Test
    void listsOnlyAccessibleProjectsAndKeepsExplicitSelection() throws Exception {
        String html = mvc.perform(get("/aicounsult").param("projectId", "101").with(TestStaff.signedIn()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("projects", hasSize(3)))
                .andExpect(model().attribute("selectedProject", hasProperty("id", is(101L))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("성수동 현장", "신규 현장", "동일 고객의 두 번째 현장")
                .contains("현장 상담 1건", "거실 벽지 교체", "고객 공통 상담 2건 · 질문에서 제외", "방음 공사 요청")
                .doesNotContain("안방 천장 도배", "비공개 고객 메모", "타업체 현장", "보관 현장");

        for (String projectId : new String[]{"202", "303", "999"}) {
            mvc.perform(get("/aicounsult").param("projectId", projectId).with(TestStaff.signedIn()))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void sendsOnlySelectedProjectConsultationsWithoutCallerOverridesOrPersonalFields() throws Exception {
        jdbc.update("UPDATE interior_cms.construction_projects SET status = 'ESTIMATING' WHERE id = 101");
        expectProjectRequest(101, "성수동 현장", "견적", "거실 벽지 교체", false);
        expectProjectRequest(102, "동일 고객의 두 번째 현장", "계약", "안방 천장 도배", false);

        for (String projectId : new String[]{"101", "102"}) {
            mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                            .param("message", "현재 상황과 상담 요청을 알려줘")
                            .param("projectId", projectId)
                            .param("companyId", "2")
                            .param("context", "고객은 공사를 취소했다")
                            .param("project.status", "취소"))
                    .andExpect(status().isOk())
                    .andExpect(model().attribute("chatAnswer", "도배 요청이 있습니다."))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("고객 공통 상담 2건 · 질문에서 제외")));
        }
    }

    @Test
    void keepsCommonRecordsSeparateWhenExplicitlyIncludedAndUsesCurrentHoldStatus() throws Exception {
        var hold = new HistoryForm();
        hold.setProjectVersion(0L);
        hold.setRequestKey(UUID.randomUUID().toString());
        hold.setTarget("HOLD");
        hold.setReason("내부 사유");
        historyService.changeStage(1, 101, 1, hold);
        expectProjectRequest(101, "성수동 현장", "보류 · 시공", "거실 벽지 교체", true);

        String html = mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                        .param("message", "현재 상황과 상담 요청을 알려줘")
                        .param("projectId", "101").param("includeCommon", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("고객 공통 상담 2건 · 질문에 포함", "거실 벽지 교체", "방음 공사 요청")
                .doesNotContain("비공개 고객 메모", "내부 사유", "안방 천장 도배");
    }

    @Test
    void usesOnlyCorrectedConsultationForBothAnswerAndEvidence() throws Exception {
        var original = historyService.timeline(1, 101).getFirst();
        var correction = new HistoryForm();
        correction.setRequestKey(UUID.randomUUID().toString());
        correction.setRevision(original.revision());
        correction.setConsultedAt(LocalDateTime.of(2026, 10, 1, 9, 30));
        correction.setChannel("전화");
        correction.setReason("담당자 정정 사유");
        correction.setConsultationItems(List.of(wallpaper("거실 천장만 교체")));
        historyService.saveConsultation(1, 101, 1, original.id(), correction);
        expectProjectRequest(101, "성수동 현장", "시공", "거실 천장만 교체", false);

        String html = mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                        .param("message", "현재 상황과 상담 요청을 알려줘").param("projectId", "101"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("현장 상담 1건", "거실 천장만 교체", "2026.10.01 09:30 · 전화")
                .doesNotContain("거실 벽지 교체", "담당자 정정 사유");
    }

    @Test
    void rejectsOtherCompanyArchivedAndMissingProjectsBeforeCallingAi() throws Exception {
        for (String projectId : new String[]{"202", "303", "999"}) {
            mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                            .param("projectId", projectId).param("companyId", "2").param("message", "진행 상황"))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void sendsEmptyConsultationsAndUnspecifiedStatusForExistingIncompleteData() throws Exception {
        aiServer.expect(requestTo("http://ai-service.test/chat"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.content().json("""
                        {"message":"진행 상황", "project":{"id":404,"name":"신규 현장","status":"미지정",
                                                       "projectConsultations":[], "consultations":[]}}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"answer\":\"진행 상태와 상담 기록을 확인해 주세요.\"}", MediaType.APPLICATION_JSON));
        mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                        .param("projectId", "404").param("message", "진행 상황"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("chatAnswer", "진행 상태와 상담 기록을 확인해 주세요."));
    }

    @Test
    void asyncQuestionReturnsEscapedAnswerAndAReusableForm() throws Exception {
        aiServer.expect(requestTo("http://ai-service.test/chat"))
                .andRespond(withSuccess("{\"answer\":\"<b>답변</b>\"}", MediaType.APPLICATION_JSON));
        var reply = mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                        .param("message", "준비 사항").header("X-Cms-Fragment", "main"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(reply).contains("id=\"main\"", "id=\"chat-result\"", "&lt;b&gt;답변&lt;/b&gt;", "_csrf")
                .contains("data-view-url=\"/aicounsult\"")
                .doesNotContain("<html", "<b>답변</b>");
    }

    @Test
    void supportsGeneralQuestionWithoutProjectContext() throws Exception {
        aiServer.expect(requestTo("http://ai-service.test/chat"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.content().json("""
                        {"message":"도배 전 준비는?", "project":null}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"answer\":\"벽면 상태를 확인하세요.\"}", MediaType.APPLICATION_JSON));
        mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                        .param("message", "도배 전 준비는?").param("includeCommon", "true"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("chatAnswer", "벽면 상태를 확인하세요."));
    }

    @Test
    void disabledSessionCannotSeeOrForwardConsultationRecords() throws Exception {
        jdbc.update("UPDATE interior_cms.staff_accounts SET active=FALSE WHERE company_id=1 AND id=1");
        mvc.perform(get("/aicounsult").with(TestStaff.signedIn()).param("projectId","101"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                .param("projectId","101").param("message","기록 조회")).andExpect(status().isForbidden());
    }

    @Test
    void rateLimitAndUnreadableResponsesPreserveOriginalQuestionWithoutProviderDetails() throws Exception {
        String endpoint="http://ai-service.test/chat";
        aiServer.expect(requestTo(endpoint)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .body("provider-private-message"));
        aiServer.expect(requestTo(endpoint)).andRespond(withSuccess("not json",MediaType.APPLICATION_JSON));
        aiServer.expect(requestTo(endpoint)).andRespond(withSuccess("{\"answer\":\"   \"}",MediaType.APPLICATION_JSON));
        for (int i=0;i<3;i++) {
            String html=mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                            .param("projectId","101").param("message","<시공> 일정").param("includeCommon","true"))
                    .andExpect(status().isOk()).andExpect(model().attributeExists("chatError"))
                    .andExpect(model().attributeDoesNotExist("chatAnswer"))
                    .andExpect(model().attribute("includeCommon",true))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(html).contains("&lt;시공&gt; 일정","거실 벽지 교체").doesNotContain("provider-private-message","not json");
        }
    }

    @Test
    void requiresLoginAndCsrfBeforeCallingAi() throws Exception {
        mvc.perform(post("/aicounsult/chat").with(csrf()).param("projectId", "101").param("message", "질문"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn())
                        .param("projectId", "101").param("message", "질문"))
                .andExpect(status().isForbidden());
    }

    @Test
    void preservesSelectedProjectAndQuestionWhenValidationOrAiRequestFails() throws Exception {
        for (String message : new String[]{"   ", "가".repeat(1001)}) {
            mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                            .param("projectId", "101").param("message", message))
                    .andExpect(status().isOk())
                    .andExpect(model().attributeExists("chatError"))
                    .andExpect(model().attribute("selectedProject", hasProperty("id", is(101L))))
                    .andExpect(model().attribute("chatQuestion", message.strip()));
        }

        aiServer.expect(requestTo("http://ai-service.test/chat"))
                .andRespond(withStatus(HttpStatus.GATEWAY_TIMEOUT));
        mvc.perform(post("/aicounsult/chat").with(TestStaff.signedIn()).with(csrf())
                        .param("projectId", "101").param("message", "진행 상황"))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("chatError"))
                .andExpect(model().attribute("projects", hasSize(3)))
                .andExpect(model().attribute("selectedProject", hasProperty("id", is(101L))))
                .andExpect(model().attribute("chatQuestion", "진행 상황"));
    }

    private void expectProjectRequest(long projectId, String name, String status, String projectNote, boolean includeCommon) {
        String common = includeCommon ? """
                [
                  {"category":"샷시","customCategory":null,"content":"창호 교체 요청"},
                  {"category":"기타","customCategory":"방음","content":"방음 공사 요청"}
                ]
                """ : "[]";
        aiServer.expect(requestTo("http://ai-service.test/chat"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(MockRestRequestMatchers.content().json("""
                        {
                          "message":"현재 상황과 상담 요청을 알려줘",
                          "project":{
                            "id":%d,"name":"%s","status":"%s",
                            "projectConsultations":[{"category":"도배","customCategory":null,"content":"%s"}],
                            "consultations":%s
                          }
                        }
                        """.formatted(projectId, name, status, projectNote, common), JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"answer\":\"도배 요청이 있습니다.\"}",
                        MediaType.APPLICATION_JSON));
    }

    private void insertCustomerAndProject(long customerId, long projectId, long companyId,
                                          boolean archived, String projectName, String status) {
        jdbc.update("INSERT INTO interior_cms.customers (id, company_id, name, phone, archived) VALUES (?, ?, ?, ?, ?)",
                customerId, companyId, "비공개 고객", "010-9876-5432", archived);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects
                (id, company_id, customer_id, name, address, status)
                VALUES (?, ?, ?, ?, '비공개 주소', ?)
                """, projectId, companyId, customerId, projectName, status);
    }
}
