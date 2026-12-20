package org.integratedmodelling.klab.services.runtime;

import java.util.Map;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.data.LocalResourceContextualizer;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

public class LocalAdapterExecutor extends AbstractExecutor
    implements CompiledDataflow.ContextualExecutor {

  private final Adapter adapter;
  private final Map<String, String> outputBindings;
  private final Resource resource;
  private final boolean replay;

  public LocalAdapterExecutor(
      CompiledDataflow.CallDescriptors callInfo,
      Observation observation,
      Map<String, Observation> dependencies,
      ContextScope scope,
      ShardExecution shardExecution) {
    this(callInfo, observation, dependencies, scope, shardExecution, Map.of());
  }

  LocalAdapterExecutor(
      CompiledDataflow.CallDescriptors callInfo,
      Observation observation,
      Map<String, Observation> dependencies,
      ContextScope scope,
      ShardExecution shardExecution,
      Map<String, String> outputBindings) {
    super(callInfo, observation, scope, dependencies, shardExecution);
    this.outputBindings = outputBindings;
    this.adapter = callInfo.embeddedAdapter();
    this.resource = callInfo.resource();
    this.replay = DataflowAdapter.NAME.equals(resource.getAdapterType());
  }

  @Override
  public boolean execute(
      Scheduler.Event event, ServiceContextScope context,
      RuntimeService.ContextualizationScope contextualization) {
    if (!replay) return super.execute(event, context, contextualization);
    // The nested plan owns its partitions and writable scanners. Running it once per outer
    // shard would duplicate graph mutations and wait for a permit already held by this thread.
    if (context.isInterrupted() || Thread.currentThread().isInterrupted())
      throw new java.util.concurrent.CancellationException("Dataflow replay cancelled");
    return run(event, Map.of(), context, contextualization);
  }

  @Override
  protected java.util.List<String> temporalOutputPorts() {
    if (resourceExecution != null) return java.util.List.of(Dataflow.SELF_ID);
    return SampledResource.outputPorts(resource, observation);
  }

  @Override
  public boolean validate() {
    return adapter.validate(
        resource, scope, ResourceAdapter.Validator.LifecyclePhase.PreContextualization);
  }

  @Override
  protected boolean run(
      Scheduler.Event event,
      Map<String, Storage.Scanner> scanners,
      ContextScope scope,
      RuntimeService.ContextualizationScope contextualizationScope) {

    var res = resource;
    var scanner = scanners == null ? null : scanners.get(Dataflow.SELF_ID);
    var invocationGeometry = contextualizationScope instanceof ContextualizationScopeImpl local
        ? local.executionGeometry() : null;
    var geometry = TemporalGeometry.localize(scanner == null
        ? invocationGeometry == null ? observation.getGeometry() : invocationGeometry
        : scanner.shard().getGeometry(), event);
    if (resourceExecution != null) {
      geometry = resourceExecution.geometry(geometry, event);
      res = resourceExecution.bind(resource, event);
    }
    if (adapter.hasContextualizer() && (resourceExecution == null || !resourceExecution.contextualized())) {
      try {
        res =
            adapter.contextualize(
                resource,
                geometry,
                scope);
      } catch (Throwable e) {
        observation.getNotifications().add(Notification.error(e));
        return false;
      }
    }

    final var contextualizer =
        new LocalResourceContextualizer(adapter, res, observation, dependencies, outputBindings);

    try {
      // The replay resource is already referenced by URN. Keep the target's own parameters
      // instead of persisting another complete source file in the observation.
      var ok = replay
          ? contextualizer.contextualizeMember(scanner, event, scope, contextualizationScope, geometry)
          : contextualizer.contextualize(scanner, event, scope, contextualizationScope, geometry);
      if (ok && contextualizationScope instanceof ContextualizationScopeImpl local && local.usage != null)
        local.usage.resource(res);
      return ok;
    } catch (Throwable e) {
      observation.getNotifications().add(Notification.error(e));
      return false;
    }
  }
}
