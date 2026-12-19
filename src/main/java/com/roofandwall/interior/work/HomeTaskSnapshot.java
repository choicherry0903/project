package com.roofandwall.interior.work;

import com.roofandwall.interior.tasks.TaskItem;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** 같은 홈을 구성하는 두 GET 사이에서만 본인의 업무 알림을 재사용한다. */
@Component
@SessionScope
public class HomeTaskSnapshot {
    private static final int SECONDS = 5;
    private final Clock clock;
    private record Entry(String id, long company, long staff, Instant expires, List<WorkBoardService.Alert> alerts) {}
    private Entry entry;

    public HomeTaskSnapshot(Clock clock) {
        this.clock = clock;
    }

    public synchronized String remember(long company, long staff, List<TaskItem> open) {
        entry = null;
        if (open.size() > 500) return null;
        var alerts = WorkBoardService.taskAlerts(company, staff, java.time.LocalDateTime.now(clock), open);
        if (alerts.size() > 100) return null;
        String id = UUID.randomUUID().toString();
        entry = new Entry(id, company, staff, clock.instant().plusSeconds(SECONDS), List.copyOf(alerts));
        // 스크립트가 실행되지 않거나 탭을 닫아도 세션에 알림 내용을 남겨 두지 않는다.
        CompletableFuture.delayedExecutor(SECONDS, TimeUnit.SECONDS).execute(() -> discard(id));
        return id;
    }

    private synchronized void discard(String id) {
        if (entry != null && entry.id.equals(id)) entry = null;
    }

    public synchronized Optional<List<WorkBoardService.Alert>> take(String id, long company, long staff) {
        if (entry == null || !entry.id.equals(id)) return Optional.empty();
        Entry current = entry;
        entry = null;
        if (current.company != company || current.staff != staff || !clock.instant().isBefore(current.expires)) {
            return Optional.empty();
        }
        return Optional.of(current.alerts);
    }
}
