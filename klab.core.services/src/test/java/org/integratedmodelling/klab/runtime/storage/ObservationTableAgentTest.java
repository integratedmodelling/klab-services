package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.common.runtime.actors.AgentImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.runtime.extension.Actor;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.kactors.compiler.AgentCompiler;
import org.integratedmodelling.klab.runtime.kactors.compiler.runtime.AgentRegistry;
import org.integratedmodelling.klab.runtime.kactors.view.ApplicationUiRuntimeTest;
import org.integratedmodelling.klab.runtime.libraries.CoreActorLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ObservationTableAgentTest {
  @Test void compiledKactorsCanUseTheHandleReturnedByTheSupplier(@TempDir Path temp) throws Exception {
    ServiceConfiguration.injectInstantiators();
    var registry = mock(ComponentRegistry.class, CALLS_REAL_METHODS);
    var globals = ComponentRegistry.class.getDeclaredField("globalInstances");
    globals.setAccessible(true);
    globals.set(registry, new HashMap<>());
    var discover = ComponentRegistry.class.getDeclaredMethod("createActorDescriptor", Actor.class, String.class, Class.class);
    discover.setAccessible(true);
    doReturn(List.of()).when(registry).getActorDescriptors(anyString(), isNull());
    for (var actor : List.of(CoreActorLibrary.Context.class, CoreActorLibrary.Table.class, CoreActorLibrary.File.class)) {
      var descriptor = (Extensions.ActorDescriptor) discover.invoke(registry, actor.getAnnotation(Actor.class), "core.", actor);
      doReturn(List.of(descriptor)).when(registry).getActorDescriptors(descriptor.urn, null);
    }
    var env = AgentCompiler.runtimeEnvironment(AgentCompiler.componentResolver(registry), null);
    var output = temp.resolve("terrain.csv");
    var markdown = temp.resolve("terrain.md");
    var script = ApplicationUiRuntimeTest.parse("""
        script reports.table_agent_demo
          "Print an observation table and export the same result."
          version 1.0
          using core.context as context, core.file as file

        action main:
          ctx <- context.current()
          terrain <- ctx.table("reports.terrain.elevation_counts" +print)
          contents <- terrain.csv()
          file.write("%s", contents)
          rendered <- terrain.markdown()
          file.write("%s", rendered)
        """.formatted(output.toString().replace('\\', '/'), markdown.toString().replace('\\', '/')));
    var definition = ObservationTableExecutionTest.definition(ObservationTableExecutionTest.example());
    try (var f = new ConformantScanTest.Fixture(1, Storage.Type.DOUBLE, Data.FillCurve.D2_XY,
        ConformantScanTest.grid(2, 2, 0, 2, 0, 2))) {
      ObservationTableExecutionTest.overwrite(f, 400, 500, 1500, Double.NaN);
      var source = ObservationTableExecutionTest.bind(f, definition, f.storage);
      var session = mock(SessionScope.class);
      doReturn(session).when(f.scope).getParentScope(Scope.Type.SESSION, SessionScope.class);
      doReturn(f.scope).when(f.scope).withResolutionConstraints(any(ResolutionConstraint[].class));
      var runtime = f.scope.getService(RuntimeService.class);
      when(runtime.submit(any(), same(f.scope))).thenAnswer(call -> {
        var target = (org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl) call.getArgument(0);
        target.setId(83);
        target.setResolvedCoverage(1);
        return CompletableFuture.completedFuture(target);
      });
      when(runtime.readTable(83, f.scope)).thenAnswer(call -> CompletableFuture.completedFuture(
          org.integratedmodelling.klab.runtime.table.ObservationTableProcessor.prepare(definition.getUrn(), f.scope)
              .compute(source, f.scope, () -> false)));
      var request = new AgentImpl();
      request.setBehaviorUrn(script.getUrn());
      var agent = AgentRegistry.INSTANCE.getOrCreateAgent(request, script, f.scope, env.validator(), env.resolver());
      assertTrue(agent.isViable(), () -> agent.getNotifications().toString());
      try {
        assertTrue(agent.start(), () -> agent.getNotifications().toString());
        assertTrue(Files.readString(output).contains(",/level~1all,/valid,valid,3,1,VALUE,4,3\r\n"));
        assertTrue(Files.readString(markdown).contains("| All | 4 | 3 | Detail 4 |"));
      } finally {
        agent.stop();
      }
    }
  }
}
