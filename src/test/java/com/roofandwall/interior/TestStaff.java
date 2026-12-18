package com.roofandwall.interior;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

final class TestStaff {
    private TestStaff() {}

    static void insertActive(JdbcTemplate jdbc) {
        jdbc.update("""
                INSERT INTO interior_cms.staff_accounts(id,company_id,username,password_hash,display_name,role,active)
                VALUES(1,1,'test-office','unused-test-hash','테스트 직원','OFFICE',TRUE)
                """);
    }

    static RequestPostProcessor signedIn() {
        return user(new StaffPrincipal(1, 1, "test-office", "unused-test-hash", "테스트 직원", "OFFICE", true));
    }
}
