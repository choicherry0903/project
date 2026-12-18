package com.roofandwall.interior;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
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

import javax.imageio.ImageIO;
import java.nio.file.Path;
import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
class ContractPdfIntegrationTest {
    private static final String ROOT = "/customers/201/contract";
    private static final String ORIGINAL = ROOT + "/pdf";
    private static final String ADD = ROOT + "/changes/501/pdf";
    private static final String DEDUCT = ROOT + "/changes/502/pdf";
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;

    @BeforeEach
    void fixtures() {
        db.update("""
                INSERT INTO interior_cms.staff_accounts (id,company_id,username,display_name,password_hash,role,active)
                VALUES (1,1,'contract-test','내부 등록자','unused','OFFICE',TRUE)
                """);
        db.update("""
                INSERT INTO interior_cms.customers (id,company_id,name,phone,memo,archived)
                VALUES (101,1,'변경 고객','01012341234','내부 고객 메모',FALSE),
                       (102,2,'다른 업체 고객','01078907890',NULL,FALSE)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_projects (id,company_id,customer_id,name,address,status)
                VALUES (201,1,101,'변경된 현장명','변경 주소','CONTRACTED'),
                       (202,1,101,'별도 현장','대전','CONTRACTED'),(203,2,102,'외부 현장','부산','CONTRACTED')
                """);
        db.update("""
                INSERT INTO interior_cms.estimates (id,company_id,project_id,created_at,updated_at,revision,status,
                    discount,tax_rate,supply_amount,tax_amount,total_amount,revision_reason)
                VALUES (301,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,3,'CONFIRMED',0,0.1,13500000,1350000,14850000,'내부 견적 메모'),
                       (302,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,4,'CONFIRMED',0,0,14860000,0,14860000,NULL),
                       (303,1,201,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,5,'CONFIRMED',0,0,14650000,0,14650000,NULL),
                       (304,2,203,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,1,'CONFIRMED',0,0,1000,0,1000,NULL)
                """);
        db.update("""
                INSERT INTO interior_cms.construction_contracts
                    (id,company_id,project_id,estimate_id,created_at,updated_at,consented_at,consent_method,
                     scope_snapshot,excluded_work,special_terms,total_amount,quoted_amount,start_date,end_date,
                     customer_name,customer_phone,site_name,site_address,issuer,created_by)
                VALUES (401,1,201,301,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,'대면 서면 동의',
                        '거실과 안방 벽지 교체 56㎡, 천장 도장, 바닥 보양','가구 운반, 주방 설비 공사',
                        '벽지 색상은 착공 전 현장에서 확인한 견본을 기준으로 한다.',14300000,14850000,
                        DATE '2026-12-21',DATE '2026-12-29','윤지민','010-0000-0000','한강 아파트 실내 공사',
                        '서울특별시 마포구 한강아파트 101동 1203호','지붕과벽 시공팀 · 02-000-0000',1)
                """, OffsetDateTime.parse("2026-12-18T05:30:00Z"));
        db.update("""
                INSERT INTO interior_cms.construction_contracts
                    (id,company_id,project_id,estimate_id,created_at,updated_at,consented_at,consent_method,scope_snapshot,total_amount)
                VALUES (402,2,203,304,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'서면','타사 계약',1000)
                """);
    }

    private void changes() {
        db.update("""
                INSERT INTO interior_cms.contract_changes
                    (id,company_id,contract_id,estimate_id,created_at,updated_at,delta_amount,reason,consented_at,consent_method,created_by)
                VALUES (501,1,401,302,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,560000,'안방 단열 보강 추가',?,'문자 동의',1),
                       (502,1,401,303,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,-210000,'거실 몰딩 교체 제외',?,'이메일 동의',1)
                """, OffsetDateTime.parse("2026-12-22T14:15:00+09:00"), OffsetDateTime.parse("2026-12-23T09:40:00+09:00"));
    }

    @Test
    void originalAlwaysPrintsTheInitialSnapshotAndOmitsInternalDataAndLaterPayments() throws Exception {
        String initial = read(ORIGINAL, "contract-preview");
        assertThat(initial).contains("공사 계약서", "윤지민", "010-0000-0000", "지붕과벽 시공팀", "02-000-0000",
                        "한강 아파트 실내 공사", "101동 1203호", "2026.12.21", "2026.12.29", "2026.12.18 14:30:00",
                        "대면 서면 동의", "3차 견적서", "56m²", "주방 설비 공사", "견본을 기준으로", "14,850,000",
                        "14,300,000", "발주자 서명", "시공자 서명")
                .doesNotContain("내부", "변경 고객", "변경된 현장명", "변경 주소", "요청값", "?");
        changes();
        db.update("""
                INSERT INTO interior_cms.payment_plans (company_id,contract_id,created_at,updated_at,name,due_date,amount)
                VALUES (1,401,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'새 수금 일정',DATE '2026-12-30',14650000)
                """);
        db.update("UPDATE interior_cms.customers SET name='수정 후 고객' WHERE id=101");
        assertThat(read(ORIGINAL, null)).isEqualTo(initial);
    }

