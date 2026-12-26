package org.integratedmodelling.klab.runtime.computation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.collections.impl.PairImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.mediation.impl.NumericRangeImpl;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.impl.CodelistImpl;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.ExpressionCode;
import org.integratedmodelling.klab.api.lang.kim.KimClassifier;
import org.integratedmodelling.klab.api.lang.kim.KimLookupTable;
import org.integratedmodelling.klab.api.lang.kim.impl.KimClassifierImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimClassificationImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimLookupTableImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimTableImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimValueMappingValidator;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.MappingProjection;
import org.integratedmodelling.klab.api.services.resources.MappingProjection.*;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.junit.jupiter.api.Test;

class CompiledValueMappingTest {
  @Test
  void transportedConceptAndIntervalLookupUsesKeyAndNumericScanners() throws Exception {
    var scope = mock(ContextScope.class);
    var reasoner = mock(Reasoner.class);
    var caps = mock(Reasoner.Capabilities.class);
    var owner = mock(ResourcesService.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(scope.getService(ResourcesService.class)).thenReturn(owner);
    when(reasoner.capabilities(scope)).thenReturn(caps);
    when(caps.getSemanticContentFingerprint()).thenReturn("world1");
    var forest = mock(Concept.class);
    var water = mock(Concept.class);
    when(forest.getUrn()).thenReturn("cover:Forest");
    when(water.getUrn()).thenReturn("cover:Water");
    when(reasoner.resolveConcept("cover:Forest")).thenReturn(forest);
    var urn = "atlas:stats:lab:bands";
    var columns = List.of(new Column("cover",Kind.CONCEPT),new Column("band",Kind.INTERVAL),
        new Column("score",Kind.INTEGER));
    var rows = List.of(List.of(new Cell("cover:Forest",false),new Cell("[1,4)",false),new Cell("2",false)));
    var read = new Request(urn,Role.LOOKUP,null);
    var proof = new Request(urn,Role.LOOKUP,"r1");
    when(owner.readMapping(read,scope)).thenReturn(new MappingProjection(2,urn,Role.LOOKUP,"r1",null,columns,rows,Map.of()));
    when(owner.readMapping(proof,scope)).thenReturn(new MappingProjection(2,urn,Role.LOOKUP,"r1",null,columns,List.of(),Map.of()));
    var cover = mock(org.integratedmodelling.klab.api.knowledge.Observable.class);
    var age = mock(org.integratedmodelling.klab.api.knowledge.Observable.class);
    when(cover.getStatedName()).thenReturn("cover");
    when(cover.getArtifactType()).thenReturn(Artifact.Type.CONCEPT);
    when(age.getStatedName()).thenReturn("age");
    when(age.getArtifactType()).thenReturn(Artifact.Type.NUMBER);
    var model = mock(org.integratedmodelling.klab.api.knowledge.Model.class);
    var action = new org.integratedmodelling.common.lang.ContextualizableImpl();
    action.setMappingReference(new Reference(Role.LOOKUP,urn,List.of("cover","age","?")));
    when(model.getDependencies()).thenReturn(List.of(cover,age));
    when(model.getComputation()).thenReturn(List.of(action));
    when(model.getObservables()).thenReturn(List.of(age));
    var call = new org.integratedmodelling.klab.runtime.language.MappingActions().bind(model,action,scope);
    var json = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper();
    var restored = json.readValue(json.writeValueAsBytes(call),org.integratedmodelling.klab.api.lang.ServiceCall.class);
    var target = numericObservation();
    var builder = ScalarComputationGroovy.builder(target,scope,mock(Actuator.class),
        Map.of("cover",observation(Storage.Type.KEYED),"age",numericObservation()));
    assertTrue(builder.add(restored));
    var executable = builder.build();
    assertNotNull(executable,target.getNotifications().toString());
    var output = new ArrayDoubleScanner(0,0,0,0);
    assertTrue(executable.execute(Map.of("self",output,"cover",new ArrayKeyScanner(forest,forest,water,forest),
        "age",new ArrayDoubleScanner(1,4,2,2)),null,scope));
    assertEquals(List.of(2d,Double.NaN,Double.NaN,2d),output.written);
    org.mockito.Mockito.verify(owner).readMapping(read,scope);
    org.mockito.Mockito.verify(owner).readMapping(proof,scope);
    org.mockito.Mockito.verify(reasoner).resolveConcept("cover:Forest");
  }

  @Test
  void portableClassificationUsesNamedScannerAndKeepsExactLongKeys() throws Exception {
    var reasoner = mock(Reasoner.class);
    var scope = mock(ContextScope.class);
    var caps = mock(Reasoner.Capabilities.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(reasoner.capabilities(scope)).thenReturn(caps);
    when(caps.getSemanticContentFingerprint()).thenReturn("world1");
    var owner = mock(ResourcesService.class);
    when(scope.getService(ResourcesService.class)).thenReturn(owner);
    var urn = "atlas:stats:lab:legend";
    var proof = new MappingProjection.Request(urn, Role.CODES, "v1");
    when(owner.readMapping(proof,scope)).thenReturn(new MappingProjection(1,urn,Role.CODES,"v1",null,
        List.of(new Column("code",Kind.INTEGER),new Column("concept",Kind.TEXT)),List.of(),Map.of()));
    var forest = mock(Concept.class);
    var water = mock(Concept.class);
    when(reasoner.resolveConcept("cover:Forest")).thenReturn(forest);
    when(reasoner.resolveConcept("cover:Water")).thenReturn(water);
    var codes = new CodelistImpl();
    codes.setUrn(urn);
    for (long code : new long[]{10,20,Long.MIN_VALUE,Long.MAX_VALUE,1L<<53,(1L<<53)+1}) {
      String id = code==20 || (code&1)==1 ? "cover:Water" : "cover:Forest";
      codes.getEntries().add(new CodelistImpl.Entry("legend",code,concept(id),id,code==10||code==20));
    }
    var palette = "v1\ncover:Forest\t" + 0xff228b22;
    var call = new ServiceCallImpl(RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),
        "mappingUrn",urn,"mappingRole","CODES","mappingRevision","v1","mappingWorldview","world1",
        "accordingTo","legend","codelist",codes,"mappingInput","code","mappingPalette",palette);
    var json = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper();
    var restored = json.readValue(json.writeValueAsBytes(call),org.integratedmodelling.klab.api.lang.ServiceCall.class);
    var target = observation(Storage.Type.KEYED);
    var builder = ScalarComputationGroovy.builder(target,scope,mock(Actuator.class),Map.of("code",numericObservation()));
    assertTrue(builder.add(restored));
    var executable = builder.build();
    assertNotNull(executable,target.getNotifications().toString());
    var out = new ArrayKeyScanner(null,null,null,null,null);
    assertTrue(executable.execute(Map.of("self",out,"code",new ArrayDoubleScanner(10,20,10.5,30,Double.NaN)),null,scope));
    assertEquals(java.util.Arrays.asList(forest,water,null,null,null),out.written);
    org.mockito.Mockito.verify(owner).readMapping(proof,scope);
    assertEquals(palette,target.getMetadata().get(MappingProjection.PALETTE));
    var saved = json.readValue(json.writeValueAsBytes(target),Observation.class);
    assertEquals(palette,saved.getMetadata().get(MappingProjection.PALETTE));
    var exact = CompiledValueMapping.compile((CodelistImpl)restored.getParameters().get("codelist"),"legend",scope);
    for (var code : new Object[]{Long.MIN_VALUE,1L<<53}) assertEquals(forest,exact.lookup(new Object[]{code},scope));
    for (var code : new Object[]{Long.MAX_VALUE,(1L<<53)+1}) assertEquals(water,exact.lookup(new Object[]{code},scope));
    for (var code : new Object[]{0x1.0p63,Double.POSITIVE_INFINITY,-0x1.1p63})
      assertEquals(null,exact.lookup(new Object[]{code},scope));
  }


  @Test
  @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "mapping.scale", matches = "true")
  void mappingScale() {
    var codes = new CodelistImpl();
    codes.setUrn("cover:CoverType");
    codes.getEntries().add(new CodelistImpl.Entry("legend",10L,concept("cover:Forest"),"Forest",true));
    codes.getEntries().add(new CodelistImpl.Entry("legend",20L,concept("cover:Water"),"Water",true));
    var table = new KimTableImpl();
    var any = new KimClassifierImpl();
    any.setCatchAll(true);
    table.setRows(List.of(new KimClassifier[]{text("forest"),number(1),number(.9),text("wet")},
        new KimClassifier[]{text("forest"),number(2),number(.6),text("dry")},
        new KimClassifier[]{any,any,number(.1),text("default")}));
    var lut = lookup(table,"cover","zone","?","*");
    for (int n : List.of(100, 1000000)) {
      var times = new double[4];
      for (int trial = 0; trial < 4; trial++) {
        var scope = mock(ContextScope.class);
        var reasoner = mock(Reasoner.class);
        when(scope.getService(Reasoner.class)).thenReturn(reasoner);
        var forest = mock(Concept.class);
        when(reasoner.resolveConcept("cover:Forest")).thenReturn(forest);
        var water = mock(Concept.class);
        when(reasoner.resolveConcept("cover:Water")).thenReturn(water);
        long start = System.nanoTime();
        var a = CompiledValueMapping.compile(codes,"legend",scope);
        var b = CompiledValueMapping.compile(lut,scope);
        int matched = 0;
        for (int i=0; i<n; i++) {
          if (a.lookup(new Object[]{i%2==0?10:20}, scope)==forest) matched++;
          if (Double.valueOf(.6).equals(b.lookup(new Object[]{"forest",i%2+1},scope))) matched++;
        }
        times[trial]=(System.nanoTime()-start)/1e6;
        assertEquals(n,matched);
        org.mockito.Mockito.verify(reasoner,org.mockito.Mockito.times(2)).resolveConcept(org.mockito.Mockito.anyString());
      }
      java.util.Arrays.sort(times,1,4);
      System.out.println("Mapping scale " + n + " cold and sorted warm ms " + java.util.Arrays.toString(times));
    }
  }

