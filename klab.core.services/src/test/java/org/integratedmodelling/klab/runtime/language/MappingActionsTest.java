package org.integratedmodelling.klab.runtime.language;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.integratedmodelling.klab.api.services.resources.MappingProjection.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.lang.ContextualizableImpl;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.kim.KimLookupTable;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resources.MappingProjection;
import org.integratedmodelling.klab.runtime.computation.CompiledValueMapping;
import org.junit.jupiter.api.*;

class MappingActionsTest {
  static final String URN = "atlas:stats:lab:legend#profile=summer";
  private final ContextScope scope = mock(ContextScope.class);
  private final ResourcesService owner = mock(ResourcesService.class);
  private final Reasoner reasoner = mock(Reasoner.class);
  private final Reasoner.Capabilities caps = mock(Reasoner.Capabilities.class);
  private final Model model = mock(Model.class);
  private final Observable output = mock(Observable.class);
  private final ContextualizableImpl action = new ContextualizableImpl();
  private final AtomicInteger reads = new AtomicInteger(), checks = new AtomicInteger();
  private String revision = "r1";

  private static Observable port(String name, Artifact.Type type) {
    var port = mock(Observable.class);
    when(port.getStatedName()).thenReturn(name);
    when(port.getArtifactType()).thenReturn(type);
    return port;
  }
  private static Cell literal(String value) { return new Cell(value,false); }
  private static final Cell ANY = new Cell(null,true);

  @BeforeEach void setup() {
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(scope.getService(ResourcesService.class)).thenReturn(owner);
    when(reasoner.capabilities(scope)).thenReturn(caps);
    when(caps.getSemanticContentFingerprint()).thenReturn("world1");
    when(model.getObservables()).thenReturn(List.of(output));
    when(model.getComputation()).thenReturn(List.of(action));
    when(owner.readMapping(any(),same(scope))).thenAnswer(call -> {
      Request q = call.getArgument(0);
      var columns = q.role()==Role.CODES
          ? List.of(new Column("code",Kind.INTEGER),new Column("concept",Kind.TEXT),new Column("color",Kind.TEXT))
          : List.of(new Column("cover",Kind.TEXT),new Column("zone",Kind.INTEGER),
              new Column("score",Kind.NUMBER),new Column("note",Kind.TEXT));
      List<List<Cell>> rows;
      if (q.expectedRevision()!=null) {
        checks.incrementAndGet();
        rows = List.of();
      } else {
        reads.incrementAndGet();
        rows = q.role()==Role.CODES ? List.of(
            List.of(literal("10"),literal("cover:Forest"),literal("#228b22")),
            List.of(literal("11"),literal("cover:Forest"),literal("#228b22")),
            List.of(literal("20"),literal("cover:Water"),literal("#3366cc")))
            : List.of(List.of(literal("forest"),literal("1"),literal("0.9"),literal("wet")),
                List.of(literal("forest"),literal("2"),literal("0.6"),literal("dry")),
                List.of(ANY,ANY,literal("0.1"),literal("default")));
      }
      return new MappingProjection(1,q.invocation(),q.role(),revision,
          q.role()==Role.CODES?"cover:CoverType":null,columns,rows,Map.of());
    });
  }

  private Concept predicate(String urn) {
    var concept = mock(Concept.class);
    when(concept.getUrn()).thenReturn(urn);
    when(concept.is(SemanticType.PREDICATE)).thenReturn(true);
    when(reasoner.resolveConcept(urn)).thenReturn(concept);
    return concept;
  }

