package org.integratedmodelling.klab.modeler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.services.client.engine.TableObservation;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.engine.Engine;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimSymbolDefinitionImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.junit.jupiter.api.Test;

class ObserverSettingSubmissionTest {
  @Test
  void qualifiedTableUrnSubmitsOneObservationCarryingTheProjectedModel() {
    String urn = "reports.electrical.counts";
    var input = new KimObservableImpl();
    input.setUrn("physical:Impedance");
    var definition = new KimSymbolDefinitionImpl();
    definition.setDefineClass("table");
    definition.setNamespace("reports.electrical");
    definition.setProjectName("reports");
    definition.setUrn(urn);
    definition.setValue(Map.of("version", 1, "inputs", Map.of("value", input),
        "measures", Map.of("n", Map.of("op", "count", "source", "value")),
        "cells", List.of(Map.of("id", "n", "value", "n"))));

    var scope = mock(ContextScope.class);
    var selected = mock(ContextScope.class);
    var bearer = mock(Observation.class);
    var geometry = mock(Geometry.class);
    when(scope.getContextObservation()).thenReturn(bearer);
    when(bearer.getGeometry()).thenReturn(geometry);
    var resources = mock(ResourcesService.class);
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(resources.retrieve(urn, KimSymbolDefinition.class, scope)).thenReturn(definition);
    when(scope.withResolutionConstraints(any(ResolutionConstraint[].class))).thenAnswer(call -> {
      var constraints = (ResolutionConstraint[]) call.getRawArguments()[0];
      var models = Arrays.stream(constraints).filter(c -> c.getType() == ResolutionConstraint.Type.Model)
          .flatMap(c -> c.payload(KimModel.class).stream()).toList();
      assertEquals(1, models.size());
      assertEquals(urn, models.getFirst().getUrn());
      assertEquals(List.of(input), models.getFirst().getDependencies());
      return selected;
    });
    var runtime = mock(RuntimeService.class);
    when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    when(selected.getService(RuntimeService.class)).thenReturn(runtime);
    var pending = new CompletableFuture<Observation>();
    when(runtime.submit(any(), same(selected))).thenReturn(pending);
    var modeler = mock(ModelerImpl.class);
    doCallRealMethod().when(modeler).observe(scope, urn, false);

    assertSame(pending, modeler.observe(scope, urn, false));
    verify(runtime).submit(argThat(o -> TableObservation.isTable(o.getObservable())
        && o.getGeometry() == geometry), same(selected));
    verify(resources).retrieve(urn, KimSymbolDefinition.class, scope);
  }

  @Test
  void observeTransmitsClientOptOutAlongsideLexicalConstraints() {
    for (boolean disabled : new boolean[] {false, true}) {
      var modeler = mock(ModelerImpl.class);
      var engine = mock(Engine.class);
      var settings = mock(Settings.class);
      when(modeler.engine()).thenReturn(engine);
      when(engine.getSettings()).thenReturn(settings);
      when(settings.get(Setting.DO_NOT_CREATE_A_DEFAULT_OBSERVER, Boolean.class)).thenReturn(disabled);
      var scope = mock(ContextScope.class);
      var selected = mock(ContextScope.class);
      var runtime = mock(RuntimeService.class);
      var reasoner = mock(Reasoner.class);
      when(scope.getService(Reasoner.class)).thenReturn(reasoner);
      when(scope.getService(RuntimeService.class)).thenReturn(runtime);
      when(selected.getService(RuntimeService.class)).thenReturn(runtime);
      when(scope.withResolutionConstraints(any(ResolutionConstraint[].class))).thenAnswer(call -> {
        var constraints = (ResolutionConstraint[]) call.getRawArguments()[0];
        var optOut = Arrays.stream(constraints)
            .filter(c -> c.getType() == ResolutionConstraint.Type.DoNotCreateDefaultObserver).toList();
        assertEquals(disabled ? 1 : 0, optOut.size());
        if (disabled) assertEquals(java.util.List.of(true), optOut.getFirst().payload(Boolean.class));
        assertTrue(Arrays.stream(constraints).anyMatch(c -> c.getType() == ResolutionConstraint.Type.ResolutionNamespace));
        return selected;
      });
      var concept = new ConceptImpl();
      concept.setType(EnumSet.of(SemanticType.SUBJECT));
      var observable = new ObservableImpl();
      observable.setSemantics(concept);
      when(reasoner.resolveObservable("test:Subject")).thenReturn(observable);
      var definition = new KimSymbolDefinitionImpl();
      definition.setDefineClass("observation");
      definition.setNamespace("test");
      definition.setProjectName("project");
      definition.setUrn("test.request");
      definition.setValue(Map.of("semantics", "test:Subject"));
      var pending = new CompletableFuture<Observation>();
      when(runtime.submit(any(), same(selected))).thenReturn(pending);
      doCallRealMethod().when(modeler).observe(scope, definition, false);

      assertSame(pending, modeler.observe(scope, definition, false));
      verify(runtime).submit(any(), same(selected));
    }
  }
}
