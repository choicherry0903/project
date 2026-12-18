package com.roofandwall.interior;

import com.zaxxer.hikari.HikariDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.Properties;
import java.util.UUID;
import java.util.TreeMap;
import java.util.Map;

/** 개발 프로젝트에 비어 있는 PostgreSQL DB를 생성한다. 기존 DB에는 테스트 DDL/DML을 보내지 않는다. */
final class SupabaseSandbox implements AutoCloseable {
    private static final String[] SCRIPTS={
            "2026-10-16-production-schema", "project-history", "common-history", "2026-12-18-history-rls",
            "assignments","quick-inquiries","followup-tasks","2026-12-18-work-rls",
            "measurements","site-photos","estimate-events","2026-12-18-site-rls",
            "contract-billing","site-operations","2026-12-18-operations-rls",
            "finance","2026-12-18-finance","care","2026-12-18-care-rls"
    };
    final HikariDataSource pool = new HikariDataSource();
    private final String name = "cms_qa_"+UUID.randomUUID().toString().replace("-","");
    private final String adminUrl;
    private final Properties login=new Properties();
    private boolean created;
    private long oid;
    private String reset;

    private SupabaseSandbox() throws Exception {
        var env=new Properties();
        try (var file=Files.newBufferedReader(Path.of(".env"))) { env.load(file); }
        adminUrl=env.getProperty("DB_URL");
        String ref=System.getProperty("cms.qa.project","");
        String user=env.getProperty("DB_USERNAME");
        if (!ref.matches("[a-z0-9]{20}") || !("postgres."+ref).equals(user)
                || !adminUrl.matches("jdbc:postgresql://[a-z0-9.-]+\\.pooler\\.supabase\\.com:5432/postgres[?]sslmode=require&currentSchema=interior_cms&connectTimeout=10"))
            throw new IllegalStateException("지정한 개발 프로젝트와 .env의 Supabase 세션 연결 설정을 확인하세요.");
        login.setProperty("user",user);
        login.setProperty("password",env.getProperty("DB_PASSWORD"));
        login.setProperty("socketTimeout","45");
        pool.setJdbcUrl(adminUrl.replace("/postgres?", "/"+name+"?"));
        pool.setUsername(user);
        pool.setPassword(login.getProperty("password"));
        pool.addDataSourceProperty("socketTimeout","45");
    }

    static SupabaseSandbox create() throws Exception {
        var qa=new SupabaseSandbox();
        try {
            qa.initialize();
            return qa;
        } catch (Exception failure) {
            try { qa.close(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private void initialize() throws Exception {
        try (var admin=DriverManager.getConnection(adminUrl,login); var s=admin.createStatement()) {
            s.execute("CREATE DATABASE "+name+" TEMPLATE template0");
            created=true;
            try(var row=s.executeQuery("SELECT oid FROM pg_database WHERE datname='"+name+"'")) {
                if (!row.next()) throw new SQLException("새 DB를 확인할 수 없습니다.");
                oid=row.getLong(1);
            }
            s.execute("REVOKE CONNECT ON DATABASE "+name+" FROM PUBLIC");
        }
        try (var c=DriverManager.getConnection(pool.getJdbcUrl(),login); var s=c.createStatement()) {
            verify(s);
            for(String file:SCRIPTS) {
                var root=file.startsWith("2026-") ? "docs/sql" : "src/main/resources/db";
                s.execute(Files.readString(Path.of(root,file+".sql")));
            }
            try(var row=s.executeQuery("""
                    SELECT count(*),count(*) FILTER (WHERE rowsecurity),
                           string_agg('interior_cms.'||quote_ident(tablename),', ' ORDER BY tablename)
                    FROM pg_tables WHERE schemaname='interior_cms'
                    """)) {
                row.next();
                System.out.printf("QA database initialized. PostgreSQL %s, tables=%d, RLS=%d%n",
                        c.getMetaData().getDatabaseProductVersion(),row.getInt(1),row.getInt(2));
                reset="TRUNCATE "+row.getString(3)+" RESTART IDENTITY";
            }
        }
    }

    private void verify(Statement statement) throws SQLException {
        try(var r=statement.executeQuery("SELECT current_database(),oid FROM pg_database WHERE datname=current_database()")) {
            if (!r.next() || !name.equals(r.getString(1)) || oid==0 || oid!=r.getLong(2))
                throw new SQLException("테스트 전용 DB가 아니므로 실행을 중단합니다.");
        }
    }

    void resetFixtures() throws SQLException {
        try (var c=pool.getConnection();var s=c.createStatement()) {
            verify(s);
            s.execute(reset);
        }
    }

    Map<String,String> referenceStructure() throws Exception {
        try (var c=DriverManager.getConnection(adminUrl,login)) {
            c.setReadOnly(true);
            c.setAutoCommit(false);
            var result=structure(c);
            c.rollback();
            return result;
        }
    }

    Map<String,String> testStructure() throws Exception {
        try (var c=pool.getConnection()) { return structure(c); }
    }

    private static Map<String,String> structure(Connection connection) throws Exception {
        var sql=Files.readString(Path.of("src/test/resources/qa-structure.sql"));
        var result=new TreeMap<String,String>();
        try (var statement=connection.createStatement(); var rows=statement.executeQuery(sql)) {
            while (rows.next()) result.put(rows.getString(1),rows.getInt(2)+" "+rows.getString(3));
        }
        return result;
    }

    @Override public synchronized void close() throws SQLException {
        pool.close();
        if (!created || oid==0) return;
        try (var admin=DriverManager.getConnection(adminUrl,login);var s=admin.createStatement()) {
            try(var r=s.executeQuery("SELECT oid FROM pg_database WHERE datname='"+name+"'")) {
                if (!r.next() || oid!=r.getLong(1)) throw new SQLException("테스트 DB 식별자가 다릅니다.");
            }
            // 세션 풀러의 유휴 연결은 이번에 만든 임시 DB 안에서만 정리한다.
            s.execute("DROP DATABASE "+name+" WITH (FORCE)");
            created=false;
            System.out.println("QA database removed.");
        }
    }
}
