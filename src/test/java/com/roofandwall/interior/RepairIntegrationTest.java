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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
class RepairIntegrationTest {
    private static final String ROOT = "/customers/101/repairs";
    private static final String NEW = ROOT + "/new";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;

    @BeforeEach
    void setup() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,password_hash,display_name,role,active)
                VALUES (1,1,'care-author','unused','접수 직원','OFFICE',TRUE),
                       (2,1,'care-crew','unused','방문 직원','OFFICE',TRUE),
                       (3,1,'care-retired','unused','퇴사 직원','OFFICE',FALSE),
                       (4,2,'care-other','unused','타사 직원','OFFICE',TRUE)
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
                    INSERT INTO interior_cms.attachments (id,company_id,project_id,uploader_id,created_at,updated_at,
                            record_type,record_id,storage_key,original_filename,content_type,size_bytes)
                    VALUES (?,1,?,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'SITE_PHOTO',?,?,'photo.jpg','image/jpeg',1)
                    """,p,p,p,"care-"+p);
            db.update("""
                    INSERT INTO interior_cms.site_photos (attachment_id,company_id,project_id,room_name,phase,width,height,
                              image_bytes,thumbnail_bytes,request_key,request_digest,file_index,updated_by)
                    VALUES (?,1,?,?,'AFTER',1,1,?,?,?,?,0,1)
                    """,p,p,"방"+p,new byte[]{1},new byte[]{1},key(),"test");
        }
    }

    private static String key() { return UUID.randomUUID().toString(); }
    private String page(String path) throws Exception {
        return mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private MockHttpServletRequestBuilder submit(String path) {
        return post(path).with(TestStaff.signedIn()).with(csrf());
    }

    private MockHttpServletRequestBuilder create(String key) {
        return create(key,"2025-01-01","2025-01-10");
    }

    private MockHttpServletRequestBuilder create(String key, String received, String due) {
        return submit(NEW).param("requestKey",key).param("category","들뜸").param("location","안방")
                .param("symptom","창가 <오른쪽> 들뜸").param("receivedDate",received)
                .param("dueDate",due).param("urgency","URGENT").param("chargeType","REVIEW")
                .param("companyId","2").param("createdBy","4").param("status","CLOSED");
    }

    private long insert() throws Exception {
        mvc.perform(create(key())).andExpect(status().is3xxRedirection());
        return db.queryForObject("SELECT id FROM interior_cms.after_service_requests WHERE project_id=101",Long.class);
    }

    private MockHttpServletRequestBuilder update(long id, int version, String status, String charge) {
        return submit(ROOT+"/"+id+"/update").param("version",""+version).param("status",status)
                .param("assigneeId","2").param("dueDate","2025-01-10").param("urgency","NORMAL").param("chargeType",charge);
    }

    private String state(long id) {
        return db.queryForObject("SELECT status FROM interior_cms.after_service_requests WHERE id=?",String.class,id);
    }

    @Test
    void schedulesVisitInSeoulDisplaysCoverageAndPreventsDuplicateSubmission() throws Exception {
        db.update("""
                INSERT INTO interior_cms.completion_inspections
                    (id,company_id,created_at,updated_at,project_id,requester_id,scope_checked,finish_checked,cleanup_checked,status)
                VALUES (301,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,101,1,TRUE,TRUE,TRUE,'COMPLETED')
                """);
        db.update("""
                INSERT INTO interior_cms.completion_warranties(company_id,inspection_id,process_name,starts_on,ends_on,terms)
                VALUES (1,301,'도배',DATE '2024-01-01',DATE '2025-01-01','도배 보증 안내')
                """);
        assertThat(page(NEW)).contains("도배 보증 안내","방101","방문 직원","_csrf").doesNotContain("방102","퇴사 직원","타사 직원");
        String token = key();
        mvc.perform(create(token).param("photoIds","101").param("assigneeId","2").param("visitAt","2025-01-03T10:20"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(create(token)).andExpect(model().attributeHasErrors("repairForm"));
        long id = db.queryForObject("SELECT id FROM interior_cms.after_service_requests WHERE company_id=1 AND created_by=1",Long.class);
        assertThat(state(id)).isEqualTo("SCHEDULED");
        assertThat(page(ROOT)).contains("방문 예정","2025.01.03 10:20","긴급","기한 초과","창가 &lt;오른쪽&gt; 들뜸");
        assertThat(page(ROOT+"/"+id)).contains("접수일 기준 기간 내","/photos/101/thumbnail","접수 직원","checked",">처리 중</option>")
                .doesNotContain("비용·수금 관리","방102");
        db.update("UPDATE interior_cms.staff_accounts SET role='ADMIN' WHERE id=1");
        assertThat(page(ROOT+"/"+id)).contains(ROOT+"/"+id+"/finance");
        mvc.perform(update(id,0,"IN_PROGRESS","FREE")).andExpect(redirectedUrl(ROOT+"/"+id));
        mvc.perform(update(id,0,"IN_PROGRESS","PAID")).andExpect(model().attributeHasErrors("repairForm"));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.repair_events",Integer.class)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.repair_photos",Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.site_photos",Integer.class)).isEqualTo(2);
    }

    @Test
    void resumingWorkVoidsTheOldCustomerConfirmationUntilTheNewResolutionIsConfirmed() throws Exception {
        long id = insert();
        String path = ROOT+"/"+id;
        mvc.perform(update(id,0,"ASSIGNED","FREE")).andExpect(redirectedUrl(path));
        mvc.perform(update(id,1,"IN_PROGRESS","FREE")).andExpect(redirectedUrl(path));
        mvc.perform(update(id,2,"RESOLVED","FREE").param("resolution","부분 보수")).andExpect(redirectedUrl(path));
        mvc.perform(update(id,3,"CONFIRMED","FREE").param("resolution","부분 보수").param("note","전화 확인"))
                .andExpect(redirectedUrl(path));
        mvc.perform(update(id,4,"CLOSED","FREE").param("resolution","전면 교체"))
                .andExpect(model().attributeHasErrors("repairForm"));
        mvc.perform(update(id,4,"IN_PROGRESS","FREE").param("note","추가 작업 요청"))
                .andExpect(redirectedUrl(path));
        assertThat(db.queryForObject("SELECT confirmed_at IS NULL FROM interior_cms.after_service_requests WHERE id=?",
                Boolean.class,id)).isTrue();
        mvc.perform(update(id,5,"RESOLVED","FREE").param("resolution","전면 교체")).andExpect(redirectedUrl(path));
        mvc.perform(update(id,6,"CLOSED","FREE").param("resolution","전면 교체"))
                .andExpect(model().attributeHasErrors("repairForm"));
        mvc.perform(update(id,6,"CONFIRMED","FREE").param("resolution","전면 교체").param("note","현장 재확인"))
                .andExpect(redirectedUrl(path));
        mvc.perform(update(id,7,"CLOSED","FREE").param("resolution","전면 교체")).andExpect(redirectedUrl(path));
        assertThat(page(path)).contains("전화 확인","추가 작업 요청","현장 재확인","전면 교체");
    }

    @Test
    void requiresResolutionCustomerConfirmationAndDecisionBeforeClosureAndLinksRecurrences() throws Exception {
        long id = insert();
        assertThat(state(id)).isEqualTo("RECEIVED");
        String url = ROOT+"/"+id;
        mvc.perform(update(id,0,"CLOSED","FREE")).andExpect(model().attributeHasErrors("repairForm"));
        mvc.perform(create(key()).param("previousId",""+id)).andExpect(model().attributeHasErrors("repairForm"));
        mvc.perform(update(id,0,"ASSIGNED","REVIEW")).andExpect(redirectedUrl(url));
        mvc.perform(update(id,1,"SCHEDULED","REVIEW").param("visitAt","2025-01-05T14:00")).andExpect(redirectedUrl(url));
        mvc.perform(update(id,2,"IN_PROGRESS","REVIEW")).andExpect(redirectedUrl(url));
        mvc.perform(update(id,3,"RESOLVED","REVIEW")).andExpect(model().attributeHasErrors("repairForm"));
        mvc.perform(update(id,3,"RESOLVED","REVIEW").param("resolution","재시공")).andExpect(redirectedUrl(url));
        mvc.perform(update(id,4,"CONFIRMED","REVIEW").param("resolution","재시공")).andExpect(model().attributeHasErrors("repairForm"));
        mvc.perform(update(id,4,"CONFIRMED","REVIEW").param("resolution","재시공").param("note","유선 확인"))
                .andExpect(redirectedUrl(url));
        mvc.perform(update(id,5,"CLOSED","REVIEW").param("resolution","재시공")).andExpect(model().attributeHasErrors("repairForm"));
        mvc.perform(update(id,5,"CLOSED","FREE").param("resolution","재시공")).andExpect(redirectedUrl(url));
        assertThat(state(id)).isEqualTo("CLOSED");
        assertThat(page(url)).contains("유선 확인","고객 확인","종결","같은 하자 재접수").doesNotContain("처리 이력 저장");
        assertThat(page(ROOT+"?open=true")).doesNotContain("재시공","창가");
        assertThat(page(NEW+"?previousId="+id)).contains("이전 접수 #"+id,"안방");
        var stale = mvc.perform(update(id,6,"IN_PROGRESS","FREE").param("note","추가 방문 필요"))
                .andExpect(model().attributeHasErrors("repairForm")).andReturn();
        assertThat(stale.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("최신 기록 확인","추가 방문 필요")
                .containsPattern("<option(?=[^>]*value=\"IN_PROGRESS\")(?=[^>]*selected)[^>]*>");
        mvc.perform(create(key()).param("previousId",""+id)).andExpect(model().attributeHasErrors("repairForm"));
        var today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).toString();
        mvc.perform(create(key(),today,today).param("previousId",""+id)).andExpect(status().is3xxRedirection());
        mvc.perform(create(key(),today,today).param("previousId",""+id)).andExpect(model().attributeHasErrors("repairForm"));
        long next = db.queryForObject("SELECT id FROM interior_cms.after_service_requests WHERE previous_request_id=?",Long.class,id);
        assertThat(page(url)).contains("재접수 #"+next);
        assertThat(page(ROOT+"/"+next)).contains("이전 접수 #"+id);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.repair_events WHERE repair_id=?",Integer.class,id)).isEqualTo(7);
    }

    @Test
    void protectsChargedCasesArchivedCustomersAndOriginalLegacyRecords() throws Exception {
        long id = insert();
        mvc.perform(update(id,0,"ASSIGNED","PAID")).andExpect(status().is3xxRedirection());
        db.update("UPDATE interior_cms.after_service_requests SET charge_amount=10000 WHERE id=?",id);
        mvc.perform(update(id,1,"IN_PROGRESS","FREE")).andExpect(model().attributeHasErrors("repairForm"));
        assertThat(state(id)).isEqualTo("ASSIGNED");
        db.update("""
                INSERT INTO interior_cms.after_service_requests
                    (id,company_id,created_at,updated_at,project_id,received_date,symptom,urgency,status)
                VALUES (9999,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,101,DATE '2024-01-01','이전 증상','NORMAL','OPEN')
                """);
        assertThat(page(ROOT+"/9999")).contains("이전 증상","조회만 가능합니다");
        mvc.perform(update(9999,0,"ASSIGNED","FREE")).andExpect(model().attributeHasErrors("repairForm"));
        assertThat(state(9999)).isEqualTo("OPEN");
        db.update("UPDATE interior_cms.customers SET archived=TRUE WHERE id=11");
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(update(id,1,"IN_PROGRESS","PAID")).andExpect(status().isNotFound());
    }

    @Test
    void rejectsOtherSitesInactiveStaffInvalidDatesAndMissingCsrf() throws Exception {
        mvc.perform(post(NEW).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(get("/customers/103/repairs").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        for (String s : new String[]{"3","4"}) {
            mvc.perform(create(key()).param("assigneeId",s)).andExpect(model().attributeHasErrors("repairForm"));
        }
        mvc.perform(create(key()).param("photoIds","102")).andExpect(model().attributeHasErrors("repairForm"));
        mvc.perform(create(key()).param("photoIds","101","101")).andExpect(model().attributeHasErrors("repairForm"));
        mvc.perform(create(key()).param("visitAt","2024-01-01T10:00")).andExpect(model().attributeHasErrors("repairForm"));
        long id = insert();
        mvc.perform(get("/customers/102/repairs/"+id).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(submit("/customers/102/repairs/"+id+"/update").param("version","0")).andExpect(status().isNotFound());
    }
}
