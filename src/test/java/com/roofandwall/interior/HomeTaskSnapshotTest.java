package com.roofandwall.interior;

import com.roofandwall.interior.tasks.TaskItem;
import com.roofandwall.interior.work.HomeTaskSnapshot;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HomeTaskSnapshotTest {
    private Instant time = Instant.parse("2026-12-01T03:00:00Z");
    private final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneId.of("Asia/Seoul"); }
        public Clock withZone(ZoneId zone) { return Clock.fixed(time, zone); }
        public Instant instant() { return time; }
    };
    private final HomeTaskSnapshot snapshot = new HomeTaskSnapshot(clock);

    private String remember() {
        var due = LocalDateTime.now(clock).minusMinutes(5);
        return snapshot.remember(1, 10, List.of(
                new TaskItem(1, 1L, null, "고객", "현장", "실측", 10, "담당", due, "메모", null, 1),
                new TaskItem(2, 1L, null, "고객", "현장", "실측", 11, "동료", due, "메모", null, 1)));
    }

    @Test
    void onlyTheCurrentDocumentCanConsumeItsOwnRemindersOnce() {
        String older = remember();
        String current = remember();
        assertThat(snapshot.take(older, 1, 10)).isEmpty();
        assertThat(snapshot.take(current, 1, 10).orElseThrow()).singleElement()
                .satisfies(alert -> assertThat(alert.path()).isEqualTo("/tasks/1/edit"));
        assertThat(snapshot.take(current, 1, 10)).isEmpty();
    }

    @Test
    void otherCompanyStaffSessionAndExpiredEntriesMiss() {
        assertThat(snapshot.take(remember(), 2, 10)).isEmpty();
        assertThat(snapshot.take(remember(), 1, 11)).isEmpty();
        String id = remember();
        assertThat(new HomeTaskSnapshot(clock).take(id, 1, 10)).isEmpty();
        time = time.plusSeconds(5);
        assertThat(snapshot.take(id, 1, 10)).isEmpty();
    }
}
