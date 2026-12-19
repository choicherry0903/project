package com.roofandwall.interior;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
class PageStylesIntegrationTest {
    private static final Pattern STYLE = Pattern.compile("href=\"/css/([a-z-]+)\\.css\"");
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    @BeforeEach
    void staff() { TestStaff.insertActive(jdbc); }

    @ParameterizedTest
    @CsvSource({
            "/customers, app customers history assignment tasks site",
            "/customers/detail, app customers history assignment tasks site",
            "/customers/regform, app customers tasks inquiry",
            "/inquiries, app customers inquiry",
            "/schedule, app operations schedule",
            "/workers, app work operations schedule",
            "/alerts, app work",
            "/aicounsult, app"
    })
    void usesActualPageAndNestedFragmentStyles(String path, String expected) throws Exception {
        String html = page(path);
        assertThat(html).contains("/js/navigation.js");
        assertThat(styles(html)).containsExactly(expected.split(" "));
    }

    @Test
    void loadsAdminAnalysisStylesOnlyForAnalysis() throws Exception {
        jdbc.update("UPDATE interior_cms.staff_accounts SET role='ADMIN' WHERE id=1");
        assertThat(styles(page("/finance/analytics"))).containsExactly("app", "analytics", "performance", "analysis-operations");
        assertThat(styles(page("/finance"))).containsExactly("app", "repair-finance", "report");
        assertThat(styles(page("/customers"))).doesNotContain("analytics", "report", "costs");
    }

    @Test
    void keepsLoginAndDashboardIndependentOfPageNavigation() throws Exception {
        String login = mvc.perform(get("/login")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        // 홈 CSS는 낮은 우선순위로만 예열하고 로그인 화면에는 적용하지 않는다.
        assertThat(styles(login)).containsExactly("app", "work", "dashboard");
        assertThat(login).contains("rel=\"prefetch\" as=\"style\" href=\"/css/work.css\"",
                "rel=\"prefetch\" as=\"style\" href=\"/css/dashboard.css\"")
                .containsOnlyOnce("rel=\"stylesheet\"");
        assertThat(login).doesNotContain("/js/navigation.js");
        String home = page("/home");
        assertThat(home).contains("/js/dashboard.js").doesNotContain("/js/navigation.js");
        assertThat(styles(home)).contains("dashboard").doesNotContain("customers", "schedule", "report");
    }

    private String page(String path) throws Exception {
        return mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static java.util.List<String> styles(String html) {
        return STYLE.matcher(html).results().map(match -> match.group(1)).toList();
    }
}
