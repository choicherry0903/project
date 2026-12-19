package com.roofandwall.interior;

import com.roofandwall.interior.tasks.TaskService;
import com.roofandwall.interior.billing.CollectionBoard;
import com.roofandwall.interior.operations.OperationsBoard;
import com.roofandwall.interior.work.WorkBoardService;
import com.roofandwall.interior.work.WorkRepository;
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
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
class WorkBoardIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired WorkBoardService service;
    @Autowired WorkRepository repository;
    @Autowired TaskService tasks;
    @Autowired CollectionBoard collections;
    @Autowired OperationsBoard operations;
    @Autowired com.roofandwall.interior.care.CareBoard care;
    @Autowired MockMvc mvc;

    @BeforeEach
    void seed() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,display_name,password_hash,role,active)
                VALUES (1,1,'owner','영업 직원','unused','OFFICE',true),
                       (2,1,'second','현장 직원','unused','OFFICE',true),
                       (3,2,'foreign','다른 업체 직원','unused','OFFICE',true)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,archived)
                VALUES (101,1,'김고객','01000000000',false),(102,1,'보관 고객','01000001111',true),
                       (103,2,'외부 고객','01000002222',false)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status)
                VALUES (201,1,101,'성수 매장','서울','ESTIMATING'),
                       (202,1,102,'보관 현장','세종','CONSULTATION'),
                       (203,2,103,'외부 현장','광주','CONSULTATION')
                """);
    }

    private void task(int staff, OffsetDateTime due, String kind) {
        jdbc.update("""
                INSERT INTO interior_cms.followup_tasks
                   (company_id,customer_id,project_id,kind,assignee_id,due_at,created_by,request_key)
                VALUES (1,101,201,?,?,?,1,?)
                """,kind,staff,due,UUID.randomUUID().toString());
    }

    @Test
    void filtersDeadlinesAtKoreanMidnightAndKeepsCompanyAndStaffScopes() {
        var now = OffsetDateTime.parse("2026-12-18T15:15Z");
        var fixed = new WorkBoardService(repository,tasks,collections,operations,care,Clock.fixed(now.toInstant(),ZoneId.of("Asia/Seoul")));
        task(1, now.minusMinutes(16), "견적 작성");
        task(1, now.plusHours(1), "실측");
        task(2, now.plusHours(2), "계약 상담");
        var board = fixed.board(1,1,false,"open");
        assertThat(board.today()).isEqualTo(2);
        assertThat(board.overdue()).isEqualTo(1);
        assertThat(board.work()).hasSize(3);
        assertThat(fixed.board(1,1,true,"today").work()).singleElement()
                .satisfies(t -> assertThat(t.kind()).isEqualTo("실측"));
        assertThat(board.unassigned()).singleElement().satisfies(c -> assertThat(c.site()).isEqualTo("성수 매장"));
        assertThat(fixed.board(2,3,false,"open").work()).isEmpty();
    }

    @Test
    void dashboardFragmentsKeepScopeAndPostProtectionWithoutLoadingOtherPanels() throws Exception {
        task(1, OffsetDateTime.now().minusDays(1), "실측");
        task(2, OffsetDateTime.now().minusDays(1), "견적 발송");
        var html = mvc.perform(get("/home/tasks?view=late&mine=true").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"work-list\"", "id=\"work-stats\"", "실측", "성수 매장",
                        "name=\"_csrf\"", "name=\"version\"", "data-mine=\"true\"")
                .doesNotContain("견적 발송", "외부 현장", "보관 현장", "시공 현황", "<html");
        mvc.perform(get("/home/tasks?view=invalid").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(model().attribute("view", "open"));
        mvc.perform(get("/home/panel?panel=invalid").with(TestStaff.signedIn()))
                .andExpect(status().isNotFound());
    }

    @Test
    void fullPageLinksOpenSelectedPanelsAndDeferLongDetails() throws Exception {
        for (int i = 1; i <= 6; i++) {
            jdbc.update("""
                    INSERT INTO interior_cms.work_schedules(id,company_id,created_at,updated_at,project_id,type,starts_at,ends_at,status)
                    VALUES(?,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,'전기',?,?,'DELAYED')
                    """, i, OffsetDateTime.now().minusHours(2), OffsetDateTime.now().plusHours(1));
        }
        var html = mvc.perform(get("/home").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html).contains("/js/dashboard.js", "aria-controls=\"field-delay\"", "field=delay#construction")
                .doesNotContain("schedules#schedule-6", "estimate-form.css", "/css/analytics.css");
        for (var url : new String[]{"/home?field=delay", "/home/panel?panel=field&field=delay"}) {
            var selected = mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(selected).contains("aria-expanded=\"true\"", "schedules#schedule-6");
        }
    }

    @Test
    void rendersAllPanelsAndAcknowledgesOnlyCurrentStaffAlerts() throws Exception {
        task(1, OffsetDateTime.now().minusDays(1), "실측");
        for (String view : new String[]{"open", "today", "late", "done", "new", "unassigned"}) {
            mvc.perform(get("/home").param("view",view).with(TestStaff.signedIn()))
                    .andExpect(status().isOk()).andExpect(view().name("work/home"))
                    .andExpect(content().string(containsString("업무 홈")));
        }
        mvc.perform(get("/alerts").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(content().string(containsString("기한 초과")));
        var board = service.board(1,1,true,"open");
        var key = board.alerts().stream().filter(a -> a.label().equals("기한 초과")).findFirst().orElseThrow().key();
        mvc.perform(post("/alerts/read").param("key",key).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(post("/alerts/read").param("key","fake").with(csrf()).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        var fragment = mvc.perform(post("/alerts/read").with(csrf()).with(TestStaff.signedIn())
                        .param("key", key).header("X-Cms-Fragment","alert-results"))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(fragment).contains("id=\"alert-results\"", "확인함", "미확인 " + (board.unread()-1) + "건")
                .doesNotContain("<html", "class=\"sidebar\"");
        for (int i=0;i<2;i++) mvc.perform(post("/alerts/read").with(TestStaff.signedIn()).with(csrf()).param("key",key))
                .andExpect(redirectedUrl("/alerts"));
        assertThat(service.board(1,1,true,"open").unread()).isEqualTo(board.unread()-1);
        assertThat(repository.readKeys(1,2)).isEmpty();
        assertThat(repository.readKeys(1,1)).hasSize(1);
        var task = board.work().getFirst();
        tasks.toggle(1,task.id(),1,task.version());
        assertThat(service.board(1,1,true,"done").work()).hasSize(1);
        assertThat(service.board(1,1,true,"open").alerts()).noneMatch(a -> a.key().equals(key));
    }

    @Test
    void unassigningAfterAnAcknowledgementCreatesAFreshAlert() throws Exception {
        var alert = service.board(1,1,false,"open").alerts().stream()
                .filter(a -> a.label().equals("담당 미배정")).findFirst().orElseThrow();
        service.acknowledge(1,1,alert.key());
        for (int version=0;version<=1;version++) {
            String owner = version==0 ? "2" : "0";
            mvc.perform(post("/customers/201/assign").with(TestStaff.signedIn()).with(csrf())
                    .param("customerVersion",String.valueOf(version)).param("assignmentVersion",String.valueOf(version-1))
                    .param("salesId",owner).param("siteManagerId",owner)).andExpect(status().is3xxRedirection());
            if (version==0) assertThat(service.board(1,1,false,"open").unassigned()).isEmpty();
        }
        assertThat(service.board(1,1,false,"open").alerts())
                .anyMatch(a -> a.label().equals("담당 미배정") && !a.read() && !alert.key().equals(a.key()));
    }

    @Test
    void warnsWhenArchivingWouldHideTasksAndDetectsNewWork() throws Exception {
        task(1,OffsetDateTime.now().plusDays(2),"실측");
        mvc.perform(get("/customers/201/delete").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("미완료 업무 1건")));
        task(2,OffsetDateTime.now().plusDays(1),"현장 방문");
        mvc.perform(post("/customers/201/delete").with(TestStaff.signedIn()).with(csrf())
                .param("customerVersion","0").param("projectVersion","0").param("confirmed","true")
                .param("taskRevision","1")).andExpect(model().hasErrors())
                .andExpect(content().string(containsString("미완료 업무 2건")));
    }

    @Test
    void quotesForUnconvertedInquiriesStayWithTheCorrectInquiry() {
        var now = OffsetDateTime.now();
        for (long id : new long[]{301,302}) {
            jdbc.update("""
                    INSERT INTO interior_cms.quick_inquiries
                    (id,company_id,customer_id,author_id,request_key,created_at)
                    VALUES (?,1,101,1,?,?)
                    """,id,UUID.randomUUID().toString(),now.minusDays(8));
        }
        jdbc.update("""
                INSERT INTO interior_cms.followup_tasks
                (company_id,customer_id,inquiry_id,kind,assignee_id,due_at,created_by,request_key,completed_at,completed_by)
                VALUES (1,101,301,'견적 발송',1,?,1,?,?,1)
                """, now.minusDays(5),UUID.randomUUID().toString(),now.minusDays(4));
        assertThat(service.board(1,1,true,"open").alerts())
                .filteredOn(a -> a.label().equals("견적 회신 확인"))
                .singleElement().satisfies(a -> assertThat(a.path()).isEqualTo("/inquiries/301"));
    }

    @Test
    void reminderUsesLatestContactAndActualCompletedQuote() {
        var now = OffsetDateTime.now();
        jdbc.update("UPDATE interior_cms.construction_projects SET created_at=? WHERE id=201", now.minusDays(10));
        assertThat(service.board(1,1,false,"open").alerts()).anyMatch(a -> a.label().equals("재연락 확인"));
        task(1,now.minusDays(6),"견적 발송");
        jdbc.update("UPDATE interior_cms.followup_tasks SET completed_at=?,completed_by=1",now.minusDays(4));
        var afterQuote = service.board(1,1,false,"open");
        assertThat(afterQuote.alerts()).anyMatch(a -> a.label().equals("견적 회신 확인"))
                .noneMatch(a -> a.label().equals("재연락 확인"));
        jdbc.update("""
                INSERT INTO interior_cms.project_history
                    (company_id,project_id,author_id,request_key,event_type,consulted_at,channel)
                VALUES(1,201,1,?,'CONSULTATION',?,'전화')
                """,UUID.randomUUID().toString(),now.minusHours(2));
        assertThat(service.board(1,1,false,"open").alerts()).noneMatch(a -> a.label().equals("견적 회신 확인"));
    }

    @Test
    void registrationSavesBothAssignmentsAndOneTaskAndRejectsForeignAssignees() throws Exception {
        var key = UUID.randomUUID().toString();
        for (String owner : new String[]{"3","2","2"}) {
            var result = mvc.perform(post("/customers/insertCustomer").with(TestStaff.signedIn()).with(csrf())
                    .param("requestKey", key).param("customerName","박고객").param("customerPhone","010-3333-4444")
                    .param("projectName","현장 추가").param("siteAddress","서울").param("salesId","1")
                    .param("siteManagerId",owner).param("addTask","true").param("task.kind","견적 작성")
                    .param("task.assigneeId",owner).param("task.dueAt","2027-02-03T11:00"));
            if (owner.equals("3")) {
                result.andExpect(model().hasErrors());
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.customers WHERE name='박고객'",Long.class)).isZero();
            } else result.andExpect(redirectedUrl("/customers"));
        }
        assertThat(jdbc.queryForObject("SELECT manager_id FROM interior_cms.customers WHERE name='박고객'",Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT manager_id FROM interior_cms.project_assignments",Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.assignment_history",Long.class)).isEqualTo(2);
        assertThat(tasks.forDashboard(1,false)).singleElement().satisfies(t -> assertThat(t.assigneeId()).isEqualTo(2));
    }
}
