package com.roofandwall.interior;

import com.roofandwall.interior.billing.CollectionBoard;
import com.roofandwall.interior.care.CareBoard;
import com.roofandwall.interior.operations.OperationsBoard;
import com.roofandwall.interior.tasks.TaskService;
import com.roofandwall.interior.work.WorkBoardService;
import com.roofandwall.interior.work.WorkCase;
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
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
class WorkBoardPerformanceTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired WorkRepository repository;
    @Autowired TaskService tasks;
    @Autowired CollectionBoard collections;
    @Autowired OperationsBoard operations;
    @Autowired CareBoard care;
    private WorkBoardService boards;

    @BeforeEach
    void seed() {
        var clock = Clock.fixed(Instant.parse("2026-12-18T15:15:00Z"), ZoneId.of("Asia/Seoul"));
        boards = new WorkBoardService(repository, tasks, collections, operations, care, clock);
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,display_name,password_hash,role,active)
                VALUES (1,1,'first','영업','unused','OFFICE',true),
                       (2,1,'second','현장','unused','OFFICE',true),
                       (3,2,'third','외부','unused','OFFICE',true)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,archived,manager_id)
                VALUES (101,1,'고객','01000000001',false,1),(102,1,'보관','01000000002',true,NULL),
                       (103,2,'외부','01000000003',false,NULL),(104,1,'신규','01000000004',false,NULL)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status,created_at)
                VALUES (201,1,101,'전환','서울','ESTIMATING','2026-12-18 15:01:00+00'),
                       (202,1,102,'보관','서울','CONSULTATION','2026-12-18 15:02:00+00'),
                       (203,2,103,'외부','서울','CONSULTATION','2026-12-18 15:03:00+00'),
                       (204,1,104,'완료','서울','COMPLETED','2026-12-18 15:04:00+00'),
                       (205,1,101,'배정','서울','CONSULTATION','2026-12-18 14:59:00+00')
                """);
        jdbc.update("INSERT INTO interior_cms.project_assignments (company_id,project_id,manager_id) VALUES (1,205,2)");
        jdbc.update("""
                INSERT INTO interior_cms.quick_inquiries (id,company_id,customer_id,project_id,author_id,request_key,created_at)
                VALUES (301,1,101,201,1,'converted','2026-12-18 14:59:00+00'),
                       (302,1,104,NULL,1,'new','2026-12-18 15:00:00+00'),
                       (303,1,101,NULL,1,'assigned','2026-12-18 14:58:00+00')
                """);
        jdbc.update("""
                INSERT INTO interior_cms.followup_tasks
                   (company_id,customer_id,project_id,kind,assignee_id,due_at,completed_at,created_by,request_key)
                VALUES (1,101,201,'실측',1,'2026-12-18 14:59:00+00',NULL,1,'yesterday'),
                       (1,101,201,'현장 방문',1,'2026-12-18 15:15:00+00',NULL,1,'now'),
                       (1,101,201,'계약 상담',2,'2026-12-18 15:14:00+00',NULL,1,'late'),
                       (1,101,201,'견적 작성',1,'2026-12-18 15:00:00+00','2026-12-18 15:02:00+00',1,'done'),
                       (1,101,201,'기타',2,'2026-12-19 15:00:00+00',NULL,1,'tomorrow'),
                       (1,102,202,'기타',1,'2026-12-18 15:00:00+00',NULL,1,'archived'),
                       (2,103,203,'기타',3,'2026-12-18 15:00:00+00',NULL,3,'other')
                """);
    }

    @Test
    void partialQueriesMatchFullBoardAndOnlyReturnVisibleLists() {
        for (boolean mine : List.of(false, true)) {
            for (String view : List.of("open", "today", "late", "done", "new", "unassigned")) {
                var full = boards.board(1, 1, mine, view);
                var part = boards.workList(1, 1, mine, view);
                assertThat(part.today()).isEqualTo(full.today()).isEqualTo(mine ? 1 : 2);
                assertThat(part.overdue()).isEqualTo(full.overdue()).isEqualTo(mine ? 1 : 2);
                assertThat(part.incomingCount()).isEqualTo(full.incomingCount()).isEqualTo(2);
                assertThat(part.unassignedCount()).isEqualTo(full.unassignedCount()).isEqualTo(2);
                if (view.equals("new") || view.equals("unassigned")) {
                    assertThat(part.work()).isEmpty();
                    assertThat(part.incoming()).extracting(WorkCase::key).containsExactly("p204", "i302");
                    assertThat(part.unassigned()).extracting(WorkCase::key).containsExactly("i302", "p201");
                } else {
                    assertThat(part.incoming()).isEmpty();
                    assertThat(part.unassigned()).isEmpty();
                    assertThat(part.work()).isEqualTo(full.work());
                    if (mine) assertThat(part.work()).allMatch(task -> task.assigneeId() == 1);
                }
            }
        }
    }

    @Test
    void reassignmentAndCompletionsAreVisibleOnNextFilterRequest() {
        assertThat(boards.workList(1, 1, false, "open").unassignedCount()).isEqualTo(2);
        jdbc.update("UPDATE interior_cms.staff_accounts SET active=false WHERE id=2");
        jdbc.update("UPDATE interior_cms.followup_tasks SET completed_at=CURRENT_TIMESTAMP WHERE request_key='now'");
        var refreshed = boards.workList(1, 1, false, "unassigned");
        assertThat(refreshed.unassigned()).extracting(WorkCase::key).containsExactlyInAnyOrder("p201","p205","i302");
        assertThat(refreshed.today()).isEqualTo(1);
        assertThat(boards.workList(1, 1, false, "open").unassignedCount()).isEqualTo(3);
        assertThat(boards.workList(2, 3, false, "unassigned").unassigned()).extracting(WorkCase::key)
                .containsExactly("p203");
    }
}
