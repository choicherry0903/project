package com.roofandwall.interior.operations;

import com.roofandwall.interior.work.RegistrationLock;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@Service
public class PartnerDirectory {
    public record Partner(long id, long version, String name, String companyName, String trade,
                          String phone, boolean active, String requestKey) {
        public static Partner create() {
            return new Partner(0,0,"","","","",true,UUID.randomUUID().toString());
        }
        public boolean matches(Partner other) {
            return name.equals(other.name) && companyName.equals(other.companyName)
                    && trade.equals(other.trade) && java.util.Objects.equals(phone,other.phone);
        }
    }
    private final JdbcClient jdbc;
    private final RegistrationLock registration;

    public PartnerDirectory(JdbcClient jdbc, RegistrationLock registration) {
        this.jdbc = jdbc;
        this.registration = registration;
    }

    private static final String QUERY = """
            SELECT id, version, name, company_name, trade, phone, active, request_key
            FROM interior_cms.partner_workers WHERE company_id=:company
            """;

    public List<Partner> list(long company) {
        return jdbc.sql(QUERY + " ORDER BY active DESC,company_name,name,id")
                .param("company",company).query(Partner.class).list();
    }

    public Partner require(long company, long id) {
        return jdbc.sql(QUERY + " AND id=:id").param("company",company).param("id",id)
                .query(Partner.class).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public void save(long company, Partner form) {
        // 서로 다른 등록 화면과 수정 화면에서도 명부의 동일인 판정 기준으로 저장 순서를 맞춘다.
        String phone = form.phone()==null ? "" : form.phone();
        registration.lock(company,"partner",String.join("\u001f",form.name(),form.companyName(),phone));
        if (form.id() == 0) {
            var previous = jdbc.sql(QUERY + " AND request_key=:key").param("company",company)
                    .param("key",form.requestKey()).query(Partner.class).optional();
            if (previous.isPresent()) {
                if (!previous.get().matches(form)) throw conflict();
                return;
            }
        } else {
            var current = jdbc.sql(QUERY + " AND id=:id FOR UPDATE").param("company",company)
                    .param("id",form.id()).query(Partner.class).optional()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if (form.version()!=current.version()) throw conflict();
            if (current.active() && !form.active() && hasOpenAssignments(company,form.id()))
                throw new IllegalArgumentException("미완료 공정에 배정된 작업자입니다. 일정을 확인해 배정을 변경하거나 공정을 완료해 주세요.");
        }
        var duplicate = jdbc.sql("""
                SELECT COUNT(*) FROM interior_cms.partner_workers
                WHERE company_id=:company AND id<>:id AND name=:name AND company_name=:partner
                  AND COALESCE(phone,'')=:phone
                """).param("company",company).param("id",form.id()).param("name",form.name())
                .param("partner",form.companyName()).param("phone",phone)
                .query(Long.class).single();
        if (duplicate > 0) throw new IllegalArgumentException("이름·소속·연락처가 같은 작업자가 있습니다. 기존 명부를 확인해 주세요.");
        var statement = jdbc.sql(form.id()==0 ? """
                INSERT INTO interior_cms.partner_workers (company_id,name,company_name,trade,phone,request_key)
                VALUES (:company,:name,:partner,:trade,:phone,:key)
                """ : """
                UPDATE interior_cms.partner_workers SET name=:name,company_name=:partner,trade=:trade,
                       phone=:phone,active=:active,version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE company_id=:company AND id=:id AND version=:version
                """).param("company",company).param("name",form.name()).param("partner",form.companyName())
                .param("trade",form.trade()).param("phone",form.phone());
        if (form.id()==0) statement.param("key",form.requestKey()).update();
        else if (statement.param("active",form.active()).param("id",form.id()).param("version",form.version()).update()!=1)
            throw conflict();
    }

    private boolean hasOpenAssignments(long company, long worker) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM interior_cms.partner_assignments a
                JOIN interior_cms.work_schedules s ON s.company_id=a.company_id AND s.id=a.schedule_id
                JOIN interior_cms.construction_projects p ON p.company_id=s.company_id AND p.id=s.project_id
                JOIN interior_cms.customers c ON c.company_id=p.company_id AND c.id=p.customer_id
                WHERE a.company_id=:company AND a.worker_id=:worker AND NOT c.archived
                  AND s.status NOT IN ('COMPLETED','CANCELLED')
                """).param("company",company).param("worker",worker).query(Long.class).single()>0;
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("작업자 정보가 변경되었습니다. 명부에서 다시 열어 주세요.");
    }
}
