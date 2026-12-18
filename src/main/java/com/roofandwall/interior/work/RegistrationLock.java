package com.roofandwall.interior.work;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 아직 잠글 행이 없는 신규 등록에서 중복 조회와 INSERT 사이를 보호한다. */
@Component
public class RegistrationLock {
    private final JdbcTemplate jdbc;

    public RegistrationLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(long companyId, String scope, String identity) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            if ("H2".equals(connection.getMetaData().getDatabaseProductName())) {
                // H2 테스트에서는 같은 업체의 고정된 행을 사용한다.
                try (var statement = connection.prepareStatement("""
                        SELECT id FROM interior_cms.staff_accounts
                        WHERE company_id=? ORDER BY id LIMIT 1 FOR UPDATE
                        """)) {
                    statement.setLong(1, companyId);
                    statement.execute();
                }
            } else {
                // 커넥션 풀에 잠금이 남지 않도록 커밋·롤백 시 해제되는 트랜잭션 잠금을 사용한다.
                try (var statement = connection.prepareStatement(
                        "SELECT pg_advisory_xact_lock(hashtextextended(?, ?))")) {
                    statement.setString(1, "interior_cms:" + scope + ":" + identity);
                    statement.setLong(2, companyId);
                    statement.execute();
                }
            }
            return null;
        });
    }
}
