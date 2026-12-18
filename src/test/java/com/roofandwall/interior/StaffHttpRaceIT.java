package com.roofandwall.interior;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/** 실제 내장 웹 서버, 직원별 독립된 쿠키 저장소와 로그인 화면의 CSRF 토큰을 사용한다. */
class StaffHttpRaceIT extends StaffRaceSupport {
    @Value("${local.server.port}") int port;
    private static final Pattern TOKEN=Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"");

    private class Session implements AutoCloseable {
        final HttpClient client=HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ORIGINAL_SERVER))
                .connectTimeout(Duration.ofSeconds(5)).build();

        HttpRequest.Builder request(String path) {
            return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(35));
        }

        CompletableFuture<HttpResponse<String>> get(String path) {
            return client.sendAsync(request(path).GET().build(),HttpResponse.BodyHandlers.ofString(UTF_8));
        }

        CompletableFuture<HttpResponse<String>> post(String path,String page,Map<String,String> form) {
            var token=TOKEN.matcher(page);
            assertThat(token.find()).as("CSRF token for %s",path).isTrue();
            var body=form.entrySet().stream().map(e->e.getKey()+"="+URLEncoder.encode(e.getValue(),UTF_8))
                    .collect(Collectors.joining("&"))+"&_csrf="+URLEncoder.encode(token.group(1),UTF_8);
            var post=request(path).header("Content-Type","application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            return client.sendAsync(post,HttpResponse.BodyHandlers.ofString(UTF_8));
        }

        Session signIn(String user) throws Exception {
            var login=post("/login",get("/login").get().body(),Map.of("username",user,"password",PASSWORD)).get();
            assertThat(login.statusCode()).isEqualTo(302);
            assertThat(login.headers().firstValue("location").orElseThrow()).endsWith("/home");
            return this;
        }

        @Override public void close() { client.close(); }
    }

    @Test
    void jdbcPoolUsesTheReferenceSchemaAndBlocksAnonymousApiAccess() throws Exception {
        assertThat(sandbox.testStructure()).isEqualTo(sandbox.referenceStructure());
        assertThat(sandbox.pool.getMaximumPoolSize()).isEqualTo(3);
        assertThat(db.queryForObject("""
                SELECT has_schema_privilege('anon','interior_cms','USAGE')
                    OR has_schema_privilege('authenticated','interior_cms','USAGE')
                """,Boolean.class)).isFalse();
    }

    @Test
    void simultaneousHttpSavesKeepOneVersionAndShowUnsavedChanges() throws Exception {
        try (var first=new Session();var second=new Session()) {
            first.signIn("alice");
            second.signIn("bob");
            String path="/customers/"+projectId+"/edit";
            var a=first.get(path);
            var b=second.get(path);
            String formA=a.get().body(),formB=b.get().body();
            var left=first.post(path,formA,edit("하나"));
            var right=second.post(path,formB,edit("둘"));
            var replies=List.of(left.get(),right.get());
            assertThat(replies).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(302,200);
            String winner=left.get().statusCode()==302?"하나":"둘";
            String other=winner.equals("하나")?"둘":"하나";
            assertThat(replies.stream().filter(r->r.statusCode()==200).findFirst().orElseThrow().body())
                    .contains("최신 정보를 다시","주소 "+other);
            assertThat(first.get("/customers/detail?projectId="+projectId).get().body())
                    .contains("고객 "+winner,"현장 "+winner,"주소 "+winner).doesNotContain("주소 "+other);
        }
    }

    private Map<String,String> edit(String label) {
        return Map.of("customerVersion","0","projectVersion","0","customerName","고객 "+label,
                "customerPhone","010-0000-0101","projectName","현장 "+label,"siteAddress","주소 "+label);
    }

    @Test
    void sixStaffSubmittingTheSamePhoneExceedThePoolButCreateOneCustomer() throws Exception {
        db.update("""
                INSERT INTO interior_cms.staff_accounts
                    (id,company_id,created_at,updated_at,username,password_hash,display_name,role,active)
                SELECT n,1,now(),now(),'extra'||n,password_hash,'접수 직원 '||n,'OFFICE',true
                FROM interior_cms.staff_accounts CROSS JOIN generate_series(5,7) n WHERE id=3
                """);
        var sessions=new ArrayList<Session>();
        try {
            for (String name:List.of("alice","bob","clerk","extra5","extra6","extra7")) {
                var session=new Session();
                sessions.add(session);
                session.signIn(name);
            }
            var pages=sessions.stream().map(s -> s.get("/customers/regform")).toList();
            CompletableFuture.allOf(pages.toArray(CompletableFuture[]::new)).get(40,TimeUnit.SECONDS);
            var pending=new ArrayList<CompletableFuture<HttpResponse<String>>>();
            var keys=Pattern.compile("name=\"requestKey\"[^>]*value=\"([^\"]+)\"");
            for (int i=0;i<sessions.size();i++) {
                var form=pages.get(i).get().body();
                var key=keys.matcher(form);
                assertThat(key.find()).isTrue();
                pending.add(sessions.get(i).post("/customers/insertCustomer",form,Map.of(
                        "requestKey",key.group(1),"customerPhone",i%2==0 ? "01000000777":"010-0000-0777",
                        "customerName","신규 고객 "+i,"projectName","현장 "+i,"siteAddress","주소 "+i)));
            }
            int saved=0;
            for (int i=0;i<pending.size();i++) {
                var response=pending.get(i).get();
                if (response.statusCode()==302) {
                    assertThat(response.headers().firstValue("location").orElseThrow()).endsWith("/customers");
                    saved++;
                } else {
                    assertThat(response.statusCode()).isEqualTo(200);
                    assertThat(response.body()).contains("별도","신규 고객 "+i,"주소 "+i);
                }
            }
            assertThat(saved).isEqualTo(1);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.customers",Integer.class)).isEqualTo(2);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM interior_cms.construction_projects",Integer.class)).isEqualTo(2);
        } finally {
            sessions.forEach(Session::close);
        }
    }

    @Test
    void concurrentReadsRespectCompanyAndFinancialPermissionsAndInvalidatedSessions() throws Exception {
        try (var owner=new Session();var admin=new Session();var office=new Session();var outside=new Session()) {
            owner.signIn("alice");
            admin.signIn("bob");
            office.signIn("clerk");
            outside.signIn("outside");
            var pages=new ArrayList<CompletableFuture<HttpResponse<String>>>();
            for (String path:List.of("/home","/briefing","/finance","/finance/analytics","/alerts","/schedule"))
                pages.add(owner.get(path));
            for (String path:List.of("/customers","/customers/"+projectId+"/profit",
                    "/customers/"+projectId+"/estimates","/customers/"+projectId+"/repairs",
                    "/customers/"+projectId+"/completion","/drafts?projectId="+projectId+"&kind=CONSULTATION"))
                pages.add(admin.get(path));
            var forbidden=office.get("/finance");
            var otherCompany=outside.get("/customers/detail?projectId="+projectId);
            var list=outside.get("/customers");
            var allowed=office.get("/customers/detail?projectId="+projectId);
            for (var pending:pages) {
                var response=pending.get(40,TimeUnit.SECONDS);
                assertThat(response.statusCode()).as("%s",response.uri().getPath()).isEqualTo(200);
            }
            assertThat(forbidden.get().statusCode()).isEqualTo(403);
            assertThat(otherCompany.get().statusCode()).isEqualTo(404);
            assertThat(list.get().statusCode()).isEqualTo(200);
            assertThat(list.get().body()).doesNotContain("검증 고객","검증 현장");
            assertThat(allowed.get().body()).contains("검증 고객","검증 현장");
            db.update("UPDATE interior_cms.staff_accounts SET active=false WHERE id=3 AND company_id=1");
            assertThat(office.get("/customers").get().statusCode()).isEqualTo(403);
            assertThat(office.get("/customers").get().statusCode()).isEqualTo(302);
            assertThat(admin.get("/customers").get().statusCode()).isEqualTo(200);
        }
    }
}
