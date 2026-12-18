package com.roofandwall.interior;

import com.roofandwall.interior.measurement.Measurement;
import com.roofandwall.interior.measurement.MeasurementService;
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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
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
class MeasurementIntegrationTest {
    private static final String BASE = "/customers/801/measurements";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired MeasurementService measurements;

    @BeforeEach
    void fixtures() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts
                    (id, company_id, username, password_hash, display_name, role, active)
                VALUES (1, 1, 'surveyor-a', 'unused', '현장 직원', 'OFFICE', TRUE),
                       (2, 1, 'surveyor-b', 'unused', '기존 직원', 'OFFICE', FALSE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id, company_id, name, phone, archived)
                VALUES (11, 1, '기존 고객', '010-2222-1111', FALSE),
                       (12, 2, '타사 고객', '010-3333-1111', FALSE),
                       (13, 1, '보관 고객', '010-4444-1111', TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id, company_id, customer_id, name, address, status)
                VALUES (801, 1, 11, '첫 현장', '서울', 'SURVEY_SCHEDULED'),
                       (802, 1, 11, '같은 고객의 다른 현장', '인천', 'ESTIMATING'),
                       (803, 2, 12, '다른 업체', '경기', 'CONSULTATION'),
                       (804, 1, 13, '보관 현장', '부산', 'COMPLETED')
                """);
    }

    @Test
    void usesRectangleDimensionsRatherThanSubmittedAreasAndDeduplicates() throws Exception {
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("저장한 실측 정보가 없습니다")))
                .andExpect(content().string(containsString("_csrf")))
                .andExpect(content().string(containsString("/customers/801/estimates/new")));
        String key = UUID.randomUUID().toString();
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(rectangle(key).param("perimeter", "999").param("ceilingArea", "999")
                            .param("includeCeiling", "true").param("companyId", "2").param("projectId", "802")
                            .param("surveyorId", "2").param("surfaceCondition", "창가 <보수>"))
                    .andExpect(redirectedUrl(BASE));
        }
        var items = measurements.latest(1, 801);
        assertThat(items).hasSize(1);
        var room = items.getFirst();
        assertThat(room.revision()).isEqualTo(1);
        assertThat(room.surveyor()).isEqualTo("현장 직원");
        assertThat(room.perimeter()).isEqualByComparingTo("15.60");
        assertThat(room.ceilingArea()).isEqualByComparingTo("15.12");
        assertThat(room.wallArea()).isEqualByComparingTo("35.64");
        assertThat(room.totalArea()).isEqualByComparingTo("50.76");
        assertThat(measurements.latest(1, 802)).isEmpty();
        assertThat(measurements.latest(2, 801)).isEmpty();
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("50.76 ㎡")))
                .andExpect(content().string(containsString("창가 &lt;보수&gt;")));
    }

    @Test
    void preservesLegacyDimensionsNameAndAuthorAndRejectsStaleEdits() throws Exception {
        jdbc.update("""
                INSERT INTO interior_cms.room_measurements
                (company_id, project_id, created_at, updated_at, surveyor_id, room_key, revision, room_name,
                 perimeter, height, opening_area, ceiling_area, include_ceiling, surface_condition)
                VALUES (1, 801, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 2, 'legacy', 3, '거실 이전 이름',
                        12, 2.4, 0.5, 8, FALSE, '기존 벽 상태')
                """);
        var previous = measurements.latest(1, 801).getFirst();
        assertThat(previous.totalArea()).isEqualByComparingTo("28.30");
        String edit = BASE + "/" + previous.id() + "/edit";
        mvc.perform(get(edit).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("거실 이전 이름")))
                .andExpect(content().string(containsString("기존 벽 상태")));
        mvc.perform(direct(edit, "수정한 이름").param("revision", "3")
                        .param("includeCeiling", "true").param("ceilingArea", "8.45"))
                .andExpect(redirectedUrl(BASE));
        mvc.perform(direct(edit, "덮어쓰면 안 되는 값").param("revision", "3"))
                .andExpect(model().hasErrors()).andExpect(content().string(containsString("덮어쓰면 안 되는 값")));
        assertThat(measurements.latest(1, 801)).singleElement().satisfies(room -> {
            assertThat(room.roomKey()).isEqualTo("legacy");
            assertThat(room.revision()).isEqualTo(4);
            assertThat(room.roomName()).isEqualTo("수정한 이름");
            assertThat(room.wallArea()).isEqualByComparingTo("30.00");
            assertThat(room.totalArea()).isEqualByComparingTo("38.45");
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.room_measurements WHERE project_id=801",
                Integer.class)).isEqualTo(2);
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("이전 실측 이력 1건")))
                .andExpect(content().string(containsString("기존 직원")))
                .andExpect(content().string(containsString("거실 이전 이름")));
    }

    @Test
    void excludesCeilingAndRoundsEachWallAfterSubtractingOpenings() throws Exception {
        mvc.perform(post(BASE).with(TestStaff.signedIn()).with(csrf()).param("requestKey", UUID.randomUUID().toString())
                        .param("roomName", "안방").param("mode", "direct").param("perimeter", "10.25")
                        .param("height", "2.42").param("openingArea", "1.00").param("ceilingArea", "7.31"))
                .andExpect(redirectedUrl(BASE));
        mvc.perform(rectangle(UUID.randomUUID().toString())).andExpect(redirectedUrl(BASE));
        var items = measurements.latest(1, 801);
        assertThat(items).hasSize(2);
        assertThat(items.stream().map(Measurement::totalArea).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add))
                .isEqualByComparingTo("59.45");
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(content().string(containsString("59.45 ㎡")));
    }

    @Test
    void invalidNumbersAndCrossProjectReferencesAreRejected() throws Exception {
        mvc.perform(direct(BASE, "거실").param("requestKey", UUID.randomUUID().toString())
                        .param("openingArea", "31"))
                .andExpect(model().hasErrors()).andExpect(content().string(containsString("개구부 면적이")));
        mvc.perform(direct(BASE, "거실").param("requestKey", UUID.randomUUID().toString())
                        .param("includeCeiling", "true")).andExpect(model().hasErrors());
        for (String invalid : new String[]{"-1", "0", "1.111", "text", "9999999999.99"}) {
            mvc.perform(post(BASE).with(TestStaff.signedIn()).with(csrf()).param("requestKey", UUID.randomUUID().toString())
                            .param("roomName", "공간").param("widthM", invalid).param("depthM", "3").param("height", "2"))
                    .andExpect(model().hasErrors());
        }
        assertThat(measurements.latest(1, 801)).isEmpty();
        mvc.perform(post(BASE).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        mvc.perform(rectangle(UUID.randomUUID().toString())).andExpect(redirectedUrl(BASE));
        long id = measurements.latest(1, 801).getFirst().id();
        for (int project : new int[]{802, 803, 804, 999}) {
            String path = "/customers/" + project + "/measurements/" + id + "/edit";
            mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isNotFound());
            mvc.perform(direct(path, "다른 현장").param("revision", "1")).andExpect(status().isNotFound());
        }
        jdbc.update("UPDATE interior_cms.customers SET archived=TRUE WHERE id=11");
        assertThat(measurements.latest(1, 801)).isEmpty();
        mvc.perform(get(BASE).with(TestStaff.signedIn())).andExpect(status().isNotFound());
    }

    private MockHttpServletRequestBuilder rectangle(String key) {
        return post(BASE).with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                .param("mode", "rectangle").param("roomName", "거실").param("widthM", "4.20")
                .param("depthM", "3.60").param("height", "2.40").param("openingArea", "1.80");
    }

    private MockHttpServletRequestBuilder direct(String path, String name) {
        return post(path).with(TestStaff.signedIn()).with(csrf()).param("roomName", name)
                .param("mode", "direct").param("perimeter", "12").param("height", "2.5");
    }
}
