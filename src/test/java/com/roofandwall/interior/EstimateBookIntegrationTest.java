package com.roofandwall.interior;

import com.roofandwall.interior.work.WorkBoardService;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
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

import java.time.OffsetDateTime;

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
class EstimateBookIntegrationTest {
    private static final String ROOT="/customers/201/estimates";
    private static final String FIRST=ROOT+"/301";
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired WorkBoardService boards;

    @BeforeEach
    void seed() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,display_name,password_hash,role,active)
                VALUES (1,1,'owner','담당자','unused','OFFICE',true),(2,2,'outside','외부','unused','OFFICE',true)
                """);
        db.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,archived)
                VALUES (101,1,'강유나','01000000000',false),(102,2,'다른 고객','01000000001',false)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status)
                VALUES (201,1,101,'성수 매장','서울','ESTIMATING'),(202,1,101,'다른 매장','부산','ESTIMATING'),
                       (203,2,102,'외부 업체','제주','ESTIMATING')
                """);
        db.update("""
                INSERT INTO interior_cms.estimates (id,company_id,project_id,created_at,updated_at,revision,status,
                        discount,tax_rate,supply_amount,tax_amount,total_amount,scope_of_work,excluded_work)
                VALUES (301,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'DRAFT',0,0.1,2000,200,2200,'천장 도배','철거 제외'),
                       (302,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,2,'DRAFT',0,0.1,3000,300,3300,'천장 도배','철거 제외'),
                       (303,2,203,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'DRAFT',0,0,0,0,0,NULL,NULL)
                """);
        line(301,2);
        line(302,3);
    }

    private void line(int estimate,int count) {
        db.update("""
                INSERT INTO interior_cms.estimate_items (company_id,estimate_id,created_at,updated_at,category,name,unit,
                        quantity,unit_price,amount)
                VALUES (1,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'도배','벽지','㎡',?,1000,?)
                """,estimate,count,count*1000);
    }

    private void event(String status,int version,boolean ok) throws Exception {
        mvc.perform(post(FIRST+"/events").with(TestStaff.signedIn()).with(csrf())
                .param("version",String.valueOf(version)).param("action",status).param("issuer","지붕과벽 건축팀")
                .param("channel","전화").param("note","사내 메모"))
                .andExpect(redirectedUrl(FIRST)).andExpect(flash().attributeExists(ok ? "message" : "warning"));
    }

    @Test
    void listsRevisionsComparesItemsAndRejectsOtherSitesOrTenants() throws Exception {
        mvc.perform(get(ROOT).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("2차 견적")));
        mvc.perform(get(ROOT+"/302").param("compare","301").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("+1,100원")))
                .andExpect(content().string(containsString("벽지")));
        for (String url : new String[]{FIRST+"?compare=303",ROOT+"/303","/customers/202/estimates/301",
                "/customers/203/estimates/303/pdf","/customers/202/estimates/301/pdf"})
            mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(post(FIRST+"/events").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        db.update("UPDATE interior_cms.customers SET archived=true WHERE id=101");
        mvc.perform(get(FIRST).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(get(FIRST+"/pdf").with(TestStaff.signedIn())).andExpect(status().isNotFound());
    }

    @Test
    void requiresPricedLinesAndConsistentTotalsBeforeConfirmation() throws Exception {
        mvc.perform(get(FIRST+"/pdf").with(TestStaff.signedIn())).andExpect(status().isConflict());
        event("SENT",0,false);
        db.update("UPDATE interior_cms.estimate_items SET quantity_missing=true WHERE estimate_id=301");
        event("CONFIRMED",0,false);
        db.update("UPDATE interior_cms.estimate_items SET quantity_missing=false,amount=100 WHERE estimate_id=301");
        event("CONFIRMED",0,false);
        assertThat(db.queryForObject("SELECT count(*) FROM interior_cms.estimate_events",Integer.class)).isZero();
    }

    @Test
    void confirmsOnceAndPreservesHeaderInKoreanPdfWithoutInternalNotes() throws Exception {
        event("CONFIRMED",0,true);
        event("CONFIRMED",0,false);
        event("SENT",0,false);
        event("SENT",1,true);
        db.update("UPDATE interior_cms.customers SET name='변경 고객' WHERE id=101");
        db.update("UPDATE interior_cms.construction_projects SET address='변경 주소' WHERE id=201");
        var response=mvc.perform(get(FIRST+"/pdf").with(TestStaff.signedIn()).param("customerName","잘못된 값"))
                .andExpect(status().isOk()).andExpect(content().contentType("application/pdf"))
                .andExpect(header().string("Content-Disposition",containsString("attachment"))).andReturn().getResponse();
        try (var pdf=Loader.loadPDF(response.getContentAsByteArray())) {
            assertThat(new PDFTextStripper().getText(pdf)).contains("지붕과벽 건축팀","강유나","성수 매장","서울","m²","2,200")
                    .doesNotContain("사내 메모","변경 고객","변경 주소","잘못된 값","?");
        }
        assertThat(db.queryForObject("SELECT count(*) FROM interior_cms.estimate_events",Integer.class)).isEqualTo(2);
    }

    @Test
    void repliesStopSentRemindersAndDoNotCreateAContract() throws Exception {
        db.update("UPDATE interior_cms.construction_projects SET created_at=? WHERE id=201",OffsetDateTime.now().minusDays(10));
        event("CONFIRMED",0,true);
        event("SENT",1,true);
        db.update("UPDATE interior_cms.estimate_events SET created_at=? WHERE event_type='SENT'",OffsetDateTime.now().minusDays(4));
        assertThat(boards.board(1,1,true,"open").alerts()).anyMatch(a->a.label().equals("견적 회신 확인"));
        event("ACCEPTED",2,true);
        event("DECLINED",2,false);
        assertThat(boards.board(1,1,true,"open").alerts()).noneMatch(a->a.label().equals("견적 회신 확인"));
        assertThat(db.queryForObject("SELECT status FROM interior_cms.construction_projects WHERE id=201",String.class))
                .isEqualTo("ESTIMATING");
    }

    @Test
    void customerArchiveWarnsAboutEstimatesAndRejectsAnOutdatedReview() throws Exception {
        mvc.perform(get("/customers/201/delete").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("견적서 2건")));
        event("CONFIRMED",0,true);
        mvc.perform(post("/customers/201/delete").with(TestStaff.signedIn()).with(csrf())
                .param("customerVersion","0").param("projectVersion","0")
                .param("confirmed","true").param("siteRevision","2")).andExpect(model().hasErrors());
    }

    @Test
    void requiresAnActiveStaffAccountEvenWhenSessionWasCreatedEarlier() throws Exception {
        db.update("UPDATE interior_cms.staff_accounts SET active=false WHERE id=1");
        for (String url : new String[]{FIRST,FIRST+"/pdf",ROOT+"/new","/customers/201/measurements","/customers/201/photos"})
            mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(post(FIRST+"/events").with(TestStaff.signedIn()).with(csrf())
                .param("action","CONFIRMED").param("version","0").param("issuer","발행 업체"))
                .andExpect(status().isForbidden());
    }

    @Test
    void legacyConfirmedDocumentsStayReadableWithoutReissuingFromCurrentData() throws Exception {
        db.update("UPDATE interior_cms.estimates SET status='CONFIRMED', confirmed_at=CURRENT_TIMESTAMP WHERE id=301");
        mvc.perform(get(FIRST).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("이전 견적의 확정 당시")));
        mvc.perform(get(FIRST+"/pdf").with(TestStaff.signedIn())).andExpect(status().isConflict());
        event("SENT",0,false);
        db.update("UPDATE interior_cms.estimates SET status='DRAFT' WHERE id=301");
        event("CONFIRMED",0,false);
    }

    @Test
    void longQuoteRepeatsColumnTitlesAndPrintsTheLastPage() throws Exception {
        for(int i=0;i<48;i++) line(301,1);
        db.update("UPDATE interior_cms.estimates SET supply_amount=50000,tax_amount=5000,total_amount=55000 WHERE id=301");
        event("CONFIRMED",0,true);
        var data=mvc.perform(get(FIRST+"/pdf").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try(var pdf=Loader.loadPDF(data)) {
            assertThat(pdf.getNumberOfPages()).isGreaterThan(1);
            var text=new PDFTextStripper().getText(pdf);
            assertThat(text.split("공정 / 품목",-1).length).isGreaterThan(2);
            assertThat(text).contains("철거 제외","55,000");
        }
    }
}
