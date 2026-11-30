package com.fitmatch.service;

import com.fitmatch.scheduler.GroupClassStartJob;
import com.fitmatch.scheduler.SessionCompletionJob;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GroupClassStartJobTest {

    @Mock private GroupClassService groupClassService;
    @Mock private TicketMaintenanceService maintenanceService;

    @Test
    void evaluateDueClasses_isolatesExceptionPerClass() {
        GroupClassStartJob job = new GroupClassStartJob(groupClassService);
        when(groupClassService.classesDueForStartCheck()).thenReturn(List.of(10L, 20L, 30L));
        doThrow(new RuntimeException("boom on 20")).when(groupClassService).evaluateStart(20L);

        job.evaluateDueClasses();

        verify(groupClassService).evaluateStart(10L);
        verify(groupClassService).evaluateStart(20L);
        verify(groupClassService).evaluateStart(30L);
    }

    @Test
    void evaluateDueClasses_noDueClasses_doesNothing() {
        GroupClassStartJob job = new GroupClassStartJob(groupClassService);
        when(groupClassService.classesDueForStartCheck()).thenReturn(List.of());

        job.evaluateDueClasses();

        verify(groupClassService, never()).evaluateStart(org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void sessionCompletionJob_executesExactStepOrder() {
        GroupClassStartJob startJob = org.mockito.Mockito.mock(GroupClassStartJob.class);
        SessionCompletionJob completionJob = new SessionCompletionJob(maintenanceService, startJob);

        completionJob.completeElapsedSessions();

        InOrder order = inOrder(maintenanceService, startJob);
        order.verify(maintenanceService).autoResolvePtCancellations();
        order.verify(startJob).evaluateDueClasses();
        order.verify(maintenanceService).completeElapsedSessions();
    }

    @Test
    void sessionCompletionJob_step1Throws_stillEvaluatesDueClassesAndCompletesElapsedSessions() {
        GroupClassStartJob startJob = org.mockito.Mockito.mock(GroupClassStartJob.class);
        SessionCompletionJob completionJob = new SessionCompletionJob(maintenanceService, startJob);
        doThrow(new RuntimeException("step 1 failure"))
                .when(maintenanceService).autoResolvePtCancellations();

        completionJob.completeElapsedSessions();

        InOrder order = inOrder(maintenanceService, startJob);
        order.verify(maintenanceService).autoResolvePtCancellations();
        order.verify(startJob).evaluateDueClasses();
        order.verify(maintenanceService).completeElapsedSessions();
    }
}
