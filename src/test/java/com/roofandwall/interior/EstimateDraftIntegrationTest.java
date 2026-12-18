package com.roofandwall.interior;

import com.roofandwall.interior.estimate.EstimateForm;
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

import java.math.BigDecimal;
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
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
@Transactional
class EstimateDraftIntegrationTest {
    private static final String BASE = "/customers/101/estimates/";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setup() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts (id, company_id, username, password_hash, display_name, role, active)
                VALUES (1, 1, 'estimate-drafter', 'unused', '실측 직원', 'OFFICE', TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id, company_id, name, phone, archived)
                VALUES (11, 1, '견적 고객', '01012340000', FALSE),
                       (12, 1, '보관 고객', '01012340001', TRUE),
                       (13, 2, '타사 고객', '01012340002', FALSE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id, company_id, customer_id, name, address, status)
                VALUES (101, 1, 11, '거실', '주소1', 'ESTIMATING'), (102, 1, 11, '주방', '주소2', 'CONSULTATION'),
                       (103, 1, 12, '보관', '주소3', 'CONSULTATION'), (104, 2, 13, '타사', '주소4', 'CONSULTATION')
                """);
    }

    @Test
    void newFormLoadsOnlyCurrentMeasurementsAndRespectsCeilingSelection() throws Exception {
        jdbc.update("""
                INSERT INTO interior_cms.room_measurements
                    (company_id, project_id, surveyor_id, created_at, updated_at, revision, room_name, room_key,
                     perimeter, height, opening_area, ceiling_area, include_ceiling)
                VALUES (1, 101, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 1, '이전 실측', 'A', 10, 2, 0, 7, TRUE),
                       (1, 101, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 2, '안방', 'A', 12, 2.5, 1.25, 7, FALSE),
                       (1, 101, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 1, '작은방', 'B', 10, 2, 0, 7, TRUE),
                       (1, 102, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 1, '다른 현장 실측', 'C', 8, 2, 0, 7, TRUE)
                """);
        String html = mvc.perform(get(BASE + "new").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(view().name("estimate/form"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("안방", "작은방", "data-area=\"28.75\"", "data-area=\"27.00\"",
                        "items[0].name", "name=\"taxPercent\"", "value=\"10\"", "_csrf")
                .doesNotContain("이전 실측", "다른 현장 실측");
    }

    @Test
    void recomputesRoundedLinesAndTaxAndDeduplicatesSubmissions() throws Exception {
        String key = UUID.randomUUID().toString();
        for (int i = 0; i < 2; i++) {
            mvc.perform(row("new", "1.25", "82").param("requestKey", key)
                            .param("items[1].category", "기타").param("items[1].name", "추가 공정")
                            .param("items[1].unit", "식").param("items[1].quantity", "1.5").param("items[1].unitPrice", "1")
                            .param("discount", "10").param("taxPercent", "10").param("validUntil", "2030-10-01")
                            .param("scopeOfWork", "벽면").param("excludedWork", "천장")
                            .param("status", "CONFIRMED").param("companyId", "2").param("revision", "20")
                            .param("items[0].amount", "9").param("totalAmount", "9"))
                    .andExpect(status().is3xxRedirection()).andExpect(redirectedUrlPattern(BASE + "*"));
        }
        assertThat(count()).isOne();
        assertThat(jdbc.queryForList("SELECT amount FROM interior_cms.estimate_items ORDER BY id", Long.class))
                .containsExactly(103L, 2L);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM interior_cms.estimates
                WHERE company_id=1 AND project_id=101 AND revision=1 AND status='DRAFT' AND discount=10
                  AND supply_amount=95 AND tax_rate=0.1 AND tax_amount=10 AND total_amount=105
                  AND valid_until=DATE '2030-10-01' AND scope_of_work='벽면' AND excluded_work='천장'
                """, Integer.class)).isOne();
    }

    @Test
    void reusedKeyPreservesChangedItemsEvenWithTheSameTotalAndAllowsExplicitResubmission() throws Exception {
        long saved = create();
        String key = jdbc.queryForObject("SELECT request_key FROM interior_cms.estimates WHERE id=?", String.class, saved);
        mvc.perform(row("new", "1.00", "100").param("requestKey", key).param("taxPercent", "10.00"))
                .andExpect(redirectedUrl(BASE + saved));

        var draft = retained(row("new", "2", "50"), key, saved);
        assertThat(draft.getItems().getFirst().getQuantity()).isEqualTo("2");
        assertThat(draft.getItems().getFirst().getUnitPrice()).isEqualTo("50");
        assertThat(count()).isOne();
        assertThat(jdbc.queryForObject("SELECT unit_price FROM interior_cms.estimate_items WHERE estimate_id=?",
                Long.class, saved)).isEqualTo(100L);

        mvc.perform(row("new", "2", "50").param("requestKey", draft.getRequestKey()))
                .andExpect(status().is3xxRedirection());
        assertThat(count()).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT unit_price FROM interior_cms.estimate_items ORDER BY id", Long.class))
                .containsExactly(100L, 50L);
    }

    @Test
    void reusedCopyKeyChecksReasonTermsAndMissingVersusFreePrice() throws Exception {
        String copy = create() + "/copy";
        String key = UUID.randomUUID().toString();
        mvc.perform(row(copy, "1", "").param("requestKey", key).param("version", "0").param("revisionReason", "추가"))
                .andExpect(status().is3xxRedirection());
        long saved = jdbc.queryForObject("SELECT id FROM interior_cms.estimates WHERE request_key=?", Long.class, key);
        var draft = retained(row(copy, "1", "").param("version", "0").param("revisionReason", "단가 재검토"), key, saved);
        assertThat(draft.getRevisionReason()).isEqualTo("단가 재검토");
        assertThat(draft.getVersion()).isZero();
        retained(row(copy, "1", "").param("version", "0").param("revisionReason", "추가")
                .param("excludedWork", "철거 제외"), key, saved);
        retained(row(copy, "1", "0").param("version", "0").param("revisionReason", "추가")
                .param("items[0].freeItemReason", "무상 보수"), key, saved);
        assertThat(count()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT unit_price_missing FROM interior_cms.estimate_items WHERE estimate_id=?",
                Boolean.class, saved)).isTrue();
    }

    @Test
    void missingAndFreeAreDifferentAndInvalidValuesNeverReachStorage() throws Exception {
        for (var request : new MockHttpServletRequestBuilder[]{
                row("new", "1", "0"), row("new", "0", "20"), row("new", "0.123", "20"),
                row("new", "1", "-1"), row("new", "1", "20").param("discount", "21"),
                row("new", "1", "20").param("taxPercent", "100.01"),
                row("new", "9999999999.99", "9223372036854775807")}) {
            mvc.perform(request.param("requestKey", UUID.randomUUID().toString()))
                    .andExpect(status().isOk()).andExpect(model().attributeHasErrors("estimateForm"));
        }
        assertThat(count()).isZero();
        mvc.perform(row("new", "", "").param("requestKey", UUID.randomUUID().toString())
                        .param("items[1].category", "서비스").param("items[1].name", "현장 청소")
                        .param("items[1].unit", "식").param("items[1].quantity", "1").param("items[1].unitPrice", "0")
                        .param("items[1].freeItemReason", "계약 포함"))
                .andExpect(status().is3xxRedirection());
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM interior_cms.estimate_items WHERE quantity_missing AND unit_price_missing
                """, Integer.class)).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM interior_cms.estimate_items WHERE NOT unit_price_missing AND free_item_reason='계약 포함'
                """, Integer.class)).isOne();
    }

    @Test
    void editRequiresCurrentVersionAndPreservesExistingRowIdentity() throws Exception {
        long id = create();
        long line = jdbc.queryForObject("SELECT id FROM interior_cms.estimate_items", Long.class);
        String edit = id + "/edit";
        mvc.perform(get(BASE + edit).with(TestStaff.signedIn())).andExpect(status().isOk());
        mvc.perform(row(edit, "1", "500").param("version", "0")).andExpect(model().attributeExists("conflict"));
        mvc.perform(row(edit, "1", "500").param("version", "0").param("items[0].id", "" + line).param("taxPercent", "7.25"))
                .andExpect(redirectedUrl(BASE + id));
        mvc.perform(row(edit, "2", "100").param("version", "0").param("items[0].id", "" + line))
                .andExpect(model().attributeExists("conflict"));
        assertThat(jdbc.queryForObject("SELECT amount FROM interior_cms.estimate_items WHERE id=?", Long.class, line)).isEqualTo(500L);
        assertThat(jdbc.queryForObject("SELECT tax_rate FROM interior_cms.estimates", BigDecimal.class)).isEqualByComparingTo("0.0725");
        assertThat(jdbc.queryForObject("SELECT total_amount FROM interior_cms.estimates", Long.class)).isEqualTo(536L);
        mvc.perform(row(edit, "1", "60").param("version", "1").param("removedIds", "" + line))
                .andExpect(redirectedUrl(BASE + id));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.estimate_items WHERE id=?", Integer.class, line)).isZero();
    }

    @Test
    void anotherStaffConfirmationWhileEditingKeepsUnsavedInputOnTheConflictPage() throws Exception {
        long id = create();
        long line = jdbc.queryForObject("SELECT id FROM interior_cms.estimate_items", Long.class);
        mvc.perform(get(BASE + id + "/edit").with(TestStaff.signedIn())).andExpect(status().isOk());
        jdbc.update("""
                UPDATE interior_cms.estimates SET status='CONFIRMED', confirmed_at=CURRENT_TIMESTAMP, version=version+1
                WHERE id=?
                """, id);
        String html = mvc.perform(row(id + "/edit","3","725").param("version","0")
                        .param("items[0].id",Long.toString(line)).param("scopeOfWork","새로 추가할 천장 공사"))
                .andExpect(status().isConflict()).andExpect(view().name("estimate/form"))
                .andExpect(model().attributeHasErrors("estimateForm"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("이번 입력은 저장되지 않았습니다","새로 추가할 천장 공사","value=\"725\"",BASE+id+"/copy");
        assertThat(jdbc.queryForObject("SELECT total_amount FROM interior_cms.estimates WHERE id=?",Long.class,id))
                .isEqualTo(110L);
        assertThat(count()).isOne();
    }

    @Test
    void copiesConfirmedEstimateIntoSeparateDraftWithReasonWithoutChangingOriginal() throws Exception {
        long id = create();
        jdbc.update("UPDATE interior_cms.estimates SET status='CONFIRMED', confirmed_at=CURRENT_TIMESTAMP WHERE id=?", id);
        mvc.perform(get(BASE + id + "/edit").with(TestStaff.signedIn())).andExpect(status().isConflict());
        mvc.perform(row(id + "/edit", "1", "1").param("version", "0")).andExpect(status().isConflict());
        var model = mvc.perform(get(BASE + id + "/copy").with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getModelAndView().getModel();
        var form = (EstimateForm) model.get("estimateForm");
        assertThat(form.getItems().getFirst().getId()).isNull();
        assertThat(form.getItems().getFirst().getName()).isEqualTo("거실 도배");
        String copy = id + "/copy";
        mvc.perform(row(copy, "1", "40").param("version", "0").param("requestKey", form.getRequestKey()))
                .andExpect(model().attributeHasErrors("estimateForm"));
        for (int i = 0; i < 2; i++) {
            mvc.perform(row(copy, "1", "40").param("version", "0").param("requestKey", form.getRequestKey())
                            .param("revisionReason", "물량 변경"))
                    .andExpect(status().is3xxRedirection());
        }
        assertThat(count()).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM interior_cms.estimates WHERE status='DRAFT' AND revision=2
                AND revision_reason='물량 변경' AND total_amount=44 AND confirmed_at IS NULL
                """, Integer.class)).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM interior_cms.estimates WHERE id=? AND status='CONFIRMED' AND version=0 AND total_amount=110
                """, Integer.class, id)).isOne();
    }

    @Test
    void deniesOtherProjectsCompaniesArchivedRecordsAndInvalidCsrf() throws Exception {
        long id = create();
        for (int project : new int[]{102, 103, 104, 999}) {
            mvc.perform(get("/customers/" + project + "/estimates/" + id + "/copy").with(TestStaff.signedIn()))
                    .andExpect(status().isNotFound());
        }
        mvc.perform(post(BASE + "new").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        jdbc.update("UPDATE interior_cms.estimates SET archived=TRUE WHERE id=?", id);
        mvc.perform(get(BASE + id + "/edit").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(row(id + "/copy", "1", "20").param("version", "0").param("revisionReason", "신규")
                        .param("requestKey", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound());
        assertThat(count()).isOne();
    }

    private EstimateForm retained(MockHttpServletRequestBuilder request, String key, long saved) throws Exception {
        var result = mvc.perform(request.param("requestKey", key)).andExpect(status().isOk())
                .andExpect(view().name("estimate/form")).andExpect(model().attributeHasErrors("estimateForm"))
                .andExpect(model().attribute("savedId", saved)).andReturn();
        var form = (EstimateForm) result.getModelAndView().getModel().get("estimateForm");
        assertThat(form.getRequestKey()).isNotBlank().isNotEqualTo(key);
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("현재 입력을 유지했습니다", BASE + saved, "value=\"" + form.getRequestKey() + "\"")
                .doesNotContain(key);
        return form;
    }

    private long create() throws Exception {
        mvc.perform(row("new", "1", "100").param("requestKey", UUID.randomUUID().toString()))
                .andExpect(status().is3xxRedirection());
        return jdbc.queryForObject("SELECT id FROM interior_cms.estimates", Long.class);
    }

    private MockHttpServletRequestBuilder row(String path, String quantity, String price) {
        return post(BASE + path).with(TestStaff.signedIn()).with(csrf())
                .param("items[0].category", "도배").param("items[0].name", "거실 도배")
                .param("items[0].unit", "㎡").param("items[0].quantity", quantity).param("items[0].unitPrice", price);
    }

    private int count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.estimates", Integer.class);
    }
}