  @Test
  void annotationCodelistsCompileToExactIntegralConceptMappings() {
    var reasoner = mock(Reasoner.class);
    var scope = mock(ContextScope.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    var pasture = mock(Concept.class);
    when(reasoner.resolveConcept("landcover:Pastures")).thenReturn(pasture);
    var codelist = new CodelistImpl();
    codelist.setUrn("landcover:LandCoverType");
    codelist.getEntries().add(
        new CodelistImpl.Entry(
            "corine", 231L, concept("landcover:Pastures"), "Pastures", true));

    var mapping = CompiledValueMapping.compile(codelist, "corine", scope);
    assertEquals(pasture, mapping.lookup(new Object[] {231}, scope));
    assertEquals(pasture, mapping.lookup(new Object[] {231.0}, scope));
    assertEquals(null, mapping.lookup(new Object[] {231.5}, scope));
    assertEquals(null, mapping.lookup(new Object[] {Double.NaN}, scope));
  }

  @Test
  void matchesTheStagingFixtureWithFirstMatchWinsAndCachesMisses() {
    var mapping = CompiledValueMapping.compile(recreationTable(), null, 32);

    assertEquals(1.0, mapping.lookup(new Object[] {0.1, 0.2}, null));
    assertEquals(1.0, mapping.lookup(new Object[] {0.1, 0.2}, null));
    assertEquals(9.0, mapping.lookup(new Object[] {0.8, 0.9}, null));
    assertTrue(Double.isNaN((Double) mapping.lookup(new Object[] {Double.NaN, 0.9}, null)));
    assertTrue(Double.isNaN((Double) mapping.lookup(new Object[] {Double.NaN, 0.9}, null)));

    var statistics = mapping.statistics();
    assertTrue(statistics.hits() >= 2);
    assertTrue(statistics.misses() >= 3);
  }

  @Test
  void computedResultsAreEvaluatedAfterTheMatchedRuleIsCached() {
    var table = new KimTableImpl();
    var computed = new KimClassifierImpl();
    computed.setExpressionMatch(ExpressionCode.of("self * 2", "groovy"));
    computed.setType(Artifact.Type.NUMBER);
    table.setRows(
        List.<KimClassifier[]>of(
            new KimClassifier[] {interval(null, null, true, true), computed}));
    var lookup = lookup(table, "value", "?");

    var mapping = CompiledValueMapping.compile(lookup, null, 4);
    assertEquals(6.0, ((Number) mapping.lookup(new Object[] {3.0}, null)).doubleValue());
    assertEquals(6.0, ((Number) mapping.lookup(new Object[] {3.0}, null)).doubleValue());
    assertEquals(1, mapping.statistics().hits());
  }

  @Test
  void cacheIsBoundedAndCanBeDisabled() {
    var lookup = recreationTable();
    var bounded = CompiledValueMapping.compile(lookup, null, 2);
    for (int i = 0; i < 20; i++) bounded.lookup(new Object[] {i / 20.0, 0.2}, null);
    assertTrue(bounded.statistics().size() <= 2);
    assertTrue(bounded.statistics().evictions() > 0);

    var disabled = CompiledValueMapping.compile(lookup, null, 0);
    disabled.lookup(new Object[] {0.1, 0.2}, null);
    disabled.lookup(new Object[] {0.1, 0.2}, null);
    assertEquals(new CompiledValueMapping.Statistics(0, 0, 0, 0), disabled.statistics());
  }

  @Test
  void twoWayTablesMatchTheirRowAndColumnClassifiers() {
    var table = new KimTableImpl();
    table.setTwoWay(true);
    table.setRows(
        List.of(
            new KimClassifier[] {number(1), number(2)},
            new KimClassifier[] {number(3), number(4)}));
    table.setRowClassifiers(List.of(interval(null, 0.5, true, false), interval(0.5, null, true, true)));
    table.setColumnClassifiers(List.of(text("a"), text("b")));
    var lookup = new KimLookupTableImpl();
    lookup.setTwoWay(true);
    lookup.setTable(table);
    lookup.setRowClassifiers(table.getRowClassifiers());
    lookup.setColumnClassifiers(table.getColumnClassifiers());
    lookup.setArguments(
        new ArrayList<>(
            List.of(argument("score", KimLookupTable.Argument.Dimension.ROW), argument("kind", KimLookupTable.Argument.Dimension.COLUMN))));
    KimValueMappingValidator.validateAndNormalize(lookup, false);
    var mapping = CompiledValueMapping.compile(lookup, null, 8);
    assertEquals(2.0, mapping.lookup(new Object[] {0.25, "b"}, null));
    assertEquals(3.0, mapping.lookup(new Object[] {0.75, "a"}, null));
  }

  @Test
  void classificationsResolveConceptResultsOnceAndPreserveRuleOrder() {
    var reasoner = mock(Reasoner.class);
    var scope = mock(ContextScope.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    var lowSyntax = concept("test:Low");
    var fallbackSyntax = concept("test:Fallback");
    var low = mock(Concept.class);
    var fallback = mock(Concept.class);
    when(reasoner.resolveConcept("test:Low")).thenReturn(low);
    when(reasoner.resolveConcept("test:Fallback")).thenReturn(fallback);
    var any = new KimClassifierImpl();
    any.setCatchAll(true);
    any.setType(Artifact.Type.VALUE);
    var classification = new KimClassificationImpl();
    classification.setClassifiers(
        new ArrayList<>(
            List.of(
                new PairImpl<>(lowSyntax, interval(null, 0.5, true, true)),
                new PairImpl<>(fallbackSyntax, any))));

    var mapping = CompiledValueMapping.compile(classification, scope, 8);
    assertEquals(low, mapping.lookup(new Object[] {0.25}, scope));
    assertEquals(fallback, mapping.lookup(new Object[] {0.75}, scope));
    assertEquals(low, mapping.lookup(new Object[] {0.25}, scope));
    assertTrue(mapping.statistics().hits() > 0);
  }

  @Test
  void scalarBuilderRunsTheCompiledMappingInOneScannerLoop() {
    var target = numericObservation();
    var remoteness = numericObservation();
    var potential = numericObservation();
    var builder =
        ScalarComputationGroovy.builder(
            target,
            mock(ContextScope.class),
            mock(Actuator.class),
            Map.of("remoteness", remoteness, "recreation_potential", potential));
    assertTrue(
        builder.add(
            new ServiceCallImpl(
                RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),
                "lookupTable",
                recreationTable())));
    var computation = builder.build();
    assertNotNull(computation, target.getNotifications().toString());

    var output = new ArrayDoubleScanner(0, 0, 0);
    assertTrue(
        computation.execute(
            Map.of(
                "self",
                output,
                "remoteness",
                new ArrayDoubleScanner(0.1, 0.3, 0.8),
                "recreation_potential",
                new ArrayDoubleScanner(0.2, 0.6, 0.9)),
            null,
            null));
    assertEquals(List.of(1.0, 5.0, 9.0), output.written);
  }

  @Test
  void consecutiveScalarStepsShareSelfInOneScannerLoop() {
    var table = new KimTableImpl();
    table.setRows(
        List.of(
            new KimClassifier[] {interval(null, 0.5, true, true), number(1)},
            new KimClassifier[] {interval(0.5, null, false, true), number(2)}));
    var target = numericObservation();
    var builder =
        ScalarComputationGroovy.builder(
            target, mock(ContextScope.class), mock(Actuator.class), Map.of());
    assertTrue(
        builder.add(
            new ServiceCallImpl(
                RuntimeService.CoreFunctor.CONSTANT_RESOLVER.getServiceCallName(),
                "value",
                0.75)));
    assertTrue(
        builder.add(
            new ServiceCallImpl(
                RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),
                "lookupTable",
                lookup(table, "self", "?"))));
    var computation = builder.build();
    assertNotNull(computation, target.getNotifications().toString());

    var output = new ArrayDoubleScanner(0, 0, 0);
    assertTrue(computation.execute(Map.of("self", output), null, null));
    assertEquals(List.of(2.0, 2.0, 2.0), output.written);
  }

