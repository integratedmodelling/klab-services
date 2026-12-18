package org.integratedmodelling.klab.services.runtime;

import java.util.Map;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.exceptions.KlabServiceAccessException;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.data.RemoteResourceContextualizer;

public class RemoteAdapterExecutor extends AbstractExecutor
    implements CompiledDataflow.ContextualExecutor {

  private final AdapterDescriptor adapterInfo;
  private Resource resource;
  private ResourcesService service = null;

  public RemoteAdapterExecutor(
      CompiledDataflow.CallDescriptors callInfo,
      Observation observation,
      Map<String, Observation> dependencies,
      ContextScope scope,
      ShardExecution shardExecution) {

    super(callInfo, observation, scope, dependencies, shardExecution);

    this.resource = callInfo.resource();

    /*
     * TODO - this logic implies that the adapter is on the SAME service for every shard. We
     *  can use a more intelligent logic to determine the service to use in each shard when the
     *  resource is mirrored.
     */
    var service =
        scope.getServices(ResourcesService.class).stream()
            .filter(r -> r.serviceId().equals(this.resource.getServiceId()))
            .findFirst();

    this.adapterInfo =
        service
            .filter(resourcesService -> resource != null)
            .map(
                resourcesService -> {
                  this.service = resourcesService;
                  return resourcesService.info(
                      resource.getAdapterType(),
                      KlabAsset.KnowledgeClass.RESOURCE_ADAPTER,
                      AdapterDescriptor.class,
                      scope);
                })
            .orElse(null);
  }

  @Override
  protected boolean run(
      Scheduler.Event event,
      Map<String, Storage.Scanner> scanners,
      ContextScope scope,
      RuntimeService.ContextualizationScope contextualizationScope) {

    var invocationGeometry = contextualizationScope instanceof ContextualizationScopeImpl local
        ? local.executionGeometry() : null;
    var scanner = scanners.get(Dataflow.SELF_ID);
    var geometry = TemporalGeometry.localize(scanner == null
        ? invocationGeometry == null ? observation.getGeometry() : invocationGeometry
        : scanner.shard().getGeometry(), event);

    if (resource == null) {
      cause = new KlabResourceAccessException("Resource not found in remote resource adapter");
      return false;
    }
    if (service == null || adapterInfo == null) {
      cause = new KlabServiceAccessException("No adapter info for resource " + resource.getUrn());
      return false;
    }
    final RemoteResourceContextualizer contextualizer;
    {
      var service =
          scope.getServices(ResourcesService.class).stream()
              .filter(r -> r.serviceId().equals(resource.getServiceId()))
              .findFirst();

      if (service.isEmpty()) {
        cause =
            new KlabIllegalStateException("Illegal service ID in resource " + resource.getUrn());
        return false;
      }

      var res = this.resource;
      // TODO validate type chain
      // TODO DEPS!
      if (resourceExecution != null) {
        geometry = resourceExecution.geometry(geometry, event);
        res = resourceExecution.bind(resource, event);
      }
      if (adapterInfo.isContextualizing() && (resourceExecution == null || !resourceExecution.contextualized())) {
        res =
            service
                .get()
                .contextualizeResource(
                    resource,
                    geometry,
                    scope);
      }

      // enqueue data extraction from service method TODO pass the scanner and use its geometry
      if (res != null && contextualizationScope instanceof ContextualizationScopeImpl local && local.usage != null)
        local.usage.resource(res);
      contextualizer =
          new RemoteResourceContextualizer(service.get(), res, observation, dependencies);
    }
    return contextualizer.contextualize(
        scanner, event, scope, contextualizationScope, geometry);
  }

  @Override
  protected java.util.List<String> temporalOutputPorts() {
    if (resourceExecution != null) return java.util.List.of(Dataflow.SELF_ID);
    return SampledResource.outputPorts(resource, observation);
  }

  @Override
  public boolean validate() {
    // TODO send the validation request to the service
    return true;
  }
}
