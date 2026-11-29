package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.collections.Identifier;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationBuilderImpl;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.junit.jupiter.api.Test;

class ConnectionContextualizerTest {
  public static void connect(Data.Builder builder, Observable observable, Geometry geometry,
      ContextScope scope, Observation source, Observation target) {
    assertNotNull(source); assertNotNull(target);
    builder.relationship("link", Observable.promote(observable.getSemantics().singular()), geometry,
        Urn.of("connector:link"), source, target);
  }

  public static void failingConnector(Data.Builder builder) {
    throw new IllegalArgumentException("Invalid relationship endpoints");
  }

  public static void typed(
      @KlabFunction.Input(name = "source") Observation origin,
      @KlabFunction.Argument(name = "amount", type = Artifact.Type.NUMBER,
          description = "A numeric setting") double increment,
      Data.Builder builder) {
    builder.metadata("example:source", origin.getId()).activityMetadata("example:increment", increment);
  }

  public static void optionalInput(@KlabFunction.Input(name = "source") Observation source) {
    assertNull(source, "An omitted optional port must not bind an unrelated dependency");
  }

  @Test void aSavedOptionalAliasSuppressesFallbackAndARequiredAliasRejectsAmbiguity()
      throws Exception {
    ServiceConfiguration.injectInstantiators();
    var target = ConnectionExecutionTest.observation(-10, SemanticType.SUBJECT, true, false);
    target.setGeometry(Geometry.UNIVERSAL);
    var other = ConnectionExecutionTest.observation(-11, SemanticType.SUBJECT, false, false);
    var more = ConnectionExecutionTest.observation(-12, SemanticType.SUBJECT, false, false);
    var scope = mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
    var registry = mock(ComponentRegistry.class);
    var descriptor = new Extensions.FunctionDescriptor();
    descriptor.staticMethod = true;
    descriptor.serviceInfo = mock(ServiceInfo.class);
    var input = mock(ServiceInfo.Argument.class);
    when(input.getName()).thenReturn("source");
    when(descriptor.serviceInfo.listInputs()).thenReturn(List.of(input));
    var implementation = new ComponentRegistry.ServiceImplementation();
    implementation.method = getClass().getMethod("optionalInput", Observation.class);
    when(registry.implementation(descriptor)).thenReturn(implementation);
    var call = new ServiceCallImpl();
    var descriptors = new CompiledDataflow.CallDescriptors(null, descriptor, null, null);
    var executor = new ContextualizerExecutor(registry, descriptors, target,
        Map.of("other", other), call, scope, new ShardExecution(() -> 1), null, null,
        Set.of("source"));
    assertTrue(executor.execute(null, scope, new ContextualizationScopeImpl(target, null)),
        () -> String.valueOf(executor.getCause()));
    assertThrows(IllegalArgumentException.class, () -> new ContextualizerExecutor(registry,
        descriptors, target, Map.of("other", other, "more", more), call, scope,
        new ShardExecution(() -> 1), null, null, Set.of()));
  }