  @Test
  void classificationWritesConceptsAndUnmatchedCellsThroughAKeyScanner() {
    checkClassifiedSample(0.75, true);
    checkClassifiedSample(2.0, false);
  }

  private void checkClassifiedSample(double sample, boolean matchesHigh) {
    var reasoner = mock(Reasoner.class);
    var scope = mock(ContextScope.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    var low = mock(Concept.class);
    var high = mock(Concept.class);
    when(reasoner.resolveConcept("test:Low")).thenReturn(low);
    when(reasoner.resolveConcept("test:High")).thenReturn(high);
    var classification = new KimClassificationImpl();
    classification.setClassifiers(
        new ArrayList<>(
            List.of(
                new PairImpl<>(concept("test:Low"), interval(null, 0.5, true, true)),
                new PairImpl<>(concept("test:High"), interval(0.5, 1.0, false, true)))));
    var target = observation(Storage.Type.KEYED);
    var builder =
        ScalarComputationGroovy.builder(target, scope, mock(Actuator.class), Map.of());
    assertTrue(
        builder.add(
            new ServiceCallImpl(
                RuntimeService.CoreFunctor.CONSTANT_RESOLVER.getServiceCallName(),
                "value",
                sample)));
    assertTrue(
        builder.add(
            new ServiceCallImpl(
                RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),
                "classification",
                classification)));
    var computation = builder.build();
    assertNotNull(computation, target.getNotifications().toString());

    var output = new ArrayKeyScanner(null, null, null);
    assertTrue(computation.execute(Map.of("self", output), null, scope));
    assertEquals(java.util.Collections.nCopies(3, matchesHigh ? high : null), output.written);
  }