    @Test
    void eachAgreementUsesOnlyItsOwnBeforeAndAfterAmounts() throws Exception {
        changes();
        String add = read(ADD, null);
        assertThat(add).contains("추가 공사 합의서", "안방 단열 보강 추가", "14,300,000", "+560,000", "14,860,000",
                        "4차 견적서", "2026.12.22 14:15:00", "문자 동의", "발주자 서명")
                .doesNotContain("거실 몰딩", "14,650,000", "내부 등록자");
        String deduct = read(DEDUCT, "change-preview");
        assertThat(deduct).contains("공사 감액 합의서", "거실 몰딩 교체 제외", "14,860,000", "-210,000", "14,650,000",
                        "5차 견적서", "2026.12.23 09:40:00", "이메일 동의", "시공자 서명")
                .doesNotContain("안방 단열 보강 추가", "문자 동의", "내부 등록자");
    }

    @Test
    void legacyContractsAndUnconfirmedChangesDoNotIssueNewDocuments() throws Exception {
        changes();
        db.update("UPDATE interior_cms.contract_changes SET consent_method=NULL WHERE id=501");
        mvc.perform(get(ADD).with(TestStaff.signedIn())).andExpect(status().isConflict());
        db.update("UPDATE interior_cms.construction_contracts SET site_address=NULL WHERE id=401");
        mvc.perform(get(ORIGINAL).with(TestStaff.signedIn())).andExpect(status().isConflict());
        mvc.perform(get(DEDUCT).with(TestStaff.signedIn())).andExpect(status().isConflict());
    }

    @Test
    void rejectsDirectDownloadsWhenThePaymentScheduleDisagreesWithTheContract() throws Exception {
        changes();
        db.update("""
                INSERT INTO interior_cms.payment_plans (company_id,contract_id,created_at,updated_at,name,due_date,amount)
                VALUES (1,401,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'금액 불일치',DATE '2026-12-30',14300000)
                """);
        for (String path : new String[]{ORIGINAL, ADD, DEDUCT}) {
            mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isConflict());
        }
    }

    @Test
    void rejectsOtherProjectsCompaniesArchivedCustomersAndInactiveAccounts() throws Exception {
        changes();
        mvc.perform(get(ORIGINAL)).andExpect(status().is3xxRedirection());
        for (String path : new String[]{"/customers/203/contract/pdf", "/customers/202/contract/changes/501/pdf",
                ROOT + "/changes/999/pdf"}) {
            mvc.perform(get(path).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        }
        db.update("UPDATE interior_cms.customers SET archived=TRUE WHERE id=101");
        mvc.perform(get(ORIGINAL).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        mvc.perform(get(ADD).with(TestStaff.signedIn())).andExpect(status().isNotFound());
        db.update("UPDATE interior_cms.staff_accounts SET active=FALSE WHERE id=1");
        mvc.perform(get(ORIGINAL).with(TestStaff.signedIn())).andExpect(status().isForbidden());
    }

    @Test
    void handlesLongKoreanTermsAndKeepsSignatureLinesOnTheLastPage() throws Exception {
        db.update("UPDATE interior_cms.construction_contracts SET scope_snapshot=?, special_terms=? WHERE id=401",
                "거실 안쪽 벽면과 천장 도장 공사 12㎡\n".repeat(58) + "범위 마지막 문장",
                "작업 전 바닥과 창틀을 보양한다. ".repeat(60) + "\n특약 마지막 문장");
        String text = read(ORIGINAL, "contract-overflow-preview");
        assertThat(text).contains("범위 마지막 문장", "특약 마지막 문장", "(계속)", "시공자 서명");
        assertThat(text.indexOf("특약 마지막 문장")).isLessThan(text.indexOf("발주자 서명"));
    }

    private String read(String path, String preview) throws Exception {
        var response = mvc.perform(get(path).with(TestStaff.signedIn()).param("customer", "요청값"))
                .andExpect(status().isOk()).andExpect(content().contentType("application/pdf"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andReturn().getResponse();
        try (var pdf = Loader.loadPDF(response.getContentAsByteArray())) {
            if (preview != null && Boolean.getBoolean("contract.pdf.preview")) {
                var renderer = new PDFRenderer(pdf);
                for (int page = 0; page < pdf.getNumberOfPages(); page++) {
                    String suffix = page == 0 ? "" : "-" + (page + 1);
                    ImageIO.write(renderer.renderImageWithDPI(page, 110), "png",
                            Path.of("target", preview + suffix + ".png").toFile());
                }
            }
            return new PDFTextStripper() {
                @Override protected void processTextPosition(TextPosition position) {
                    if (position.getXDirAdj() < 38 || position.getEndX() > 558 || position.getYDirAdj() > 812)
                        throw new AssertionError("PDF 인쇄 영역을 벗어난 문자가 있습니다.");
                    super.processTextPosition(position);
                }
            }.getText(pdf);
        }
    }
}
