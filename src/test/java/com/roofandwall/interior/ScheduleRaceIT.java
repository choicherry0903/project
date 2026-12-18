package com.roofandwall.interior;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ScheduleRaceIT extends StaffRaceSupport {
    private static String key() { return UUID.randomUUID().toString(); }

    // 고객 행 잠금이 서로 달라도 작업자가 겹치는 경우를 검증한다.
    private void anotherSite() {
        db.update("""
                INSERT INTO interior_cms.customers(id,company_id,created_at,updated_at,name,phone,request_key,archived)
                VALUES(702,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'테스트 고객','01000000702',?,FALSE)
                """,key());
        db.update("""
                INSERT INTO interior_cms.construction_projects(id,company_id,created_at,updated_at,customer_id,name,
                        address,construction_type,occupied,status,on_hold,request_key)
                VALUES(802,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,702,'두 번째 현장','서울','미정',FALSE,'IN_PROGRESS',FALSE,?)
                """,key());
        db.update("""
                INSERT INTO interior_cms.partner_workers(id,company_id,name,company_name,trade,request_key)
                VALUES(71,1,'협력 팀장','협력 업체','목공',?)
                """,key());
    }

    private MockHttpServletRequestBuilder schedule(MockHttpSession session, long project, String start, String end,
                                                   String... workers) {
        return post("/customers/"+project+"/schedules/new").session(session).with(csrf())
                .param("type","목공").param("status","PLANNED").param("requestKey",key())
                .param("startsAt","2025-02-11T"+start).param("endsAt","2025-02-11T"+end)
                .param("workers",workers);
    }

    private MvcResult rejected(List<MvcResult> responses) {
        assertThat(responses).extracting(r -> r.getResponse().getStatus()).containsExactlyInAnyOrder(302,200);
        return responses.stream().filter(r -> r.getResponse().getStatus()==200).findFirst().orElseThrow();
    }

    private MockHttpServletRequestBuilder worker(MockHttpSession session, String phone, String trade) {
        return post("/workers/new").session(session).with(csrf()).param("requestKey",key())
                .param("companyName","테스트 협력사").param("name","같은 작업자")
                .param("phone",phone).param("trade",trade);
    }

    @Test
    void concurrentRegistrationsCannotDuplicateTheSamePartnerInTheRoster() throws Exception {
        for (String phone : List.of("","010-0000-0701","010-0000-0702")) {
            var responses = race(worker(alice,phone,"목공"),worker(bob,phone,"철거"));
            assertThat(db.queryForObject("""
                    SELECT COUNT(*) FROM interior_cms.partner_workers
                    WHERE company_id=1 AND name='같은 작업자' AND company_name='테스트 협력사'
                      AND COALESCE(phone,'')=?
                    """,Integer.class,phone)).isOne();
            assertThat(rejected(responses).getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .contains("이름·소속·연락처가 같은 작업자");
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"S1","P71"})
    void overlappingAssignmentsAcrossDifferentCustomersCommitOnce(String worker) throws Exception {
        anotherSite();
        var blocked = rejected(race(
                schedule(alice,projectId,"08:00","12:00",worker),
                schedule(bob,802,"11:30","15:00",worker)));
        assertThat(blocked.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("이미 배정");
        assertThat(db.queryForObject("SELECT count(*) FROM interior_cms.work_schedules",Integer.class)).isOne();
        String table = worker.equals("S1") ? "worker_assignments" : "partner_assignments";
        assertThat(db.queryForObject("SELECT count(*) FROM interior_cms."+table,Integer.class)).isOne();
    }

    @Test
    void adjacentShiftsWithTheCrewInReverseOrderCanBothCommit() throws Exception {
        anotherSite();
        var results = race(schedule(alice,projectId,"08:00","12:00","S1","S2","P71"),
                           schedule(bob,802,"12:00","16:00","P71","S2","S1"));
        assertThat(results).extracting(r -> r.getResponse().getStatus()).containsExactly(302,302);
        assertThat(db.queryForObject("SELECT count(*) FROM interior_cms.work_schedules",Integer.class)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM interior_cms.worker_assignments",Integer.class)).isEqualTo(4);
        assertThat(db.queryForObject("SELECT count(*) FROM interior_cms.partner_assignments",Integer.class)).isEqualTo(2);
    }

    @Test
    void cancellationAndFirstWorkLogCannotBothCommit() throws Exception {
        mvc.perform(schedule(alice,projectId,"08:00","12:00","S1")).andExpect(status().is3xxRedirection());
        long id = db.queryForObject("SELECT id FROM interior_cms.work_schedules",Long.class);
        String site = "/customers/"+projectId;
        var results = race(
                post(site+"/schedules/"+id+"/cancel").session(alice).with(csrf()).param("version","0"),
                post(site+"/logs/new").session(bob).with(csrf()).param("scheduleId",Long.toString(id))
                        .param("workDate","2025-02-11").param("headcount","2")
                        .param("content","가구 조립 완료").param("requestKey",key()));
        var cancel = results.stream().filter(r -> r.getRequest().getRequestURI().endsWith("/cancel")).findFirst().orElseThrow();
        var log = results.stream().filter(r -> r!=cancel).findFirst().orElseThrow();
        assertThat(cancel.getResponse().getStatus()).isEqualTo(302);
        String state = db.queryForObject("SELECT status FROM interior_cms.work_schedules WHERE id=?",String.class,id);
        var authors = db.queryForList("SELECT author_id FROM interior_cms.work_logs WHERE schedule_id=?",Long.class,id);
        if ("CANCELLED".equals(state)) {
            assertThat(cancel.getFlashMap().get("message")).isEqualTo("일정이 취소되었습니다.");
            assertThat(log.getResponse().getStatus()).isEqualTo(200);
            assertThat(log.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .contains("취소된 일정","가구 조립 완료");
            assertThat(authors).isEmpty();
        } else {
            assertThat(state).isEqualTo("PLANNED");
            assertThat(cancel.getFlashMap().get("error")).isEqualTo("작업일지가 등록된 일정은 취소할 수 없습니다.");
            assertThat(log.getFlashMap().get("logMessage")).isEqualTo("작업일지를 저장했습니다.");
            assertThat(authors).containsExactly(2L);
        }
    }

    private MockHttpServletRequestBuilder repair(MockHttpSession session, String state, String note) {
        return post("/customers/"+projectId+"/repairs/91/update").session(session).with(csrf())
                .param("version","0").param("status",state).param("assigneeId","2")
                .param("urgency","NORMAL").param("chargeType","FREE").param("dueDate","2025-02-13")
                .param("resolution","도배 보수").param("note",note);
    }

    @Test
    void closingAndReopeningTheSameRepairRecordsOneDecisionAndShowsTheOtherDraft() throws Exception {
        db.update("""
                INSERT INTO interior_cms.after_service_requests(id,company_id,created_at,updated_at,project_id,
                        received_date,symptom,urgency,status,charge_type,assignee_id,due_date,created_by,
                        request_key,resolution,confirmed_at)
                VALUES(91,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,DATE '2025-02-10','들뜸','NORMAL',
                       'CONFIRMED','FREE',2,DATE '2025-02-13',1,?,'도배 보수',CURRENT_TIMESTAMP)
                """,projectId,key());
        var stale = rejected(race(repair(alice,"CLOSED","종결 요청"),repair(bob,"IN_PROGRESS","재작업 요청")));
        var row = db.queryForMap("""
                SELECT r.version,r.status,r.confirmed_at,r.closed_at,e.actor_id,e.status AS event_status,e.note
                FROM interior_cms.after_service_requests r
                JOIN interior_cms.repair_events e ON e.company_id=r.company_id AND e.repair_id=r.id
                WHERE r.id=91
                """);
        assertThat(row.get("status")).isIn("CLOSED","IN_PROGRESS");
        boolean closed = "CLOSED".equals(row.get("status"));
        assertThat(row).containsEntry("version",1L).containsEntry("event_status",row.get("status"))
                .containsEntry("actor_id",closed ? 1L : 2L);
        assertThat(row.get("closed_at")!=null).isEqualTo(closed);
        assertThat(row.get("confirmed_at")!=null).isEqualTo(closed);
        assertThat((String) row.get("note")).contains(closed ? "종결 요청" : "재작업 요청");
        String unsaved = closed ? "IN_PROGRESS" : "CLOSED";
        assertThat(stale.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("최신 기록 확인",closed ? "재작업 요청" : "종결 요청")
                .containsPattern("<option(?=[^>]*value=\""+unsaved+"\")(?=[^>]*selected)[^>]*>");
    }
}