  @Test
  void transportedRestrictionSelectsOriginalIdentitiesOncePerDistinctValue() throws Exception {
    var reasoner = mock(Reasoner.class);
    var scope = mock(ContextScope.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    var requested = mock(Concept.class);
    when(requested.getUrn()).thenReturn("LAND:Trees");
    when(requested.is(SemanticType.AUTHORITY_IDENTITY)).thenReturn(true);
    var observable = mock(org.integratedmodelling.klab.api.knowledge.Observable.class);
    var type = mock(Concept.class);
    when(observable.getSemantics()).thenReturn(type);
    when(reasoner.describedType(type)).thenReturn(requested);
    var forest = mock(Concept.class);
    var urban = mock(Concept.class);
    when(forest.getUrn()).thenReturn("LAND:311");
    when(urban.getUrn()).thenReturn("LAND:111");
    when(reasoner.resolveConcept("LAND:311")).thenReturn(forest);
    when(reasoner.resolveConcept("LAND:111")).thenReturn(urban);
    when(reasoner.is(forest, requested)).thenReturn(true);
    var codes = new CodelistImpl();
    codes.setUrn("test:corine");
    for (long key : new long[] {1, 111, 23, 311, 1}) {
      String id = key == 23 || key == 311 || codes.getEntries().size() == 4 ? "LAND:311" : "LAND:111";
      codes.getEntries().add(new CodelistImpl.Entry("legend", key, concept(id), id, key > 100));
    }
    var call = new ServiceCallImpl(RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),
        "accordingTo", "legend", "codelist", codes,
        CompiledValueMapping.REQUESTED_CATEGORY, requested.getUrn());
    var json = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper();
    var restored = json.readValue(json.writeValueAsBytes(call), org.integratedmodelling.klab.api.lang.ServiceCall.class);
    var target = (ObservationImpl) observation(Storage.Type.KEYED);
    target.setObservable(observable);
    var builder = ScalarComputationGroovy.builder(target, scope, mock(Actuator.class), Map.of());
    assertTrue(builder.add(restored));
    var executable = builder.build();
    assertNotNull(executable, target.getNotifications().toString());
    var out = new ArrayKeyScanner(new Concept[8]);
    assertTrue(executable.execute(Map.of("self", out, "__prior_self",
        new ArrayDoubleScanner(1, 111, 23, 311, 311, 23.5, 0, Double.NaN)), null, scope));
    assertEquals(java.util.Arrays.asList(null, null, forest, forest, forest, null, null, null), out.written);
    org.mockito.Mockito.verify(reasoner).is(urban, requested);
    org.mockito.Mockito.verify(reasoner).is(forest, requested);
    var unfiltered = CompiledValueMapping.compile(codes, "legend", scope);
    assertEquals(urban, unfiltered.lookup(new Object[] {1}, scope));
    assertEquals(forest, unfiltered.lookup(new Object[] {311}, scope));
    var empty = CompiledValueMapping.compile(codes, "legend", "self", scope, mock(Concept.class));
    assertEquals(null, empty.lookup(new Object[] {311}, scope));
    when(reasoner.describedType(type)).thenReturn(urban);
    org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
        () -> ScalarComputationGroovy.builder(target, scope, mock(Actuator.class), Map.of()).add(restored));
  }

  @Test
  void rejectingFirstClassificationResultDoesNotExposeAFallback() {
    var reasoner = mock(Reasoner.class);
    var scope = mock(ContextScope.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    var wanted = mock(Concept.class);
    var first = mock(Concept.class);
    var second = mock(Concept.class);
    when(first.getUrn()).thenReturn("test:First");
    when(second.getUrn()).thenReturn("test:Second");
    when(reasoner.resolveConcept("test:First")).thenReturn(first);
    when(reasoner.resolveConcept("test:Second")).thenReturn(second);
    when(reasoner.is(second, wanted)).thenReturn(true);
    var classification = new KimClassificationImpl();
    classification.setClassifiers(new ArrayList<>(List.of(
        new PairImpl<>(concept("test:First"), interval(0.0, 0.5, true, true)),
        new PairImpl<>(concept("test:Second"), interval(0.0, 1.0, true, true)))));
    var mapping = CompiledValueMapping.compile(classification, scope, 8, wanted);
    assertEquals(null, mapping.lookup(new Object[] {0.25}, scope));
    assertEquals(second, mapping.lookup(new Object[] {0.75}, scope));
  }

  private static Observation numericObservation() {
    return observation(Storage.Type.DOUBLE);
  }

  private static Observation observation(Storage.Type type) {
    var observation = new ObservationImpl();
    var contextualization = new ObservationImpl.ContextualizationDataImpl();
    contextualization.setNativeShardingStrategy(Data.ShardingStrategy.trivial(type));
    observation.setContextualizationData(contextualization);
    return observation;
  }

  private static KimLookupTable recreationTable() {
    var table = new KimTableImpl();
    var rows = new ArrayList<KimClassifier[]>();
    for (int potential = 0; potential < 3; potential++) {
      for (int remoteness = 0; remoteness < 3; remoteness++) {
        rows.add(
            new KimClassifier[] {
              remoteness == 0
                  ? interval(null, 0.25, true, true)
                  : remoteness == 1
                      ? interval(0.25, 0.5, true, true)
                      : interval(0.5, null, false, true),
              potential == 0
                  ? interval(null, 0.5, true, true)
                  : potential == 1
                      ? interval(0.5, 0.75, true, true)
                      : interval(0.75, null, false, true),
              number(potential * 3 + remoteness + 1),
              text("description")
            });
      }
    }
    table.setRows(rows);
    return lookup(table, "remoteness", "recreation_potential", "?", "*");
  }

  private static KimLookupTable lookup(KimTableImpl table, String... ids) {
    var lookup = new KimLookupTableImpl();
    lookup.setTable(table);
    var arguments = new ArrayList<KimLookupTable.Argument>();
    for (var id : ids) arguments.add(argument(id, null));
    lookup.setArguments(arguments);
    KimValueMappingValidator.validateAndNormalize(lookup, false);
    return lookup;
  }

  private static KimLookupTable.Argument argument(
      String id, KimLookupTable.Argument.Dimension dimension) {
    var argument = new KimLookupTable.Argument();
    argument.id = id;
    argument.dimension = dimension;
    return argument;
  }

  private static KimClassifier interval(
      Double lower, Double upper, boolean lowerInclusive, boolean upperInclusive) {
    var classifier = new KimClassifierImpl();
    classifier.setIntervalMatch(
        new NumericRangeImpl(lower, upper, !lowerInclusive, !upperInclusive));
    classifier.setType(Artifact.Type.NUMBER);
    return classifier;
  }

  private static KimClassifier number(double value) {
    var classifier = new KimClassifierImpl();
    classifier.setNumberMatch(value);
    classifier.setType(Artifact.Type.NUMBER);
    return classifier;
  }

  private static KimClassifier text(String value) {
    var classifier = new KimClassifierImpl();
    classifier.setStringMatch(value);
    classifier.setType(Artifact.Type.TEXT);
    return classifier;
  }

  private static KimConceptImpl concept(String urn) {
    var concept = new KimConceptImpl();
    concept.setUrn(urn);
    concept.setName(urn.substring(urn.indexOf(':') + 1));
    return concept;
  }

  private static final class ArrayDoubleScanner implements Storage.DoubleScanner {
    private final double[] values;
    private final List<Double> written = new ArrayList<>();
    private int index;

    private ArrayDoubleScanner(double... values) {
      this.values = values;
    }

    @Override
    public double get() {
      return values[index++];
    }

    @Override
    public double peek() {
      return values[index];
    }

    @Override
    public void add(double value) {
      written.add(value);
      index++;
    }

    @Override
    public boolean hasNext() {
      return index < values.length;
    }

    @Override
    public long nextLong() {
      return index++;
    }

    @Override
    public Storage.Shard shard() {
      return null;
    }

    @Override
    public long position() { return index; }

    @Override
    public long size() {
      return values.length;
    }
  }

  private static final class ArrayKeyScanner implements Storage.KeyScanner<Concept> {
    private final Concept[] values;
    private final List<Concept> written = new ArrayList<>();
    private int index;

    private ArrayKeyScanner(Concept... values) {
      this.values = values;
    }

    @Override
    public org.integratedmodelling.klab.api.data.mediation.classification.DataKey key() {
      return null;
    }

    @Override
    public Concept get() {
      return values[index++];
    }

    @Override
    public Concept peek() {
      return values[index];
    }

    @Override
    public void add(Concept value) {
      written.add(value);
      index++;
    }

    @Override
    public boolean hasNext() {
      return index < values.length;
    }

    @Override
    public long nextLong() {
      return index++;
    }

    @Override
    public Storage.Shard shard() {
      return null;
    }

    @Override
    public long position() { return index; }

    @Override
    public long size() {
      return values.length;
    }
  }
}
