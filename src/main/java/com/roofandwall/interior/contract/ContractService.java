package com.roofandwall.interior.contract;

import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.billing.BillingLedger.Account;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.estimate.EstimateBook;
import com.roofandwall.interior.payment.PlanForm;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

@Service
@Transactional(readOnly = true)
public class ContractService {
    private final JdbcClient jdbc;
    private final CustomerQueryService customers;
    private final EstimateBook estimates;
    private final BillingLedger ledger;
    private final Clock clock;

    public ContractService(JdbcClient jdbc, CustomerQueryService customers, EstimateBook estimates,
                           BillingLedger ledger, Clock clock) {
        this.jdbc = jdbc;
        this.customers = customers;
        this.estimates = estimates;
        this.ledger = ledger;
        this.clock = clock;
    }

    LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES);
    }

    private static boolean eligible(EstimateBook.Header header, Account account) {
        if (account == null) return header.contractEligible();
        // 계약 후 견적 회신이 바뀌어도 최초 계약의 근거는 유지한다.
        if (header.id() == account.contract().estimateId())
            return header.contractEligible() || (header.confirmed() != null
                    && ("CHANGES_REQUESTED".equals(header.status()) || "DECLINED".equals(header.status())));
        return header.revision() > account.contract().revision() && header.contractEligible();
    }

    public record Quotes(List<EstimateBook.Header> choices, List<Long> visibleIds) {}

    public Quotes quotes(long company, long project, Account account) {
        var headers = estimates.list(company, project);
        return new Quotes(headers.stream().filter(h -> eligible(h, account)).toList(),
                headers.stream().map(EstimateBook.Header::id).toList());
    }

    public EstimateBook.Document quote(long company, CustomerItem project, long id) {
        var doc = estimates.document(company, project, id);
        if (!doc.header().contractEligible())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "확정된 견적을 선택해 주세요.");
        return doc;
    }

    private CustomerItem lockProject(long company, long project) {
        long customer = jdbc.sql("""
                SELECT id FROM interior_cms.customers
                WHERE company_id = :company AND NOT archived AND id = (
                    SELECT customer_id FROM interior_cms.construction_projects WHERE company_id = :company AND id = :project
                ) FOR UPDATE
                """).param("company", company).param("project", project).query(Long.class)
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        jdbc.sql("""
                SELECT id FROM interior_cms.construction_projects
                WHERE company_id = :company AND id = :project AND customer_id = :customer FOR UPDATE
                """).param("company", company).param("project", project).param("customer", customer)
                .query(Long.class).optional().orElseThrow(ContractService::conflict);
        return customers.requireProject(company, project);
    }

    @Transactional
    public void register(long company, long projectId, long staff, ContractForm form) {
        long original = form.validate(now(), false);
        var project = lockProject(company, projectId);
        if (ledger.exists(company, projectId)
                || !Objects.equals(form.getCustomerVersion(), project.getCustomerVersion())
                || !Objects.equals(form.getProjectVersion(), project.getProjectVersion())) throw conflict();
        // 고객·현장 정보와 견적액은 잠금 뒤 DB에서 다시 읽어 계약 당시 값으로 보관한다.
        var quote = quote(company, project, form.getEstimateId()).header();
        jdbc.sql("""
                INSERT INTO interior_cms.construction_contracts
                    (company_id, created_at, updated_at, project_id, estimate_id, consented_at, consent_method,
                     scope_snapshot, total_amount, special_terms, start_date, end_date, customer_name, customer_phone,
                     site_name, site_address, issuer, excluded_work, quoted_amount, created_by, request_key)
                VALUES (:company, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :project, :estimate, :consented, :method,
                        :scope, :amount, :terms, :start, :end, :customer, :phone, :site, :address, :issuer,
                        :excluded, :quoted, :staff, :key)
                """).param("company", company).param("project", projectId).param("estimate", quote.id())
                .param("consented", form.getConsentedAt().atZone(clock.getZone()).toOffsetDateTime())
                .param("method", form.getConsentMethod()).param("scope", form.getScope()).param("amount", original)
                .param("terms", form.getSpecialTerms()).param("start", form.getStartDate()).param("end", form.getEndDate())
                .param("customer", project.getCustomerName()).param("phone", project.getCustomerPhone())
                .param("site", project.getProjectName()).param("address", project.getSiteAddress())
                .param("issuer", form.getIssuer()).param("excluded", form.getExcludedWork())
                .param("quoted", quote.total()).param("staff", staff).param("key", form.getRequestKey()).update();
    }

    @Transactional
    public void change(long company, long projectId, long staff, ContractForm form) {
        long delta = form.validate(now(), true);
        var project = lockProject(company, projectId);
        var account = ledger.lock(company, projectId);
        var contract = account.contract();
        if (!account.managed() || !account.reliable() || !Objects.equals(form.getVersion(), contract.version()))
            throw conflict();
        if (form.getConsentedAt().isBefore(contract.consentedAt()))
            throw new IllegalArgumentException("변경 동의 일시는 최초 계약 동의 일시와 같거나 이후여야 합니다.");
        var source = estimates.document(company, project, form.getEstimateId()).header();
        if (!eligible(source, account))
            throw new IllegalArgumentException("최초 계약 견적이나 이후 확정된 견적을 선택해 주세요.");
        long revised = add(account.total(), delta);
        if (revised < 1 || revised < account.paid())
            throw new IllegalArgumentException("변경 후 계약금액은 1원 이상이며 이미 입금된 금액보다 작을 수 없습니다.");

        // 원금은 수정하지 않는다. 변경 이력, 계획 증감, 버전 갱신은 한 트랜잭션에서 처리한다.
        adjustPlan(company, account, form, delta);
        jdbc.sql("""
                INSERT INTO interior_cms.contract_changes
                    (company_id, created_at, updated_at, contract_id, estimate_id, delta_amount, reason,
                     consented_at, consent_method, created_by, request_key)
                VALUES (:company, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :contract, :estimate, :delta, :reason,
                        :consented, :method, :staff, :key)
                """).param("company", company).param("contract", contract.id()).param("estimate", source.id())
                .param("delta", delta).param("reason", form.getReason())
                .param("consented", form.getConsentedAt().atZone(clock.getZone()).toOffsetDateTime())
                .param("method", form.getConsentMethod()).param("staff", staff).param("key", form.getRequestKey()).update();
        ledger.bump(company, contract.id(), contract.version());
    }

    private void adjustPlan(long company, Account account, ContractForm form, long delta) {
        Long planId = form.getPlanId();
        if (account.plans().isEmpty()) {
            if (planId != null) throw conflict();
            return;
        }
        if (planId == null) throw new IllegalArgumentException("변경 금액을 반영할 수금 회차를 선택해 주세요.");
        long contract = account.contract().id();
        if (planId == 0) {
            if (delta < 0 || form.getDueDate() == null)
                throw new IllegalArgumentException("새 회차는 추가금에만 사용할 수 있습니다. 수금 예정일을 입력해 주세요.");
            if (account.plans().size() >= PlanForm.LIMIT)
                throw new IllegalArgumentException("수금 계획은 " + PlanForm.LIMIT + "회차까지 가능합니다. 기존 회차를 선택해 주세요.");
            var names = account.plans().stream().map(BillingLedger.Plan::name).toList();
            int next = 1;
            while (names.contains("추가금 " + next)) next++;
            jdbc.sql("""
                    INSERT INTO interior_cms.payment_plans
                        (company_id, created_at, updated_at, contract_id, name, due_date, amount)
                    VALUES (:company, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :contract, :name, :due, :amount)
                    """).param("company", company).param("contract", contract).param("name", "추가금 " + next)
                    .param("due", form.getDueDate()).param("amount", delta).update();
            return;
        }
        var plan = account.plans().stream().filter(p -> p.id() == planId).findFirst()
                .orElseThrow(ContractService::conflict);
        long amount = add(plan.amount(), delta);
        if (amount < 0 || amount < plan.paid())
            throw new IllegalArgumentException("선택한 회차의 미수금까지만 감액할 수 있습니다. 수금 계획을 확인해 주세요.");
        // 입금과 취소가 상쇄된 경우에도 거래가 연결된 회차는 0원으로 남긴다.
        boolean remove = amount == 0 && jdbc.sql("""
                SELECT COUNT(*) FROM interior_cms.payment_transactions WHERE company_id=:company AND plan_id=:plan
                """).param("company", company).param("plan", planId).query(Long.class).single() == 0;
        String command = remove ? "DELETE FROM interior_cms.payment_plans" : """
                UPDATE interior_cms.payment_plans SET amount=:amount, updated_at=CURRENT_TIMESTAMP, version=version+1
                """;
        var query = jdbc.sql(command + """
                 WHERE company_id=:company AND contract_id=:contract AND id=:plan AND version=:version
                """).param("company", company).param("contract", contract).param("plan", planId)
                .param("version", plan.version());
        if (!remove) query.param("amount", amount);
        if (query.update() != 1) throw conflict();
    }

    private static long add(long value, long delta) {
        try {
            return Math.addExact(value, delta);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("변경 후 금액이 저장 범위를 초과합니다.");
        }
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("계약 또는 관련 자료가 변경되었습니다.");
    }
}
