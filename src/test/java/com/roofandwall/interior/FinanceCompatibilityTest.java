package com.roofandwall.interior;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.sql.init.schema-locations=classpath:test-schema.sql," +
        "classpath:db/project-history.sql,classpath:db/common-history.sql,classpath:db/assignments.sql," +
        "classpath:db/quick-inquiries.sql,classpath:db/followup-tasks.sql,classpath:site-base.sql," +
        "classpath:db/measurements.sql,classpath:db/site-photos.sql,classpath:db/estimate-events.sql," +
        "classpath:billing-base.sql,classpath:db/contract-billing.sql,classpath:operations-base.sql," +
        "classpath:db/site-operations.sql,classpath:finance-base.sql")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners=DependencyInjectionTestExecutionListener.class,inheritListeners=false)
class FinanceCompatibilityTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;

    @Test
    void phaseFiveStillRunsBeforeFinanceIsInstalled() throws Exception {
        db.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,display_name,role,password_hash,active)
                VALUES(1,1,'one','직원','ADMIN','x',true)
                """);
        db.update("INSERT INTO interior_cms.customers(id,company_id,name,phone,archived) VALUES (1,1,'고객','01000000000',false)");
        db.update("INSERT INTO interior_cms.construction_projects(id,company_id,customer_id,name,address,status) VALUES (10,1,1,'현장','서울','CONTRACTED')");
        mvc.perform(get("/home").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("수금 현황")))
                .andExpect(content().string(containsString("시공 현황")))
                .andExpect(content().string(not(containsString("href=\"/finance\""))));
        mvc.perform(get("/customers?projectId=10").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("/customers/10/payments")))
                .andExpect(content().string(containsString("/customers/10/orders")));
        mvc.perform(get("/customers/10/delete").with(TestStaff.signedIn())).andExpect(status().isOk());
        mvc.perform(get("/schedule").with(TestStaff.signedIn())).andExpect(status().isOk());
        mvc.perform(get("/customers/10/orders").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("/customers/10/costs"))));
        mvc.perform(get("/customers/10/logs").with(TestStaff.signedIn())).andExpect(status().isOk());
        mvc.perform(get("/finance").with(TestStaff.signedIn())).andExpect(status().isServiceUnavailable());
    }
}
