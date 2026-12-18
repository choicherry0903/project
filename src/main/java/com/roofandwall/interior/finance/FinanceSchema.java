package com.roofandwall.interior.finance;

import com.roofandwall.interior.operations.OperationsSchema;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class FinanceSchema {
    private final JdbcClient jdbc;
    private final OperationsSchema operations;
    private volatile boolean installed;

    public FinanceSchema(JdbcClient jdbc, OperationsSchema operations) {
        this.jdbc = jdbc;
        this.operations = operations;
    }

    public boolean ready() {
        if (!installed && operations.ready()) {
            installed = jdbc.sql("""
                    SELECT COUNT(*) FROM information_schema.columns WHERE LOWER(table_schema)='interior_cms'
                    AND ((LOWER(table_name)='project_costs' AND LOWER(column_name) IN
                        ('payee','title','process_name','due_date','created_by','paid_amount','voided_at','voided_by',
                         'void_reason','request_key','order_item_id','schedule_id','log_id','worker_code','daily_rate',
                         'half_day','overtime_amount','receipt_type','receipt_bytes','batch_key','batch_digest'))
                        OR (LOWER(table_name) IN ('finance_members','purchase_order_returns','worker_daily_rates',
                             'project_budgets','project_budget_items','cost_payments') AND LOWER(column_name)='company_id'))
                    """).query(Integer.class).single() == 27;
        }
        return installed;
    }
}
