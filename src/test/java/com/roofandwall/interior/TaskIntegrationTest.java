package com.roofandwall.interior;

import com.roofandwall.interior.history.ProjectHistoryService;
import com.roofandwall.interior.tasks.TaskItem;
import com.roofandwall.interior.tasks.TaskForm;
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

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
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
class TaskIntegrationTest {
    private static final String ADD = "/customers/501/tasks/new";
    private static final String CONTACT = "/customers/501/consultations/new";
    private static final String DETAIL = "/customers?projectId=501";
    private static final String DUE = "2025-06-16T00:30";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired TaskService tasks;
    @Autowired ProjectHistoryService history;

    @BeforeEach
    void seed() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts
                    (id, company_id, username, password_hash, display_name, role, active)
                VALUES (1, 1, 'author', 'unused', '상담 직원', 'OFFICE', TRUE),
                       (2, 1, 'site', 'unused', '현장 담당', 'OFFICE', TRUE),
                       (3, 1, 'inactive', 'unused', '비활성 직원', 'OFFICE', FALSE),
                       (4, 2, 'other', 'unused', '타사 직원', 'OFFICE', TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id, company_id, name, phone, archived)
                VALUES (201, 1, '고객', '010-2222-3333', FALSE), (202, 2, '타사 고객', '010-8222-3333', FALSE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id, company_id, customer_id, name, address, status)
                VALUES (501, 1, 201, '첫 현장', '서울', 'CONSULTATION'),
                       (502, 1, 201, '두 번째 현장', '수원', 'IN_PROGRESS'),
                       (503, 2, 202, '타사 현장', '제주', 'CONSULTATION')
                """);
        jdbc.update("INSERT INTO interior_cms.project_assignments (company_id, project_id, manager_id) VALUES (1, 501, 2)");
    }

    @Test
    void togglingFromProjectOnlyRefreshesTasksAndRejectsStaleVersions() throws Exception {
        mvc.perform(create(UUID.randomUUID().toString(), "2")).andExpect(redirectedUrl(DETAIL));
        var task = tasks.forProject(1, 501).getFirst();
        String path = "/tasks/" + task.id() + "/toggle";
        mvc.perform(post(path).with(TestStaff.signedIn()).header("X-Cms-Fragment", "task-results")
                        .param("version", "0")).andExpect(status().isForbidden());
        var fragment = mvc.perform(toggle(path, "0").header("X-Cms-Fragment", "task-results"))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(fragment).contains("id=\"task-results\"", "재개", "is-complete", "_csrf", "name=\"version\"")
                .doesNotContain("<html", "타사 고객");
        mvc.perform(toggle(path, "0").header("X-Cms-Fragment", "task-results"))
                .andExpect(content().string(containsString("task-conflict")));
        assertThat(tasks.forProject(1, 501).getFirst().completed()).isTrue();
    }

    @Test
    void addsEditsCompletesAndReopensUsingVersionAndKoreaTime() throws Exception {
        mvc.perform(get(ADD).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("업무 등록")))
                .andExpect(content().string(not(containsString("비활성 직원"))))
                .andExpect(content().string(not(containsString("타사 직원"))));
        String key = UUID.randomUUID().toString();
        for (int i = 0; i < 2; i++) {
            mvc.perform(create(key, "2").param("companyId", "2").param("projectId", "503"))
                    .andExpect(redirectedUrl(DETAIL));
        }
        assertThat(tasks.forProject(1, 501)).hasSize(1);
        assertThat(tasks.forProject(1, 502)).isEmpty();
        var task = tasks.forDashboard(1, false).getFirst();
        assertThat(task.dueLabel()).isEqualTo("2025.06.16 00:30");
        assertThat(task.assigneeName()).isEqualTo("현장 담당");
        assertThat(task.overdue()).isTrue();
        String edit = "/tasks/" + task.id() + "/edit";
        String toggle = "/tasks/" + task.id() + "/toggle";
        mvc.perform(get(DETAIL).with(TestStaff.signedIn()))
                .andExpect(content().string(containsString(edit)))
                .andExpect(content().string(containsString(toggle)))
                .andExpect(content().string(containsString("실측 &lt;확인&gt;")));
        mvc.perform(get(edit).with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("실측 &lt;확인&gt;")))
                .andExpect(content().string(containsString(DUE)));
        mvc.perform(post(edit).with(TestStaff.signedIn()).with(csrf())
                        .param("version", "0").param("assigneeId", "1").param("dueAt", "2026-04-02T10:15")
                        .param("kind", "견적 발송").param("description", "문자 발송"))
                .andExpect(redirectedUrl(DETAIL));
        mvc.perform(post(edit).with(TestStaff.signedIn()).with(csrf())
                        .param("version", "0").param("assigneeId", "2").param("dueAt", DUE).param("kind", "실측"))
                .andExpect(content().string(containsString("다른 화면에서")));
        mvc.perform(toggle(toggle, "1").param("returnTo", "home")).andExpect(redirectedUrl("/home"));
        mvc.perform(toggle(toggle, "1")).andExpect(content().string(containsString("다른 화면에서")));
        assertThat(tasks.forDashboard(1, false)).isEmpty();
        var done = tasks.forDashboard(1, true).getFirst();
        assertThat(done.completed()).isTrue();
        assertThat(done.overdue()).isFalse();
        assertThat(done.assigneeId()).isEqualTo(1);
        assertThat(done.description()).isEqualTo("문자 발송");
        assertThat(done.dueLabel()).isEqualTo("2026.04.02 10:15");
        mvc.perform(toggle(toggle, "2")).andExpect(redirectedUrl(DETAIL));
        assertThat(tasks.forDashboard(1, false)).singleElement().extracting(TaskItem::version).isEqualTo(3L);
        mvc.perform(toggle(toggle, "3").param("returnTo", "home").param("view", "today").param("mine", "true"))
                .andExpect(redirectedUrl("/home?view=today&mine=true"));
        mvc.perform(toggle(toggle, "4").param("returnTo", "home").param("view", "other"))
                .andExpect(redirectedUrl("/home"));
    }

    @Test
    void savesOneTaskAndOneConsultationTogetherAndNeverOnCorrection() throws Exception {
        mvc.perform(get(CONTACT).with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("후속 업무 함께 등록")))
                .andExpect(content().string(containsString("name=\"task.dueAt\"")));
        String key = UUID.randomUUID().toString();
        mvc.perform(contact(key, "4")).andExpect(model().hasErrors())
                .andExpect(content().string(containsString("현장 확인 희망")));
        assertThat(history.timeline(1, 501)).isEmpty();
        assertThat(tasks.forProject(1, 501)).isEmpty();
        mvc.perform(contact(key, "2")).andExpect(redirectedUrl(DETAIL));
        mvc.perform(contact(key, "2")).andExpect(redirectedUrl(DETAIL));
        var consultations = history.timeline(1, 501);
        assertThat(consultations).hasSize(1);
        assertThat(tasks.forProject(1, 501)).singleElement().satisfies(item -> {
            assertThat(item.kind()).isEqualTo("현장 방문");
            assertThat(item.assigneeId()).isEqualTo(2);
        });
        mvc.perform(get("/customers/501/consultations/" + consultations.getFirst().id() + "/correct")
                        .with(TestStaff.signedIn()))
                .andExpect(content().string(not(containsString("후속 업무 함께 등록"))));
    }

    @Test
    void warnsAboutAnotherTaskSubmittedFromADuplicatedTabAndKeepsTheNewDraft() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(create(key, "2")).andExpect(redirectedUrl(DETAIL));
        var result = mvc.perform(newVisit(ADD, key)).andExpect(status().isOk()).andExpect(model().hasErrors())
                .andExpect(content().string(containsString("이번 입력은 저장되지 않았습니다")))
                .andExpect(content().string(containsString("주차장 입구 확인"))).andReturn();
        assertThat(tasks.forProject(1, 501)).singleElement().extracting(TaskItem::kind).isEqualTo("실측");
        var draft = (TaskForm) result.getModelAndView().getModel().get("taskForm");
        assertThat(draft.getRequestKey()).isNotEqualTo(key);
        mvc.perform(newVisit(ADD, draft.getRequestKey())).andExpect(redirectedUrl(DETAIL));
        assertThat(tasks.forProject(1, 501)).hasSize(2);
    }

    @Test
    void comparesTheFollowupEvenWhenConsultationTextIsUnchanged() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(contact(key, "2")).andExpect(redirectedUrl(DETAIL));
        mvc.perform(contact(key, "1")).andExpect(model().hasErrors())
                .andExpect(content().string(containsString("이번 입력은 저장되지 않았습니다")));
        mvc.perform(post(CONTACT).with(TestStaff.signedIn()).with(csrf()).param("requestKey",key)
                        .param("channel","전화").param("consultedAt","2025-06-12T10:30")
                        .param("consultationItems[0].category","도배").param("consultationItems[0].content","현장 확인 희망"))
                .andExpect(model().hasErrors());
        assertThat(tasks.forProject(1,501)).singleElement().extracting(TaskItem::assigneeId).isEqualTo(2L);
        assertThat(history.timeline(1,501)).hasSize(1);
    }

    @Test
    void replayingASavedContactCannotAttachAnUnrequestedTask() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(post(CONTACT).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                        .param("channel", "전화").param("consultedAt", "2025-06-12T10:30")
                        .param("consultationItems[0].category", "도배")
                        .param("consultationItems[0].content", "전화 상담만 진행"))
                .andExpect(redirectedUrl(DETAIL));
        mvc.perform(contact(key, "2")).andExpect(model().hasErrors())
                .andExpect(content().string(containsString("이번 입력은 저장되지 않았습니다")))
                .andExpect(content().string(containsString("현장 확인 희망")));
        assertThat(history.timeline(1, 501)).singleElement().satisfies(entry ->
                assertThat(entry.items().getFirst().getContent()).isEqualTo("전화 상담만 진행"));
        assertThat(tasks.forProject(1, 501)).isEmpty();
    }

    @Test
    void rejectsCrossTenantArchivedAndInactiveTargetsAndCsrf() throws Exception {
        mvc.perform(get("/customers/503/tasks/new").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(create(UUID.randomUUID().toString(), "3")).andExpect(model().hasErrors());
        mvc.perform(create(UUID.randomUUID().toString(), "4")).andExpect(model().hasErrors());
        assertThat(tasks.forDashboard(1, true)).isEmpty();
        tasks.createForProject(2, 503, 4, 4, LocalDateTime.parse(DUE), "실측", null, UUID.randomUUID().toString());
        Long other = tasks.forDashboard(2, false).getFirst().id();
        mvc.perform(get("/tasks/" + other).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(toggle("/tasks/" + other + "/toggle", "0")).andExpect(status().isNotFound());
        mvc.perform(create(UUID.randomUUID().toString(), "2")).andExpect(redirectedUrl(DETAIL));
        var id = tasks.forDashboard(1, true).getFirst().id();
        mvc.perform(post("/tasks/" + id + "/toggle").with(TestStaff.signedIn()).param("version", "0"))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE interior_cms.customers SET archived = TRUE WHERE id = 201");
        assertThat(tasks.forDashboard(1, true)).isEmpty();
        mvc.perform(get("/tasks/" + id).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(toggle("/tasks/" + id + "/toggle", "0")).andExpect(status().isNotFound());
    }

    @Test
    void addTaskAfterIntakeWithoutDeadlineAndPreserveDraftAcrossConversion() throws Exception {
        jdbc.update("UPDATE interior_cms.customers SET manager_id = 2 WHERE id = 201");
        jdbc.update("""
                INSERT INTO interior_cms.quick_inquiries (id, company_id, customer_id, author_id, request_key)
                VALUES (81, 1, 201, 1, ?), (82, 2, 202, 4, ?)
                """, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String add = "/inquiries/81/tasks/new";
        mvc.perform(get("/inquiries/81").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString(add)));
        mvc.perform(get(add).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("빠른 상담 #81")))
                .andExpect(content().string(containsString("action=\"" + add + "\"")))
                .andExpect(content().string(containsString("_csrf")));
        mvc.perform(get("/inquiries/82/tasks/new").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(post(add).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        String key = UUID.randomUUID().toString();
        for (int i = 0; i < 2; i++) {
            mvc.perform(newVisit(add, key).param("customerId", "202").param("projectId", "502"))
                    .andExpect(redirectedUrl("/inquiries/81"));
        }
        assertThat(tasks.forInquiry(1, 81)).singleElement().satisfies(task -> {
            assertThat(task.assigneeId()).isEqualTo(2);
            assertThat(task.kind()).isEqualTo("현장 방문");
            assertThat(task.description()).isEqualTo("주차장 입구 확인");
            assertThat(task.projectId()).isNull();
        });
        mvc.perform(post("/inquiries/81/convert").with(TestStaff.signedIn()).with(csrf())
                        .param("projectName", "신규 현장").param("siteAddress", "경기 성남시"))
                .andExpect(status().is3xxRedirection());
        Long project = jdbc.queryForObject("SELECT project_id FROM interior_cms.quick_inquiries WHERE id=81", Long.class);
        assertThat(tasks.forInquiry(1, 81)).isEmpty();
        assertThat(tasks.forProject(1, project)).hasSize(1);
        String projectAdd = "/customers/" + project + "/tasks/new";
        mvc.perform(get(add).with(TestStaff.signedIn())).andExpect(redirectedUrl(projectAdd));
        String staleKey = UUID.randomUUID().toString();
        mvc.perform(newVisit(add, staleKey)).andExpect(status().isOk())
                .andExpect(content().string(containsString("이미 현장으로 전환")))
                .andExpect(content().string(containsString("주차장 입구 확인")))
                .andExpect(content().string(containsString("action=\"" + projectAdd + "\"")));
        assertThat(tasks.forProject(1, project)).hasSize(1);
        mvc.perform(newVisit(projectAdd, staleKey)).andExpect(redirectedUrl("/customers?projectId=" + project));
        assertThat(tasks.forProject(1, project)).hasSize(2);
        jdbc.update("UPDATE interior_cms.customers SET archived = TRUE WHERE id = 201");
        mvc.perform(newVisit(add, key)).andExpect(status().isNotFound());
    }

    private MockHttpServletRequestBuilder newVisit(String path, String key) {
        return post(path).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                .param("assigneeId", "2").param("kind", "현장 방문").param("dueAt", DUE)
                .param("description", "주차장 입구 확인");
    }

    @Test
    void pendingInquiryTaskReturnsToItsOwnPage() throws Exception {
        String key = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO interior_cms.quick_inquiries (id, company_id, customer_id, author_id, request_key)
                VALUES (81, 1, 201, 1, ?)
                """, key);
        tasks.createForInquiry(1, 201, 81, 1, 1, LocalDateTime.parse(DUE), key);
        var task = tasks.forInquiry(1, 81).getFirst();
        assertThat(task.kind()).isEqualTo("고객 재연락");
        mvc.perform(get("/tasks/" + task.id()).with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("빠른 상담")));
        mvc.perform(toggle("/tasks/" + task.id() + "/toggle", "0"))
                .andExpect(redirectedUrl("/inquiries/81"));
    }

    private MockHttpServletRequestBuilder create(String key, String assignee) {
        return post(ADD).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                .param("assigneeId", assignee).param("kind", "실측").param("dueAt", DUE)
                .param("description", "실측 <확인>");
    }

    private MockHttpServletRequestBuilder contact(String key, String assignee) {
        return post(CONTACT).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                .param("channel", "전화").param("consultedAt", "2025-06-12T10:30")
                .param("consultationItems[0].category", "도배").param("consultationItems[0].content", "현장 확인 희망")
                .param("addTask", "true").param("task.assigneeId", assignee)
                .param("task.kind", "현장 방문").param("task.dueAt", DUE);
    }

    private MockHttpServletRequestBuilder toggle(String path, String version) {
        return post(path).with(TestStaff.signedIn()).with(csrf()).param("version", version);
    }
}
