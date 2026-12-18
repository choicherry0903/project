package com.roofandwall.interior.care;

import com.roofandwall.interior.finance.FinanceSchema;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class CareSchema {
    private final JdbcClient jdbc;
    private final FinanceSchema finance;
    private volatile boolean installed;

    public CareSchema(JdbcClient jdbc, FinanceSchema finance) {
        this.jdbc = jdbc;
        this.finance = finance;
    }

    public boolean ready() {
        if (!installed && finance.ready()) {
            installed = jdbc.sql("""
                    SELECT COUNT(*) FROM information_schema.columns WHERE LOWER(table_schema)='interior_cms'
                    AND ((LOWER(table_name)='completion_inspections' AND LOWER(column_name) IN
                        ('status','utilities_checked','request_key','note','completed_at','confirmed_by','customer_name',
                         'customer_phone','site_name','site_address','issuer','confirmation_method','handover_note'))
                        OR (LOWER(table_name)='after_service_requests' AND LOWER(column_name) IN
                        ('request_key','created_by','category','location','charge_type','assignee_id','visit_at',
                         'due_date','confirmed_at','closed_at','charge_amount','charge_date','charge_by','charge_reason'))
                        OR (LOWER(table_name)='project_costs' AND LOWER(column_name)='repair_id')
                        OR (LOWER(table_name) IN ('completion_warranties','repair_events','repair_photos',
                            'repair_receipts') AND LOWER(column_name)='company_id'))
                    """).query(Integer.class).single() == 32;
        }
        return installed;
    }
}
