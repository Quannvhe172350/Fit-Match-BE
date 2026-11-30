package com.fitmatch.scheduler;

import com.fitmatch.service.GroupClassService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class GroupClassStartJob {

    private final GroupClassService classes;

    @Scheduled(fixedDelayString = "${app.group-class.start-check-delay-ms:60000}")
    public void evaluateDueClasses() {
        for (Long id : classes.classesDueForStartCheck()) {
            try {
                classes.evaluateStart(id);
            } catch (RuntimeException e) {
                log.error("Could not evaluate group class {} at start", id, e);
            }
        }
    }
}
