package com.roofandwall.interior;

import com.roofandwall.interior.assignment.AssignmentService;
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
class AssignmentIntegrationTest {
    private static final String PROJECT = "/customers/101/assign";
    private static final String INQUIRY = "/inquiries/51/assign";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AssignmentService service;

    @BeforeEach
    void fixtures() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts
                    (id, company_id, username, password_hash, display_name, role, active)
                VALUES (1, 1, 'admin', 'unused', '변경직원', 'OFFICE', TRUE),
                       (2, 1, 'sales', 'unused', '이영업', 'OFFICE', TRUE),
                       (3, 1, 'site', 'unused', '김현장', 'OFFICE', TRUE),
                       (4, 1, 'retired', 'unused', '퇴사직원', 'OFFICE', FALSE),
                       (5, 2, 'outside', 'unused', '타사직원', 'OFFICE', TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id, company_id, name, phone, archived)
                VALUES (11, 1, '기존 고객', '01012340000', FALSE),
                       (12, 1, '보관 고객', '01012340001', TRUE),
                       (13, 2, '타사 고객', '01012340002', FALSE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id, company_id, customer_id, name, address, status)
                VALUES (101, 1, 11, '거실', '주소1', 'CONSULTATION'),
                       (102, 1, 11, '주방', '주소2', 'CONSULTATION'),
                       (103, 1, 12, '보관', '주소3', 'CONSULTATION'),
                       (104, 2, 13, '타사', '주소4', 'CONSULTATION')
                """);
        jdbc.update("""
                INSERT INTO interior_cms.quick_inquiries (id, company_id, customer_id, project_id, author_id, request_key)
                VALUES (51, 1, 11, NULL, 1, 'open'), (52, 1, 11, 102, 1, 'converted'),
                       (53, 1, 12, NULL, 1, 'archived'), (54, 2, 13, NULL, 5, 'other')
                """);
    }

    @Test
    void salesApplyAcrossProjectsAndSiteAssignmentsStayLocal() throws Exception {
        String form = mvc.perform(get(PROJECT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(form).contains("미배정", "이영업", "김현장", "_csrf").doesNotContain("타사직원", "퇴사직원");
        mvc.perform(change(0, -1, 2, 3)).andExpect(redirectedUrl(PROJECT));
        var first = service.forProject(1, 101);
        var second = service.forProject(1, 102);
        assertThat(first.salesId()).isEqualTo(2);
        assertThat(first.siteManagerId()).isEqualTo(3);
        assertThat(second.salesId()).isEqualTo(2);
        assertThat(second.siteManagerId()).isNull();
        String summary = mvc.perform(get("/customers?projectId=101").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(summary).contains("이영업", "김현장", PROJECT);
        mvc.perform(change(1, 0, 2, 3)).andExpect(redirectedUrl(PROJECT));
        mvc.perform(change(1, 0, 3, 2)).andExpect(redirectedUrl(PROJECT));
        mvc.perform(change(2, 1, 0, 0)).andExpect(redirectedUrl(PROJECT));
        assertThat(service.forProject(1, 101).siteManagerId()).isNull();
        assertThat(service.forProject(1, 102).salesId()).isNull();
        String history = mvc.perform(get(PROJECT).with(TestStaff.signedIn()))
                .andExpect(model().attribute("changes", hasSize(6)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(history).contains("영업 담당 배정", "현장 담당 재배정", "영업 담당 해제", "현장 담당 해제",
                "김현장 → 이영업", "변경직원");
        mvc.perform(get("/customers/102/assign").with(TestStaff.signedIn()))
                .andExpect(model().attribute("changes", hasSize(3)));
    }

    @Test
    void keepsBothOriginalAssignmentsWhenEitherVersionIsStale() throws Exception {
        jdbc.update("UPDATE interior_cms.customers SET manager_id = 2 WHERE id = 11");
        service.recordInitial(1, 11, 101L, 2L, 3L, 1);
        mvc.perform(change(0, -1, 1, 1)).andExpect(model().attributeExists("assignmentError"));
        mvc.perform(change(1, 0, 1, 1)).andExpect(model().attributeExists("assignmentError"));
        assertThat(service.forProject(1, 101).siteManagerId()).isEqualTo(3);
        assertThat(service.forProject(1, 101).salesId()).isEqualTo(2);
        assertThat(changes()).isEqualTo(2);
    }

    @Test
    void rejectsUnavailableStaffAndInaccessibleTargetsBeforeWriting() throws Exception {
        for (long employee : new long[]{4, 5, 99}) {
            mvc.perform(change(0, -1, 2, employee)).andExpect(model().attributeExists("assignmentError"));
            mvc.perform(change(0, -1, employee, 3)).andExpect(model().attributeExists("assignmentError"));
        }
        for (String path : new String[]{"/customers/103/assign", "/customers/104/assign",
                "/inquiries/52/assign", "/inquiries/53/assign", "/inquiries/54/assign"}) {
            mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isNotFound());
            var request = post(path).with(TestStaff.signedIn()).with(csrf())
                    .param("salesId", "2").param("customerVersion", "0");
            if (path.startsWith("/customers")) request.param("siteManagerId", "3").param("assignmentVersion", "-1");
            mvc.perform(request).andExpect(status().isNotFound());
        }
        mvc.perform(post(PROJECT).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        assertThat(changes()).isZero();
        assertThat(service.forProject(1, 101).salesId()).isNull();
    }

    @Test
    void inquiryOffersOnlySharedSalesUntilConverted() throws Exception {
        String form = mvc.perform(get(INQUIRY).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(form).contains("영업 담당", "/inquiries/51").doesNotContain("siteManagerId");
        mvc.perform(post(INQUIRY).with(TestStaff.signedIn()).with(csrf())
                        .param("salesId", "2").param("customerVersion", "0").param("siteManagerId", "3"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(INQUIRY).with(TestStaff.signedIn()).with(csrf())
                        .param("salesId", "2").param("customerVersion", "0"))
                .andExpect(redirectedUrl(INQUIRY));
        assertThat(service.forProject(1, 101).salesId()).isEqualTo(2);
        jdbc.update("UPDATE interior_cms.quick_inquiries SET project_id=101 WHERE id=51");
        mvc.perform(post(INQUIRY).with(TestStaff.signedIn()).with(csrf())
                        .param("salesId", "0").param("customerVersion", "1"))
                .andExpect(status().isNotFound());
        assertThat(changes()).isEqualTo(1);
    }

    private MockHttpServletRequestBuilder change(int customerVersion, int siteVersion, long sales, long site) {
        return post(PROJECT).with(TestStaff.signedIn()).with(csrf())
                .param("customerVersion", Integer.toString(customerVersion))
                .param("assignmentVersion", Integer.toString(siteVersion))
                .param("salesId", Long.toString(sales)).param("siteManagerId", Long.toString(site));
    }

    private int changes() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.assignment_history", Integer.class);
    }
}
