package org.integratedmodelling.common.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.runtime.objects.JobStatus;
import org.junit.jupiter.api.Test;

class PollingFutureTest {

  @Test
  void cancellingDuringTheFirstWaitDoesNotInterruptTheStatusConnection() throws Exception {
    var client = mock(Utils.Http.Client.class);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var returned = new CountDownLatch(1);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "await", true))
        .thenAnswer(ignored -> {
          entered.countDown();
          release.await(5, TimeUnit.SECONDS);
          returned.countDown();
          return status(Scope.Status.INTERRUPTED);
        });
    when(client.get(ServicesAPI.JOBS.CANCEL, Boolean.class, "id", 42L)).thenReturn(true);
    var future = new Utils.Http.PollingFuture<>(client, String.class, 42, true, -1, 10);
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertTrue(future.cancel(true));
    } finally {
      release.countDown();
    }
    assertTrue(returned.await(5, TimeUnit.SECONDS));
    assertTrue(future.isCancelled());
  }

  @Test
  void firstWaitCanRetrieveAReadyJobWithOneStatusRequest() throws Exception {
    var client = mock(Utils.Http.Client.class);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "await", true))
        .thenReturn(status(Scope.Status.FINISHED));
    when(client.get(ServicesAPI.JOBS.RETRIEVE, String.class, "id", 42L)).thenReturn("ready");
    var future = new Utils.Http.PollingFuture<>(client, String.class, 42, true, -1, 10);
    assertEquals("ready", future.get(2, TimeUnit.SECONDS));
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "await", true);
    verify(client).get(ServicesAPI.JOBS.RETRIEVE, String.class, "id", 42L);
    org.mockito.Mockito.verifyNoMoreInteractions(client);
  }

  @Test
  void timedOutFirstWaitResumesOrdinaryPolling() throws Exception {
    var client = mock(Utils.Http.Client.class);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "await", true))
        .thenReturn(status(Scope.Status.WAITING));
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L))
        .thenReturn(status(Scope.Status.INTERRUPTED));
    var future = new Utils.Http.PollingFuture<>(client, String.class, 42, true, -1, 10);
    assertThrows(CancellationException.class, () -> future.get(2, TimeUnit.SECONDS));
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "await", true);
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L);
    org.mockito.Mockito.verifyNoMoreInteractions(client);
  }

  @Test
  void cancelInvokesJobApiAndCompletesFutureAsCancelled() {
    var client = mock(Utils.Http.Client.class);
    when(client.get(ServicesAPI.JOBS.CANCEL, Boolean.class, "id", 42L)).thenReturn(true);
    var future = new Utils.Http.PollingFuture<>(client, String.class, 42, -1, 10);

    assertEquals(42, future.getJobId());
    assertTrue(future.cancel(true));
    verify(client).get(ServicesAPI.JOBS.CANCEL, Boolean.class, "id", 42L);
    assertTrue(future.isCancelled());
  }

  @Test
  void remotelyInterruptedJobCancelsLocallyWithoutCallingCancelAgain() throws Exception {
    var client = mock(Utils.Http.Client.class);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L))
        .thenReturn(status(Scope.Status.INTERRUPTED));
    var future = new Utils.Http.PollingFuture<>(client, String.class, 42, -1, 10);

    assertThrows(CancellationException.class, () -> future.get(2, TimeUnit.SECONDS));
    assertTrue(future.isCancelled());
    verify(client, never()).get(ServicesAPI.JOBS.CANCEL, Boolean.class, "id", 42L);
  }

  @Test
  void transformsResultBeforeExposingCompletionAndKeepsPollingFuture() throws Exception {
    var client = mock(Utils.Http.Client.class);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L))
        .thenReturn(status(Scope.Status.FINISHED));
    when(client.get(ServicesAPI.JOBS.RETRIEVE, String.class, "id", 42L))
        .thenReturn("resolved");
    var future = new Utils.Http.PollingFuture<>(client, String.class, 42, -1, 10);

    var returned = future.transformResult(String::toUpperCase);

    assertTrue(returned instanceof Utils.Http.PollingFuture<?>);
    assertEquals("RESOLVED", returned.get(2, TimeUnit.SECONDS));
  }

  @Test
  void completionDoesNotInterruptDependentStages() throws Exception {
    var client = mock(Utils.Http.Client.class);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L))
        .thenReturn(status(Scope.Status.FINISHED));
    when(client.get(ServicesAPI.JOBS.RETRIEVE, String.class, "id", 42L))
        .thenReturn("resolved");
    var future = new Utils.Http.PollingFuture<>(client, String.class, 42, -1, 10);

    var dependentStage =
        future.thenApply(
            result -> {
              assertFalse(Thread.currentThread().isInterrupted());
              return result;
            });

    assertEquals("resolved", dependentStage.get(2, TimeUnit.SECONDS));
  }

  private static JobStatus status(Scope.Status status) {
    var ret = new JobStatus();
    ret.setStatus(status);
    return ret;
  }
}
