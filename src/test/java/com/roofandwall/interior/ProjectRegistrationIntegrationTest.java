package com.roofandwall.interior;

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

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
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
class ProjectRegistrationIntegrationTest {
    private static final String REGISTER = "/customers/insertCustomer";
    private static final String ADD = "/customers/901/projects/new";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ProjectHistoryService history;

    @BeforeEach
    void fixtures() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts
                (id, company_id, username, password_hash, display_name, role, active)
                VALUES (1, 1, 'new-project-staff', 'unused', '직원', 'OFFICE', TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id, company_id, name, phone, archived)
                VALUES (801, 1, '기존 고객', '010-1234-5678', FALSE),
                       (802, 2, '다른 업체 고객', '01012345678', FALSE),
                       (803, 1, '보관 고객', '01012345678', TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id, company_id, customer_id, name, address, status)
                VALUES (901, 1, 801, '기존 주택', '서울', 'IN_PROGRESS'),
                       (902, 2, 802, '다른 업체 현장', '인천', 'CONSULTATION'),
                       (903, 1, 803, '숨긴 현장', '대구', 'CONSULTATION'),
                       (904, 1, 801, '기존 상가', '수원', 'COMPLETED')
                """);
    }

    @Test
    void addingProjectInvalidatesAnEarlierArchiveConfirmation() throws Exception {
        mvc.perform(get("/customers/901/delete").with(TestStaff.signedIn()))
                .andExpect(model().attribute("linkedSites", hasSize(2)));
        mvc.perform(post(ADD).with(TestStaff.signedIn()).with(csrf()).param("requestKey", UUID.randomUUID().toString())
                        .param("projectName", "새 현장").param("siteAddress", "수원"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/customers/901/delete").with(TestStaff.signedIn()).with(csrf())
                        .param("projectVersion", "0").param("customerVersion", "0").param("confirmed", "true"))
                .andExpect(model().hasErrors()).andExpect(model().attribute("linkedSites", hasSize(3)));
        assertThat(jdbc.queryForObject("SELECT archived FROM interior_cms.customers WHERE id=801", Boolean.class)).isFalse();
    }

    @Test
    void checksPhoneAloneAndGroupsOnlyVisibleProjectsByCustomer() throws Exception {
        String html = mvc.perform(post(REGISTER).with(TestStaff.signedIn()).with(csrf())
                        .param("checkPhone", "true").param("customerPhone", "010 1234 5678"))
                .andExpect(status().isOk()).andExpect(model().hasNoErrors())
                .andExpect(model().attribute("matchingCustomers", hasSize(1)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("기존 고객", "기존 주택", "기존 상가", "/customers?projectId=901",
                        "/customers?projectId=904", "/customers/904/projects/new", "별도 고객으로 등록")
                .doesNotContain("다른 업체 고객", "보관 고객", "다른 업체 현장", "숨긴 현장");
        assertThat(projectCount()).isEqualTo(4);
    }

    @Test
    void duplicateIsCheckedAgainAtSaveAndExplicitSeparateRegistrationIsIdempotent() throws Exception {
        String key = UUID.randomUUID().toString();
        String html = mvc.perform(newCustomer(key).param("separatePhone", "01011112222"))
                .andExpect(status().isOk()).andExpect(model().attribute("matchingCustomers", hasSize(1)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("새 고객", "새 현장", "상담 초안", key, "name=\"separatePhone\"");
        assertThat(projectCount()).isEqualTo(4);

        mvc.perform(newCustomer(key).param("separatePhone", "01012345678"))
                .andExpect(redirectedUrl("/customers"));
        mvc.perform(newCustomer(key)).andExpect(redirectedUrl("/customers"));
        assertThat(projectCount()).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.customers WHERE name = '새 고객'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void preparationPreservesProjectAndConsultationWithoutChangingCustomerOrSaving() throws Exception {
        String key = UUID.randomUUID().toString();
        String html = mvc.perform(withDraft(ADD, key).param("prepare", "true")
                        .param("customerName", "입력한 이름"))
                .andExpect(status().isOk()).andExpect(view().name("customer/project-registration"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("기존 고객", "010-1234-5678", "새 현장", "상담 초안", key, "_csrf")
                .doesNotContain("입력한 이름");
        assertThat(projectCount()).isEqualTo(4);
    }

    @Test
    void rejectsReusingAnAddedProjectKeyForAnotherAddressOrSeparateCustomer() throws Exception {
        String key=UUID.randomUUID().toString();
        mvc.perform(withDraft(ADD,key)).andExpect(status().is3xxRedirection());
        var changed=mvc.perform(withDraft(ADD,key).with(r -> {
                    r.setParameter("siteAddress","다른 주소");
                    return r;
                })).andExpect(status().isOk()).andExpect(model().hasErrors())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(changed).contains("이번 입력은 저장되지 않았습니다","다른 주소");
        mvc.perform(newCustomer(key).param("separatePhone","01012345678")).andExpect(model().hasErrors());
        assertThat(projectCount()).isEqualTo(5);
    }

    @Test
    void addsOneProjectAndOneProjectSpecificConsultationOnlyForThePathCustomer() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(withDraft(ADD, key).param("companyId", "2").param("customerId", "802")
                        .param("customerName", "변조").param("status", "COMPLETED"))
                .andExpect(status().is3xxRedirection());
        long id = jdbc.queryForObject("""
                SELECT id FROM interior_cms.construction_projects
                WHERE company_id = 1 AND customer_id = 801 AND status = 'CONSULTATION' AND request_key = ?
                """, Long.class, key);
        mvc.perform(withDraft(ADD, key)).andExpect(redirectedUrl("/customers?projectId=" + id));
        assertThat(projectCount()).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT name FROM interior_cms.customers WHERE id = 801",
                String.class)).isEqualTo("기존 고객");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.customer_consultation_items WHERE customer_id = 801",
                Integer.class)).isZero();
        assertThat(history.timeline(1, 901)).isEmpty();
        assertThat(history.timeline(1, id)).singleElement().satisfies(entry ->
                assertThat(entry.items().getFirst().getContent()).isEqualTo("상담 초안"));
    }

    @Test
    void validatesProjectAndAcceptsAnEmptyInitialConsultation() throws Exception {
        String html = mvc.perform(get(ADD).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("기존 고객", "기존 주택", "name=\"requestKey\"", "name=\"projectName\"",
                "name=\"siteAddress\"", "consultationItems[0].content");
        String key = UUID.randomUUID().toString();
        mvc.perform(post(ADD).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key))
                .andExpect(status().isOk()).andExpect(model().attributeHasFieldErrors("form", "projectName", "siteAddress"));
        assertThat(projectCount()).isEqualTo(4);
        mvc.perform(post(ADD).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                        .param("projectName", "추가 현장").param("siteAddress", "부산"))
                .andExpect(status().is3xxRedirection());
        assertThat(projectCount()).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.project_history",
                Integer.class)).isZero();
    }

    @Test
    void rejectsHiddenMissingAndOtherCompanySourcesAndRequiresCsrf() throws Exception {
        for (int id : new int[]{902, 903, 999}) {
            String url = "/customers/" + id + "/projects/new";
            mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isNotFound());
            mvc.perform(withDraft(url, UUID.randomUUID().toString())).andExpect(status().isNotFound());
        }
        mvc.perform(post(ADD).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        assertThat(projectCount()).isEqualTo(4);
    }

    private MockHttpServletRequestBuilder newCustomer(String key) {
        return withDraft(REGISTER, key).param("customerName", "새 고객").param("customerPhone", "01012345678");
    }

    private MockHttpServletRequestBuilder withDraft(String path, String key) {
        return post(path).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                .param("projectName", "새 현장").param("siteAddress", "서울 2층")
                .param("consultationItems[0].category", "타일").param("consultationItems[0].content", "상담 초안");
    }

    private int projectCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.construction_projects", Integer.class);
    }
}
