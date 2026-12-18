package com.roofandwall.interior.finance;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
public class FinancePermissions {
    public record Member(long id, String name, boolean admin, boolean enabled, long version) {}
    private final JdbcClient jdbc;
    private final FinanceSchema schema;

    public FinancePermissions(JdbcClient jdbc, FinanceSchema schema) {
        this.jdbc = jdbc;
        this.schema = schema;
    }

    // 로그인 이후에도 사용 중지·권한 회수가 즉시 반영되도록 실제 계정을 확인한다.
    private static final String SELECT = """
            SELECT a.id, a.display_name, a.role='ADMIN' AS is_admin,
                   COALESCE(m.enabled,FALSE) AS permitted, COALESCE(m.version,-1) AS revision
            FROM interior_cms.staff_accounts a
            LEFT JOIN interior_cms.finance_members m ON m.company_id=a.company_id AND m.staff_id=a.id
            WHERE a.company_id=:company AND a.active AND (a.email IS NULL OR a.email_verified_at IS NOT NULL)
            """;

    private static final org.springframework.jdbc.core.RowMapper<Member> ROW = (rs,n) ->
            new Member(rs.getLong(1),rs.getString(2),rs.getBoolean(3),rs.getBoolean(4),rs.getLong(5));

    public Member membership(long company,long staff) {
        if (!schema.ready()) return null;
        return jdbc.sql(SELECT + " AND a.id=:id").param("company",company).param("id",staff)
                .query(ROW).optional().orElse(null);
    }

    public boolean allowed(long company,long staff) {
        var access=membership(company,staff);
        return access!=null && (access.admin || access.enabled);
    }

    private void checkAdmin(long company,long staff) {
        var access=membership(company,staff);
        if (access==null || !access.admin) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public List<Member> members(long company,long staff) {
        checkAdmin(company,staff);
        return jdbc.sql(SELECT+" ORDER BY a.display_name,a.id").param("company",company).query(ROW).list();
    }

    @Transactional
    public void set(long company,long actor,long target,boolean enabled,long version) {
        checkAdmin(company,actor);
        jdbc.sql("SELECT id FROM interior_cms.staff_accounts WHERE company_id=:company AND id=:id FOR UPDATE")
                .param("company",company).param("id",target).query(Long.class).optional()
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
        var current = membership(company,target);
        if (current==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (current.admin) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (version!=current.version || enabled==current.enabled) throw new OptimisticLockingFailureException("권한이 변경되었습니다.");
        jdbc.sql(version<0 ? """
                INSERT INTO interior_cms.finance_members(company_id,staff_id,enabled,updated_by)
                VALUES(:company,:id,:enabled,:actor)
                """ : """
                UPDATE interior_cms.finance_members SET enabled=:enabled,updated_by=:actor,
                   updated_at=CURRENT_TIMESTAMP,version=version+1 WHERE company_id=:company AND staff_id=:id
                """).param("company",company).param("id",target).param("enabled",enabled).param("actor",actor).update();
    }
}
