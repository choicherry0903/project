package com.roofandwall.interior.payment;

import com.roofandwall.interior.billing.BillingLedger.Account;

import java.util.ArrayList;
import java.util.List;

public class PlanForm {
    public static final int LIMIT = 100;
    private Long version;
    private List<Row> rows = new ArrayList<>();
    private List<Long> removedIds = new ArrayList<>();

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public List<Row> getRows() { return rows; }
    public void setRows(List<Row> rows) { this.rows = rows; }
    public List<Long> getRemovedIds() { return removedIds; }
    public void setRemovedIds(List<Long> removedIds) { this.removedIds = removedIds; }

    public static class Row {
        private Long id;
        private String name;
        private String dueDate;
        private String amount;

        public Row() {}
        Row(Long id, String name, String dueDate, long amount) {
            this.id = id;
            this.name = name;
            this.dueDate = dueDate;
            this.amount = Long.toString(amount);
        }

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getDueDate() { return dueDate; }
        public void setDueDate(String dueDate) { this.dueDate = dueDate; }
        public String getAmount() { return amount; }
        public void setAmount(String amount) { this.amount = amount; }
    }

    static PlanForm from(Account account) {
        var form = new PlanForm();
        form.version = account.contract().version();
        for (var plan : account.plans()) {
            form.rows.add(new Row(plan.id(), plan.name(), plan.dueDate().toString(), plan.amount()));
        }
        if (form.rows.isEmpty()) {
            long total = account.total();
            if (total < 4) {
                form.rows.add(new Row(null, "일시금", null, total));
            } else {
                long deposit = total / 10 * 3 + total % 10 * 3 / 10;
                long interim = total / 10 * 4 + total % 10 * 4 / 10;
                form.rows.add(new Row(null, "계약금", null, deposit));
                form.rows.add(new Row(null, "중도금", null, interim));
                form.rows.add(new Row(null, "잔금", null, total - deposit - interim));
            }
        }
        return form;
    }
}
