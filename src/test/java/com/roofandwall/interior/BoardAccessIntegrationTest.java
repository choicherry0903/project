package com.roofandwall.interior;

import com.roofandwall.interior.auth.service.BoardAccess;
import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.finance.report.FinanceReportService;
import com.roofandwall.interior.work.WorkBoardService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
class BoardAccessIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired BoardAccess access;
    @Autowired WorkBoardService boards;
    @Autowired FinanceReportService reports;

    private final StaffPrincipal principal = new StaffPrincipal(1, 1, "owner", "unused", "관리자", "ADMIN", true);

    @BeforeEach
    void accounts() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'owner','관리자','ADMIN','x',true),(2,1,'colleague','직원','OFFICE','x',true)
                """);
    }

    @Test
    void onlyMatchingStaffOnTheSameGetCanReuseTheCheck() {
        var previous = RequestContextHolder.getRequestAttributes();
        try {
            var get = new MockHttpServletRequest("GET", "/home");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(get));
            var member = access.verify(principal, get);
            assertThat(member.admin()).isTrue();
            assertThat(access.membership(1,1)).isSameAs(member);
            assertThat(access.membership(1,2).admin()).isFalse();
            assertThat(access.membership(2,1)).isNull();
            assertThat(access.active(2,1)).isFalse();

            db.update("UPDATE interior_cms.staff_accounts SET role='OFFICE' WHERE id=1");
            var post = new MockHttpServletRequest("POST", "/alerts/read");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(post));
            assertThat(access.verify(principal, post).admin()).isFalse();
            db.update("UPDATE interior_cms.staff_accounts SET active=false WHERE id=1");
            assertThat(access.active(1,1)).isFalse();
            assertThat(access.membership(1,1)).isNull();

            var next = new MockHttpServletRequest("GET", "/home");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(next));
            assertThat(access.verify(principal, next)).isNull();
            assertThat(access.active(1,1)).isFalse();
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
    }

    @Test
    void inquiriesAndArchivedCustomersCanSkipFinanceButHeldCompletedSitesCannot() {
        db.update("""
                INSERT INTO interior_cms.customers(id,company_id,name,phone,archived)
                VALUES(101,1,'상담','01000000001',false),(102,1,'현장','01000000002',true)
                """);
        db.update("""
                INSERT INTO interior_cms.quick_inquiries(id,company_id,customer_id,author_id,request_key)
                VALUES(201,1,101,1,'inquiry')
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status,on_hold)
                VALUES(301,1,102,'완료 현장','서울','COMPLETED',true)
                """);
        var board = boards.board(1,1,false,"open");
        assertThat(board.cases()).hasSize(1);
        assertThat(board.hasProjects()).isFalse();
        assertThat(board.collections().all()).isEmpty();
        var month = YearMonth.of(2026, 12);
        assertThat(reports.summary(1,month)).isEqualTo(FinanceReportService.emptySummary(1,month));
        db.update("UPDATE interior_cms.customers SET archived=false WHERE id=102");
        assertThat(boards.board(1,1,true,"open").hasProjects()).isTrue();
    }
}
