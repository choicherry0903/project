package com.roofandwall.interior;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.history.ProjectHistoryService;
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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
@Transactional
class ProjectHistoryIntegrationTest {
    private static final String NEW = "/customers/71/consultations/new";
    private static final String STAGE = "/customers/71/stage";
    private static final String DETAIL = "/customers?projectId=71";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ProjectHistoryService history;
    @Autowired CustomerQueryService customers;

    @BeforeEach
    void seed() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts
                    (id, company_id, username, password_hash, display_name, role, active)
                VALUES (1, 1, 'office-one', 'unused', '최초 담당자', 'OFFICE', TRUE),
                       (2, 1, 'office-two', 'unused', '정정 담당자', 'OFFICE', TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id, company_id, name, phone, archived)
                VALUES (71, 1, '고객', '010-1234-5678', FALSE),
                       (72, 1, '보관 고객', '010-2234-1234', TRUE),
                       (73, 2, '타사 고객', '010-3333-2222', FALSE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id, company_id, customer_id, name, address, status)
                VALUES (71, 1, 71, '첫 현장', '서울', 'CONSULTATION'),
                       (72, 1, 71, '다른 현장', '충남', 'IN_PROGRESS'),
                       (73, 1, 72, '보관 현장', '부산', 'COMPLETED'),
                       (74, 2, 73, '타사 현장', '춘천', 'ESTIMATING')
                """);
    }

    @Test
    void groupTradesPreserveOriginalAndRejectConflictingCorrections() throws Exception {
        mvc.perform(get(NEW).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("상담 저장")))
                .andExpect(content().string(containsString("_csrf")));
        String key = UUID.randomUUID().toString();
        for (int n = 0; n < 2; n++) {
            mvc.perform(contact(NEW, key, "원문 <벽>")
                            .param("consultationItems[1].category", "기타")
                            .param("consultationItems[1].customCategory", "방음")
                            .param("consultationItems[1].content", "안방만"))
                    .andExpect(redirectedUrl(DETAIL));
        }
        var events = history.timeline(1, 71);
        assertThat(events).hasSize(1);
        var first = events.getFirst();
        assertThat(first.isConsultation()).isTrue();
        assertThat(first.whenLabel()).isEqualTo("2025.06.12 10:30");
        assertThat(first.channel()).isEqualTo("전화");
        assertThat(first.items()).hasSize(2);
        assertThat(first.items().getLast().getCustomCategory()).isEqualTo("방음");
        assertThat(history.timeline(1, 72)).isEmpty();
        assertThat(history.timeline(2, 71)).isEmpty();
        String correct = "/customers/71/consultations/" + first.id() + "/correct";
        mvc.perform(get(correct).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("원문 &lt;벽&gt;")))
                .andExpect(content().string(containsString("2025-06-12T10:30")));
        mvc.perform(get(correct.replace("/71/", "/72/")).with(TestStaff.signedIn()))
                .andExpect(status().isNotFound());
        mvc.perform(contact(correct, UUID.randomUUID().toString(), "정정본").param("revision", "0"))
                .andExpect(model().hasErrors());
        var colleague = new StaffPrincipal(2, 1, "office-two", "unused", "정정 담당자", "OFFICE", true);
        mvc.perform(contact(correct, UUID.randomUUID().toString(), "정정본").with(user(colleague))
                        .param("revision", "0").param("reason", "실측 결과 반영"))
                .andExpect(redirectedUrl(DETAIL));
        mvc.perform(contact(correct, UUID.randomUUID().toString(), "다른 초안")
                        .param("revision", "0").param("reason", "동시 수정"))
                .andExpect(model().hasErrors()).andExpect(content().string(containsString("다른 초안")));
        var latest = history.timeline(1, 71).getFirst();
        assertThat(latest.author()).isEqualTo("최초 담당자");
        assertThat(latest.versions()).hasSize(2);
        assertThat(latest.versions().getFirst().items().getFirst().getContent()).isEqualTo("원문 <벽>");
        assertThat(latest.versions().getLast().author()).isEqualTo("정정 담당자");
        assertThat(latest.items().getFirst().getContent()).isEqualTo("정정본");
        mvc.perform(get(DETAIL).with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(content().string(containsString("실측 결과 반영")))
                .andExpect(content().string(containsString("원문 &lt;벽&gt;")));
    }

    @Test
    void changedContentStageOrReasonNeverGetsASuccessfulReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(contact(NEW,key,"기존 상담")).andExpect(redirectedUrl(DETAIL));
        mvc.perform(contact(NEW,key,"다른 약속")).andExpect(model().hasErrors())
                .andExpect(content().string(containsString("다른 약속")))
                .andExpect(content().string(containsString("이번 입력은 저장되지 않았습니다")));
        mvc.perform(stage("0","CANCELLED",key).param("reason","기존 상담과 다른 요청"))
                .andExpect(model().hasErrors());

        String stageKey = UUID.randomUUID().toString();
        mvc.perform(stage("0","SURVEY_SCHEDULED",stageKey).param("reason","방문 요청"))
                .andExpect(redirectedUrl(DETAIL));
        mvc.perform(stage("0","CANCELLED",stageKey).param("reason","방문 요청"))
                .andExpect(model().hasErrors());
        mvc.perform(stage("0","SURVEY_SCHEDULED",stageKey).param("reason","새로운 사유"))
                .andExpect(model().hasErrors()).andExpect(content().string(containsString("새로운 사유")));
        assertThat(customers.requireDetail(1,71).getStatus()).isEqualTo("SURVEY_SCHEDULED");
        assertThat(history.timeline(1,71)).hasSize(2);
    }

    @Test
    void stageTransitionsHoldResumeCancelAndKeepSiblingSiteVisible() throws Exception {
        mvc.perform(get(STAGE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("현장 확인 예정")));
        String key = UUID.randomUUID().toString();
        for (int n = 0; n < 2; n++) {
            mvc.perform(stage("0", "SURVEY_SCHEDULED", key).param("reason", "실측 예약"))
                    .andExpect(redirectedUrl(DETAIL));
        }
        mvc.perform(stage("1", "HOLD", UUID.randomUUID().toString()).param("reason", "고객 일정 변경"))
                .andExpect(redirectedUrl(DETAIL));
        var held = customers.requireDetail(1, 71);
        assertThat(held.isOnHold()).isTrue();
        assertThat(held.getHoldReason()).isEqualTo("고객 일정 변경");
        assertThat(held.getStatus()).isEqualTo("SURVEY_SCHEDULED");
        mvc.perform(stage("2", "RESUME", UUID.randomUUID().toString()).param("reason", "일정 재확인"))
                .andExpect(redirectedUrl(DETAIL));
        var resumed = customers.requireDetail(1, 71);
        assertThat(resumed.isOnHold()).isFalse();
        assertThat(resumed.getHoldReason()).isNull();
        mvc.perform(stage("3", "CANCELLED", UUID.randomUUID().toString()).param("reason", "해당 현장만 취소"))
                .andExpect(redirectedUrl(DETAIL));
        assertThat(customers.requireDetail(1, 71).getStatus()).isEqualTo("CANCELLED");
        assertThat(customers.requireDetail(1, 72).getStatus()).isEqualTo("IN_PROGRESS");
        var events = history.timeline(1, 71);
        assertThat(events).hasSize(4);
        assertThat(events.getFirst().isConsultation()).isFalse();
        assertThat(events.getFirst().reason()).isEqualTo("해당 현장만 취소");
        mvc.perform(get(DETAIL).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("일정 재확인")));
        mvc.perform(stage("0", "ESTIMATING", UUID.randomUUID().toString()).param("reason", "오래된 화면"))
                .andExpect(model().hasErrors());
        assertThat(history.timeline(1, 71)).hasSize(4);
    }

    @Test
    void rejectEmptyInvalidOrOutOfScopeRequests() throws Exception {
        mvc.perform(contact(NEW, UUID.randomUUID().toString(), "  ")).andExpect(model().hasErrors());
        mvc.perform(stage("0", "HOLD", UUID.randomUUID().toString())).andExpect(model().hasErrors());
        for (var path : new String[]{STAGE, NEW}) {
            mvc.perform(post(path).with(TestStaff.signedIn())).andExpect(status().isForbidden());
            for (String site : new String[]{"73", "74", "999"}) {
                mvc.perform(post(path.replace("71", site)).with(TestStaff.signedIn()).with(csrf()))
                        .andExpect(status().isNotFound());
            }
        }
        mvc.perform(stage("0", "UNDEFINED", UUID.randomUUID().toString()).param("reason", "유효하지 않은 단계"))
                .andExpect(model().hasErrors());
        assertThat(history.timeline(1, 71)).isEmpty();
    }

    private MockHttpServletRequestBuilder contact(String path, String key, String content) {
        return post(path).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                .param("channel", "전화").param("consultedAt", "2025-06-12T10:30")
                .param("consultationItems[0].category", "도배")
                .param("consultationItems[0].content", content);
    }

    private MockHttpServletRequestBuilder stage(String version, String target, String key) {
        return post(STAGE).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                .param("projectVersion", version).param("target", target);
    }
}
