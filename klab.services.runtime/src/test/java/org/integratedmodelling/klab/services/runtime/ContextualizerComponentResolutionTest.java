package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.Test;

class ContextualizerComponentResolutionTest {

  @Test
  void synchronizedComponentIsReturnedAsAResolvedServiceImplementation() throws Exception {
    var runtime = mock(RuntimeService.class, CALLS_REAL_METHODS);
    var registry = mock(ComponentRegistry.class);
    var settings = mock(Settings.class);
    var scope = mock(ContextScope.class);
    var resources = mock(ResourcesService.class);
    var contextualizable = mock(Contextualizable.class);
    var call = mock(ServiceCall.class);
    var implementation = mock(Extensions.FunctionDescriptor.class);
    var componentResolution = new ResourceSet();
    componentResolution
        .getResults()
        .add(
            new ResourceSet.Resource(
                "remote-resources",
                "klab.component.generators",
                null,
                Version.create("1.0.0"),
                KlabAsset.KnowledgeClass.COMPONENT,
                42L,
                false));

    when(contextualizable.getServiceCall()).thenReturn(call);
    when(contextualizable.getResourceUrns()).thenReturn(List.of());
    when(call.getUrn()).thenReturn("klab.generators.geospatial.terrain");
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(resources.resolve(
            "klab.generators.geospatial.terrain",
            KlabAsset.KnowledgeClass.SERVICE_IMPLEMENTATION,
            scope))
        .thenReturn(componentResolution);
    when(registry.getFunctionDescriptor(call, scope)).thenReturn(null);
    when(registry.getFunctionDescriptor(call)).thenReturn(List.of(implementation));
    when(registry.loadComponents(any(ResourceSet.class), eq(scope))).thenReturn(true);
    when(settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class)).thenReturn(true);
    doReturn(registry).when(runtime).getComponentRegistry();
    doReturn("runtime").when(runtime).serviceId();
    var settingsField = BaseService.class.getDeclaredField("settings");
    settingsField.setAccessible(true);
    settingsField.set(runtime, settings);
    var resolved = runtime.resolveContextualizables(List.of(contextualizable), scope);

