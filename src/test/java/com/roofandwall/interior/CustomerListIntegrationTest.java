package com.roofandwall.interior;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners = {
        DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class
}, inheritListeners = false)
@Transactional
class CustomerListIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void staff() { TestStaff.insertActive(jdbc); }

    @Test
    void readsJoinedProjectsNewestFirstAndEscapesCustomerInput() throws Exception {
        insertFixture(1, 1, false, "첫 번째 현장", "기존 고객", "서울 마포구", null, "CONSULTATION");
        insertFixture(2, 1, false, "두 번째 현장", "<script>alert(1)</script>", "서울 성동구", "101호", "IN_PROGRESS");

        String html = mvc.perform(get("/customers").with(TestStaff.signedIn()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("result", hasSize(2)))
                .andExpect(content().string(containsString("2건")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(html.indexOf("두 번째 현장")).isLessThan(html.indexOf("첫 번째 현장"));
        assertThat(html).contains("010-1234-5678", "서울 성동구 101호", "상담", "시공");
        assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;").doesNotContain("<script>alert(1)</script>");
        assertThat(html).doesNotContain("등록된 현장이 없습니다");
        assertThat(html).contains("href=\"/customers/detail?projectId=2\"");
    }

    @Test
    void searchesByPhoneAddressAndNameAndRetainsFiltersOnMobileAndInTable() throws Exception {
        insertFixture(101, 1, false, "마포 아파트", "김상담", "서울 마포대로", "301호", "ESTIMATING");
        insertFixture(102, 1, false, "다른 현장", "다른 이름", "부산", null, "CONSULTATION");
        insertFixture(103, 2, false, "다른 업체", "김상담", "서울 마포대로", "301호", "ESTIMATING");
        insertFixture(104, 1, true, "보관 현장", "김상담", "서울 마포대로", "301호", "ESTIMATING");
        for (String query : new String[]{"김상담", "마포 아파트", "마포대로 301호", "5678", "01012345678", "010-1234"}) {
            mvc.perform(get("/customers").with(TestStaff.signedIn()).param("q", query)
                            .param("status", "ESTIMATING").param("projectId", "101"))
                    .andExpect(status().isOk()).andExpect(model().attribute("result", hasSize(1)))
                    .andExpect(content().string(containsString("마포 아파트")))
                    .andExpect(content().string(containsString("검색 결과로")));
        }
        mvc.perform(get("/customers").with(TestStaff.signedIn()).param("view", "table").param("q", "301호"))
                .andExpect(model().attribute("result", hasSize(1)))
                .andExpect(content().string(containsString("project-row")));
        mvc.perform(get("/customers").with(TestStaff.signedIn()).param("q", "%"))
                .andExpect(model().attribute("result", hasSize(0)))
                .andExpect(content().string(containsString("일치하는 현장이 없습니다")));
        for (String id : new String[]{"103", "104", "105"})
            mvc.perform(get("/customers").with(TestStaff.signedIn()).param("projectId", id))
                    .andExpect(status().isNotFound());
    }

    @Test
    void holdFilterIsSeparateFromTheUnderlyingStage() throws Exception {
        insertFixture(1, 1, false, "실측 보류", "고객", "서울", null, "SURVEY_SCHEDULED");
        jdbc.update("UPDATE interior_cms.construction_projects SET on_hold = TRUE, hold_reason = '일정 조정' WHERE id=1");
        mvc.perform(get("/customers").with(TestStaff.signedIn()).param("status", "ON_HOLD"))
                .andExpect(model().attribute("result", hasSize(1)))
                .andExpect(content().string(containsString("일정 조정")));
        mvc.perform(get("/customers").with(TestStaff.signedIn()).param("status", "SURVEY_SCHEDULED"))
                .andExpect(model().attribute("result", hasSize(0)));
    }

    @Test
    void pagesSearchResultsAndOpensThePageContainingADirectProjectLink() throws Exception {
        for (int i = 1; i <= 31; i++) {
            insertFixture(i, 1, false, "검색 현장 " + i, "고객 " + i, "서울", null, "ESTIMATING");
        }
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status)
                VALUES (32,1,31,'검색 현장 32','서울','ESTIMATING')
                """);
        insertFixture(33, 1, true, "보관", "보관 고객", "서울", null, "ESTIMATING");
        insertFixture(34, 2, false, "타사", "타사 고객", "서울", null, "ESTIMATING");
        insertFixture(35, 1, false, "상담", "상담 고객", "서울", null, "CONSULTATION");
        String first = mvc.perform(get("/customers").param("q", "서울").param("status", "ESTIMATING")
                        .header("X-Cms-Fragment", "main").with(TestStaff.signedIn()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("result", hasSize(30)))
                .andExpect(model().attribute("page", 1))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(first).contains("id=\"main\"", "고객 31명", "현장 32건", "page=2", "다음 →")
                .doesNotContain("<html", "class=\"sidebar\"", "타사 고객", "보관 고객", "상담 고객", "data-project=\"1\"");

        mvc.perform(get("/customers").param("q", "서울").param("status", "ESTIMATING")
                        .param("view", "table").param("page", "999").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(model().attribute("page", 2))
                .andExpect(model().attribute("result", hasSize(2)))
                .andExpect(content().string(containsString("view=table")));
        mvc.perform(get("/customers?projectId=1").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(model().attribute("page", 2))
                .andExpect(content().string(containsString("aria-current=\"true\"")));
    }

    @Test
    void selectingOneProjectRendersOnlyItsAuthorizedPanel() throws Exception {
        insertFixture(101, 1, false, "마포 아파트", "김상담", "서울", null, "ESTIMATING");
        insertFixture(102, 1, false, "다른 현장", "최상담", "서울", null, "ESTIMATING");
        insertFixture(103, 2, false, "타사", "이상담", "서울", null, "ESTIMATING");
        insertFixture(104, 1, true, "보관", "박상담", "서울", null, "ESTIMATING");
        String html = mvc.perform(get("/customers?projectId=101&status=ESTIMATING&page=2")
                        .header("X-Cms-Fragment", "project-selection").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(model().attributeDoesNotExist("result", "groups"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"project-selection\"", "마포 아파트", "현장 상담 및 단계 이력",
                        "status=ESTIMATING", "page=2")
                .doesNotContain("<html", "id=\"main\"", "directory-group", "최상담", "이상담", "박상담");
        for (long id : new long[]{103, 104, 999}) {
            mvc.perform(get("/customers").param("projectId", Long.toString(id))
                            .header("X-Cms-Fragment", "project-selection").with(TestStaff.signedIn()))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void excludesOtherCompaniesAndArchivedCustomers() throws Exception {
        insertFixture(1, 2, false, "다른 업체 현장", "다른 업체 고객", "서울", null, "CONSULTATION");
        insertFixture(2, 1, true, "보관 현장", "보관 고객", "서울", null, "CONSULTATION");
        mvc.perform(get("/customers").with(TestStaff.signedIn()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("result", hasSize(0)));
    }

    @Test
    void emptyDatabaseShowsEmptyState() throws Exception {
        mvc.perform(get("/customers").with(TestStaff.signedIn()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("result", hasSize(0)))
                .andExpect(content().string(containsString("등록된 현장이 없습니다")));
    }

    @Test
    void registrationScreenHasEditableFieldsAndRequestKey() throws Exception {
        String html = mvc.perform(get("/customers/regform").with(TestStaff.signedIn()))
                .andExpect(status().isOk())
                .andExpect(view().name("customer/customer-registration"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("name=\"customerName\"", "name=\"customerPhone\"",
                "name=\"projectName\"", "name=\"siteAddress\"", "name=\"requestKey\"");
        assertThat(html).doesNotContain("type=\"submit\" disabled", "입력한 내용은 저장되지 않으며");
        assertThat(projectCount()).isZero();
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/registration-preview.html"), html);
    }

    @Test
    void registrationPostHasNoHandlerAndDoesNotSave() throws Exception {
        mvc.perform(post("/customers").with(TestStaff.signedIn()).with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                        .param("customerName", "고객")
                        .param("customerPhone", "010-1234-5678")
                        .param("projectName", "현장")
                        .param("siteAddress", "서울"))
                .andExpect(status().isMethodNotAllowed());
        assertThat(projectCount()).isZero();
    }

    private long projectCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.construction_projects", Long.class);
    }

    private void insertFixture(long id, long companyId, boolean archived, String projectName,
                               String customerName, String address, String detailAddress, String status) {
        jdbc.update("""
                INSERT INTO interior_cms.customers (id, company_id, name, phone, archived)
                VALUES (?, ?, ?, ?, ?)
                """, id, companyId, customerName, "010-1234-5678", archived);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects
                (id, company_id, customer_id, name, address, detail_address, status)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, companyId, id, projectName, address, detailAddress, status);
    }
}
