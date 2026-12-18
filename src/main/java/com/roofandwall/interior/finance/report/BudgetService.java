package com.roofandwall.interior.finance.report;

import com.roofandwall.interior.estimate.EstimateBook;
import com.roofandwall.interior.operations.OperationsSite;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class BudgetService {
    private final JdbcClient jdbc;
    private final EstimateBook estimates;
    private final OperationsSite sites;

    public BudgetService(JdbcClient jdbc, EstimateBook estimates, OperationsSite sites) {
        this.jdbc = jdbc;
        this.estimates = estimates;
        this.sites = sites;
    }

    public record Budget(long id, long version, long estimate, int revision, BigDecimal rate, Map<String,Long> items) {
        public BigInteger total() { return items.values().stream().map(BigInteger::valueOf).reduce(BigInteger.ZERO, BigInteger::add); }
    }
    public record Line(String process, BigInteger quote) {}
    public record Selection(List<EstimateBook.Header> choices, EstimateBook.Header quote, List<Line> lines, Budget current) {
        BudgetForm form() {
            var form = new BudgetForm();
            form.setVersion(current == null ? -1L : current.version);
            if (current != null) form.setTargetRate(current.rate.toPlainString());
            if (quote != null) form.setEstimateId(quote.id());
            for (var line : lines) {
                form.getProcesses().add(line.process);
                var value = current == null || current.estimate != quote.id() ? null : current.items.get(line.process);
                form.getAmounts().add(value == null ? "" : value.toString());
            }
            return form;
        }
    }

    Budget budget(long company, long project) {
        var items = new LinkedHashMap<String, Long>();
        var budget = jdbc.sql("""
                SELECT b.*,e.revision FROM interior_cms.project_budgets b
                JOIN interior_cms.estimates e ON e.company_id=b.company_id AND e.project_id=b.project_id AND e.id=b.estimate_id
                WHERE b.company_id=:company AND b.project_id=:project
                """).param("company",company).param("project",project).query((rs,n) ->
                new Budget(rs.getLong("id"),rs.getLong("version"),rs.getLong("estimate_id"),rs.getInt("revision"),
                        rs.getBigDecimal("target_rate"),items)).optional().orElse(null);
        if (budget != null) jdbc.sql("""
                SELECT process_name,amount FROM interior_cms.project_budget_items
                WHERE company_id=:company AND budget_id=:budget ORDER BY process_name
                """).param("company",company).param("budget",budget.id)
                .query(rs -> { items.put(rs.getString(1),rs.getLong(2)); });
        return budget;
    }

    Selection select(long company, long project, Long requested) {
        var current = budget(company,project);
        var choices = estimates.list(company,project).stream().filter(h -> h.confirmed()!=null).toList();
        if (requested == null && choices.isEmpty()) return new Selection(choices,null,List.of(),current);
        long id = requested != null ? requested : current != null && choices.stream().anyMatch(h -> h.id()==current.estimate)
                ? current.estimate : choices.getFirst().id();
        var quote = choices.stream().filter(h -> h.id()==id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var lines = jdbc.sql("""
                SELECT category,SUM(amount) AS quoted FROM interior_cms.estimate_items
                WHERE company_id=:company AND estimate_id=:estimate GROUP BY category ORDER BY MIN(id)
                """).param("company",company).param("estimate",id)
                .query((rs,n) -> new Line(rs.getString(1),rs.getBigDecimal(2).toBigIntegerExact())).list();
        return new Selection(choices,quote,lines,current);
    }

    @Transactional
    public void save(long company, long project, long staff, BudgetForm form) {
        sites.lock(company,project);
        if (form.getEstimateId() == null) throw new IllegalArgumentException("확정한 견적을 선택해 주세요.");
        var selected = select(company,project,form.getEstimateId());
        var prior = selected.current;
        if (!Objects.equals(form.getVersion(), prior == null ? -1L : prior.version)) throw conflict();
        if (form.getTargetRate()==null || !form.getTargetRate().matches("[0-9]{1,3}([.][0-9]{1,2})?")
                || new BigDecimal(form.getTargetRate()).compareTo(BigDecimal.valueOf(100))>0)
            throw new IllegalArgumentException("목표 이익률은 0~100% 범위에서 소수 둘째 자리까지 입력해 주세요.");
        var lines = selected.lines;
        if (lines.isEmpty() || !form.getProcesses().equals(lines.stream().map(Line::process).toList())
                || form.getAmounts().size()!=lines.size()) throw conflict();

        var values = new ArrayList<Long>();
        for (String value : form.getAmounts()) {
            try {
                if (value == null || !value.matches("[0-9]{1,19}")) throw new NumberFormatException();
                values.add(Long.parseLong(value));
            } catch (NumberFormatException bad) {
                throw new IllegalArgumentException("모든 공정의 예상 원가를 0원 이상 원 단위로 입력해 주세요.");
            }
        }
        var rate = new BigDecimal(form.getTargetRate());
        long budget;
        if (prior == null) {
            var key = new GeneratedKeyHolder();
            jdbc.sql("""
                    INSERT INTO interior_cms.project_budgets (company_id,project_id,estimate_id,target_rate,updated_by)
                    VALUES (:company,:project,:estimate,:target,:staff)
                    """).param("company",company).param("project",project).param("estimate",selected.quote.id())
                    .param("target",rate).param("staff",staff).update(key,"id");
            budget = key.getKey().longValue();
        } else {
            budget = prior.id;
            int count = jdbc.sql("""
                    UPDATE interior_cms.project_budgets SET target_rate=:target,estimate_id=:estimate,
                        version=version+1,updated_at=CURRENT_TIMESTAMP,updated_by=:staff
                    WHERE company_id=:company AND project_id=:project AND id=:id AND version=:version
                    """).param("company",company).param("project",project).param("estimate",selected.quote.id())
                    .param("target",rate).param("staff",staff).param("id",budget).param("version",prior.version).update();
            if (count!=1) throw conflict();
            jdbc.sql("DELETE FROM interior_cms.project_budget_items WHERE company_id=:company AND budget_id=:id")
                    .param("company",company).param("id",budget).update();
        }
        for (int i=0;i<lines.size();i++) {
            jdbc.sql("""
                    INSERT INTO interior_cms.project_budget_items (company_id,budget_id,process_name,amount)
                    VALUES (:company,:budget,:process,:amount)
                    """).param("company",company).param("budget",budget).param("process",lines.get(i).process)
                    .param("amount",values.get(i)).update();
        }
    }

    private static OptimisticLockingFailureException conflict() {
        return new OptimisticLockingFailureException("기준 견적과 예산을 다시 확인해 주세요.");
    }
}
