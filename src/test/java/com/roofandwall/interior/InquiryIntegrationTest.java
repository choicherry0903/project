package com.roofandwall.interior;

import com.roofandwall.interior.history.ProjectHistoryService;
import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.tasks.TaskService;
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
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
@Transactional
class InquiryIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired TaskService tasks;
    @Autowired ProjectHistoryService history;

    @BeforeEach
    void fixtures() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts
                (id, company_id, username, password_hash, display_name, role, active)
                VALUES (1, 1, 'inquiry-staff', 'unused', '접수 직원', 'OFFICE', TRUE),
                       (2, 1, 'sales-staff', 'unused', '영업 직원', 'OFFICE', TRUE),
                       (3, 2, 'elsewhere', 'unused', '타사 직원', 'OFFICE', TRUE),
                       (4, 1, 'inactive', 'unused', '비활성 직원', 'OFFICE', FALSE)
                """);
    }

    @Test
    void filteredResultsKeepTheTotalAndLimitEachPage() throws Exception {
        jdbc.update("INSERT INTO interior_cms.customers(id,company_id,name,phone,archived) VALUES(1,1,'김상담','01000000000',false)");
        for (int i = 1; i <= 31; i++) {
            jdbc.update("""
                    INSERT INTO interior_cms.quick_inquiries(company_id, customer_id, author_id, memo, request_key)
                    VALUES (1,1,1,?,?)
                    """, "현장 메모 " + i + "번", UUID.randomUUID().toString());
        }
        var first = mvc.perform(get("/inquiries").param("q", "메모").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(model().attribute("entries", hasSize(30)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(first).contains("31건", "현장 메모 31번", "1 / 2 페이지").doesNotContain("현장 메모 1번");
        var second = mvc.perform(get("/inquiries?page=2&state=open").param("q", "메모")
                        .header("X-Cms-Fragment", "main").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(model().attribute("entries", hasSize(1)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(second).contains("현장 메모 1번", "2 / 2 페이지", "state=open")
                .doesNotContain("<html", "현장 메모 31번");
        mvc.perform(get("/inquiries?page=0").with(TestStaff.signedIn())).andExpect(status().isBadRequest());
    }

    @Test
    void nameAndPhoneOnlyCreateOneCustomerNoPlaceholderProjectAndAnAccessibleInquiry() throws Exception {
        String start = mvc.perform(get("/inquiries/new").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(start).contains("고객명", "연락처", "영업 직원", "_csrf")
                .doesNotContain("타사 직원", "비활성 직원", "name=\"projectName\"", "name=\"siteAddress\"");
        String key = UUID.randomUUID().toString();
        mvc.perform(draft(key)).andExpect(status().is3xxRedirection());
        long id = idFor(key);
        mvc.perform(draft(key)).andExpect(redirectedUrl("/inquiries/" + id));
        assertThat(count("customers")).isEqualTo(1);
        assertThat(count("quick_inquiries")).isEqualTo(1);
        assertThat(count("construction_projects")).isZero();
        assertThat(count("followup_tasks")).isZero();
        String html = mvc.perform(get("/inquiries/" + id).with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("문의 고객", "/inquiries/" + id + "/convert", "/inquiries/" + id + "/assign");
        mvc.perform(get("/inquiries").with(TestStaff.signedIn()).param("state", "open").param("q", "12345678"))
                .andExpect(status().isOk()).andExpect(model().attribute("entries", hasSize(1)));
    }

    @Test
    void warnsOnChangedMemoOrDeadlineAndRecognizesReplayAfterTaskMovesToSite() throws Exception {
        String key=UUID.randomUUID().toString();
        String due="2030-05-03T14:30";
        mvc.perform(draft(key).param("memo","안방 도배").param("dueAt",due))
                .andExpect(status().is3xxRedirection());
        long id=idFor(key);
        var changed=mvc.perform(draft(key).param("memo","욕실 보수").param("dueAt",due))
                .andExpect(model().hasErrors()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(changed).contains("이번 입력은 저장되지 않았습니다","욕실 보수","/inquiries/"+id);
        mvc.perform(draft(key).param("memo","안방 도배").param("dueAt","2030-05-03T15:30"))
                .andExpect(model().hasErrors());
        mvc.perform(convert(id)).andExpect(status().is3xxRedirection());
        mvc.perform(draft(key).param("memo","안방 도배").param("dueAt",due))
                .andExpect(redirectedUrl("/inquiries/"+id));
        assertThat(count("quick_inquiries")).isOne();
        assertThat(count("followup_tasks")).isOne();
    }

    @Test
    void anUnconvertedCustomerIsFoundInBothFormsAndChoiceIsBoundToTheCheckedNumber() throws Exception {
        String firstKey = UUID.randomUUID().toString();
        mvc.perform(draft(firstKey).param("salesId", "2")).andExpect(status().is3xxRedirection());
        long id = idFor(firstKey);
        long customer = jdbc.queryForObject("SELECT customer_id FROM interior_cms.quick_inquiries WHERE id = ?", Long.class, id);
        String match = mvc.perform(post("/customers/insertCustomer").with(TestStaff.signedIn()).with(csrf())
                        .param("checkPhone", "true").param("customerPhone", "01012345678"))
                .andExpect(status().isOk()).andExpect(model().attribute("matchingCustomers", hasSize(1)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(match).contains("/inquiries/" + id + "/convert", "이 상담을 현장으로 전환");
        String key = UUID.randomUUID().toString();
        String choices = mvc.perform(draft(key).param("checkedPhone", "01087654321").param("customerChoice", "new"))
                .andExpect(status().isOk()).andExpect(model().attribute("matches", hasSize(1)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(choices).contains("영업 직원", "별도 신규 고객", "/inquiries/" + id);
        mvc.perform(draft(key).param("checkedPhone", "01012345678").param("customerChoice", "999"))
                .andExpect(model().hasErrors());
        assertThat(count("quick_inquiries")).isEqualTo(1);
        mvc.perform(draft(key).param("checkedPhone", "01012345678").param("customerChoice", Long.toString(customer))
                        .param("salesId", "1").param("dueAt", "2030-05-03T14:30"))
                .andExpect(status().is3xxRedirection());
        assertThat(count("customers")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT manager_id FROM interior_cms.customers WHERE id = ?", Long.class, customer))
                .isEqualTo(2L);
        assertThat(count("assignment_history")).isEqualTo(1);
        assertThat(tasks.forInquiry(1, idFor(key)).getFirst().assigneeId()).isEqualTo(2L);
        mvc.perform(draft(UUID.randomUUID().toString()).param("checkedPhone", "01012345678").param("customerChoice", "new"))
                .andExpect(status().is3xxRedirection());
        assertThat(count("customers")).isEqualTo(2);
        assertThat(count("quick_inquiries")).isEqualTo(3);
    }

    @Test
    void conversionPreservesOriginalConsultationAndMovesTheSameTaskOnce() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(draft(key).param("memo", "욕실 타일 교체").param("source", "소개").param("dueAt", "2030-05-03T14:30"))
                .andExpect(status().is3xxRedirection());
        long id = idFor(key);
        var task = tasks.forInquiry(1, id).getFirst();
        assertThat(task.assigneeId()).isEqualTo(1);
        assertThat(task.dueAt()).isEqualTo(LocalDateTime.of(2030, 5, 3, 14, 30));
        jdbc.update("UPDATE interior_cms.quick_inquiries SET author_id=2, created_at=? WHERE id=?",
                java.time.OffsetDateTime.parse("2026-03-04T10:30:00+09:00"), id);
        String html = mvc.perform(get("/inquiries/" + id).with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("욕실 타일 교체", "소개", "/tasks/" + task.id() + "/edit");
        mvc.perform(convert(id).param("prepare", "true")).andExpect(view().name("inquiry/detail"));
        mvc.perform(post("/inquiries/" + id + "/convert").with(TestStaff.signedIn()).with(csrf()))
                .andExpect(model().attributeHasFieldErrors("form", "projectName", "siteAddress"));
        assertThat(count("construction_projects")).isZero();
        mvc.perform(convert(id).param("siteManagerId", "2").param("customerId", "777")
                        .param("consultationItems[0].category", "타일").param("consultationItems[0].content", "줄눈 선택"))
                .andExpect(status().is3xxRedirection());
        long project = jdbc.queryForObject("SELECT project_id FROM interior_cms.quick_inquiries WHERE id = ?", Long.class, id);
        mvc.perform(convert(id).param("siteManagerId", "2").param("customerId", "777")
                        .param("consultationItems[0].category", "타일").param("consultationItems[0].content", "줄눈 선택"))
                .andExpect(redirectedUrl("/customers?projectId=" + project));
        assertThat(count("construction_projects")).isEqualTo(1);
        assertThat(count("project_assignments")).isEqualTo(1);
        assertThat(tasks.forInquiry(1, id)).isEmpty();
        assertThat(tasks.forProject(1, project)).singleElement().satisfies(moved -> {
            assertThat(moved.id()).isEqualTo(task.id());
            assertThat(moved.version()).isEqualTo(task.version() + 1);
            assertThat(moved.dueAt()).isEqualTo(task.dueAt());
        });
        var records = history.timeline(1, project);
        assertThat(records).hasSize(2);
        assertThat(records).anySatisfy(entry -> {
            assertThat(entry.author()).isEqualTo("영업 직원");
            assertThat(entry.whenLabel()).isEqualTo("2026.03.04 10:30");
            assertThat(entry.items().getFirst().getContent()).isEqualTo("욕실 타일 교체");
        });
        String detail = mvc.perform(get("/inquiries/" + id).with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(detail).contains("/customers?projectId=" + project, "전환 완료").doesNotContain("/convert");
        mvc.perform(get("/inquiries").with(TestStaff.signedIn()).param("state", "converted"))
                .andExpect(model().attribute("entries", hasSize(1)));
    }

    @Test
    void staleConversionPreservesUnsavedConsultationAndVisitInsteadOfReportingSuccess() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(draft(key)).andExpect(status().is3xxRedirection());
        long id = idFor(key);
        mvc.perform(convert(id)).andExpect(status().is3xxRedirection());
        long project = jdbc.queryForObject("SELECT project_id FROM interior_cms.quick_inquiries WHERE id = ?", Long.class, id);
        var colleague = user(new StaffPrincipal(2, 1, "sales-staff", "unused", "영업 직원", "OFFICE", true));
        String html = mvc.perform(convert(id).with(colleague)
                        .param("consultationItems[0].category", "기타").param("consultationItems[0].customCategory", "방음")
                        .param("consultationItems[0].content", "두 번째 상담 <시공>")
                        .param("addTask", "true").param("task.kind", "현장 방문").param("task.assigneeId", "2")
                        .param("task.dueAt", "2030-05-03T14:30").param("task.description", "주차장 입구에서 만나기"))
                .andExpect(status().isOk()).andExpect(view().name("inquiry/detail")).andExpect(model().hasErrors())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("이미 현장으로 전환", "저장되지 않았습니다", "방음", "두 번째 상담 &lt;시공&gt;",
                        "현장 방문", "영업 직원", "2030-05-03", "14:30", "주차장 입구에서 만나기",
                        "한강 아파트 욕실", "서울 203호", "/customers?projectId=" + project, "target=\"_blank\"")
                .doesNotContain("두 번째 상담 <시공>", "/convert");
        mvc.perform(convert(id).param("consultationItems[0].category", "타일")
                        .param("consultationItems[0].content", "같은 직원의 다른 입력"))
                .andExpect(model().attributeExists("unsaved"));
        mvc.perform(convert(id).param("prepare", "true")).andExpect(model().attributeExists("unsaved"));
        mvc.perform(convert(id)).andExpect(redirectedUrl("/customers?projectId=" + project));
        assertThat(count("construction_projects")).isEqualTo(1);
        assertThat(count("followup_tasks")).isZero();
        assertThat(history.timeline(1, project)).isEmpty();
    }

    @Test
    void rejectsInactiveOrForeignAssigneesInvalidRequestsAndMissingCsrf() throws Exception {
        for (String salesId : new String[]{"3", "4"}) {
            mvc.perform(draft(UUID.randomUUID().toString()).param("salesId", salesId)).andExpect(model().hasErrors());
        }
        mvc.perform(draft("invalid")).andExpect(model().hasErrors());
        mvc.perform(draft(UUID.randomUUID().toString()).param("memo", "가".repeat(2001))).andExpect(model().hasErrors());
        mvc.perform(post("/inquiries/new").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        assertThat(count("customers")).isZero();
        assertThat(count("quick_inquiries")).isZero();
    }

    @Test
    void hiddenOrOtherCompanyInquiriesCannotBeListedReadOrConverted() throws Exception {
        jdbc.update("""
                INSERT INTO interior_cms.customers (id, company_id, name, phone, archived)
                VALUES (8801, 1, '보관 고객', '01011112222', TRUE), (8802, 2, '타사 고객', '01011112222', FALSE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.quick_inquiries (id, company_id, customer_id, author_id, request_key)
                VALUES (9901, 1, 8801, 1, 'archived'), (9902, 2, 8802, 3, 'other-company')
                """);
        mvc.perform(get("/inquiries").with(TestStaff.signedIn())).andExpect(model().attribute("entries", hasSize(0)));
        for (long id : new long[]{9901, 9902, 9903}) {
            mvc.perform(get("/inquiries/" + id).with(TestStaff.signedIn())).andExpect(status().isNotFound());
            mvc.perform(convert(id)).andExpect(status().isNotFound());
        }
        assertThat(count("construction_projects")).isZero();
    }

    private MockHttpServletRequestBuilder draft(String key) {
        return post("/inquiries/new").with(TestStaff.signedIn()).with(csrf())
                .param("requestKey", key).param("customerName", "문의 고객").param("customerPhone", "010-1234-5678");
    }

    private MockHttpServletRequestBuilder convert(long id) {
        return post("/inquiries/" + id + "/convert").with(TestStaff.signedIn()).with(csrf())
                .param("projectName", "한강 아파트 욕실").param("siteAddress", "서울 203호");
    }

    private long idFor(String key) {
        return jdbc.queryForObject("SELECT id FROM interior_cms.quick_inquiries WHERE request_key = ?", Long.class, key);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms." + table, Integer.class);
    }
}
