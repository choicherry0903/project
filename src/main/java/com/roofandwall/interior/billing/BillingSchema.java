package com.roofandwall.interior.billing;

import com.roofandwall.interior.site.SiteSchema;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class BillingSchema {
    private final JdbcClient jdbc;
    private final SiteSchema site;
    private volatile boolean installed;

    public BillingSchema(JdbcClient jdbc, SiteSchema site) {
        this.jdbc = jdbc;
        this.site = site;
    }

    public boolean ready() {
        if (!installed && site.ready()) {
            installed = jdbc.sql("""
                    SELECT COUNT(*) FROM information_schema.columns
                    WHERE LOWER(table_schema)='interior_cms' AND (
                      (LOWER(table_name)='construction_contracts' AND LOWER(column_name) IN
                        ('start_date','end_date','customer_name','customer_phone','site_name','site_address',
                         'issuer','excluded_work','quoted_amount','created_by','request_key'))
                      OR (LOWER(table_name)='contract_changes' AND LOWER(column_name) IN ('consent_method','created_by','request_key'))
                      OR (LOWER(table_name)='payment_plans' AND LOWER(column_name)='due_date')
                      OR (LOWER(table_name)='payment_transactions' AND LOWER(column_name)='created_by'))
                    """).query(Integer.class).single() == 16;
        }
        return installed;
    }
}