    assertTrue(
        resolved.getResults().stream()
            .anyMatch(
                resource ->
                    resource.getKnowledgeClass()
                            == KlabAsset.KnowledgeClass.SERVICE_IMPLEMENTATION
                        && "klab.generators.geospatial.terrain"
                            .equals(resource.getResourceUrn())));
  }

  @Test
  void universalResourceDiscoversAndInstallsItsAdapterComponent() throws Exception {
    var runtime = mock(RuntimeService.class, CALLS_REAL_METHODS);
    var registry = mock(ComponentRegistry.class);
    var settings = mock(Settings.class);
    var scope = mock(ContextScope.class);
    var resources = mock(ResourcesService.class);
    var contextualizable = mock(Contextualizable.class);
    var adapter = mock(Adapter.class);
    var urn = Urn.of("klab:random:test:value");

    var resourceResolution =
        ResourceSet.of(
            new ResourceSet.Resource(
                "remote-resources",
                urn.getUrn(),
                null,
                Version.ANY_VERSION,
                KlabAsset.KnowledgeClass.RESOURCE,
                42L,
                false));
    var componentResolution =
        ResourceSet.of(
            new ResourceSet.Resource(
                "remote-resources",
                "klab.component.generators",
                null,
                Version.create("1.0.0"),
                KlabAsset.KnowledgeClass.COMPONENT,
                43L,
                false));

    when(contextualizable.getServiceCall()).thenReturn(null);
    when(contextualizable.getResourceUrns()).thenReturn(List.of(urn));
    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(resources.resolve(urn.getUrn(), KlabAsset.KnowledgeClass.RESOURCE, scope))
        .thenReturn(resourceResolution);
    when(resources.resolve("random", KlabAsset.KnowledgeClass.RESOURCE_ADAPTER, scope))
        .thenReturn(componentResolution);
    when(registry.getAdapter("random", Version.ANY_VERSION, scope))
        .thenReturn(null, adapter);
    when(adapter.isEmbeddable()).thenReturn(true);
    when(registry.loadComponents(any(ResourceSet.class), eq(scope))).thenReturn(true);
    when(settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class)).thenReturn(true);
    doReturn(registry).when(runtime).getComponentRegistry();
    var settingsField = BaseService.class.getDeclaredField("settings");
    settingsField.setAccessible(true);
    settingsField.set(runtime, settings);

    var resolved = runtime.resolveContextualizables(List.of(contextualizable), scope);

    assertTrue(
        resolved.getResults().stream()
            .anyMatch(
                resource ->
                    resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.COMPONENT
                        && "klab.component.generators".equals(resource.getResourceUrn())));
    assertTrue(
        resolved.getResults().stream()
            .anyMatch(
                resource ->
                    resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.RESOURCE
                        && urn.getUrn().equals(resource.getResourceUrn())));
    verify(resources).resolve("random", KlabAsset.KnowledgeClass.RESOURCE_ADAPTER, scope);
    verify(registry).loadComponents(componentResolution, scope);
  }

  @Test
  void universalResourceFallsBackToAdapterDiscoveryWhenProvidersDoNotSynthesizeIt()
      throws Exception {
    var runtime = mock(RuntimeService.class, CALLS_REAL_METHODS);
    var registry = mock(ComponentRegistry.class);
    var settings = mock(Settings.class);
    var scope = mock(ContextScope.class);
    var resources = mock(ResourcesService.class);
    var contextualizable = mock(Contextualizable.class);
    var adapter = mock(Adapter.class);
    var descriptor = new AdapterDescriptor();
    descriptor.setName("random");
    descriptor.setEmbeddable(true);
    descriptor.setTimestamp(44L);
    var urn = Urn.of("klab:random:objects:polygons");
    var unavailableResource =
        ResourceSet.empty(Notification.error("Universal resource synthesis is not supported"));
    var componentResolution =
        ResourceSet.of(
            new ResourceSet.Resource(
                "remote-resources",
                "klab.component.generators",
                null,
                Version.create("1.0.0"),
                KlabAsset.KnowledgeClass.COMPONENT,
                43L,
                false));

    when(contextualizable.getServiceCall()).thenReturn(null);
    when(contextualizable.getResourceUrns()).thenReturn(List.of(urn));
    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(resources.resolve(urn.getUrn(), KlabAsset.KnowledgeClass.RESOURCE, scope))
        .thenReturn(unavailableResource);
    when(resources.resolve("random", KlabAsset.KnowledgeClass.RESOURCE_ADAPTER, scope))
        .thenReturn(componentResolution);
    when(registry.getAdapter("random", Version.ANY_VERSION, scope))
        .thenReturn(null, adapter);
    when(adapter.isEmbeddable()).thenReturn(true);
    when(adapter.getVersion()).thenReturn(Version.create("1.0.0"));
    when(adapter.getAdapterInfo()).thenReturn(descriptor);
    when(registry.loadComponents(any(ResourceSet.class), eq(scope))).thenReturn(true);
    when(settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class)).thenReturn(true);
    doReturn(registry).when(runtime).getComponentRegistry();
    doReturn("runtime").when(runtime).serviceId();
    var settingsField = BaseService.class.getDeclaredField("settings");
    settingsField.setAccessible(true);
    settingsField.set(runtime, settings);

    var resolved = runtime.resolveContextualizables(List.of(contextualizable), scope);

    assertTrue(
        resolved.getResults().stream()
            .anyMatch(
                resource ->
                    resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.COMPONENT
                        && "klab.component.generators".equals(resource.getResourceUrn())));
    assertTrue(
        resolved.getResults().stream()
            .anyMatch(
                resource ->
                    resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.RESOURCE
                        && urn.getUrn().equals(resource.getResourceUrn())
                        && "runtime".equals(resource.getServiceId())));
    verify(resources).resolve("random", KlabAsset.KnowledgeClass.RESOURCE_ADAPTER, scope);
    verify(registry).loadComponents(componentResolution, scope);
    var notifications = org.mockito.ArgumentCaptor.forClass(Notification.class);
    verify(scope, org.mockito.Mockito.times(2)).send(notifications.capture());
    assertEquals(
        List.of(
            "Discovering component for universal resource adapter 'random'",
            "Installed component for universal resource adapter 'random'"),
        notifications.getAllValues().stream().map(Notification::getMessage).toList());
  }

  @Test
  void admissionRequestsTheInvocationEvenWhenDiscoveryReturnsOnlyTheCatalogKey() throws Exception {
    var runtime = mock(RuntimeService.class, CALLS_REAL_METHODS);
    var settings = mock(Settings.class);
    var field = BaseService.class.getDeclaredField("settings");
    field.setAccessible(true);
    field.set(runtime, settings);
    when(settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class)).thenReturn(false);
    var scope = mock(ContextScope.class);
    var resources = mock(ResourcesService.class);
    var action = mock(Contextualizable.class);
    var urn = Urn.of("local:test:demo:network#profile=stations");
    when(action.getResourceUrns()).thenReturn(List.of(urn));
    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(scope.findService(eq(ResourcesService.class), any())).thenReturn(Optional.of(resources));
    when(resources.resolve(urn.toInvocationString(), KlabAsset.KnowledgeClass.RESOURCE, scope)).thenReturn(
        ResourceSet.of(new ResourceSet.Resource("resources", urn.getUrn(), null,
            Version.ANY_VERSION, KlabAsset.KnowledgeClass.RESOURCE, 42L, false)));
    when(resources.retrieve(urn.toInvocationString(), Resource.class, scope)).thenReturn(
        Resource.builder(urn.toInvocationString()).withType(Artifact.Type.OBJECT).build());
    assertTrue(!runtime.resolveContextualizables(List.of(action), scope).isEmpty());
    verify(resources).retrieve(urn.toInvocationString(), Resource.class, scope);
    verify(resources, never()).retrieve(urn.getUrn(), Resource.class, scope);
  }

  @Test
  void admissionUsesTheAuthorizedProfileSummaryWithoutRetrievingTheTable() throws Exception {
    var runtime = mock(RuntimeService.class, CALLS_REAL_METHODS);
    var settings = mock(Settings.class);
    var field = BaseService.class.getDeclaredField("settings");
    field.setAccessible(true);
    field.set(runtime, settings);
    when(settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class)).thenReturn(false);
    var scope = mock(ContextScope.class);
    var resources = mock(ResourcesService.class);
    var action = mock(Contextualizable.class);
    var urn = Urn.of("local:test:demo:network#profile=stations");
    when(action.getResourceUrns()).thenReturn(List.of(urn));
    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(scope.findService(eq(ResourcesService.class), any())).thenReturn(Optional.of(resources));
    var summary = new ResourceSet.Resource("resources", urn.toInvocationString(), null,
        Version.ANY_VERSION, KlabAsset.KnowledgeClass.RESOURCE, 42L, false);
    summary.getMetadata().put(Adapter.Binding.PROFILE, "stations");
    summary.getMetadata().put(Adapter.Binding.TYPE, "OBJECT");
    when(resources.resolve(urn.toInvocationString(), KlabAsset.KnowledgeClass.RESOURCE, scope))
        .thenReturn(ResourceSet.of(summary));
    var result = runtime.resolveContextualizables(List.of(action), scope);
    assertEquals("OBJECT", result.getResults().iterator().next().getMetadata().get(Adapter.Binding.TYPE));
    verify(resources, never()).retrieve(any(), eq(Resource.class), eq(scope));
  }

  @Test
  void inlineSelectionsHaveDistinctScopeKeysAndUseTheConfiguredSchema() throws Exception {
    var runtime = mock(RuntimeService.class, CALLS_REAL_METHODS);
    var settings = mock(Settings.class);
    var field = BaseService.class.getDeclaredField("settings");
    field.setAccessible(true);
    field.set(runtime, settings);
    when(settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class)).thenReturn(false);
    var scope = mock(ServiceContextScope.class);
    when(scope.getData()).thenReturn(Parameters.create());
    var action = mock(Contextualizable.class);
    var base = "inline:resources:demo:network";
    var symbol = mock(KimSymbolDefinition.class);
    when(symbol.getUrn()).thenReturn("demo.network");
    when(symbol.getValue()).thenReturn(Map.of("adapter", "table", "schema", "stations"));
    var namespace = mock(KimNamespace.class);
    doReturn(List.of(symbol)).when(namespace).getStatements();
    var adapter = mock(Adapter.class);
    when(adapter.isEmbeddable()).thenReturn(true);
    when(adapter.hasInvocationType()).thenReturn(true);
    when(adapter.resourceType(any(Resource.class), eq(scope))).thenAnswer(call -> {
      Resource resource = call.getArgument(0);
      assertEquals("stations", resource.getParameters().get("schema"));
      return resource.getUrn().equals(base) ? Artifact.Type.NUMBER : Artifact.Type.OBJECT;
    });
    try (var common = mockStatic(org.integratedmodelling.common.utils.Utils.Resources.class);
         var local = mockStatic(org.integratedmodelling.klab.utilities.Utils.Resources.class)) {
      common.when(() -> org.integratedmodelling.common.utils.Utils.Resources
          .resolveNamespace("demo", scope)).thenReturn(namespace);
      local.when(() -> org.integratedmodelling.klab.utilities.Utils.Resources
          .resolveAdapter("table", scope, runtime)).thenReturn(adapter);
      for (String id : List.of(base, base + "#profile=stations", base)) {
        when(action.getResourceUrns()).thenReturn(List.of(Urn.of(id)));
        runtime.resolveContextualizables(List.of(action), scope);
      }
    }
    assertEquals(Artifact.Type.NUMBER, scope.getData().get(base, Resource.class).getType());
    assertEquals(Artifact.Type.OBJECT, scope.getData().get(base + "#profile=stations", Resource.class).getType());
    verify(adapter, org.mockito.Mockito.times(2)).resourceType(any(Resource.class), eq(scope));
  }

  @Test
  void compiledResourceCallsReuseEachInvocationWithoutSharingItsType() throws Exception {
    var scope = mock(ServiceContextScope.class);
    var registry = mock(ComponentRegistry.class);
    var service = mock(ResourcesService.class);
    var adapter = mock(Adapter.class);
    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(service);
    when(registry.getAdapter("table", Version.ANY_VERSION, scope)).thenReturn(adapter);
    when(adapter.getAdapterInfo()).thenReturn(mock(AdapterDescriptor.class));
    var base = "local:test:demo:network";
    var objects = Urn.of(base);
    objects.getParameters().put("profile", "station & sample");
    when(service.retrieve(base, Resource.class, scope)).thenReturn(
        Resource.builder(base).withAdapterType("table").withType(Artifact.Type.NUMBER).build());
    var stations = Resource.builder(objects.toInvocationString()).withAdapterType("table")
        .withType(Artifact.Type.OBJECT).build();
    stations.getMetadata().put(Adapter.Binding.PROFILE, "stations");
    stations.getMetadata().put(Adapter.Binding.TYPE, "OBJECT");
    when(service.retrieve(objects.toInvocationString(), Resource.class, scope)).thenReturn(stations);
    var compiled = new CompiledDataflow(mock(RuntimeService.class), mock(Dataflow.class), registry, scope);
    var mapper = JacksonConfiguration.newObjectMapper();
    for (var urn : List.of(objects, Urn.of(base))) {
      var call = new ServiceCallImpl("klab.core.urn.resolver", "urns", List.of(urn));
      var transported = mapper.readValue(mapper.writeValueAsBytes(call), ServiceCall.class);
      var expected = urn.getParameters().isEmpty() ? Artifact.Type.NUMBER : Artifact.Type.OBJECT;
      for (int i = 0; i < 100; i++) {
        assertEquals(expected, compiled.getCallInfo(transported, null).resource().getType());
      }
      if (expected == Artifact.Type.OBJECT) {
        assertTrue(compiled.getCallInfo(transported, null).embeddedAdapter() == null);
        var target = mock(org.integratedmodelling.klab.api.knowledge.observation.Observation.class);
        var wrong = mock(org.integratedmodelling.klab.api.knowledge.Observable.class);
        when(target.getObservable()).thenReturn(wrong);
        when(wrong.getArtifactType()).thenReturn(Artifact.Type.NUMBER);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
            () -> compiled.getCallInfo(transported, target));
      }
      verify(service).retrieve(urn.toInvocationString(), Resource.class, scope);
    }
  }

  @Test
  void compiledDataflowSynthesizesUniversalResourceFromInstalledAdapter() throws Exception {
    var runtime = mock(RuntimeService.class);
    var registry = mock(ComponentRegistry.class);
    var scope = mock(ServiceContextScope.class);
    var adapter = mock(Adapter.class);
    var urn = Urn.of("klab:random:test:value#seed=41");
    urn.getParameters().put("query", "n[name=\"A&B\"]");

    when(runtime.serviceId()).thenReturn("runtime");
    when(scope.getData()).thenReturn(Parameters.create());
    when(registry.getAdapter("random", Version.ANY_VERSION, scope)).thenReturn(adapter);
    when(adapter.getAdapterInfo()).thenReturn(mock(AdapterDescriptor.class));
    when(adapter.getVersion()).thenReturn(Version.create("1.0.0"));
    when(adapter.resourceType(any(Urn.class))).thenReturn(Artifact.Type.NUMBER);
    var compiled =
        new CompiledDataflow(runtime, mock(Dataflow.class), registry, scope);

    var mapper = JacksonConfiguration.newObjectMapper();
    var call = new ServiceCallImpl("klab.core.urn.resolver", "urns", List.of(urn));
    var transported = mapper.readValue(mapper.writeValueAsBytes(call), ServiceCall.class);
    var descriptors = compiled.getCallInfo(transported, null);
    var resource = descriptors.resource();
    assertSame(descriptors, compiled.getCallInfo(transported, null));
    verify(adapter).resourceType(any(Urn.class));

    assertEquals(urn.getParameters(), resource.getParameters());
    assertEquals(urn.getParameters(), Urn.of(resource.getUrn()).getParameters());
    assertEquals("random", resource.getAdapterType());
    assertEquals(Artifact.Type.NUMBER, resource.getType());
    assertEquals("runtime", resource.getServiceId());
  }

  @Test
  void universalResourceKeepsNonEmbeddableAdapterOnRemoteProvider() throws Exception {
    var runtime = mock(RuntimeService.class, CALLS_REAL_METHODS);
    var registry = mock(ComponentRegistry.class);
    var settings = mock(Settings.class);
    var scope = mock(ContextScope.class);
    var resources = mock(ResourcesService.class);
    var contextualizable = mock(Contextualizable.class);
    var descriptor = new AdapterDescriptor();
    descriptor.setName("remote");
    descriptor.setEmbeddable(false);
    var urn = Urn.of("klab:remote:test:value");
    var remoteResource = mock(Resource.class);
    var resolution =
        ResourceSet.of(
            new ResourceSet.Resource(
                "remote-resources",
                urn.getUrn(),
                null,
                Version.ANY_VERSION,
                KlabAsset.KnowledgeClass.RESOURCE,
                42L,
                false));

    when(contextualizable.getServiceCall()).thenReturn(null);
    when(contextualizable.getResourceUrns()).thenReturn(List.of(urn));
    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(scope.findService(eq(ResourcesService.class), any())).thenReturn(Optional.of(resources));
    when(resources.resolve(urn.getUrn(), KlabAsset.KnowledgeClass.RESOURCE, scope))
        .thenReturn(resolution);
    when(resources.info(
            "remote",
            KlabAsset.KnowledgeClass.RESOURCE_ADAPTER,
            AdapterDescriptor.class,
            scope))
        .thenReturn(descriptor);
    when(resources.retrieve(urn.getUrn(), Resource.class, scope)).thenReturn(remoteResource);
    when(registry.getAdapter("remote", Version.ANY_VERSION, scope)).thenReturn(null);
    when(registry.loadComponents(any(ResourceSet.class), eq(scope))).thenReturn(true);
    when(settings.get(Setting.LOAD_REMOTE_RUNTIME_COMPONENTS, Boolean.class)).thenReturn(true);
    doReturn(registry).when(runtime).getComponentRegistry();
    var settingsField = BaseService.class.getDeclaredField("settings");
    settingsField.setAccessible(true);
    settingsField.set(runtime, settings);

    var resolved = runtime.resolveContextualizables(List.of(contextualizable), scope);

    assertTrue(
        resolved.getResults().stream()
            .anyMatch(
                resource ->
                    resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.RESOURCE
                        && urn.getUrn().equals(resource.getResourceUrn())));
    verify(resources, never())
        .resolve("remote", KlabAsset.KnowledgeClass.RESOURCE_ADAPTER, scope);
  }

  @Test
  void compiledDataflowRetrievesUniversalResourceWhenAdapterIsRemote() {
    var runtime = mock(RuntimeService.class);
    var registry = mock(ComponentRegistry.class);
    var scope = mock(ServiceContextScope.class);
    var resources = mock(ResourcesService.class);
    var remoteResource = mock(Resource.class);
    var urn = Urn.of("klab:remote:test:value");

    when(scope.getData()).thenReturn(Parameters.create());
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(registry.getAdapter("remote", Version.ANY_VERSION, scope)).thenReturn(null);
    when(resources.retrieve(urn.getUrn(), Resource.class, scope)).thenReturn(remoteResource);
    var compiled =
        new CompiledDataflow(runtime, mock(Dataflow.class), registry, scope);

    assertEquals(
        remoteResource,
        compiled.resolveResource(List.of(urn.getUrn()), null, scope));
  }
}
