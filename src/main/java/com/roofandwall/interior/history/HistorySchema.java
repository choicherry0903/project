package com.roofandwall.interior.history;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 수동 SQL 적용 전에도 기존 고객 화면은 계속 사용한다. */
@Component
public class HistorySchema {
    private final JdbcClient jdbc;
    private volatile boolean available;

    public HistorySchema(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean ready() {
        if (!available) {
            available = jdbc.sql("""
                    SELECT COUNT(*) FROM information_schema.tables
                    WHERE LOWER(table_schema) = 'interior_cms'
                      AND LOWER(table_name) IN ('project_history', 'project_history_items', 'common_item_changes')
                    """).query(Integer.class).single() == 3;
        }
        return available;
    }
}
