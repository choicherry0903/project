package com.roofandwall.interior;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;

@EnabledIfSystemProperty(named="cms.qa.project", matches="[a-z0-9]{20}")
@SpringBootTest(classes={InteriorCmsApplication.class, StaffRaceSupport.Config.class},
        webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={"spring.sql.init.mode=never","server.address=127.0.0.1","ai.service.base-url=http://127.0.0.1:1"})
@AutoConfigureMockMvc
@TestExecutionListeners(listeners=DependencyInjectionTestExecutionListener.class, inheritListeners=false)
@ResourceLock("cms-qa-database")
@ExtendWith(StaffRaceSupport.Cleanup.class)
abstract class StaffRaceSupport {
    @TestConfiguration(proxyBeanMethods=false)
    static class Config {
        @Bean
        SupabaseSandbox sandbox() throws Exception { return SupabaseSandbox.create(); }

        @Bean
        HikariDataSource dataSource(SupabaseSandbox sandbox,
                                    @Value("${spring.datasource.hikari.maximum-pool-size}") int size,
                                    @Value("${spring.datasource.hikari.minimum-idle}") int idle,
                                    @Value("${spring.datasource.hikari.connection-timeout}") long timeout) {
            sandbox.pool.setMaximumPoolSize(size);
            sandbox.pool.setMinimumIdle(idle);
            sandbox.pool.setConnectionTimeout(timeout);
            return sandbox.pool;
        }
    }

    // Spring 컨텍스트가 캐시되어도 모든 테스트 종료 시 생성한 DB를 정리한다.
    static class Cleanup implements BeforeAllCallback {
        @Override public void beforeAll(ExtensionContext context) {
            var sandbox=SpringExtension.getApplicationContext(context).getBean(SupabaseSandbox.class);
            context.getRoot().getStore(ExtensionContext.Namespace.create(Cleanup.class))
                    .put(sandbox, sandbox);
        }
    }

    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired SupabaseSandbox sandbox;
    MockHttpSession alice, bob;
    final long customerId=101, projectId=201;
    static final String PASSWORD=UUID.randomUUID().toString();
    private static final String HASH=new BCryptPasswordEncoder().encode(PASSWORD);

    @BeforeEach
    void seed() throws Exception {
        sandbox.resetFixtures();
        db.update("""
                INSERT INTO interior_cms.staff_accounts
                    (id,company_id,created_at,updated_at,username,password_hash,display_name,role,active)
                VALUES (1,1,now(),now(),'alice',?,'직원 가','ADMIN',true),
                       (2,1,now(),now(),'bob',?,'직원 나','ADMIN',true),
                       (3,1,now(),now(),'clerk',?,'사무 직원','OFFICE',true),
                       (4,2,now(),now(),'outside',?,'다른 업체 직원','ADMIN',true)
                """,HASH,HASH,HASH,HASH);
        db.update("""
                INSERT INTO interior_cms.customers
                    (id,company_id,created_at,updated_at,name,phone,request_key,archived)
                VALUES (?,1,now(),now(),'검증 고객','01000000101',?,false)
                """,customerId,UUID.randomUUID().toString());
        db.update("""
                INSERT INTO interior_cms.construction_projects
                    (id,company_id,created_at,updated_at,customer_id,name,address,construction_type,occupied,
                     status,on_hold,request_key)
                VALUES (?,1,now(),now(),?,'검증 현장','서울','미정',false,'ESTIMATING',false,?)
                """,projectId,customerId,UUID.randomUUID().toString());
        alice=login("alice");
        bob=login("bob");
    }

    MockHttpSession login(String name) throws Exception {
        return (MockHttpSession)mvc.perform(formLogin().user(name).password(PASSWORD))
                .andExpect(authenticated().withUsername(name)).andReturn().getRequest().getSession(false);
    }

    List<MvcResult> race(MockHttpServletRequestBuilder... requests) throws Exception {
        var start=new CyclicBarrier(requests.length);
        try (var workers=Executors.newFixedThreadPool(requests.length)) {
            var futures=new ArrayList<Future<MvcResult>>();
            for (var request:requests) {
                futures.add(workers.submit(() -> {
                    start.await(10,TimeUnit.SECONDS);
                    return mvc.perform(request).andReturn();
                }));
            }
            var results=new ArrayList<MvcResult>();
            for (var future:futures) results.add(future.get(45,TimeUnit.SECONDS));
            return results;
        }
    }
}
