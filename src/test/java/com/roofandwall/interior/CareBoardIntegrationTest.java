package com.roofandwall.interior;

import com.roofandwall.interior.work.WorkBoardService;
import com.roofandwall.interior.work.WorkDirectory;
import static com.roofandwall.interior.care.CareBoard.Group.*;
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
class CareBoardIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired WorkBoardService boards;
    @Autowired WorkDirectory directory;
    private final java.time.OffsetDateTime start=LocalDate.now(ZoneId.of("Asia/Seoul"))
            .atStartOfDay(ZoneId.of("Asia/Seoul")).toOffsetDateTime();

    @BeforeEach
    void setup() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'one','영업','ADMIN','x',true),(2,1,'two','현장','OFFICE','x',true),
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

    private void inspection(int id, int project, String status) {
        db.update("""
                INSERT INTO interior_cms.completion_inspections(id,company_id,created_at,updated_at,project_id,
                    requester_id,status,scope_checked,finish_checked,cleanup_checked,utilities_checked)
                VALUES(?,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,2,?,TRUE,TRUE,TRUE,TRUE)
                """,id,project,status);
    }

    @Test
    void lastNonCancelledEndInSeoulAndLatestReviewDetermineActions() throws Exception {
        slot(401,201,-2,0,"COMPLETED");
        slot(402,201,14,7*24,"PLANNED");
        slot(403,201,8,8*24,"CANCELLED");
        slot(404,202,0,7*24+1,"PLANNED");
        inspection(301,201,"REVISION");
        var board = boards.board(1,2,false,"open");
        assertThat(board.care().rows(UPCOMING)).singleElement()
                .satisfies(r->assertThat(r.detail()).startsWith(start.toLocalDate().plusDays(6).toString()));
        assertThat(board.care().rows(HANDOVER)).hasSize(1);
        inspection(302,201,"REQUESTED");
        assertThat(boards.board(1,2,false,"open").alerts()).noneMatch(a->a.label().equals(REVIEW.label));
        var admin = boards.board(1,1,false,"open");
        assertThat(admin.care().rows(HANDOVER)).isEmpty();
        assertThat(admin.alerts()).anyMatch(a->a.label().equals(REVIEW.label));
        db.update("UPDATE interior_cms.construction_projects SET on_hold=TRUE WHERE id=201");
        assertThat(boards.board(1,1,false,"open").care().rows(REVIEW)).isEmpty();
        db.update("UPDATE interior_cms.construction_projects SET on_hold=FALSE,status='CANCELLED' WHERE id=201");
        assertThat(boards.board(1,1,false,"open").care().rows(REVIEW)).isEmpty();
        db.update("UPDATE interior_cms.construction_projects SET status='COMPLETED' WHERE id=201");
        mvc.perform(get("/home?care=review").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("/customers/201/completion")))
                .andExpect(content().string(containsString("준공 검사 #302")));
        db.update("UPDATE interior_cms.completion_inspections SET status='APPROVED' WHERE id=302");
        assertThat(boards.board(1,2,false,"open").alerts()).anyMatch(a->a.label().equals(HANDOVER.label));
        db.update("UPDATE interior_cms.completion_inspections SET status='COMPLETED' WHERE id=302");
        for (int day : new int[]{-1,0,30,31})
            db.update("""
                    INSERT INTO interior_cms.completion_warranties(company_id,inspection_id,process_name,starts_on,ends_on)
                    VALUES(1,302,'방수',?,?)
                    """,start.minusYears(1).toLocalDate(),start.plusDays(day).toLocalDate());
        board = boards.board(1,2,true,"open");
        assertThat(board.care().rows(UPCOMING)).isEmpty();
        assertThat(board.care().rows(WARRANTY)).hasSize(2);
        assertThat(board.alerts().stream().filter(a->a.label().equals(WARRANTY.label))).hasSize(2);
    }

    @Test
    void assignedRepairsRemainVisibleAfterCompletionAndLeaveOnCloseOrArchive() throws Exception {
        db.update("UPDATE interior_cms.construction_projects SET status='COMPLETED' WHERE id=201");
        db.update("""
                INSERT INTO interior_cms.after_service_requests(id,company_id,created_at,updated_at,project_id,
                    received_date,symptom,urgency,status,category,assignee_id,visit_at,due_date)
                VALUES(501,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,?,'누수','URGENT','SCHEDULED','방수',1,?,?)
                """,start.minusDays(2).toLocalDate(),start,start.minusDays(1).toLocalDate());
        var initial = directory.archiveImpact(1,101);
        assertThat(initial.repairs()).isEqualTo(1);
        var admin = boards.board(1,1,false,"open");
        for (var group : new com.roofandwall.interior.care.CareBoard.Group[]{OPEN,URGENT,VISIT,OVERDUE})
            assertThat(admin.care().rows(group)).singleElement()
                    .satisfies(r->assertThat(r.path()).isEqualTo("/customers/201/repairs/501"));
        assertThat(boards.board(1,2,false,"open").alerts()).noneMatch(a->a.key().contains(":care:"));
        var key = admin.alerts().stream().filter(a->a.label().equals(VISIT.label)).findFirst().orElseThrow().key();
        mvc.perform(post("/alerts/read").param("key",key).with(csrf()).with(TestStaff.signedIn()))
                .andExpect(status().is3xxRedirection());
        assertThat(boards.board(1,1,false,"open").alerts()).anyMatch(a->a.key().equals(key) && a.read());
        mvc.perform(get("/home?care=urgent").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("/customers/201/repairs/501")));
        mvc.perform(get("/customers/201/delete").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("하자·A/S 1건")));
        db.update("UPDATE interior_cms.after_service_requests SET visit_at=?,version=version+1 WHERE id=501",start.plusDays(1));
        assertThat(directory.archiveImpact(1,101).siteRevision()).isGreaterThan(initial.siteRevision());
        assertThat(boards.board(1,1,false,"open").care().rows(VISIT)).isEmpty();
        db.update("UPDATE interior_cms.customers SET archived=TRUE WHERE id=101");
        assertThat(boards.board(1,1,false,"open").care().groups()).isEmpty();
        db.update("UPDATE interior_cms.customers SET archived=FALSE WHERE id=101");
        db.update("UPDATE interior_cms.after_service_requests SET status='CLOSED' WHERE id=501");
        assertThat(boards.board(1,1,false,"open").care().groups()).isEmpty();
    }
}
