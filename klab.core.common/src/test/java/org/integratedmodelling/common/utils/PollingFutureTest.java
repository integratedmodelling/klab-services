package org.integratedmodelling.common.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.klab.api.exceptions.KlabServiceAccessException;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.runtime.objects.JobStatus;
import org.junit.jupiter.api.Test;

class PollingFutureTest {

  private static Utils.Http.PollingFuture<String> publication(Utils.Http.Client client, int delay) {
    return new Utils.Http.PollingFuture<>(client, String.class, 42,
        Utils.Http.PollingFuture.StatusMode.PUBLICATION, -1, delay);
  }

  @Test
  void publishedResultIsRetrievedSeparatelyWithTheSameJobId() throws Exception {
    var client = mock(Utils.Http.Client.class);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication"))
        .thenReturn(status(Scope.Status.FINISHED));
    when(client.get(ServicesAPI.JOBS.RETRIEVE, String.class, "id", 42L)).thenReturn("ready");
    var future = publication(client, 10);
    assertEquals(42L, future.getJobId());
    assertEquals("ready", future.get(5, TimeUnit.SECONDS));
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication");
    verify(client).get(ServicesAPI.JOBS.RETRIEVE, String.class, "id", 42L);
    verifyNoMoreInteractions(client);
  }

  @Test
  void earlyWaitingResponsesKeepThePollingCadenceAndRepeatTheWait() throws Exception {
    var client = mock(Utils.Http.Client.class);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication"))
        .thenReturn(status(Scope.Status.WAITING), status(Scope.Status.WAITING),
            status(Scope.Status.INTERRUPTED));
    // A server can ignore an unfamiliar parameter and return WAITING immediately.
    long started = System.nanoTime();
    var future = publication(client, 100);
    assertThrows(CancellationException.class, () -> future.get(5, TimeUnit.SECONDS));
    assertTrue(System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(180));
    verify(client, times(3)).get(
        ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication");
    verifyNoMoreInteractions(client);
  }

  @Test
  void cancellingDuringTheSecondWaitLeavesTheConnectionAloneAndDiscardsLateCompletion()
      throws Exception {
    var client = mock(Utils.Http.Client.class);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var returned = new CountDownLatch(1);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication"))
        .thenReturn(status(Scope.Status.WAITING))
        .thenAnswer(ignored -> {
          entered.countDown();
          release.await(5, TimeUnit.SECONDS);
          returned.countDown();
          return status(Scope.Status.FINISHED);
        });
    when(client.get(ServicesAPI.JOBS.CANCEL, Boolean.class, "id", 42L)).thenReturn(true);
    var future = publication(client, 10);
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertTrue(future.cancel(true));
    } finally {
      release.countDown();
    }
    assertTrue(returned.await(5, TimeUnit.SECONDS));
    assertTrue(future.isCancelled());
    verify(client, times(2)).get(
        ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication");
    verify(client).get(ServicesAPI.JOBS.CANCEL, Boolean.class, "id", 42L);
    verifyNoMoreInteractions(client);
  }

  @Test
  void abortedPublicationRequiresFreshAuthorizationForFailureDetails() {
    var client = mock(Utils.Http.Client.class);
    var details = status(Scope.Status.ABORTED);
    details.setStackTrace("authorized diagnostic");
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication"))
        .thenReturn(status(Scope.Status.ABORTED));
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L)).thenReturn(details);
    var future = publication(client, 10);
    var failure = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
    assertInstanceOf(KlabServiceAccessException.class, failure.getCause());
    assertEquals("authorized diagnostic", failure.getCause().getMessage());
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication");
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L);
    verifyNoMoreInteractions(client);
  }

  @Test
  void missingOrConflictingDetailRefreshCannotDiscloseData() {
    var changed = status(Scope.Status.FINISHED);
    changed.setStackTrace("private diagnostic");
    checkFailedRefresh(null);
    checkFailedRefresh(changed);
  }

  private static void checkFailedRefresh(JobStatus refresh) {
    var client = mock(Utils.Http.Client.class);
    var untrusted = status(Scope.Status.ABORTED);
    untrusted.setStackTrace("private diagnostic");
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication"))
        .thenReturn(untrusted);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L)).thenReturn(refresh);
    var future = publication(client, 10);
    var failure = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
    assertFalse(failure.getCause().toString().contains("private diagnostic"));
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication");
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L);
    verifyNoMoreInteractions(client);
  }

  @Test
  void unknownJobStopsPublicationPollingWithoutRetrievingAnotherResult() {
    var client = mock(Utils.Http.Client.class);
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication"))
        .thenReturn(status(Scope.Status.EMPTY), status(Scope.Status.FINISHED));
    var future = publication(client, 10);
    var failure = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
    assertInstanceOf(KlabServiceAccessException.class, failure.getCause());
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication");
    verifyNoMoreInteractions(client);
  }

  @Test
  void missingResponsesStillExhaustTheOrdinaryRetryBudget() {
    var client = mock(Utils.Http.Client.class);
    var future = publication(client, 10);
    var failure = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
    assertInstanceOf(KlabServiceAccessException.class, failure.getCause());
    verify(client, times(4)).get(
        ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication");
    verifyNoMoreInteractions(client);
  }

  @Test
  void failedPublicationRequestDoesNotStrandThePollingFuture() {
    var client = mock(Utils.Http.Client.class);
    var denied = new SecurityException("lease expired");
    when(client.get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication"))
        .thenThrow(denied);
    var future = publication(client, 10);
    try {
      var failure = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
      assertSame(denied, failure.getCause());
    } finally {
      if (!future.isDone()) future.completeExceptionally(denied);
    }
    verify(client).get(ServicesAPI.JOBS.STATUS, JobStatus.class, "id", 42L, "waitFor", "publication");
    verifyNoMoreInteractions(client);
  }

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
