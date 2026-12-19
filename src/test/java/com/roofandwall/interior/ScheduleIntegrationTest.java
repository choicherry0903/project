package com.roofandwall.interior;

import com.roofandwall.interior.operations.schedule.ScheduleService;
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
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
@Transactional
class ScheduleIntegrationTest {
    private static final String BASE = "/customers/601/schedules";
    private static final String OTHER = "/customers/602/schedules";
    private static final String START = "2026-03-30T08:00";
    private static final String END = "2026-04-01T00:00";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ScheduleService schedules;

    @BeforeEach
    void setup() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,password_hash,display_name,role,active)
                VALUES (1,1,'site-worker','unused','현장 직원','OFFICE',TRUE),
                       (2,1,'inactive-worker','unused','퇴사자','OFFICE',FALSE),
                       (3,2,'other-worker','unused','타사 직원','OFFICE',TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.partner_workers (id,company_id,name,company_name,trade,request_key)
                VALUES (1,1,'협력 팀장','인테리어','목공',?),(2,2,'타사 작업자','다른 회사','도배',?)
                """,key(),key());
        jdbc.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,archived) VALUES
                (11,1,'고객 A','011',FALSE),(12,1,'고객 B','012',FALSE),
                (13,2,'타사 고객','013',FALSE),(14,1,'보관 고객','014',TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status)
                VALUES (601,1,11,'목동','서울','CONSULTATION'), (602,1,12,'둔촌','서울','IN_PROGRESS'),
                       (603,2,13,'타사 현장','경기','CONSULTATION'), (604,1,14,'보관 현장','경기','CONSULTATION')
                """);
    }

    private static String key() { return UUID.randomUUID().toString(); }
    private static MockHttpServletRequestBuilder form(String path, String start, String end, String state) {
        return post(path).with(TestStaff.signedIn()).with(csrf()).param("type","목공 공정")
                .param("startsAt",start).param("endsAt",end).param("status",state);
    }
    private static MockHttpServletRequestBuilder create(String path,String key,String... people) {
        return form(path+"/new", START, END,"PLANNED").param("requestKey",key).param("workers",people);
    }
    private long register() throws Exception {
        String key = key();
        for (int n=0;n<2;n++) mvc.perform(create(BASE,key,"S1","P1").param("leader","P1"))
                .andExpect(status().is3xxRedirection());
        var rows = schedules.forProject(1,601);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().crew()).contains("협력 팀장 (팀장)","현장 직원");
        return rows.getFirst().id();
    }
    private static MockHttpServletRequestBuilder cancel(long id,int version) {
        return post(BASE+"/"+id+"/cancel").with(TestStaff.signedIn()).with(csrf()).param("version",String.valueOf(version));
    }

    @Test
    void monthWeekDayAndSiteShowTheSameSeoulDates() throws Exception {
        mvc.perform(get(BASE+"/new").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("_csrf"))).andExpect(content().string(not(containsString("타사 작업자"))));
        long id = register();
        for (String view : new String[]{"month","week","day"}) {
            mvc.perform(get("/schedule").param("date","2026-03-31").param("worker","P1").param("view",view)
                            .param("projectId","601").with(TestStaff.signedIn()))
                    .andExpect(status().isOk()).andExpect(model().attribute("count",1))
                    .andExpect(content().string(containsString(BASE+"#schedule-"+id)));
        }
        mvc.perform(get("/schedule?date=2026-04-01&worker=S1&view=day").with(TestStaff.signedIn()))
                .andExpect(model().attribute("count",0));
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("2026-03-30 ~ 2026-03-31")))
                .andExpect(content().string(containsString("scheduleId="+id)));
        mvc.perform(get(BASE+"/"+id+"/edit").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("목공 공정")));
    }

    @Test
    void partialPeriodKeepsTheWholeCrewAndOmitsFiltersAndUnrelatedSchedules() throws Exception {
        long id = register();
        mvc.perform(form(OTHER+"/new",START,END,"PLANNED").param("requestKey",key()))
                .andExpect(status().is3xxRedirection());
        for (String worker : new String[]{"P1", "S1"}) {
            var html = mvc.perform(get("/schedule?date=2026-03-31&view=week").param("worker",worker)
                            .header("X-Cms-Fragment","schedule-grid").with(TestStaff.signedIn()))
                    .andExpect(status().isOk()).andExpect(model().attribute("count",1))
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(html).contains("id=\"schedule-grid\"", "data-date=\"2026-03-31\"", "data-view=\"week\"",
                            "worker="+worker, "현장 직원", "협력 팀장 (팀장)", "08:00–24:00", "00:00–24:00")
                    .doesNotContain("<html", "sched-options", "둔촌", "타사 현장");
            assertThat(html.split("#schedule-"+id+"\"", -1)).hasSize(3);
        }
        mvc.perform(get("/schedule?date=2026-03-31&projectId=602").header("X-Cms-Fragment","schedule-grid")
                        .with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(model().attribute("count",1))
                .andExpect(content().string(containsString("인력 미배정")));
        mvc.perform(get("/schedule?date=2026-03-31").header("X-Cms-Fragment","schedule-grid").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(model().attribute("count",2));
    }

    @Test
    void filterFragmentDoesNotExposeAnotherCompanyAndChecksStaleSelections() throws Exception {
        var html = mvc.perform(get("/schedule?date=2026-03-30&projectId=601&worker=P1")
                        .header("X-Cms-Fragment","main").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"main\"", "sched-options", "목동 · 고객 A", "협력 팀장",
                        BASE+"/new?date=2026-03-30", "data-async=\"schedule-grid\"")
                .doesNotContain("<html", "타사 직원", "타사 현장", "타사 작업자", "보관 현장");
        for (var query : new String[]{"projectId=603", "projectId=604", "worker=P2", "worker=S3", "worker=oops"}) {
            mvc.perform(get("/schedule?"+query).header("X-Cms-Fragment","schedule-grid").with(TestStaff.signedIn()))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void workerSearchUsesOnlyTheCompanyRosterAndPreservesScheduleLinks() throws Exception {
        String workers = mvc.perform(get("/workers").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(workers).contains("id=\"worker-search\"", "id=\"worker-kind\"", "id=\"reset-workers\"",
                        "협력 팀장", "worker=P1", "worker=S1", "현장 직원")
                .doesNotContain("타사 작업자", "타사 직원", "퇴사자");
    }

    @Test
    void allowsAnUnassignedSiteBeforeContractAndKeepsTheFirstRequest() throws Exception {
        mvc.perform(get("/schedule").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("모든 현장")))
                .andExpect(content().string(not(containsString("보관 현장"))));
        mvc.perform(get(BASE+"/new?date=2026-03-30").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("2026-03-30T09:00")));
        String key = key();
        mvc.perform(form(BASE+"/new",START,END,"PLANNED").param("requestKey",key))
                .andExpect(status().is3xxRedirection());
        mvc.perform(form(BASE+"/new",START,END,"IN_PROGRESS").param("requestKey",key))
                .andExpect(model().hasErrors());
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("최초 계약 기간"))))
                .andExpect(content().string(containsString("인력 미배정")));
        assertThat(schedules.forProject(1,601)).singleElement().satisfies(e -> assertThat(e.status()).isEqualTo("PLANNED"));
    }

    @Test
    void blocksCrossSiteConflictsButAllowsBackToBackAndCancelledSlots() throws Exception {
        long id = register();
        for (String person : new String[]{"S1","P1"}) mvc.perform(create(OTHER,key(),person))
                .andExpect(model().hasErrors()).andExpect(content().string(containsString("이미 배정")));
        mvc.perform(form(OTHER+"/new",END,"2026-04-01T09:00","PLANNED").param("requestKey",key()).param("workers","S1"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(cancel(id,0)).andExpect(flash().attributeExists("message"));
        mvc.perform(create(OTHER,key(),"S1","P1")).andExpect(status().is3xxRedirection());
        assertThat(schedules.require(1,601,id).cancelled()).isTrue();
        assertThat(schedules.require(1,601,id).workers()).hasSize(2);
        assertThat(schedules.forProject(1,602)).hasSize(2);
    }

    @Test
    void checksReasonsVersionsAndLogCoverage() throws Exception {
        long id = register();
        String path = BASE+"/"+id+"/edit";
        mvc.perform(form(path,START,END,"DELAYED").param("version","0")).andExpect(model().hasErrors());
        mvc.perform(form(path,START,END,"DELAYED").param("version","0").param("delayReason","납기 지연")
                        .param("workers","S1").param("leader","S1")).andExpect(status().is3xxRedirection());
        mvc.perform(form(path,START,END,"COMPLETED").param("version","0")).andExpect(model().hasErrors());
        mvc.perform(cancel(id,0)).andExpect(flash().attributeExists("error"));
        jdbc.update("""
                INSERT INTO interior_cms.work_logs(company_id,created_at,updated_at,schedule_id,author_id,work_date,content,resolved)
                VALUES (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,1,'2026-03-30','작업',FALSE)
                """,id);
        mvc.perform(cancel(id,1)).andExpect(flash().attributeExists("error"));
        mvc.perform(form(path,"2026-03-31T08:00",END,"IN_PROGRESS").param("version","1")).andExpect(model().hasErrors());
        var row = schedules.require(1,601,id);
        assertThat(row.delayReason()).isEqualTo("납기 지연");
        assertThat(row.workers()).hasSize(1);
        assertThat(row.crew()).contains("현장 직원 (팀장)");
    }

    @Test
    void canCompleteTheOriginalScheduleAfterAFundedTeamLeaderBecomesInactive() throws Exception {
        long id=register();
        jdbc.update("""
                INSERT INTO interior_cms.project_costs(company_id,created_at,updated_at,project_id,incurred_date,
                    category,supply_amount,payment_status,process_name,created_by,paid_amount,worker_code,schedule_id)
                VALUES(1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,601,DATE '2026-03-30','LABOR',120000,'UNPAID','목공 공정',1,0,'P1',?)
                """,id);
        jdbc.update("UPDATE interior_cms.partner_workers SET active=false WHERE company_id=1 AND id=1");
        String path=BASE+"/"+id+"/edit";
        mvc.perform(form(path,START,END,"COMPLETED").param("version","0").param("workers","S1"))
                .andExpect(model().hasErrors())
                .andExpect(content().string(containsString("협력 팀장 · 인테리어 (비활성)")));
        mvc.perform(form(path,START,"2026-04-02T00:00","COMPLETED").param("version","0")
                .param("workers","S1","P1").param("leader","P1")).andExpect(model().hasErrors());
        mvc.perform(form(path,START,END,"COMPLETED").param("version","0")
                .param("workers","S1","P1").param("leader","P1")).andExpect(status().is3xxRedirection());
        var saved=schedules.require(1,601,id);
        assertThat(saved.status()).isEqualTo("COMPLETED");
        assertThat(saved.crew()).contains("협력 팀장 (팀장) (비활성)");
    }

    @Test
    void isolatesTenantsAndArchivedCustomersAndValidatesWorkerSelection() throws Exception {
        for (String path : new String[]{"/customers/603/schedules","/customers/604/schedules"}) {
            mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isNotFound());
            mvc.perform(create(path,key(),"S1")).andExpect(status().isNotFound());
        }
        mvc.perform(get("/schedule?worker=P2").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(get("/schedule?projectId=604").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(post(BASE+"/new").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        for (String code : new String[]{"S2","S3","P2"}) mvc.perform(create(BASE,key(),code)).andExpect(model().hasErrors());
        mvc.perform(create(BASE,key(),"S1").param("leader","P1")).andExpect(model().hasErrors());
        mvc.perform(form(BASE+"/new",END,START,"PLANNED").param("requestKey",key())).andExpect(model().hasErrors());
        assertThat(schedules.forProject(1,601)).isEmpty();
    }
}
