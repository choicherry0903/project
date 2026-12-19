package com.roofandwall.interior;

import com.roofandwall.interior.work.WorkBoardService;
import com.roofandwall.interior.work.WorkDirectory;
import com.roofandwall.interior.operations.PartnerDirectory;
import static com.roofandwall.interior.operations.OperationsBoard.Group.*;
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

import java.time.LocalDate;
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
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
class OperationsIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired WorkBoardService boards;
    @Autowired WorkDirectory directory;
    @Autowired PartnerDirectory partners;
    private final java.time.OffsetDateTime start=LocalDate.now(ZoneId.of("Asia/Seoul"))
            .atStartOfDay(ZoneId.of("Asia/Seoul")).toOffsetDateTime();

    @BeforeEach
    void setup() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'one','영업','OFFICE','x',true),(2,1,'two','현장','OFFICE','x',true),
                      (3,2,'other','타사','OFFICE','x',true)
                """);
        db.update("INSERT INTO interior_cms.customers(id,company_id,name,phone,manager_id,archived) VALUES(101,1,'김현장','01000000000',1,false)");
        db.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status)
                VALUES (201,1,101,'수원','경기','CONTRACTED'), (202,1,101,'서울','마포','CONTRACTED')
                """);
        db.update("INSERT INTO interior_cms.project_assignments(company_id,project_id,manager_id) VALUES(1,201,2)");
    }

    private void slot(int id, int project, int from, int to, String status) {
        db.update("""
                INSERT INTO interior_cms.work_schedules(id,company_id,created_at,updated_at,project_id,type,starts_at,ends_at,status)
                VALUES(?,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'전기',?,?,?)
                """,id,project,start.plusHours(from),start.plusHours(to),status);
    }

    @Test
    void countsSitesOnceAndFindsFirstActiveScheduleAcrossMidnight() throws Exception {
        slot(401,201,-12,0,"PLANNED");
        slot(402,201,0,24,"IN_PROGRESS");
        slot(403,201,6,24,"DELAYED");
        slot(404,202,-2,2,"CANCELLED");
        slot(405,202,24,36,"PLANNED");
        slot(406,202,24,36,"PLANNED");
        db.update("""
                INSERT INTO interior_cms.worker_assignments(company_id,created_at,updated_at,schedule_id,worker_id,team_leader)
                VALUES(1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,402,1,true)
                """);
        var progress=boards.board(1,1,false,"open").operations();
        assertThat(progress.rows(TODAY)).hasSize(1);
        assertThat(progress.rows(TODAY).getFirst().id()).isEqualTo(402);
        assertThat(progress.rows(START)).hasSize(1);
        assertThat(progress.rows(DELAY)).hasSize(2);
        assertThat(progress.rows(CREW)).hasSize(4);
        mvc.perform(get("/home?field=delay").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("/customers/201/schedules#schedule-401")));
        assertThat(boards.board(2,3,false,"open").operations().rows(TODAY)).isEmpty();
    }

    @Test
    void partialReceiptsAndOpenIssuesNotifySiteManagerUntilCleared() throws Exception {
        slot(401,201,-24,0,"COMPLETED");
        db.update("""
                INSERT INTO interior_cms.purchase_orders(id,company_id,created_at,updated_at,project_id,supplier_name,expected_date,status)
                VALUES (501,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,'자재상',?,'PARTIAL'),
                       (502,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,'당일입고',?,'ORDERED')
                """,start.toLocalDate().minusDays(1),start.toLocalDate());
        db.update("""
                INSERT INTO interior_cms.work_logs(id,company_id,created_at,updated_at,schedule_id,author_id,work_date,content,issue,resolved)
                VALUES(601,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,1,?,'작업','누수',false)
                """,start.toLocalDate().minusDays(1));
        var board=boards.board(1,2,false,"open");
        assertThat(board.operations().rows(SUPPLY)).hasSize(1);
        assertThat(board.operations().rows(ISSUE)).hasSize(1);
        assertThat(boards.board(1,1,false,"open").alerts()).noneMatch(a->a.label().equals("입고 지연"));
        var alert=board.alerts().stream().filter(a->a.label().equals("입고 지연")).findFirst().orElseThrow();
        assertThat(alert.path()).isEqualTo("/customers/201/orders#order-501");
        boards.acknowledge(1,2,alert.key());
        assertThat(boards.board(1,2,false,"open").alerts()).anyMatch(a->a.key().equals(alert.key()) && a.read());
        mvc.perform(get("/home?field=issue").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("/customers/201/logs#log-601")));
        // 같은 날짜와 ID가 서로 다른 표에 있어도 두 목록의 날짜·ID 순서와 링크를 각각 유지한다.
        db.update("""
                INSERT INTO interior_cms.purchase_orders(id,company_id,created_at,updated_at,project_id,supplier_name,expected_date,status)
                VALUES (601,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,'도배지',?,'ORDERED'),
                       (600,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,'장판',?,'ORDERED')
                """,start.toLocalDate().minusDays(1), start.toLocalDate().minusDays(2));
        db.update("""
                INSERT INTO interior_cms.work_logs(id,company_id,created_at,updated_at,schedule_id,author_id,work_date,content,issue,resolved)
                VALUES(602,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,401,1,?,'작업','오염',false)
                """,start.toLocalDate().minusDays(2));
        var refreshed = boards.operations(1,2);
        assertThat(refreshed.rows(SUPPLY)).extracting(row -> row.id()).containsExactly(600L,501L,601L);
        assertThat(refreshed.rows(ISSUE)).extracting(row -> row.id()).containsExactly(602L,601L);
        assertThat(refreshed.rows(SUPPLY).getLast().detail()).endsWith(" 입고 예정 · 도배지");
        assertThat(refreshed.rows(ISSUE).getLast().detail()).endsWith(" · 전기 작업일지");
        assertThat(refreshed.rows(SUPPLY).getLast().path()).endsWith("/orders#order-601");
        assertThat(refreshed.rows(ISSUE).getLast().path()).endsWith("/logs#log-601");
        db.update("UPDATE interior_cms.purchase_orders SET status='RECEIVED'");
        db.update("UPDATE interior_cms.work_logs SET resolved=true");
        assertThat(boards.board(1,2,false,"open").alerts()).noneMatch(a->a.key().contains(":site:"));
    }

    @Test
    void preservesHistoryAndRechecksChangesBeforeArchiving() throws Exception {
        slot(401,201,0,24,"PLANNED");
        var before=directory.archiveImpact(1,101);
        assertThat(before.schedules()).isEqualTo(1);
        mvc.perform(get("/customers/201/delete").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("공사 일정 1건")));
        db.update("UPDATE interior_cms.work_schedules SET version=version+1 WHERE id=401");
        mvc.perform(post("/customers/201/delete").with(TestStaff.signedIn()).with(csrf())
                .param("customerVersion","0").param("projectVersion","0").param("confirmed","true")
                .param("siteRevision",Long.toString(before.siteRevision()))).andExpect(model().hasErrors());
        db.update("UPDATE interior_cms.customers SET archived=true");
        assertThat(boards.board(1,1,false,"open").operations().rows(TODAY)).isEmpty();
        assertThat(directory.archiveImpact(1,101).schedules()).isEqualTo(1);
    }

    @Test
    void keepsPartnerRosterSeparateAndPreventsDeactivationWhileAssigned() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(get("/workers/new").with(TestStaff.signedIn())).andExpect(status().isOk());
        for (int i=0;i<2;i++) mvc.perform(post("/workers/new").with(TestStaff.signedIn()).with(csrf())
                .param("name","조팀장").param("companyName","미래시공").param("trade","전기").param("requestKey",key))
                .andExpect(redirectedUrl("/workers"));
        assertThat(partners.list(1)).hasSize(1);
        assertThat(partners.list(2)).isEmpty();
        long id = partners.list(1).getFirst().id();
        mvc.perform(get("/workers").with(TestStaff.signedIn())).andExpect(content().string(containsString("worker=P"+id)));
        mvc.perform(get("/workers/"+id+"/edit").with(TestStaff.signedIn())).andExpect(status().isOk());
        slot(401,201,0,24,"PLANNED");
        db.update("""
                INSERT INTO interior_cms.partner_assignments(company_id,schedule_id,worker_id,team_leader) VALUES(1,401,?,true)
                """,id);
        assertThat(boards.board(1,2,false,"open").operations().rows(CREW)).isEmpty();
        mvc.perform(post("/workers/"+id+"/edit").with(TestStaff.signedIn()).with(csrf())
                .param("name","조팀장").param("companyName","미래시공").param("trade","전기")
                .param("version","0").param("active","false"))
                .andExpect(content().string(containsString("미완료 공정")));
        assertThat(partners.require(1,id).active()).isTrue();
    }

    @Test
    void inactiveStaffCannotAccessFieldData() throws Exception {
        db.update("UPDATE interior_cms.staff_accounts SET active=false WHERE id=1");
        for (String path : new String[]{"/workers","/schedule","/customers/201/schedules","/customers/201/orders","/customers/201/logs"})
            mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isForbidden());
    }
}
