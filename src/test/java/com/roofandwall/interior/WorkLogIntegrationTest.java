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
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
class WorkLogIntegrationTest {
    private static final String ROOT = "/customers/101/logs";
    private static final String NEW = ROOT + "/new";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;

    @BeforeEach
    void setup() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,password_hash,display_name,role,active)
                VALUES (1,1,'log-author','unused','작성 직원','OFFICE',TRUE)
                """);
        db.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,archived)
                VALUES (11,1,'고객','01012345678',FALSE),(12,2,'타사','01012345678',FALSE)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status)
                VALUES (101,1,11,'한강 현장','서울','IN_PROGRESS'),(102,1,11,'다른 현장','서울','CONSULTATION'),
                       (103,2,12,'다른 회사','인천','IN_PROGRESS')
                """);
        for (int p : new int[]{101,102}) {
            db.update("""
                    INSERT INTO interior_cms.work_schedules (id,company_id,created_at,updated_at,project_id,type,starts_at,ends_at,status)
                    VALUES (?,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'도배',?,?,'IN_PROGRESS')
                    """, p, p, OffsetDateTime.parse("2025-02-10T00:00:00+09:00"), OffsetDateTime.parse("2025-02-12T00:00:00+09:00"));
            db.update("""
                    INSERT INTO interior_cms.attachments (id,company_id,project_id,uploader_id,created_at,updated_at,
                            record_type,record_id,storage_key,original_filename,content_type,size_bytes)
                    VALUES (?,1,?,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'SITE_PHOTO',?,?,'before.jpg','image/jpeg',1)
                    """, p,p,p,"photo-"+p);
            db.update("""
                    INSERT INTO interior_cms.site_photos (attachment_id,company_id,project_id,room_name,phase,width,height,
                              image_bytes,thumbnail_bytes,request_key,request_digest,file_index,updated_by)
                    VALUES (?,1,?,?,'BEFORE',1,1,?,?,?,?,0,1)
                    """, p,p,"방"+p,new byte[]{1},new byte[]{1},UUID.randomUUID().toString(),"test");
        }
    }

    private MockHttpServletRequestBuilder request(String path, String key, String content) {
        return post(path).with(TestStaff.signedIn()).with(csrf()).param("scheduleId","101")
                .param("workDate","2025-02-11").param("headcount","3").param("content",content)
                .param("issue","벽면 누수").param("nextPlan","건조 상태 확인").param("requestKey",key)
                .param("authorId","9").param("companyId","2");
    }

    private String page(String path) throws Exception {
        return mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private long insert() throws Exception {
        mvc.perform(request(NEW, UUID.randomUUID().toString(),"초안").param("photoIds","101"))
                .andExpect(status().is3xxRedirection());
        return db.queryForObject("SELECT id FROM interior_cms.work_logs WHERE company_id=1",Long.class);
    }

    @Test
    void linksExistingPicturesAndDetectsChangedResubmissions() throws Exception {
        assertThat(page(NEW+"?scheduleId=101")).contains("도배","방101","시공 전","_csrf").doesNotContain("방102");
        String key = UUID.randomUUID().toString();
        for (int i=0;i<2;i++)
            mvc.perform(request(NEW,key,"작업 <점검>").param("photoIds","101")).andExpect(status().is3xxRedirection());
        assertThat(db.queryForObject("SELECT author_id FROM interior_cms.work_logs",Long.class)).isEqualTo(1);
        assertThat(page(ROOT)).contains("작업 &lt;점검&gt;","건조 상태 확인","작성 직원","/photos/101/thumbnail",
                "/tasks/new","log-","벽면 누수").doesNotContain("방102");
        mvc.perform(request(NEW,key,"다른 내용")).andExpect(model().attributeHasErrors("logForm"));
    }

    @Test
    void editsUnderVersionCheckAndKeepsTheOriginalPhoto() throws Exception {
        long id = insert();
        String edit = ROOT+"/"+id+"/edit";
        assertThat(page(edit)).contains("초안","방101","checked");
        mvc.perform(request(edit,"","보완").param("version","0")).andExpect(redirectedUrl(ROOT+"#log-"+id));
        mvc.perform(request(edit,"","덮어쓰기").param("version","0")).andExpect(model().attributeHasErrors("logForm"));
        assertThat(page(ROOT)).contains("보완","최종 변경").doesNotContain("덮어쓰기","/thumbnail");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.site_photos",Integer.class)).isEqualTo(2);
    }

    @Test
    void resolvingAndReopeningPreservesTheLastSolution() throws Exception {
        long id = insert();
        String url = ROOT+"/"+id+"/status";
        mvc.perform(post(url).with(TestStaff.signedIn()).with(csrf()).param("version","0")
                .param("resolved","true").param("resolution","누수 보수 완료")).andExpect(redirectedUrl(ROOT+"#log-"+id));
        assertThat(page(ROOT)).contains("누수 보수 완료","문제 다시 열기");
        mvc.perform(post(url).with(TestStaff.signedIn()).with(csrf()).param("version","0")
                .param("resolved","false")).andExpect(flash().attributeExists("logError"));
        assertThat(page(ROOT+"?open=true")).doesNotContain("벽면 누수");
        mvc.perform(post(url).with(TestStaff.signedIn()).with(csrf()).param("version","1")
                .param("resolved","false")).andExpect(status().is3xxRedirection());
        assertThat(page(ROOT+"?open=true")).contains("벽면 누수","누수 보수 완료","직전 해결");
    }

    @Test
    void newIssueOnALegacyLogStartsOpenEvenWhenPreviouslyMarkedResolved() throws Exception {
        db.update("""
                INSERT INTO interior_cms.work_logs (id,company_id,created_at,updated_at,schedule_id,author_id,
                   work_date,content,resolved)
                VALUES (777,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,101,1,DATE '2025-02-11','이전 작업',TRUE)
                """);
        assertThat(page(ROOT)).contains("이전 작업","인원 미기록");
        String path = ROOT+"/777/edit";
        assertThat(page(path)).doesNotContain("문제를 수정하려면 목록에서 다시 열어 주세요.");
        mvc.perform(request(path,"","이전 작업").param("version","0")).andExpect(redirectedUrl(ROOT+"#log-777"));
        assertThat(page(ROOT+"?open=true")).contains("벽면 누수");
    }

    @Test
    void enforcesScheduleDatesAndScopeAndBlocksArchivedSites() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(post(NEW).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(get(NEW+"?scheduleId=102").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(get("/customers/103/logs").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(request(NEW,key,"현장 사진").param("photoIds","102")).andExpect(model().attributeHasErrors("logForm"));
        db.update("UPDATE interior_cms.work_schedules SET ends_at=? WHERE id=101",OffsetDateTime.parse("2025-02-11T00:00:00+09:00"));
        mvc.perform(request(NEW,key,"종료일 자정")).andExpect(model().attributeHasErrors("logForm"));
        db.update("UPDATE interior_cms.work_schedules SET status='CANCELLED' WHERE id=101");
        assertThat(page(NEW)).contains("공사 일정 등록");
        mvc.perform(request(NEW,key,"취소 일정")).andExpect(model().attributeHasErrors("logForm"));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.work_logs",Integer.class)).isZero();
        db.update("UPDATE interior_cms.customers SET archived=TRUE WHERE id=11");
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(request(NEW,key,"보관")).andExpect(status().isNotFound());
    }
}
