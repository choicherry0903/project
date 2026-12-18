package com.roofandwall.interior.site;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class SiteSchema {
    private final JdbcClient jdbc;
    private volatile boolean available;

    public SiteSchema(JdbcClient jdbc) { this.jdbc = jdbc; }

    public boolean ready() {
        if (!available) {
            available = jdbc.sql("""
                    SELECT COUNT(*) FROM information_schema.columns
                    WHERE LOWER(table_schema)='interior_cms'
                      AND ((LOWER(table_name) IN ('attachments','estimates','estimate_items','estimate_events','site_photos')
                            AND LOWER(column_name)='company_id')
                           OR (LOWER(table_name)='room_measurements' AND LOWER(column_name) IN ('width_m','depth_m')))
                    """).query(Integer.class).single() == 7;
        }
        return available;
    }
}
