package com.roofandwall.interior;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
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
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class,
        TransactionalTestExecutionListener.class}, inheritListeners = false)
@Transactional
class PhotoIntegrationTest {
    private static final String BASE = "/customers/101/photos";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setup() {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts (id, company_id, username, password_hash, display_name, role, active)
                VALUES (1, 1, 'photo-staff', 'unused', '현장 직원', 'OFFICE', TRUE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.customers (id, company_id, name, phone, archived)
                VALUES (11, 1, '고객', '01012345678', FALSE), (12, 1, '보관', '01012345678', TRUE),
                       (13, 2, '타사 고객', '01012345678', FALSE)
                """);
        jdbc.update("""
                INSERT INTO interior_cms.construction_projects (id, company_id, customer_id, name, address, status)
                VALUES (101, 1, 11, '한강 아파트', '서울', 'IN_PROGRESS'), (102, 1, 11, '다른 현장', '서울', 'CONSULTATION'),
                       (103, 1, 12, '보관 현장', '서울', 'CONSULTATION'), (104, 2, 13, '타사 현장', '인천', 'IN_PROGRESS')
                """);
    }

    @Test
    void gallerySuggestsMeasuredRoomsAndSupportsCameraAndMultipleFiles() throws Exception {
        jdbc.update("""
                INSERT INTO interior_cms.room_measurements (company_id, project_id, surveyor_id, created_at, updated_at,
                    revision, room_key, room_name, perimeter, height, opening_area, ceiling_area, include_ceiling)
                VALUES (1, 101, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 1, 'kitchen', '실측한 주방', 12, 2, 1, 9, TRUE),
                       (1, 102, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 1, 'other', '다른 현장 방', 10, 3, 1, 6, TRUE)
                """);
        var html = mvc.perform(get(BASE).with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(view().name("photo/gallery"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("한강 아파트", "실측한 주방", "capture=\"environment\"", "multiple", "multipart/form-data",
                "name=\"requestKey\"", "_csrf", "시공 전", "시공 중", "시공 후").doesNotContain("다른 현장 방");
    }

    @Test
    void batchUploadIsIdempotentAndGalleryFiltersWithoutEmbeddingImageData() throws Exception {
        String key = UUID.randomUUID().toString();
        for (int i = 0; i < 2; i++) {
            mvc.perform(upload(BASE, key, png(), new MockMultipartFile("files", "phone.jpg", "image/jpeg", jpegWithOrientation()))
                            .param("companyId", "2").param("projectId", "104").param("uploaderId", "9"))
                    .andExpect(redirectedUrl(BASE));
        }
        assertThat(photoCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM interior_cms.attachments WHERE company_id=1 AND project_id=101 AND uploader_id=1
                 AND record_type='SITE_PHOTO' AND size_bytes>0 AND original_filename IN ('room.png','phone.jpg')
                """, Long.class)).isEqualTo(2);
        var html = mvc.perform(get(BASE).with(TestStaff.signedIn()).param("roomName", "거실").param("phase", "BEFORE"))
                .andExpect(status().isOk()).andExpect(model().attribute("photos", hasSize(2)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("/thumbnail", "현장 직원", "벽면 &lt;점검&gt;").doesNotContain("data:image", "벽면 <점검>");
        mvc.perform(get(BASE).with(TestStaff.signedIn()).param("phase", "AFTER"))
                .andExpect(model().attribute("photos", hasSize(0)));
        mvc.perform(get(BASE).with(TestStaff.signedIn()).param("roomName", "주방"))
                .andExpect(model().attribute("photos", hasSize(0)));
        mvc.perform(upload(BASE, key, png())).andExpect(model().hasErrors());
        assertThat(photoCount()).isEqualTo(2);
    }

    @Test
    void imageVariantsUseProtectedUrlsAndStripExifWhileRotatingThePixels() throws Exception {
        mvc.perform(upload(BASE, UUID.randomUUID().toString(),
                        new MockMultipartFile("files", "camera.jpeg", "image/jpeg", jpegWithOrientation())))
                .andExpect(redirectedUrl(BASE));
        String detail = BASE + "/" + photoId();
        mvc.perform(get(detail).with(TestStaff.signedIn())).andExpect(status().isOk())
                .andExpect(content().string(containsString("크게 보기 (320 × 960)")));
        byte[] full = mvc.perform(get(detail + "/image").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_JPEG))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(full, StandardCharsets.ISO_8859_1)).doesNotContain("Exif");
        assertThat(ImageIO.read(new ByteArrayInputStream(full)).getHeight()).isEqualTo(960);
        byte[] preview = mvc.perform(get(detail + "/thumbnail").with(TestStaff.signedIn()))
                .andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_JPEG))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(ImageIO.read(new ByteArrayInputStream(preview)).getHeight()).isEqualTo(480);
    }

    @Test
    void metadataEditKeepsTheStoredImageAndRejectsConflictingVersions() throws Exception {
        mvc.perform(upload(BASE, UUID.randomUUID().toString(), png())).andExpect(redirectedUrl(BASE));
        String detail = BASE + "/" + photoId();
        byte[] before = mvc.perform(get(detail + "/image").with(TestStaff.signedIn()))
                .andExpect(content().contentType(MediaType.IMAGE_PNG)).andReturn().getResponse().getContentAsByteArray();
        mvc.perform(edit(detail, "변경한 메모")).andExpect(redirectedUrl(detail));
        mvc.perform(edit(detail, "충돌한 메모")).andExpect(model().hasErrors())
                .andExpect(content().string(containsString("충돌한 메모")));
        mvc.perform(get(detail).with(TestStaff.signedIn())).andExpect(content().string(containsString("변경한 메모")));
        mvc.perform(get(detail + "/image").with(TestStaff.signedIn())).andExpect(content().bytes(before));
        mvc.perform(get(BASE).with(TestStaff.signedIn()).param("phase", "AFTER").param("roomName", "안방"))
                .andExpect(model().attribute("photos", hasSize(1)));
    }

    @Test
    void rejectsEmptyDisguisedAndExcessiveUploadsWithoutSavingEarlierFiles() throws Exception {
        var good = png();
        var spoof = new MockMultipartFile("files", "wrong.jpg", "image/jpeg", good.getBytes());
        var executable = new MockMultipartFile("files", "malicious.svg", "image/svg+xml", "<svg/>".getBytes());
        var tooWide = new MockMultipartFile("files", "wide.png", "image/png", image("png", 8193, 1));
        var tooLarge = new MockMultipartFile("files", "large.png", "image/png", new byte[10 * 1024 * 1024 + 1]);
        for (var invalid : new MockMultipartFile[]{spoof, executable, tooWide, tooLarge}) {
            mvc.perform(upload(BASE, UUID.randomUUID().toString(), good, invalid))
                    .andExpect(status().isOk()).andExpect(model().hasErrors());
        }
        mvc.perform(upload(BASE, UUID.randomUUID().toString())).andExpect(model().hasErrors());
        mvc.perform(upload(BASE, UUID.randomUUID().toString(), good, good, good, good, good, good))
                .andExpect(model().hasErrors());
        mvc.perform(upload(BASE, "invalid", good)).andExpect(model().hasErrors());
        mvc.perform(multipart(BASE).file(good).with(TestStaff.signedIn()).with(csrf())
                        .param("requestKey", UUID.randomUUID().toString()).param("phase", "UNKNOWN"))
                .andExpect(model().attributeHasFieldErrors("form", "roomName", "phase"));
        assertThat(photoCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.attachments", Long.class)).isZero();
    }

    @Test
    void protectsUploadsMetadataAndBytesForEveryProjectAndArchivedCustomer() throws Exception {
        mvc.perform(multipart(BASE).file(png()).with(TestStaff.signedIn())).andExpect(status().isForbidden());
        for (String url : new String[]{"/customers/103/photos", "/customers/104/photos", "/customers/999/photos"}) {
            mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isNotFound());
            mvc.perform(upload(url, UUID.randomUUID().toString(), png())).andExpect(status().isNotFound());
        }
        mvc.perform(upload(BASE, UUID.randomUUID().toString(), png())).andExpect(redirectedUrl(BASE));
        long id = photoId();
        mvc.perform(get(BASE + "/" + id + "/image")).andExpect(status().is3xxRedirection());
        mvc.perform(post(BASE + "/" + id + "/edit").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        for (String url : new String[]{"/customers/102/photos/" + id, "/customers/104/photos/" + id}) {
            mvc.perform(get(url).with(TestStaff.signedIn())).andExpect(status().isNotFound());
            mvc.perform(get(url + "/image").with(TestStaff.signedIn())).andExpect(status().isNotFound());
            mvc.perform(get(url + "/thumbnail").with(TestStaff.signedIn())).andExpect(status().isNotFound());
            mvc.perform(edit(url, "잘못된 수정")).andExpect(status().isNotFound());
        }
        jdbc.update("UPDATE interior_cms.customers SET archived=TRUE WHERE id=11");
        mvc.perform(get(BASE + "/" + id + "/thumbnail").with(TestStaff.signedIn())).andExpect(status().isNotFound());
        jdbc.update("UPDATE interior_cms.staff_accounts SET active=FALSE WHERE id=1");
        mvc.perform(get(BASE + "/" + id + "/image").with(TestStaff.signedIn())).andExpect(status().isForbidden());
        assertThat(photoCount()).isEqualTo(1);
    }

    private MockMultipartHttpServletRequestBuilder upload(String path, String key, MockMultipartFile... files) {
        var builder = multipart(path);
        for (var file : files) builder.file(file);
        return builder.with(TestStaff.signedIn()).with(csrf()).param("requestKey", key)
                .param("roomName", "거실").param("phase", "BEFORE").param("notes", "벽면 <점검>");
    }

    private MockHttpServletRequestBuilder edit(String detail, String notes) {
        return post(detail + "/edit").with(TestStaff.signedIn()).with(csrf()).param("version", "0")
                .param("roomName", "안방").param("phase", "AFTER").param("notes", notes);
    }

    private long photoCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM interior_cms.site_photos", Long.class);
    }

    private long photoId() {
        return jdbc.queryForObject("SELECT attachment_id FROM interior_cms.site_photos", Long.class);
    }

    private MockMultipartFile png() throws IOException {
        return new MockMultipartFile("files", "C:\\fakepath\\room.png", "image/png", image("png", 64, 48));
    }

    private byte[] image(String format, int width, int height) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(image, format, bytes);
        return bytes.toByteArray();
    }

    private byte[] jpegWithOrientation() throws IOException {
        byte[] jpeg = image("jpeg", 960, 320);
        // JFIF 다음에 휴대전화 세로 촬영과 같은 EXIF 방향 6을 넣는다.
        int offset = 4 + Short.toUnsignedInt(ByteBuffer.wrap(jpeg).getShort(4));
        var data = ByteBuffer.allocate(jpeg.length + 36).put(jpeg, 0, offset);
        data.putShort((short) 0xffe1).putShort((short) 34).putInt(0x45786966).putShort((short) 0)
                .putShort((short) 0x4d4d).putShort((short) 42).putInt(8).putShort((short) 1)
                .putShort((short) 0x0112).putShort((short) 3).putInt(1).putShort((short) 6)
                .putShort((short) 0).putInt(0);
        return data.put(jpeg, offset, jpeg.length - offset).array();
    }
}
