package com.roofandwall.interior;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CustomerRaceIT extends StaffRaceSupport {

    @Test
    void competingEditsCommitOneConsistentCustomerAndProject() throws Exception {
        var results = race(edit(alice, "가"), edit(bob, "나"));
        var saved = winner(results, "최신 정보를 다시", "siteAddress");
        var row = db.queryForMap("""
                SELECT c.name AS customer, p.name AS project, p.address, c.version AS cv, p.version AS pv
                FROM interior_cms.customers c JOIN interior_cms.construction_projects p ON p.customer_id=c.id
                    AND p.company_id=c.company_id WHERE c.company_id=1 AND c.id=? AND p.id=?
                """, customerId, projectId);
        assertThat(row).containsEntry("customer", saved.getRequest().getParameter("customerName"))
                .containsEntry("project", saved.getRequest().getParameter("projectName"))
                .containsEntry("address", saved.getRequest().getParameter("siteAddress"))
                .containsEntry("cv", 1L).containsEntry("pv", 1L);
    }

    @Test
    void simultaneousQuickAndFullRegistrationMustAskBeforeCreatingASecondCustomer() throws Exception {
        for (int n = 0; n < 3; n++) {
            String digits = "0100000750"+n;
            var results = race(post("/customers/insertCustomer").session(alice).with(csrf())
                            .param("requestKey", UUID.randomUUID().toString())
                            .param("customerName","신규 현장 고객").param("customerPhone",digits)
                            .param("siteAddress","부산").param("projectName","거실 도배"),
                    inquiry("010-0000-750"+n));
            assertThat(db.queryForObject("""
                    SELECT COUNT(*) FROM interior_cms.customers
                    WHERE company_id=1 AND REGEXP_REPLACE(phone, '[^0-9]', '', 'g')=?
                    """, Integer.class, digits)).isOne();
            winner(results, "별도", "customerName");
        }
        mvc.perform(inquiry("010-0000-7500").param("checkedPhone","01000007500").param("customerChoice","new"))
                .andExpect(status().is3xxRedirection());
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM interior_cms.customers
                WHERE company_id=1 AND REGEXP_REPLACE(phone, '[^0-9]', '', 'g')='01000007500'
                """, Integer.class)).isEqualTo(2);
    }

    @Test
    void twoConversionsKeepTheOriginalInquiryAndMoveItsTaskExactlyOnce() throws Exception {
        String path = mvc.perform(inquiry("010-0000-7599").param("dueAt","2030-04-04T14:00"))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        long id = Long.parseLong(path.substring(path.lastIndexOf('/')+1));
        long task = db.queryForObject("SELECT id FROM interior_cms.followup_tasks WHERE inquiry_id=?", Long.class, id);
        var saved = winner(race(convert(alice, path, "가"), convert(bob, path, "나")),
                "이미 현장으로 전환", "siteAddress");
        var row = db.queryForMap("""
                SELECT p.id, p.name, p.address, t.version, t.inquiry_id, i.customer_id
                FROM interior_cms.quick_inquiries i
                JOIN interior_cms.construction_projects p ON p.id=i.project_id AND p.customer_id=i.customer_id
                JOIN interior_cms.followup_tasks t ON t.project_id=p.id AND t.customer_id=p.customer_id
                WHERE i.id=? AND t.id=?
                """, id, task);
        assertThat(row).containsEntry("name", saved.getRequest().getParameter("projectName"))
                .containsEntry("address", saved.getRequest().getParameter("siteAddress"))
                .containsEntry("version", 1L).containsEntry("inquiry_id", null);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.construction_projects WHERE customer_id=?",
                Integer.class, row.get("customer_id"))).isOne();
        assertThat(db.queryForList("SELECT content FROM interior_cms.project_history_items WHERE project_id=?",
                String.class, row.get("id"))).containsExactly("방문 일정 문의");
    }

    @Test
    void simultaneousEstimatesHaveDistinctRevisionsAndCompetingEditsPreserveTheLosersInput() throws Exception {
        var created = race(estimate(alice, "new", "100").param("requestKey",UUID.randomUUID().toString()),
                estimate(bob, "new", "200").param("requestKey",UUID.randomUUID().toString()));
        assertThat(created).extracting(r -> r.getResponse().getStatus()).containsExactly(302,302);
        assertThat(db.queryForList("""
                SELECT revision FROM interior_cms.estimates WHERE project_id=? ORDER BY revision
                """, Integer.class, projectId)).containsExactly(1,2);
        long id = db.queryForObject("SELECT id FROM interior_cms.estimates WHERE project_id=? AND revision=1",
                Long.class, projectId);
        String line = db.queryForObject("SELECT id FROM interior_cms.estimate_items WHERE estimate_id=?", Long.class, id).toString();
        var edited = race(estimate(alice, id+"/edit", "300").param("version","0").param("items[0].id",line),
                estimate(bob, id+"/edit", "400").param("version","0").param("items[0].id",line));
        var saved = winner(edited,"견적 내용이 변경되었습니다","scopeOfWork");
        long price = Long.parseLong(saved.getRequest().getParameter("items[0].unitPrice"));
        var quote = db.queryForMap("""
                SELECT e.version, e.total_amount, e.scope_of_work, i.unit_price
                FROM interior_cms.estimates e JOIN interior_cms.estimate_items i ON i.estimate_id=e.id WHERE e.id=?
                """, id);
        assertThat(quote).containsEntry("version",1L).containsEntry("total_amount",price*11/10)
                .containsEntry("unit_price",price).containsEntry("scope_of_work","범위 "+price);
    }

    private MvcResult winner(List<MvcResult> results, String warning, String preservedField) throws Exception {
        assertThat(results).extracting(r -> r.getResponse().getStatus()).containsExactlyInAnyOrder(302,200);
        var rejected = results.stream().filter(r -> r.getResponse().getStatus()==200).findFirst().orElseThrow();
        assertThat(rejected.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(warning, rejected.getRequest().getParameter(preservedField));
        return results.stream().filter(r -> r.getResponse().getStatus()==302).findFirst().orElseThrow();
    }

    private MockHttpServletRequestBuilder edit(MockHttpSession session, String suffix) {
        return post("/customers/"+projectId+"/edit").session(session).with(csrf())
                .param("customerVersion","0").param("projectVersion","0")
                .param("customerName","고객 "+suffix).param("customerPhone","010-0000-7411")
                .param("projectName","현장 "+suffix).param("siteAddress","서울 "+suffix);
    }

    private MockHttpServletRequestBuilder inquiry(String phone) {
        return post("/inquiries/new").session(bob).with(csrf()).param("requestKey",UUID.randomUUID().toString())
                .param("customerName","신규 상담 고객").param("customerPhone",phone).param("memo","방문 일정 문의");
    }

    private MockHttpServletRequestBuilder convert(MockHttpSession session, String path, String suffix) {
        return post(path+"/convert").session(session).with(csrf())
                .param("projectName","신규 현장 "+suffix).param("siteAddress","대구 "+suffix);
    }

    private MockHttpServletRequestBuilder estimate(MockHttpSession session, String path, String price) {
        return post("/customers/"+projectId+"/estimates/"+path).session(session).with(csrf())
                .param("scopeOfWork","범위 "+price).param("items[0].category","도배")
                .param("items[0].name","안방 도배").param("items[0].unit","식")
                .param("items[0].quantity","1").param("items[0].unitPrice",price);
    }
}
