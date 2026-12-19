package com.roofandwall.interior.config;

import com.roofandwall.interior.care.CareSchema;
import com.roofandwall.interior.work.WorkDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Component
@Profile("render")
public class RenderDatabaseWarmup {
    private static final Logger log = LoggerFactory.getLogger(RenderDatabaseWarmup.class);
    private final TaskExecutor executor;
    private final WorkDirectory directory;
    private final CareSchema care;

    public RenderDatabaseWarmup(@Qualifier("applicationTaskExecutor") TaskExecutor executor,
                                WorkDirectory directory, CareSchema care) {
        this.executor = executor;
        this.directory = directory;
        this.care = care;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        executor.execute(this::prepare);
    }

    private void prepare() {
        long start = System.nanoTime();
        try {
            // These two independent chains only cache successful schema checks.
            boolean workReady = directory.ready();
            boolean careReady = care.ready();
            log.info("Database warm-up finished in {} ms (work={}, care={})",
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), workReady, careReady);
        } catch (RuntimeException failure) {
            // The next request retries the normal checks. JDBC messages may contain credentials.
            log.warn("Database warm-up deferred to the next request ({})", failure.getClass().getSimpleName());
        }
    }
}
