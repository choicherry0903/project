package com.roofandwall.interior;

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
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
class CompletionIntegrationTest {
    static final String BASE="/customers/201/completion";
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;

    static void fixtures(JdbcTemplate db) {
        db.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,display_name,role,password_hash,active)
                VALUES (1,1,'inspector','관리 직원','ADMIN','x',TRUE)
                """);
        db.update("""
                INSERT INTO interior_cms.customers(id,company_id,name,phone,archived)
                VALUES(101,1,'윤지민','010-0000-0000',FALSE),(102,2,'타사 고객','01012345678',FALSE)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status)
                VALUES(201,1,101,'한강 아파트 실내 공사','서울 마포구 한강아파트 101동','IN_PROGRESS'),
                      (202,1,101,'다른 현장','서울','COMPLETED'),(203,2,102,'타사 현장','경기','COMPLETED')
                """);
    }

    @BeforeEach
    void setup() { fixtures(db); }

    private String page() throws Exception {
        return mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private MockHttpServletRequestBuilder submit(String action) {
        return post(BASE+"/"+action).with(TestStaff.signedIn()).with(csrf());
    }

    private MockHttpServletRequestBuilder inspect(String key) {
        return submit("request").param("requestKey",key).param("scopeChecked","true").param("finishChecked","true")
                .param("cleanupChecked","true").param("utilitiesChecked","true").param("note","체크 완료");
    }

    private String latest() {
        return db.queryForObject("SELECT MAX(id) FROM interior_cms.completion_inspections WHERE project_id=201",Long.class).toString();
    }

    private MockHttpServletRequestBuilder action(String path,int version) {
        return submit(path).param("version",String.valueOf(version)).param("inspectionId",latest());
    }

    private MockHttpServletRequestBuilder finish() {
        return action("finish",1).param("customerVersion","0").param("projectVersion","0").param("confirmed","true")
                .param("issuer","지붕과벽 02-000-0000").param("confirmationMethod","서면 확인")
                .param("handoverNote","관리 안내와 열쇠 전달")
                .param("completedAt",LocalDateTime.now(ZoneId.of("Asia/Seoul")).truncatedTo(ChronoUnit.MINUTES).toString());
    }

    @Test
    void requiresAllChecksAndAdminReviewAndPreservesReturnedInspections() throws Exception {
        assertThat(page()).contains("준공 점검 요청","미완료 일정","시공 후 사진","미해결 문제","미수금","/logs?open=true");
        mvc.perform(submit("request")).andExpect(model().attributeExists("error"));
        String key=UUID.randomUUID().toString();
        for (int i=0;i<2;i++) mvc.perform(inspect(key)).andExpect(redirectedUrl(BASE));
        assertThat(page()).contains("점검 승인","보완 요청","체크 완료");
        db.update("UPDATE interior_cms.staff_accounts SET role='OFFICE' WHERE id=1");
        mvc.perform(action("review",0).param("decision","APPROVED")).andExpect(status().isForbidden());
        assertThat(page()).doesNotContain("점검 승인</button>");
        db.update("UPDATE interior_cms.staff_accounts SET role='ADMIN' WHERE id=1");
        mvc.perform(action("review",0).param("decision","REVISION")).andExpect(model().attributeExists("error"));
        mvc.perform(action("review",0).param("decision","REVISION").param("feedback","문틀 재점검")).andExpect(redirectedUrl(BASE));
        assertThat(page()).contains("문틀 재점검","재점검 요청");
        mvc.perform(inspect(UUID.randomUUID().toString()).param("inspectionId",latest()).param("version","1"))
                .andExpect(redirectedUrl(BASE));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.completion_inspections",Long.class)).isEqualTo(2);
        assertThat(page()).contains("문틀 재점검","승인 대기");
    }

    @Test
    void completesThroughStageHistoryAndVersionsTradeWarranties() throws Exception {
        mvc.perform(inspect(UUID.randomUUID().toString())).andExpect(redirectedUrl(BASE));
        mvc.perform(finish()).andExpect(model().attributeExists("error"));
        mvc.perform(action("review",0).param("decision","APPROVED")).andExpect(redirectedUrl(BASE));
        assertThat(page()).contains("고객 확인과 인수인계","공종별 보증");
        mvc.perform(finish()).andExpect(redirectedUrl(BASE));
        mvc.perform(finish()).andExpect(model().attributeExists("error"));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.project_history WHERE project_id=201 AND to_status='COMPLETED'",Long.class)).isEqualTo(1);
        assertThat(page()).contains("인수인계 완료","공사 완료 확인서 PDF","관리 안내와 열쇠 전달");
        mvc.perform(action("warranty",2).param("processName","도배").param("terms","들뜸 보수")
                .param("startsOn","2026-01-01").param("endsOn","2025-12-31")).andExpect(model().attributeExists("error"));
        mvc.perform(action("warranty",2).param("processName","도배").param("terms","들뜸 보수")
                .param("startsOn","2026-01-01").param("endsOn","2026-12-31")).andExpect(redirectedUrl(BASE));
        assertThat(page()).contains("보증기간 안내서 PDF","들뜸 보수","2026-12-31");
        var id=db.queryForObject("SELECT id FROM interior_cms.completion_warranties",Long.class);
        mvc.perform(action("warranty",3).param("warrantyId",id.toString()).param("processName","도배").param("terms","접합부 보수")
                .param("startsOn","2026-01-01").param("endsOn","2026-12-31")).andExpect(redirectedUrl(BASE));
        assertThat(page()).contains("접합부 보수");
    }

    @Test
    void rejectsForgedOrArchivedRequestsAndDisabledAccounts() throws Exception {
        mvc.perform(post(BASE+"/request").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(get("/customers/203/completion").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        db.update("UPDATE interior_cms.customers SET archived=TRUE WHERE id=101");
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(inspect(UUID.randomUUID().toString())).andExpect(status().isNotFound());
        db.update("UPDATE interior_cms.staff_accounts SET active=FALSE WHERE id=1");
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isForbidden());
    }
}