  @Test
  @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "mapping.scale", matches = "true")
  void resourceScale() throws Exception {
    var root = predicate("cover:CoverType");
    var forest = predicate("cover:Forest");
    var water = predicate("cover:Water");
    var semantics = mock(Concept.class);
    when(semantics.is(SemanticType.CLASS)).thenReturn(true);
    when(output.getSemantics()).thenReturn(semantics);
    when(output.getArtifactType()).thenReturn(Artifact.Type.CONCEPT);
    when(reasoner.describedType(semantics)).thenReturn(root);
    when(reasoner.is(forest,root)).thenReturn(true);
    when(reasoner.is(water,root)).thenReturn(true);
    var code = port("code",Artifact.Type.NUMBER);
    when(model.getDependencies()).thenReturn(List.of(code));
    action.setMappingReference(new Reference(Role.CODES,URN,List.of()));
    var scores = mock(Model.class);
    var inputs = List.of(port("cover",Artifact.Type.TEXT),port("zone",Artifact.Type.NUMBER));
    var score = port("score",Artifact.Type.NUMBER);
    when(scores.getObservables()).thenReturn(List.of(score));
    when(scores.getDependencies()).thenReturn(inputs);
    var lut = new ContextualizableImpl();
    lut.setMappingReference(new Reference(Role.LOOKUP,"atlas:stats:lab:scores",List.of("cover","zone","?","*")));
    when(scores.getComputation()).thenReturn(List.of(lut));
    var json = JacksonConfiguration.newObjectMapper();
    for (int n : List.of(100,1000000)) {
      var times = new double[4];
      int bytes = 0;
      for (int trial=0;trial<4;trial++) {
        reads.set(0);
        checks.set(0);
        clearInvocations(reasoner);
        var binder = new MappingActions();
        long start = System.nanoTime();
        var c = binder.bind(model,action,scope);
        var l = binder.bind(scores,lut,scope);
        MappingActions.verify(c,scope);
        MappingActions.verify(l,scope);
        var a = CompiledValueMapping.compile((Codelist)c.getParameters().get("codelist"),
            c.getParameters().get("accordingTo").toString(),scope);
        var b = CompiledValueMapping.compile((KimLookupTable)l.getParameters().get("lookupTable"),scope);
        int matched = 0;
        for (int i=0;i<n;i++) {
          if (a.lookup(new Object[]{i%2==0?10:20}, scope)==forest) matched++;
          if (Double.valueOf(.6).equals(b.lookup(new Object[]{"forest",i%2+1},scope))) matched++;
        }
        times[trial]=(System.nanoTime()-start)/1e6;
        bytes = json.writeValueAsBytes(c).length + json.writeValueAsBytes(l).length;
        assertEquals(n,matched);
        assertEquals(2,reads.get());
        assertEquals(2,checks.get());
        verify(reasoner,times(4)).resolveConcept(anyString());
        verify(reasoner,times(2)).is(any(),any());
      }
      java.util.Arrays.sort(times,1,4);
      System.out.println("Resource mapping scale " + n + " plan bytes " + bytes
          + " cold and sorted warm ms " + java.util.Arrays.toString(times));
    }
  }

  @Test void categoryBindingIsPinnedAndPortable() throws Exception {
    var root = predicate("cover:CoverType");
    var forest = predicate("cover:Forest");
    var water = predicate("cover:Water");
    var semantics = mock(Concept.class);
    when(semantics.is(SemanticType.CLASS)).thenReturn(true);
    when(output.getSemantics()).thenReturn(semantics);
    when(output.getArtifactType()).thenReturn(Artifact.Type.CONCEPT);
    when(reasoner.describedType(semantics)).thenReturn(root);
    when(reasoner.is(forest,root)).thenReturn(true);
    when(reasoner.is(water,root)).thenReturn(true);
    var code = port("code",Artifact.Type.NUMBER);
    when(model.getDependencies()).thenReturn(List.of(code));
    action.setMappingReference(new Reference(Role.CODES,URN,List.of()));
    ServiceCall call;
    try (var session = ModelValidationGate.openSession()) {
      call = ModelValidationGate.mappingCall(model,action,scope);
      for (int i=0;i<100;i++) assertSame(call, ModelValidationGate.mappingCall(model,action,scope));
    }
    assertEquals(1,reads.get());
    verify(reasoner,times(2)).resolveConcept(anyString());
    verify(reasoner,times(2)).is(any(),any());
    var json = JacksonConfiguration.newObjectMapper();
    var restored = json.readValue(json.writeValueAsBytes(call),ServiceCall.class);
    MappingActions.verify(restored,scope);
    assertEquals(1,checks.get());
    assertEquals("code",restored.getParameters().get("mappingInput"));
    assertTrue(restored.getParameters().get("mappingPalette").toString().contains("cover:Water"));
    var compiled = CompiledValueMapping.compile((Codelist)restored.getParameters().get("codelist"),
        restored.getParameters().get("accordingTo").toString(),scope);
    for (int i=0;i<100;i++) assertSame(forest,compiled.lookup(new Object[]{10.0},scope));
    assertSame(water,compiled.lookup(new Object[]{20},scope));
    assertNull(compiled.lookup(new Object[]{11.125},scope));
    assertNull(compiled.lookup(new Object[]{30},scope));
    verify(reasoner,times(4)).resolveConcept(anyString());
    assertEquals(1,reads.get());
    revision="r2";
    assertThrows(RuntimeException.class, () -> MappingActions.verify(restored,scope));
    revision="r1";
    when(caps.getSemanticContentFingerprint()).thenReturn("world2");
    assertThrows(RuntimeException.class, () -> MappingActions.verify(restored,scope));
    when(root.getUrn()).thenReturn("cover:Other");
    assertThrows(RuntimeException.class, () -> ModelValidationGate.mappingCall(model,action,scope));
    when(root.getUrn()).thenReturn("cover:CoverType");
    when(reasoner.is(water,root)).thenReturn(false);
    assertThrows(RuntimeException.class, () -> ModelValidationGate.mappingCall(model,action,scope));
  }

  @Test void partialWildcardShadowsSpecificRowAndMissingResultsFail() {
    var ref = new Reference(Role.LOOKUP,URN,List.of("cover","zone","?","*"));
    action.setMappingReference(ref);
    var cover = port("cover",Artifact.Type.TEXT);
    var zone = port("zone",Artifact.Type.NUMBER);
    when(model.getDependencies()).thenReturn(List.of(cover,zone));
    when(output.getArtifactType()).thenReturn(Artifact.Type.NUMBER);
    var q = new Request(URN,Role.LOOKUP,null);
    var source = owner.readMapping(q,scope);
    var rows = new java.util.ArrayList<>(source.rows());
    rows.set(0,List.of(literal("forest"),ANY,literal("1.0"),literal("any zone")));
    doAnswer(i -> new MappingProjection(1,q.invocation(),q.role(),revision,null,source.columns(),rows,Map.of()))
        .when(owner).readMapping(q,scope);
    var call = new MappingActions().bind(model,action,scope);
    verify(scope).warn("Shadowed lookup rule at row 2");
    var compiled = CompiledValueMapping.compile((KimLookupTable)call.getParameters().get("lookupTable"),scope);
    assertEquals(1.0,compiled.lookup(new Object[]{"forest",2},scope));
    for (var missing : List.of(ANY,new Cell(null,false))) {
      rows.set(0,List.of(literal("forest"),ANY,missing,literal("bad result")));
      assertThrows(RuntimeException.class, () -> new MappingActions().bind(model,action,scope));
    }
    rows.set(0,List.of(new Cell(null,false),ANY,literal("1.0"),literal("missing input")));
    assertThrows(RuntimeException.class, () -> new MappingActions().bind(model,action,scope));
  }

  @Test void classifierColumnsSurviveTransportWithoutReasoningInTheLoop() throws Exception {
    var forest = predicate("cover:Forest");
    var other = predicate("cover:Other");
    var columns = List.of(new Column("cover",Kind.CONCEPT),new Column("band",Kind.INTERVAL),
        new Column("score",Kind.INTEGER));
    doAnswer(call -> {
      Request q = call.getArgument(0);
      return new MappingProjection(2,q.invocation(),q.role(),revision,null,columns,
          q.expectedRevision()!=null ? List.of() : List.of(
              List.of(literal("cover:Forest"),literal("[0,5)"),literal("1")),
              List.of(literal("cover:Forest"),literal("[5,10]"),literal("2")),
              List.of(ANY,ANY,literal("3"))),Map.of());
    }).when(owner).readMapping(any(),same(scope));
    action.setMappingReference(new Reference(Role.LOOKUP,URN,List.of("cover","age","?")));
    var cover = port("cover",Artifact.Type.CONCEPT);
    var age = port("age",Artifact.Type.NUMBER);
    when(model.getDependencies()).thenReturn(List.of(cover,age));
    when(output.getArtifactType()).thenReturn(Artifact.Type.NUMBER);
    var binder = new MappingActions();
    var call = binder.bind(model,action,scope);
    for (int i=0;i<100;i++) assertSame(call,binder.bind(model,action,scope));
    var json = JacksonConfiguration.newObjectMapper();
    var restored = json.readValue(json.writeValueAsBytes(call),ServiceCall.class);
    MappingActions.verify(restored,scope);
    var compiled = CompiledValueMapping.compile((KimLookupTable)restored.getParameters().get("lookupTable"),scope);
    for (int i=0;i<1000;i++)
      assertEquals(i<5 ? 1.0 : i<=10 ? 2.0 : 3.0,compiled.lookup(new Object[]{forest,i},scope));
    assertEquals(3.0,compiled.lookup(new Object[]{other,1},scope));
    verify(reasoner).resolveConcept("cover:Forest");
    verify(reasoner,never()).is(any(Concept.class),any(Concept.class));
    verify(owner,times(2)).readMapping(any(),same(scope));
    when(caps.getSemanticContentFingerprint()).thenReturn("world2");
    assertThrows(RuntimeException.class, () -> MappingActions.verify(restored,scope));
    action.setMappingReference(new Reference(Role.LOOKUP,URN,List.of("cover","?","*")));
    assertThrows(RuntimeException.class, () -> binder.bind(model,action,scope));
  }

  @Test void classifierRollbackLeavesOrdinaryLookupsUsableAndRejectsAnOldProof() {
    var key = "klab.mapping.classifiers.enabled";
    var saved = System.setProperty(key,"false");
    var call = new org.integratedmodelling.common.lang.ServiceCallImpl("lookup",
        "mappingUrn",URN,"mappingRole","LOOKUP","mappingRevision","r1","mappingVersion",2);
    try {
      assertThrows(org.integratedmodelling.klab.api.exceptions.KlabValidationException.class,
          () -> MappingActions.verify(call,scope));
      assertEquals(0,checks.get());
      call.getParameters().remove("mappingVersion");
      MappingActions.verify(call,scope);
      assertEquals(1,checks.get());
      System.setProperty(key,"true");
      call.getParameters().put("mappingVersion",2);
      assertThrows(org.integratedmodelling.klab.api.exceptions.KlabValidationException.class,
          () -> MappingActions.verify(call,scope));
      assertEquals(2,checks.get());
    } finally {
      if (saved==null) System.clearProperty(key); else System.setProperty(key,saved);
    }
  }

  @Test void resourceMappingRolloutCanBeStoppedBeforeAccess() {
    var key = "klab.mapping.resources.enabled";
    var saved = System.setProperty(key,"false");
    try {
      assertThrows(org.integratedmodelling.klab.api.exceptions.KlabValidationException.class,
          () -> new MappingActions().bind(model,action,scope));
      verifyNoInteractions(owner);
    } finally {
      if (saved==null) System.clearProperty(key); else System.setProperty(key,saved);
    }
  }

  @Test void lookupRetainsOrderIgnoredColumnAndModelTypes() throws Exception {
    action.setMappingReference(new Reference(Role.LOOKUP,URN,List.of("cover","zone","?","*")));
    var cover = port("cover",Artifact.Type.TEXT);
    var zone = port("zone",Artifact.Type.NUMBER);
    when(model.getDependencies()).thenReturn(List.of(zone,cover));
    when(output.getArtifactType()).thenReturn(Artifact.Type.NUMBER);
    var binder = new MappingActions();
    var call = binder.bind(model,action,scope);
    var json = JacksonConfiguration.newObjectMapper();
    var restored = json.readValue(json.writeValueAsBytes(call), ServiceCall.class);
    var lookup = (KimLookupTable)restored.getParameters().get("lookupTable");
    assertEquals(4,lookup.getTable().getHeaders().size());
    var compiled = CompiledValueMapping.compile(lookup,scope);
    assertEquals(List.of("cover","zone"),compiled.inputNames());
    assertEquals(.6,compiled.lookup(new Object[]{"forest",2},scope));
    assertEquals(.1,compiled.lookup(new Object[]{"other",1},scope));
    assertEquals(Double.NaN,compiled.lookup(new Object[]{"other",Double.NaN},scope));
    when(zone.getArtifactType()).thenReturn(Artifact.Type.TEXT);
    assertThrows(RuntimeException.class, () -> binder.bind(model,action,scope));
    when(zone.getArtifactType()).thenReturn(Artifact.Type.NUMBER);
    when(output.getArtifactType()).thenReturn(Artifact.Type.BOOLEAN);
    assertThrows(RuntimeException.class, () -> binder.bind(model,action,scope));
    assertEquals(1,reads.get());
    verifyNoInteractions(reasoner);
  }
}
