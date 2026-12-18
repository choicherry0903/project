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
import org.springframework.transaction.annotation.Transactional;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@TestExecutionListeners(listeners={DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class},inheritListeners=false)
class CompletionPdfIntegrationTest {
    private static final String BASE=CompletionIntegrationTest.BASE+"/pdf/";
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;

    @BeforeEach
    void setup() {
        CompletionIntegrationTest.fixtures(db);
        db.update("""
                INSERT INTO interior_cms.completion_inspections(id,company_id,created_at,updated_at,project_id,requester_id,
                    approver_id,scope_checked,finish_checked,cleanup_checked,utilities_checked,approved_at,feedback,status,
                    completed_at,confirmed_by,customer_name,customer_phone,site_name,site_address,issuer,confirmation_method,handover_note)
                VALUES (301,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,1,1,TRUE,TRUE,TRUE,TRUE,?,'내부 검토','COMPLETED',
                    ?,1,'윤지민','010-0000-0000','한강 아파트 실내 공사','서울 마포구 한강아파트 101동',
                    '지붕과벽 시공팀 · 02-000-0000','현장 대면 확인','현관 열쇠와 도배 관리 안내서를 전달했습니다.')
                """, OffsetDateTime.parse("2026-12-18T09:00:00+09:00"),OffsetDateTime.parse("2026-12-18T13:30:00+09:00"));
        db.update("""
                INSERT INTO interior_cms.completion_warranties(company_id,inspection_id,process_name,starts_on,ends_on,terms)
                VALUES(1,301,'도배',DATE '2026-12-18',DATE '2027-12-17','벽지 들뜸과 이음부 보수'),
                      (1,301,'도장',DATE '2026-12-18',DATE '2027-06-17','도장면 벗겨짐 보수')
                """);
    }

    private void photo(int id,int project,String phase) throws Exception {
        var img=new BufferedImage(480,320,BufferedImage.TYPE_INT_RGB);
        var g=img.createGraphics();
        g.setColor("BEFORE".equals(phase)?new Color(177,171,164):new Color(225,235,220));
        g.fillRect(0,0,480,320);
        g.setColor(new Color(119,89,65)); g.fillRect(0,240,480,80);
        g.setColor(Color.WHITE); g.fillRect(220,55,188,126);
        g.setColor(new Color(176,210,221)); g.fillRect(228,63,80,110);g.fillRect(317,63,83,110);
        if ("BEFORE".equals(phase)) {
            g.setColor(new Color(117,108,103));g.drawPolyline(new int[]{72,56,80,59},new int[]{0,27,70,115},4);
        }
        g.dispose();
        var out=new ByteArrayOutputStream();
        ImageIO.write(img,"jpeg",out);
        db.update("""
                INSERT INTO interior_cms.attachments (id,company_id,project_id,uploader_id,created_at,updated_at,
                    record_type,record_id,storage_key,original_filename,content_type,size_bytes)
                VALUES (?,1,?,1,?,CURRENT_TIMESTAMP,'SITE_PHOTO',?,?,'photo.jpg','image/jpeg',?)
                """,id,project,OffsetDateTime.parse("2026-12-18T13:29:00+09:00"),project,"photo-"+id,out.size());
        db.update("""
                INSERT INTO interior_cms.site_photos (attachment_id,company_id,project_id,room_name,phase,width,height,
                    image_bytes,thumbnail_bytes,request_key,request_digest,file_index,updated_by)
                VALUES (?,1,?,'거실',?,480,320,?,?,?,?,0,1)
                """,id,project,phase,out.toByteArray(),out.toByteArray(),UUID.randomUUID().toString(),"test");
    }

