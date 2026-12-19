package com.roofandwall.interior;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:home-count-${random.uuid};MODE=PostgreSQL;"
        + "DB_CLOSE_DELAY=-1;QUERY_STATISTICS=TRUE;QUERY_STATISTICS_MAX_ENTRIES=1000")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
class HomeQueryCountTest {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;

    @Test
    void homeQueryCountStaysBoundedAndFragmentsCostLess() throws Exception {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'owner','관리자','ADMIN','unused',true)
                """);
        long first = home(0); // 최초 스키마 확인 비용은 별도로 측정한다.
        long empty = home(0);
        long emptyStart = landing(false);
        addProject(1);
        long one = home(1);
        long initial = landing(true);
        for (int i = 2; i <= 12; i++) addProject(i);
        long many = home(12);
        long initialMany = landing(true);
        System.out.printf("GET /home SQL: first=%d empty=%d one=%d twelve=%d%n", first, empty, one, many);
        System.out.printf("GET /home document SQL: empty=%d one=%d twelve=%d%n", emptyStart, initial, initialMany);
        assertThat(emptyStart).isEqualTo(empty).isLessThanOrEqualTo(2);
        assertThat(initial).isEqualTo(initialMany).isLessThanOrEqualTo(3).isLessThan(one);
        long tasks = measure("/home/tasks?view=today", "오늘");
        long payments = measure("/home/panel?panel=payments&payments=all", "id=\"collections\"");
        long field = measure("/home/panel?panel=field&field=sites", "id=\"construction\"");
        long care = measure("/home/panel?panel=care&care=urgent", "id=\"care\"");
        System.out.printf("GET /home fragments SQL: tasks=%d payments=%d field=%d care=%d%n",
                tasks, payments, field, care);
        assertThat(empty).isPositive();
        assertThat(one).isPositive();
        assertThat(many).as("현장별 추가 조회 방지").isEqualTo(one).isLessThanOrEqualTo(17);
        assertThat(tasks).as("오늘 업무").isPositive().isLessThanOrEqualTo(5);
        assertThat(payments).as("수금 현황").isPositive().isLessThan(many);
        assertThat(field).as("시공 현황").isPositive().isLessThan(many);
        assertThat(care).as("준공·A/S 현황").isPositive().isLessThan(many);
    }

    private long landing(boolean defer) throws Exception {
        var staff = new StaffPrincipal(1, 1, "owner", "unused", "관리자", "ADMIN", true);
        var session = new MockHttpSession();
        long before = reads();
        var page = mvc.perform(get("/home").session(session).header("Sec-Fetch-Dest", "document").with(user(staff)))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        long queries = reads() - before;
        assertThat(page).contains("id=\"work-stats\"", "id=\"work-list\"", "id=\"home-alerts\"", "id=\"home-summary\"");
        if (defer) {
            assertThat(page).contains("검증 현장 1", "summary-loading", "full=true", "name=\"_csrf\"",
                            "현황 바로가기", "href=\"#construction\"", "href=\"#home-finance\"")
                    .doesNotContain("id=\"construction\"", "id=\"collections\"");
            var id = java.util.regex.Pattern.compile("data-overview=\"([a-f0-9-]+)\"").matcher(page);
            assertThat(id.find()).isTrue();
            long fragmentStart = reads();
            var secondary = mvc.perform(get("/home?field=sites&mine=true").session(session)
                            .header("X-Cms-Overview",id.group(1)).header("X-Cms-Fragment","home-summary").with(user(staff)))
                    .andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            long summaryQueries = reads() - fragmentStart;
            System.out.printf("GET /home split SQL: first=%d secondary=%d total=%d%n",
                    queries, summaryQueries, queries + summaryQueries);
            assertThat(queries + summaryQueries).isLessThanOrEqualTo(19);
            long retry = reads();
            var fresh = mvc.perform(get("/home?field=sites&mine=true").session(session)
                            .header("X-Cms-Overview",id.group(1)).header("X-Cms-Fragment","home-summary").with(user(staff)))
                    .andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(reads() - retry).isEqualTo(summaryQueries + 1);
            assertThat(fresh).isEqualTo(secondary);
            assertThat(secondary).contains("id=\"home-summary\"", "id=\"home-alerts\"", "시공 현황", "경영 현황",
                            "id=\"collections\"", "id=\"home-finance\"", "오늘의 브리핑", "aria-expanded=\"true\"")
                    .doesNotContain("<html", "id=\"work-list\"", "id=\"work-stats\"", "summary-loading");
            var fallback = mvc.perform(get("/home?full=true").header("Sec-Fetch-Dest","document").with(user(staff)))
                    .andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(fallback).contains("id=\"work-list\"", "id=\"collections\"", "id=\"construction\"")
                    .doesNotContain("summary-loading");
        } else {
            assertThat(page).contains("시공 현황", "경영 현황", "오늘의 브리핑").doesNotContain("summary-loading");
        }
        return queries;
    }

    private long home(int projects) throws Exception {
        return projects == 0 ? measure("/home", "시공 현황", "경영 현황")
                : measure("/home", "시공 현황", "경영 현황", "검증 현장 " + projects);
    }

    private long measure(String url, String... expected) throws Exception {
        long before = reads();
        var staff = new StaffPrincipal(1, 1, "owner", "unused", "관리자", "ADMIN", true);
        var page = mvc.perform(get(url).with(user(staff))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        long count = reads() - before;
        assertThat(page).as(url).contains(expected);
        if (!url.equals("/home")) assertThat(page).as(url).doesNotContain("<html", "id=\"main\"");
        return count;
    }

    private long reads() {
        return db.queryForObject("""
                SELECT COALESCE(SUM(EXECUTION_COUNT), 0) FROM INFORMATION_SCHEMA.QUERY_STATISTICS
                WHERE SQL_STATEMENT NOT LIKE '%INFORMATION_SCHEMA.QUERY_STATISTICS%'
                  AND (UPPER(TRIM(SQL_STATEMENT)) LIKE 'SELECT%' OR UPPER(TRIM(SQL_STATEMENT)) LIKE 'WITH%')
                """, Long.class);
    }

    private void addProject(int id) {
        db.update("""
                INSERT INTO interior_cms.customers(id,company_id,name,phone,archived)
                VALUES(?,1,'검증 고객',?,false)
                """, id, "0100000%04d".formatted(id));
        db.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status)
                VALUES(?,1,?,?,'서울','CONTRACTED')
                """, id, id, "검증 현장 " + id);
        db.update("""
                INSERT INTO interior_cms.followup_tasks
                    (company_id,customer_id,project_id,kind,assignee_id,due_at,created_by,request_key)
                VALUES(1,?,?,'실측',1,CURRENT_TIMESTAMP,1,?)
                """, id, id, "task-" + id);
        db.update("""
                INSERT INTO interior_cms.estimates(id,company_id,project_id,created_at,updated_at,revision,status,
                        confirmed_at,discount,tax_rate,supply_amount,tax_amount,total_amount)
                VALUES(?,1,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'ACCEPTED',CURRENT_TIMESTAMP,0,0,1000,0,1000)
                """, id, id);
        db.update("""
                INSERT INTO interior_cms.construction_contracts(id,company_id,project_id,estimate_id,created_at,updated_at,
                        consented_at,consent_method,scope_snapshot,total_amount,start_date,end_date,customer_name,
                        customer_phone,site_name,site_address,issuer,quoted_amount,created_by)
                VALUES(?,1,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'대면','도배',1000,
                    CURRENT_DATE,CURRENT_DATE,'검증 고객','01000000000','검증 현장','서울','시공사',1000,1)
                """, id, id, id);
        db.update("""
                INSERT INTO interior_cms.payment_plans(company_id,created_at,updated_at,contract_id,name,due_date,amount)
                VALUES(1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'잔금',CURRENT_DATE,1000)
                """, id);
    }

    @Test
    void screenRequestsMeasureQueryAndResponseCosts() throws Exception {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'owner','관리자','ADMIN','unused',true)
                """);
        for (int i = 1; i <= 36; i++) addProject(i);
        home(1);
        screen("/customers", "main");
        screen("/customers?projectId=1", "project-selection");
        screen("/customers/detail?projectId=1", "main");
        screen("/schedule", "schedule-grid");
        screen("/customers/1/photos", "photo-results");
        screen("/customers/1/measurements", "main");
        screen("/customers/1/estimates", "main");
        screen("/customers/1/repairs", "main");
        screen("/customers/1/logs", "main");
        screen("/inquiries", "main");
        screen("/finance", "main");
    }

    private void screen(String url, String fragment) throws Exception {
        var staff = new StaffPrincipal(1, 1, "owner", "unused", "관리자", "ADMIN", true);
        long before = reads();
        var page = mvc.perform(get(url).with(user(staff))).andExpect(status().isOk())
                .andReturn().getResponse();
        long full = reads() - before;
        before = reads();
        var slice = mvc.perform(get(url).header("X-Cms-Fragment", fragment).with(user(staff)))
                .andExpect(status().isOk()).andReturn().getResponse();
        long partial = reads() - before;
        assertThat(partial).as(url).isLessThanOrEqualTo(full);
        if (!url.endsWith("/measurements") && !url.endsWith("/estimates")) {
            assertThat(slice.getContentAsString()).as(url).contains("id=\"" + fragment + "\"")
                    .doesNotContain("<html", "class=\"sidebar\"");
            assertThat(slice.getContentAsByteArray().length).as(url).isLessThan(page.getContentAsByteArray().length);
        }
        if (!fragment.equals("main")) assertThat(partial).as(url).isLessThan(full);
        System.out.printf("Screen %s SQL %d/%d bytes %d/%d%n", url, full, partial,
                page.getContentAsByteArray().length, slice.getContentAsByteArray().length);
    }
}
