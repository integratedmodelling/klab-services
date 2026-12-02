package org.integratedmodelling.klab.services.runtime.bindingfixture;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.extension.Actor;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;
import org.integratedmodelling.klab.api.services.runtime.extension.Verb;

@Library(name = "binding", description = "Observation lifecycle probes")
public class BindingLibrary {
  /** A test component with a visible effect, including during generated constructor init. */
  @Actor(name = "probe", description = "Record observation lifecycle calls")
  public static class Probe {
    public static Path file;
    public static Runnable interruptStartup;

    @Verb(name = "mark", description = "Record the observation ID and action")
    public static synchronized void mark(RuntimeAgent.Scope scope,
        @Verb.Argument(name = "action", description = "Lifecycle action name") String action)
        throws IOException {
      var target = scope.getAgent().getObservation();
      long id = target.getId();
      assertTrue(id > 0);
      if (target.getObservable().is(SemanticType.QUALITY)) {
        var context = (ContextScope) scope.getScope();
        var reading = context.getContextObservation();
        assertEquals(id, reading.getId());
        assertEquals(42.5, reading.getHistograms().get(0L).getMax());
        var graph = context.getDigitalTwin().getKnowledgeGraph();
        assertThrows(SecurityException.class, () -> graph.createTransaction(context));
      }
      Files.writeString(file, id + " " + action + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
      if ("interrupt".equals(action) && interruptStartup != null) interruptStartup.run();
    }
  }
}