    private String read(String kind) throws Exception {
        var bytes=mvc.perform(get(BASE+kind).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control",containsString("no-store")))
                .andExpect(content().contentType("application/pdf")).andReturn().getResponse().getContentAsByteArray();
        try (var pdf=Loader.loadPDF(bytes)) {
            if (Boolean.getBoolean("completion.pdf.preview")) {
                var renderer=new PDFRenderer(pdf);
                for (int i=0;i<pdf.getNumberOfPages();i++) {
                    String suffix=i==0?"":"-"+(i+1);
                    ImageIO.write(renderer.renderImageWithDPI(i,110),"png",
                            Path.of("target","completion-"+kind+suffix+".png").toFile());
                }
            }
            if ("photos".equals(kind)) assertThat(pdf.getPage(0).getResources().getXObjectNames()).hasSize(2);
            String text=new PDFTextStripper() {
                @Override protected void processTextPosition(TextPosition p) {
                    if (p.getXDirAdj()<38 || p.getEndX()>558 || p.getYDirAdj()>812) throw new AssertionError("인쇄 영역 초과");
                    super.processTextPosition(p);
                }
            }.getText(pdf);
            assertThat(text).contains("고객 서명","시공자 서명","윤지민","2026.12.18 13:30")
                    .doesNotContain("내부 검토","변경된 이름");
            return text;
        }
    }

    @Test
    void rendersFourSignedTemplatesWithSnapshotAndOnlySitePhotos() throws Exception {
        db.update("UPDATE interior_cms.customers SET name='변경된 이름' WHERE id=101");
        photo(401,201,"BEFORE");
        photo(402,201,"AFTER");
        photo(403,202,"BEFORE");
        assertThat(read("completion")).contains("공사 완료 확인서","마감 상태","현장 대면 확인");
        assertThat(read("handover")).contains("인수인계 확인서","현관 열쇠");
        assertThat(read("warranty")).contains("보증기간 안내서","벽지 들뜸","2027.12.17","2027.06.17");
        assertThat(read("photos")).contains("시공 전후 사진 보고서","시공 전","시공 후","거실");
        mvc.perform(get(BASE+"photos").param("selection","true").with(TestStaff.signedIn())).andExpect(status().isBadRequest());
        mvc.perform(get(BASE+"photos").param("photoIds","403").with(TestStaff.signedIn())).andExpect(status().isNotFound());
    }

    @Test
    void defaultsUseUploadMinuteEvenAfterRepairLinkAndAllowExplicitLaterPhotos() throws Exception {
        photo(401,201,"BEFORE");
        photo(402,201,"AFTER");
        photo(403,201,"AFTER");
        db.update("UPDATE interior_cms.attachments SET created_at=? WHERE id=402",
                OffsetDateTime.parse("2026-12-18T04:30:59.999Z"));
        db.update("UPDATE interior_cms.attachments SET created_at=? WHERE id=403",
                OffsetDateTime.parse("2026-12-18T13:31:00+09:00"));
        db.update("UPDATE interior_cms.site_photos SET room_name='추가 보수' WHERE attachment_id=403");
        db.update("""
                INSERT INTO interior_cms.after_service_requests
                    (id,company_id,created_at,updated_at,project_id,received_date,symptom,urgency,status,created_by,request_key)
                VALUES (501,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,201,DATE '2026-12-19','들뜸','NORMAL','RECEIVED',1,?)
                """,UUID.randomUUID().toString());
        db.update("INSERT INTO interior_cms.repair_photos(company_id,repair_id,attachment_id) VALUES(1,501,401),(1,501,403)");

        String html=mvc.perform(get(CompletionIntegrationTest.BASE).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("준공 후 등록","value=\"403\"")
                .containsPattern("<input(?=[^>]*value=\"401\")[^>]*checked=")
                .containsPattern("<input(?=[^>]*value=\"402\")[^>]*checked=")
                .containsPattern("<input(?=[^>]*value=\"403\")(?![^>]*checked=)");
        assertThat(read("photos")).contains("거실").doesNotContain("추가 보수");

        var bytes=mvc.perform(get(BASE+"photos").param("selection","true").param("photoIds","403")
                        .with(TestStaff.signedIn())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (var pdf=Loader.loadPDF(bytes)) {
            assertThat(new PDFTextStripper().getText(pdf)).contains("추가 보수").doesNotContain("거실");
        }
    }

    @Test
    void blocksMissingCompletionRecordsAndUnknownOrArchivedProjects() throws Exception {
        db.update("UPDATE interior_cms.completion_inspections SET status='APPROVED' WHERE id=301");
        mvc.perform(get(BASE+"completion").with(TestStaff.signedIn())).andExpect(status().isConflict());
        mvc.perform(get("/customers/203/completion/pdf/warranty").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        db.update("UPDATE interior_cms.customers SET archived=TRUE WHERE id=101");
        mvc.perform(get(BASE+"photos").with(TestStaff.signedIn())).andExpect(status().isNotFound());
    }
}
