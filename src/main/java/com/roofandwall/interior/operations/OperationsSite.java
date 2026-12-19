package com.roofandwall.interior.operations;

import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Component
public class OperationsSite {
    private final JdbcClient jdbc;
    private final CustomerQueryService customers;

    public OperationsSite(JdbcClient jdbc, CustomerQueryService customers) {
        this.jdbc = jdbc;
        this.customers = customers;
    }

    public CustomerItem require(long companyId, long projectId) {
        return customers.requireProject(companyId, projectId);
    }

    // 보관 확인 후 새 작업 기록이 누락되지 않도록 고객 단위로 쓰기 순서를 맞춘다.
    @Transactional(propagation = Propagation.MANDATORY)
    public CustomerItem lock(long companyId, long projectId) {
        jdbc.sql("""
                SELECT id FROM interior_cms.customers WHERE company_id=:company AND NOT archived AND id=(
                    SELECT customer_id FROM interior_cms.construction_projects WHERE company_id=:company AND id=:project
                ) FOR UPDATE
                """).param("company",companyId).param("project",projectId).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return require(companyId, projectId);
    }
}