  @Test void anExplicitAliasBindsTheRightHandleAndActivityMetadataStaysSeparate() throws Exception {
    ServiceConfiguration.injectInstantiators();
    var source = ConnectionExecutionTest.observation(-11, SemanticType.SUBJECT, false, false);
    var other = ConnectionExecutionTest.observation(-12, SemanticType.SUBJECT, false, false);
    var target = ConnectionExecutionTest.observation(-10, SemanticType.SUBJECT, true, false);
    target.setGeometry(Geometry.UNIVERSAL);
    var scope = mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
    when(scope.getCurrentTransaction()).thenReturn(mock(DigitalTwin.Transaction.class));
    var descriptor = new Extensions.FunctionDescriptor();
    descriptor.staticMethod = true;
    descriptor.serviceInfo = mock(ServiceInfo.class);
    var input = mock(ServiceInfo.Argument.class);
    when(input.getName()).thenReturn("source");
    when(descriptor.serviceInfo.listInputs()).thenReturn(List.of(input));
    var registry = mock(ComponentRegistry.class);
    var implementation = new ComponentRegistry.ServiceImplementation();
    implementation.method = getClass().getMethod("typed", Observation.class, double.class, Data.Builder.class);
    when(registry.implementation(descriptor)).thenReturn(implementation);
    var call = new ServiceCallImpl();
    call.getParameters().put("amount", 4);
    call.getParameters().put("source", Identifier.create("resolvedSource"));
    var executor = new ContextualizerExecutor(registry,
        new CompiledDataflow.CallDescriptors(null, descriptor, null, null), target,
        Map.of("resolvedSource", source, "other", other), call, scope, new ShardExecution(() -> 1));
    var results = new ContextualizationScopeImpl(target, null, null, scope);
    assertTrue(executor.execute(null, scope, results), () -> String.valueOf(executor.getCause()));
    assertEquals(-11L, target.getMetadata().get("example:source"));
    assertNull(target.getMetadata().get("example:increment"));
    assertEquals(Map.of("example:increment", 4.0), results.activityMetadata());
    assertThrows(IllegalArgumentException.class,
        () -> results.collectActivityMetadata(Map.of("example:increment", 5.0), scope));
    call.getParameters().put("amount", "4");
    assertThrows(IllegalArgumentException.class, () -> new ContextualizerExecutor(registry,
        new CompiledDataflow.CallDescriptors(null, descriptor, null, null), target,
        Map.of("source", source), call, scope, new ShardExecution(() -> 1)));
  }

  @Test void localConnectorReceivesNamedEndpointInputsAndEmitsIndividualObservations() throws Exception {
    ServiceConfiguration.injectInstantiators();
    var source = ConnectionExecutionTest.observation(-11, SemanticType.SUBJECT, false, false);
    var target = ConnectionExecutionTest.observation(-12, SemanticType.SUBJECT, false, false);
    var collective = ConnectionExecutionTest.observation(-10, SemanticType.RELATIONSHIP, true, false);
    collective.setGeometry(Geometry.UNIVERSAL);
    var scope = mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
    when(scope.observation(any(Observable.class))).thenAnswer(call -> new ObservationBuilderImpl(call.getArgument(0, Observable.class), scope) {
      public Observation register() { return build(); }
      public CompletableFuture<Observation> submit() { return CompletableFuture.completedFuture(build()); }
    });
    var registry = mock(ComponentRegistry.class);
    var descriptor = new Extensions.FunctionDescriptor(); descriptor.staticMethod = true;
    descriptor.serviceInfo = mock(ServiceInfo.class);
    var sourceInput = mock(ServiceInfo.Argument.class); when(sourceInput.getName()).thenReturn("source");
    var targetInput = mock(ServiceInfo.Argument.class); when(targetInput.getName()).thenReturn("target");
    when(descriptor.serviceInfo.listInputs()).thenReturn(List.of(sourceInput, targetInput));
    var implementation = new ComponentRegistry.ServiceImplementation();
    implementation.method = getClass().getMethod("connect", Data.Builder.class, Observable.class,
        Geometry.class, ContextScope.class, Observation.class, Observation.class);
    when(registry.implementation(descriptor)).thenReturn(implementation);
    var executor = new ContextualizerExecutor(registry,
        new CompiledDataflow.CallDescriptors(null, descriptor, null, null), collective,
        Map.of("source", source, "target", target), new ServiceCallImpl(), scope, new ShardExecution(() -> 1));
    var outcomes = new ContextualizationScopeImpl(collective, null);
    assertTrue(executor.execute(null, scope, outcomes), () -> String.valueOf(executor.getCause()));
    assertEquals(1, outcomes.getOutcomes().size());
    var result = outcomes.getOutcomes().getFirst();
    assertFalse(result.isEmpty()); assertEquals("connector:link", result.getUrn());
    assertEquals(List.of(source, target), result.getParticipants());

    implementation.method = getClass().getMethod("failingConnector", Data.Builder.class);
    assertFalse(executor.execute(null, scope, new ContextualizationScopeImpl(collective, null)));
    assertInstanceOf(IllegalArgumentException.class, executor.getCause());
    assertEquals("Invalid relationship endpoints", executor.getCause().getMessage());
    verify(scope).error(executor.getCause());
    assertTrue(collective.getNotifications().stream().anyMatch(notification ->
        notification.getMessage().contains("Invalid relationship endpoints")));
  }
}
