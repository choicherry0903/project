package com.roofandwall.interior.payment;

import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.billing.BillingLedger.Account;
import com.roofandwall.interior.billing.BillingLedger.Entry;
import com.roofandwall.interior.billing.BillingLedger.Plan;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class PaymentService {
    private final BillingLedger ledger;
    private final JdbcClient jdbc;

    public PaymentService(BillingLedger ledger, JdbcClient jdbc) {
        this.ledger = ledger;
        this.jdbc = jdbc;
    }

    static LocalDate today() { return LocalDate.now(ZoneId.of("Asia/Seoul")); }

    static boolean editable(Account account) {
        return account.managed() && account.reliable();
    }

    static Map<Long, Long> refundable(Account account) {
        Map<Long, Long> available = new HashMap<>();
        for (var e : account.entries()) {
            long id = e.originalId() == null ? e.id() : e.originalId();
            available.merge(id, e.signed(), Math::addExact);
        }
        return available;
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("수금 또는 계약 정보가 변경되었습니다.");
    }

    private static void checkVersion(Account account, Long version) {
        if (!editable(account) || version == null || account.contract().version() != version) throw conflict();
    }

    private static LocalDate date(String entered, String label) {
        try {
            if (entered != null && entered.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                LocalDate value = LocalDate.parse(entered);
                if (value.getYear() >= 1) return value;
            }
        } catch (DateTimeParseException ignored) {
            // 날짜 형식과 달력에 없는 날짜를 같은 오류로 안내한다.
        }
        throw new IllegalArgumentException(label + "을 확인해 주세요.");
    }

    private static long amount(String entered, String label, boolean allowZero) {
        if (entered != null && entered.matches("[0-9]{1,19}|[0-9]{1,3}(?:,[0-9]{3}){1,6}")) {
            try {
                long value = Long.parseLong(entered.replace(",", ""));
                if (allowZero || value > 0) return value;
            } catch (NumberFormatException tooLarge) {
                throw new IllegalArgumentException(label + "이 저장 가능한 범위를 초과했습니다.");
            }
        }
        throw new IllegalArgumentException(label + "은 " + (allowZero ? "0원" : "1원") + " 이상 원 단위로 입력해 주세요.");
    }

    private record Installment(Plan previous, String name, LocalDate due, long amount) {}

    @Transactional
    public void savePlans(long company, long project, PlanForm form) {
        var account = ledger.lock(company, project);
        checkVersion(account, form.getVersion());
        if (form.getRows().isEmpty() || form.getRows().size() > PlanForm.LIMIT)
            throw new IllegalArgumentException("수금 계획을 1~" + PlanForm.LIMIT + "회차로 입력해 주세요.");
        Map<Long, Plan> existing = new HashMap<>();
        account.plans().forEach(p -> existing.put(p.id(), p));
        var linked = account.entries().stream().map(Entry::planId).collect(java.util.stream.Collectors.toSet());
        List<Installment> next = new ArrayList<>();
        long unassigned = account.total();
        for (var row : form.getRows()) {
            String label = (next.size() + 1) + "회차 ";
            var old = existing.remove(row.getId());
            if (row.getId() != null && old == null) throw conflict();
            if (row.getName() == null || row.getName().isBlank() || row.getName().length() > 100)
                throw new IllegalArgumentException(label + "이름을 1~100자로 입력해 주세요.");
            var due = date(row.getDueDate(), label + "예정일");
            long value = amount(row.getAmount(), label + "금액", old != null && old.paid() == 0 && linked.contains(old.id()));
            if (old != null && value < old.paid())
                throw new IllegalArgumentException(label + "금액은 실입금액 " + BillingLedger.money(old.paid()) + "원 이상이어야 합니다.");
            if (value > unassigned) throw new IllegalArgumentException("수금 계획 합계가 계약 금액을 초과합니다.");
            unassigned -= value;
            next.add(new Installment(old, row.getName(), due, value));
        }
        if (unassigned != 0)
            throw new IllegalArgumentException("수금 계획 합계가 계약 금액보다 " + BillingLedger.money(unassigned) + "원 부족합니다.");

        // 폼 전송 중 누락된 행은 삭제하지 않고, 사용자가 명시한 회차만 제거한다.
        var removed = new ArrayList<Plan>();
        for (var id : form.getRemovedIds()) {
            var old = existing.remove(id);
            if (old == null) throw conflict();
            if (linked.contains(id)) throw new IllegalArgumentException("거래 내역이 있는 회차는 삭제할 수 없습니다.");
            removed.add(old);
        }
        if (!existing.isEmpty()) throw conflict();
        long contract = account.contract().id();
        ledger.bump(company, contract, form.getVersion());
        for (var old : removed) {
            int changed = jdbc.sql("""
                    DELETE FROM interior_cms.payment_plans
                    WHERE company_id=:company AND contract_id=:contract AND id=:id AND version=:version
                      AND NOT EXISTS (SELECT 1 FROM interior_cms.payment_transactions
                                      WHERE company_id=:company AND plan_id=:id)
                    """).param("company", company).param("contract", contract).param("id", old.id())
                    .param("version", old.version()).update();
            if (changed != 1) throw conflict();
        }
        for (var row : next) savePlan(company, contract, row);
    }

    private void savePlan(long company, long contract, Installment row) {
        var old = row.previous();
        if (old != null && old.name().equals(row.name()) && old.dueDate().equals(row.due()) && old.amount() == row.amount())
            return;
        var query = jdbc.sql(old == null ? """
                INSERT INTO interior_cms.payment_plans
                    (company_id, contract_id, created_at, updated_at, name, due_date, amount)
                VALUES (:company, :contract, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :name, :due, :amount)
                """ : """
                UPDATE interior_cms.payment_plans SET name=:name, due_date=:due, amount=:amount,
                    updated_at=CURRENT_TIMESTAMP, version=version+1
                WHERE company_id=:company AND contract_id=:contract AND id=:id AND version=:version
                """).param("company", company).param("contract", contract)
                .param("name", row.name()).param("due", row.due()).param("amount", row.amount());
        if (old != null) query.param("id", old.id()).param("version", old.version());
        if (query.update() != 1) throw conflict();
    }

    static class SimilarEntryException extends IllegalArgumentException {
        SimilarEntryException() { super("같은 날짜·금액·결제 수단의 거래가 있습니다. 중복 입력인지 확인해 주세요."); }
    }

    @Transactional
    public boolean record(long company, long project, long staffId, ReceiptForm form) {
        var account = ledger.lock(company, project);
        long contract = account.contract().id();
        String key = form.getRequestKey();
        if (key == null || !key.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw conflict();
        String type = form.getType();
        boolean receipt = "RECEIPT".equals(type);
        boolean cancel = "CANCEL".equals(type);
        if (!receipt && !cancel && !"REFUND".equals(type)) throw conflict();
        if (receipt != (form.getOriginalId() == null) || form.getPlanId() == null) throw conflict();
        var date = date(form.getTransactionDate(), "거래일");
        if (date.isAfter(today())) throw new IllegalArgumentException("미래 날짜로 거래를 기록할 수 없습니다.");
        long amount = amount(form.getAmount(), "거래 금액", false);
        String reason = form.getReason();
        if (!receipt && (reason == null || reason.isBlank())) throw new IllegalArgumentException("환불 또는 오입력 취소 사유를 입력해 주세요.");
        if (reason != null && reason.length() > 1000) throw new IllegalArgumentException("메모는 1,000자까지 입력할 수 있습니다.");
        if (!cancel && (form.getMethod() == null || !ReceiptForm.METHODS.contains(form.getMethod())))
            throw new IllegalArgumentException("결제 수단을 선택해 주세요.");
        var prior = jdbc.sql("""
                SELECT id FROM interior_cms.payment_transactions
                WHERE company_id=:company AND contract_id=:contract AND request_key=:key
                """).param("company", company).param("contract", contract).param("key", key).query(Long.class).optional();
        if (prior.isPresent()) {
            var saved = account.entries().stream().filter(e -> e.id() == prior.get()).findFirst().orElseThrow(PaymentService::conflict);
            if (saved.type().equals(type) && saved.planId() == form.getPlanId() && Objects.equals(saved.originalId(), form.getOriginalId())
                    && saved.date().equals(date) && saved.amount() == amount && saved.method().equals(form.getMethod())
                    && Objects.equals(saved.reason(), reason)) return false;
            throw conflict();
        }
        checkVersion(account, form.getVersion());
        var plan = account.plans().stream().filter(p -> p.id() == form.getPlanId()).findFirst().orElseThrow(PaymentService::conflict);
        var available = refundable(account);
        if (receipt) {
            if (amount > plan.remaining() || amount > account.remaining())
                throw new IllegalArgumentException("회차 또는 계약의 남은 금액을 초과할 수 없습니다.");
        } else {
            var original = account.entries().stream().filter(e -> e.id() == form.getOriginalId()
                    && e.planId() == plan.id() && "RECEIPT".equals(e.type())).findFirst().orElseThrow(PaymentService::conflict);
            if (date.isBefore(original.date())) throw new IllegalArgumentException("거래일은 원입금일보다 이를 수 없습니다.");
            if (cancel && (amount != original.amount() || !original.method().equals(form.getMethod())))
                throw new IllegalArgumentException("오입력 취소는 원입금 전액을 같은 결제 수단으로만 처리할 수 있습니다.");
            if (amount > available.getOrDefault(original.id(), 0L) || amount > plan.paid() || amount > account.paid())
                throw new IllegalArgumentException("이미 환불·취소한 금액을 제외한 원입금 잔액을 초과할 수 없습니다.");
        }
        if (!cancel && !form.isConfirmDuplicate() && account.entries().stream().anyMatch(e ->
                e.planId() == plan.id() && e.type().equals(type) && Objects.equals(e.originalId(), form.getOriginalId())
                && e.date().equals(date) && e.amount() == amount && e.method().equals(form.getMethod())
                && (!receipt || available.getOrDefault(e.id(), 0L) > 0))) throw new SimilarEntryException();
        ledger.bump(company, contract, form.getVersion());
        jdbc.sql("""
                INSERT INTO interior_cms.payment_transactions
                    (company_id, contract_id, plan_id, created_at, updated_at, type, transaction_date, amount,
                     method, reason, request_key, original_transaction_id, created_by)
                VALUES (:company, :contract, :plan, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, :type, :date, :amount,
                     :method, :reason, :key, :original, :staff)
                """).param("company", company).param("contract", contract).param("plan", plan.id())
                .param("type", type).param("date", date).param("amount", amount).param("method", form.getMethod())
                .param("reason", reason).param("key", key).param("original", form.getOriginalId()).param("staff", staffId).update();
        return true;
    }
}
