package com.roofandwall.interior;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.transaction.annotation.Transactional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 전체 앱을 기동해 템플릿 렌더링과 화면 전용 범위를 확인한다. 외부 DB/API는 필요 없다. */
@SpringBootTest
@org.springframework.test.context.ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
class ScreenScaffoldIntegrationTest {
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void staff() { TestStaff.insertActive(jdbc); }

    @Autowired
    private MockMvc mvc;

    @Test
    void rootOpensWorkDashboard() throws Exception {
        mvc.perform(get("/").with(TestStaff.signedIn()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/home"));
    }

    @ParameterizedTest
    @CsvSource({
            "/customers, customer/customer-list, 고객",
            "/customers/detail, customer/customer-detail, 고객 상세",
            "/aicounsult, ai-counsult/ai-counsult, AI 상담 정리"
    })
    void rendersThreeScreensWithSharedNavigation(String path, String view, String title) throws Exception {
        String html = mvc.perform(get(path).with(TestStaff.signedIn()))
                .andExpect(status().isOk())
                .andExpect(view().name(view))
                .andExpect(content().string(containsString("<h1>" + title + "</h1>")))
                .andExpect(content().string(containsString("지붕과벽")))

                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        String navigation = html.substring(html.indexOf("<nav"), html.indexOf("</nav>"));
        assertThat(navigation).containsSubsequence("href=\"/aicounsult\"", "href=\"/customers\"", "href=\"/customers/detail\"");
        assertThat(navigation).contains("href=\"/home\"", "href=\"/inquiries\"", "href=\"/alerts\"");
        assertThat(navigation).containsSubsequence("href=\"/alerts\"", "href=\"/schedule\"", "href=\"/workers\"");
        assertThat(navigation.split("<a ", -1)).hasSize(9);
        assertThat(navigation.split("aria-current=\"page\"", -1)).hasSize(2);
        assertThat(html).contains("src=\"/js/navigation.js\"").doesNotContain("th:replace", "<script>");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/projects", "/materials", "/survey", "/estimates", "/settings"})
    void oldScreensAreRemoved(String path) throws Exception {
        mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/customers", "/customers/detail", "/aicounsult"})
    void noBusinessSubmissionEndpointsExist(String path) throws Exception {
        mvc.perform(post(path).with(TestStaff.signedIn()).with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void stylesheetIsServed() throws Exception {
        mvc.perform(get("/css/app.css").with(TestStaff.signedIn()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(".app-shell")));
    }
}
