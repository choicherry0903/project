package com.roofandwall.interior.operations;

import com.roofandwall.interior.billing.BillingSchema;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class OperationsSchema {
    private final JdbcClient jdbc;
    private final BillingSchema billing;
    private volatile boolean installed;

    public OperationsSchema(JdbcClient jdbc, BillingSchema billing) {
        this.jdbc = jdbc;
        this.billing = billing;
    }

    public boolean ready() {
        if (!installed && billing.ready()) {
            installed = jdbc.sql("""
                    SELECT COUNT(*) FROM information_schema.columns
                    WHERE LOWER(table_schema)='interior_cms' AND (
                        (LOWER(table_name)='work_schedules' AND LOWER(column_name) IN ('request_key','delay_reason'))
                        OR (LOWER(table_name)='work_logs' AND LOWER(column_name) IN
                            ('headcount','next_plan','request_key','updated_by','resolved_by','resolved_at','resolution'))
                        OR (LOWER(table_name)='materials' AND LOWER(column_name) IN ('request_key','created_by'))
                        OR (LOWER(table_name)='purchase_orders' AND LOWER(column_name) IN
                            ('request_key','created_by','memo','cancel_reason'))
                        OR (LOWER(table_name)='purchase_order_items' AND LOWER(column_name) IN
                            ('required_quantity','estimate_item_id'))
                        OR (LOWER(table_name) IN ('worker_assignments','partner_workers','partner_assignments',
                            'work_log_photos','purchase_order_events') AND LOWER(column_name)='company_id'))
                    """).query(Integer.class).single() == 22;
        }
        return installed;
    }
}
