package org.integratedmodelling.resources.server.controllers;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowChanges;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

final class WorkflowEventStream {
  private WorkflowEventStream() {}

  static ResponseEntity<SseEmitter> open(WorkflowChanges.Subscription subscription) {
    // Bound the lifetime of the authorization. Reconnecting checks access again.
    var emitter = new SseEmitter(TimeUnit.MINUTES.toMillis(15));
    var sender = Thread.ofVirtual().name("workflow-events").unstarted(() -> {
      try (subscription) {
        // Subscribe before the first refresh to cover changes during connection or reconnection.
        emitter.send("refresh");
        while (!Thread.currentThread().isInterrupted()) {
          if (subscription.awaitChange(20, TimeUnit.SECONDS)) emitter.send("refresh");
          else emitter.send(SseEmitter.event().comment("keepalive"));
        }
      } catch (InterruptedException stopped) {
        Thread.currentThread().interrupt();
      } catch (IOException | IllegalStateException disconnected) {
        // The servlet container handles a failed write or a completed response.
      }
    });
    emitter.onCompletion(sender::interrupt);
    emitter.onError(error -> sender.interrupt());
    emitter.onTimeout(() -> {
      sender.interrupt();
      emitter.complete();
    });
    sender.start();
    return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
        .header("Cache-Control", "private, no-store").header("X-Accel-Buffering", "no").body(emitter);
  }
}
