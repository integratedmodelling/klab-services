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

public class LocalAdapterExecutor extends AbstractExecutor
    implements CompiledDataflow.ContextualExecutor {

  private final Adapter adapter;
  private Resource resource;

  public LocalAdapterExecutor(
      CompiledDataflow.CallDescriptors callInfo,
      Observation observation,
      Map<String, Observation> dependencies,
      ContextScope scope,
      ShardExecution shardExecution) {
    super(callInfo, observation, scope, dependencies, shardExecution);
    this.adapter = callInfo.embeddedAdapter();
    this.resource = callInfo.resource();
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

    // TODO do something with the deps

    // enqueue data extraction from adapter method TODO needs the scanner
    final var contextualizer =
        new LocalResourceContextualizer(adapter, res, observation, dependencies);

    try {
      // TODO this cannot be the simple executor, needs the scanner to be passed after
      var ok = contextualizer.contextualize(
          scanner,
          event,
          scope,
          contextualizationScope, geometry);
      if (ok && contextualizationScope instanceof ContextualizationScopeImpl local && local.usage != null)
        local.usage.resource(res);
      return ok;
    } catch (Throwable e) {
      observation.getNotifications().add(Notification.error(e));
      return false;
    }
  }
}
