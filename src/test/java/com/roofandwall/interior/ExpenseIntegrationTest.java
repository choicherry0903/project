package com.roofandwall.interior;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
@Transactional
class ExpenseIntegrationTest {
    private static final String BASE = "/customers/501/costs";
    private static final String NEW = BASE + "/new";
    private static final String DAY = "2025-05-01";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setup() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,password_hash,display_name,role,active)
                VALUES (1,1,'cost-admin','unused','직원','ADMIN',TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.partner_workers (id,company_id,name,company_name,trade,request_key)
                VALUES (1,1,'협력기사','서울목공','목공',?),(2,2,'타사기사','타사','목공',?)
                """,key(),key());
        jdbc.update("""
                INSERT INTO interior_cms.customers(id,company_id,name,phone,archived)
                VALUES (1,1,'고객','010',FALSE),(2,2,'타사','011',FALSE),(3,1,'보관','012',TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status)
                VALUES (501,1,1,'공사','서울','IN_PROGRESS'),(502,1,1,'옆집','서울','IN_PROGRESS'),
                       (503,2,2,'타사','경기','IN_PROGRESS'),(504,1,3,'보관','경기','COMPLETED')
                """);
        for (int id : new int[]{501,502}) {
            jdbc.update("""
                    INSERT INTO interior_cms.work_schedules(id,company_id,project_id,created_at,updated_at,type,starts_at,ends_at,status)
                    VALUES (?,1,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'목공','2025-05-01 08:00:00+09','2025-05-03 00:00:00+09','COMPLETED')
                    """,id,id);
            jdbc.update("""
                    INSERT INTO interior_cms.worker_assignments(company_id,created_at,updated_at,schedule_id,worker_id,team_leader)
                    VALUES (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,1,TRUE)
                    """,id);
        }
        jdbc.update("""
                INSERT INTO interior_cms.partner_assignments(company_id,created_at,updated_at,schedule_id,worker_id,team_leader)
                VALUES (1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,501,1,FALSE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.work_logs(id,company_id,schedule_id,created_at,updated_at,author_id,work_date,content,resolved)
                VALUES (77,1,501,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'2025-05-01','작업',FALSE)
                """);
    }

    private static String key() { return UUID.randomUUID().toString(); }
    private long count() { return jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.project_costs",Long.class); }
    private static MockMultipartFile photo() throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20,20,BufferedImage.TYPE_INT_RGB),"png",output);
        return new MockMultipartFile("receipt","receipt.png","image/png",output.toByteArray());
    }
    private static MockMultipartHttpServletRequestBuilder labor(String key,String project,String code,String date) throws Exception {
        return multipart("/customers/"+project+"/costs/new").file(photo()).with(TestStaff.signedIn()).with(csrf())
                .param("kind","LABOR").param("requestKey",key).param("scheduleId",project).param("scheduleVersion","0")
                .param("incurredDate",date).param("processName","목공").param("rows[0].selected","true")
                .param("rows[0].code",code).param("rows[0].dailyRate","100,001");
    }
    private static MockHttpServletRequestBuilder cost(String key,String kind) {
        return post(NEW).with(TestStaff.signedIn()).with(csrf()).param("kind",kind).param("requestKey",key)
                .param("incurredDate",DAY).param("title","운반").param("processName","목공").param("amount","50000");
    }

    @Test
    void linksWorkLogAndChargesActualAttendanceOnceWithSharedReceipt() throws Exception {
        mvc.perform(get(NEW+"?kind=LABOR&logId=77").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("협력기사"))).andExpect(content().string(containsString("rows[0].dailyRate")));
        String key = key();
        for (int n=0;n<2;n++) mvc.perform(labor(key,"501","S1",DAY)
                        .param("logId","77").param("logVersion","0").param("rows[0].halfDay","true")
                        .param("rows[0].overtime","10000").param("rows[0].saveRate","true")
                        .param("rows[1].selected","true").param("rows[1].code","P1").param("rows[1].dailyRate","120000"))
                .andExpect(status().is3xxRedirection());
        assertThat(count()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT SUM(supply_amount) FROM interior_cms.project_costs WHERE log_id=77",Long.class))
                .isEqualTo(180001);
        var ids = jdbc.queryForList("SELECT id FROM interior_cms.project_costs",Long.class);
        for (long id : ids) mvc.perform(get(BASE+"/"+id+"/receipt").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().contentType("image/png")).andExpect(header().string("Cache-Control",containsString("no-store")));
        mvc.perform(get(NEW+"?kind=LABOR&scheduleId=501").with(TestStaff.signedIn()))
                .andExpect(content().string(containsString("100001")));
        mvc.perform(labor(key,"501","S1",DAY)).andExpect(model().hasErrors());
        mvc.perform(labor(key(),"501","S1",DAY).param("rows[0].rateVersion","0").param("rows[0].halfDay","true"))
                .andExpect(model().hasErrors());
        mvc.perform(labor(key(),"502","S1",DAY).param("rows[0].rateVersion","0")).andExpect(model().hasErrors());
        mvc.perform(labor(key(),"502","S1",DAY).param("rows[0].rateVersion","0").param("rows[0].halfDay","true"))
                .andExpect(status().is3xxRedirection());
        assertThat(count()).isEqualTo(3);
    }

    @Test
    void paidLaborProtectsWorkDateUntilBothPaymentAndCostAreCancelled() throws Exception {
        mvc.perform(labor(key(),"501","P1",DAY).param("logId","77").param("logVersion","0"))
                .andExpect(status().is3xxRedirection());
        long cost=jdbc.queryForObject("SELECT id FROM interior_cms.project_costs WHERE log_id=77",Long.class);
        String path=BASE+"/"+cost;
        mvc.perform(post(path+"/payments").with(TestStaff.signedIn()).with(csrf())
                .param("version","0").param("amount","100001").param("paidDate",DAY).param("requestKey",key()))
                .andExpect(flash().attributeExists("success"));
        long payment=jdbc.queryForObject("SELECT id FROM interior_cms.cost_payments WHERE cost_id=?",Long.class,cost);
        mvc.perform(post(path+"/cancel").with(TestStaff.signedIn()).with(csrf())
                .param("version","1").param("reason","출근일 정정")).andExpect(flash().attributeExists("problem"));
        mvc.perform(moveWorkDate()).andExpect(model().attributeHasErrors("logForm"));
        mvc.perform(post(path+"/cancel").with(TestStaff.signedIn()).with(csrf())
                .param("version","1").param("paymentId",""+payment).param("reason","출근일 정정"))
                .andExpect(flash().attributeExists("success"));
        mvc.perform(moveWorkDate()).andExpect(model().attributeHasErrors("logForm"));
        mvc.perform(post(path+"/cancel").with(TestStaff.signedIn()).with(csrf())
                .param("version","2").param("reason","출근일 정정")).andExpect(flash().attributeExists("success"));
        mvc.perform(moveWorkDate()).andExpect(status().is3xxRedirection());
        assertThat(jdbc.queryForObject("SELECT work_date FROM interior_cms.work_logs WHERE id=77",java.time.LocalDate.class))
                .isEqualTo(java.time.LocalDate.of(2025,5,2));
        mvc.perform(labor(key(),"501","P1","2025-05-02").param("logId","77").param("logVersion","1"))
                .andExpect(status().is3xxRedirection());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.project_costs WHERE log_id=77 AND voided_at IS NULL",Long.class))
                .isOne();
    }

    private static MockHttpServletRequestBuilder moveWorkDate() {
        return post("/customers/501/logs/77/edit").with(TestStaff.signedIn()).with(csrf())
                .param("scheduleId","501").param("headcount","1").param("workDate","2025-05-02")
                .param("content","출근일 정정").param("version","0");
    }

    @Test
    void rejectsStaleVersionsUnassignedPeopleAndWrongDates() throws Exception {
        mvc.perform(labor(key(),"501","P2",DAY)).andExpect(model().hasErrors());
        mvc.perform(labor(key(),"501","P1","2025-05-03")).andExpect(model().hasErrors());
        mvc.perform(labor(key(),"501","P1","2025-05-02").param("logId","77").param("logVersion","0"))
                .andExpect(model().hasErrors());
        mvc.perform(labor(key(),"501","P1",DAY).param("logId","77").param("logVersion","9")).andExpect(model().hasErrors());
        mvc.perform(labor(key(),"501","P1",DAY).param("rows[0].rateVersion","7")).andExpect(model().hasErrors());
        jdbc.update("UPDATE interior_cms.work_schedules SET version=1 WHERE id=501");
        mvc.perform(labor(key(),"501","S1",DAY)).andExpect(model().hasErrors());
        assertThat(count()).isZero();
    }

    @Test
    void registersPartnerAndGeneralExpenseAndRejectsInvalidImage() throws Exception {
        mvc.perform(get(NEW).with(TestStaff.signedIn())).andExpect(status().isOk()).andExpect(content().string(containsString("기타 경비")));
        mvc.perform(get(NEW+"?kind=OUTSOURCE").with(TestStaff.signedIn())).andExpect(content().string(containsString("서울목공")));
        mvc.perform(cost(key(),"OUTSOURCE").param("partner","P2")).andExpect(model().hasErrors());
        mvc.perform(cost(key(),"OUTSOURCE").param("partner","P1")).andExpect(status().is3xxRedirection());
        mvc.perform(cost(key(),"EXPENSE").param("payee","운송사")).andExpect(status().is3xxRedirection());
        mvc.perform(multipart(NEW).file(new MockMultipartFile("receipt","bad.png","image/png",new byte[15]))
                .with(TestStaff.signedIn()).with(csrf()).param("kind","EXPENSE").param("requestKey",key())
                .param("incurredDate",DAY).param("title","교통비").param("processName","공통").param("amount","12").param("payee","차량"))
                .andExpect(model().hasErrors());
        assertThat(count()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT payee FROM interior_cms.project_costs WHERE category='OUTSOURCE'",String.class))
                .contains("서울목공");
    }

    @Test
    void deniesNonFinancialUsersAndReceiptsOutsideTheSite() throws Exception {
        mvc.perform(labor(key(),"501","S1",DAY)).andExpect(status().is3xxRedirection());
        var id = jdbc.queryForObject("SELECT id FROM interior_cms.project_costs",Long.class);
        for (int p : new int[]{502,503,504}) mvc.perform(get("/customers/"+p+"/costs/"+id+"/receipt").with(TestStaff.signedIn()))
                .andExpect(status().isNotFound());
        mvc.perform(post(NEW).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        jdbc.update("UPDATE interior_cms.staff_accounts SET role='OFFICE' WHERE id=1");
        mvc.perform(get(BASE+"/"+id+"/receipt").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(get(NEW).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(cost(key(),"EXPENSE").param("payee","업체")).andExpect(status().isForbidden());
        assertThat(count()).isEqualTo(1);
    }
}
