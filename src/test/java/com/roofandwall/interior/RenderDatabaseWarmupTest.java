package com.roofandwall.interior;

import com.roofandwall.interior.care.CareSchema;
import com.roofandwall.interior.config.RenderDatabaseWarmup;
import com.roofandwall.interior.finance.FinanceSchema;
import com.roofandwall.interior.work.WorkDirectory;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:warmup-${random.uuid};MODE=PostgreSQL;"
        + "DB_CLOSE_DELAY=-1;QUERY_STATISTICS=TRUE;QUERY_STATISTICS_MAX_ENTRIES=1000")
@ActiveProfiles({"render", "test"})
@TestExecutionListeners(listeners = DependencyInjectionTestExecutionListener.class, inheritListeners = false)
class RenderDatabaseWarmupTest {
    @Autowired HikariDataSource pool;
    @Autowired JdbcTemplate db;
    @Autowired WorkDirectory directory;
    @Autowired CareSchema care;
    @Autowired FinanceSchema finance;

    @BeforeEach
    void awaitBackgroundChecks() {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(schemaReads()).isGreaterThanOrEqualTo(7));
    }

    @Test
    void preparesTheConnectionAndBothSchemaChainsBeforeLogin() {
        assertThat(pool.getMinimumIdle()).isOne();
        assertThat(pool.getMaximumPoolSize()).isEqualTo(3);
        assertThat(pool.getInitializationFailTimeout()).isNegative();
        long prepared = schemaReads();
        assertThat(directory.ready()).isTrue();
        assertThat(care.ready()).isTrue();
        assertThat(schemaReads()).isEqualTo(prepared);
    }

    private long schemaReads() {
        return db.queryForObject("""
                SELECT COALESCE(SUM(EXECUTION_COUNT), 0) FROM INFORMATION_SCHEMA.QUERY_STATISTICS
                WHERE UPPER(TRIM(SQL_STATEMENT)) LIKE 'SELECT COUNT(*) FROM INFORMATION_SCHEMA.%'
                """, Long.class);
    }

    @Test
    void failedBackgroundCheckDoesNotBlockStartupOrPoisonLaterChecks() {
        var attempts = new AtomicInteger();
        var database = new DelegatingDataSource(pool) {
            @Override
            public Connection getConnection() throws SQLException {
                if (attempts.incrementAndGet() == 1) throw new SQLTransientConnectionException();
                return super.getConnection();
            }
        };
        var freshCare = new CareSchema(JdbcClient.create(database), finance);
        var pending = new AtomicReference<Runnable>();
        new RenderDatabaseWarmup(pending::set, directory, freshCare).start();
        assertThat(attempts.get()).isZero();
        pending.get().run();
        assertThat(attempts.get()).isOne();
        assertThat(freshCare.ready()).isTrue();
        assertThat(freshCare.ready()).isTrue();
        assertThat(attempts.get()).isEqualTo(2);
    }
}
