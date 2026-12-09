package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult.*;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.kactors.AgentScope;
import org.integratedmodelling.klab.runtime.language.LanguageAdapter;
import org.integratedmodelling.klab.runtime.libraries.CoreActorLibrary;
import org.integratedmodelling.klab.runtime.table.ObservationTableProcessor;
import org.integratedmodelling.languages.KimStandaloneSetup;
import org.integratedmodelling.languages.NamespaceSyntaxImpl;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.kim.Model;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ObservationTableExecutionTest {
  private static final IParser PARSER =
      new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);

  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  static KimSymbolDefinition definition(String source) throws Exception {
    return definition(source, java.util.Map.of());
  }

  static KimSymbolDefinition definition(String source, java.util.Map<String, SemanticSyntax.Type> types) throws Exception {
    var parsed = PARSER.parse(new StringReader(source));
    for (var error : parsed.getSyntaxErrors())
      fail("k.IM line " + error.getStartLine() + " at '" + error.getText() + "': "
          + error.getSyntaxErrorMessage().getMessage());
    var validation = new BasicObservableValidationScope() {
      @Override public ConceptDescriptor getConceptDescriptor(String urn) {
        var parts = urn.split(":");
        return new ConceptDescriptor(parts[0], parts[1], types.getOrDefault(urn, SemanticSyntax.Type.LENGTH),
            urn, "fixture", false, false);
      }
    };
    var syntax = new NamespaceSyntaxImpl((Model) parsed.getRootASTElement(), validation) {
      @Override protected void logWarning(ParsedObject p, EObject o, EStructuralFeature f, String message) {}
      @Override protected void logError(ParsedObject p, EObject o, EStructuralFeature f, String message) { fail(message); }
    };
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(syntax, "reports", new ArrayList<>(), 1);
    var symbol = (KimSymbolDefinition) namespace.getStatements().getFirst();
    var mapper = JacksonConfiguration.newObjectMapper();
    return mapper.readValue(mapper.writeValueAsBytes(symbol), KimSymbolDefinition.class);
  }

  static String example() throws Exception {
    try (var stream = ObservationTableExecutionTest.class.getResourceAsStream("/tables/elevation_counts.kim")) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  static ObservationImpl bind(ConformantScanTest.Fixture fixture, KimSymbolDefinition definition, Storage storage) {
    var source = (ObservationImpl) fixture.storage.temporalOwner();
    source.setId(42);
    source.setResolvedCoverage(1);
    when(fixture.scope.getId()).thenReturn("twin");
    when(fixture.scope.getCurrentTransaction()).thenReturn(null);
    when(fixture.scope.getResolutionCycleBinding()).thenReturn(null);
    when(fixture.scope.getContextObservation()).thenReturn(source);
    when(fixture.scope.getConstraint(ResolutionConstraint.Type.Geometry,
        org.integratedmodelling.klab.api.geometry.Geometry.class)).thenReturn(source.getGeometry());
    when(fixture.scope.getObservation(42L)).thenReturn(source);
    var resources = mock(ResourcesService.class);
    doReturn(resources).when(fixture.scope).getService(ResourcesService.class);
    when(resources.retrieve(definition.getUrn(), KimSymbolDefinition.class, fixture.scope)).thenReturn(definition);
    var reasoner = mock(Reasoner.class);
    doReturn(reasoner).when(fixture.scope).getService(Reasoner.class);
    when(reasoner.declareObservable(any(KimObservable.class))).thenReturn(source.getObservable());
    when(fixture.scope.getDigitalTwin().getStorageManager().getStorage(source)).thenReturn(storage);
    return source;
  }

  static void overwrite(ConformantScanTest.Fixture f, double... values) {
    var event = Scheduler.Event.initialization();
    int index = 0;
    for (var writer : f.storage.partitionWriters(event, f.strategy, f.storage.writeLayout(event))) {
      var cursor = (Storage.DoubleScanner) writer.get();
      while (cursor.hasNext()) cursor.add(values[index++]);
      f.storage.finalizeRun(cursor);
    }
    assertEquals(values.length, index);
  }

  private static Cell at(View view, int row, int column) {
    return view.cells().stream().filter(c -> c.row() == row && c.column() == column).findFirst().orElseThrow();
  }

  @Test void namedModelIncludesNestedFiltersAllocationsAndObjectInputsOnce() throws Exception {
    var def = definition("""
        namespace reports.terrain;
        define table regional as {
          version: 1
          inputs: { a: {{ geography:Elevation in m }} again: {{ geography:Elevation in m }}
                    region: {{ each earth:Region }} fraction: {{ test:Fraction }}
                    mask: {{ test:Mask }} unused: {{ test:Unused }} }
          dimensions: { zones: { objects: "region" } maskdim: { categories: "mask" }
            split: { allocate: ({ id: "local", fraction: "fraction" }, { id: "other", remainder: true }) } }
          measures: { avg: { op: "mean" source: "a" weight: "sample" }
            n: { op: "count", source: "again", where: ({ dim: "maskdim", keys: (1) }) }
            pct: { op: "share" of: "n" over: "row" } }
          rows: ({ id: "group", children: ({ id: "zone", by: "zones" }) })
          cells: ({ id: "mean", value: "avg" }
                  { id: "child", table: { columns: ("split") cells: ({ id: "pct", value: "pct" }) } })
        };
        """);
    var model = new org.integratedmodelling.common.services.client.engine.TableModel(def);
    assertEquals(def.getUrn(), model.model().getUrn());
    assertEquals(4, model.model().getDependencies().size());
    assertEquals(List.of(List.of("a", "again"), List.of("fraction"), List.of("mask"), List.of("region")),
        model.ports().stream().map(p -> p.aliases()).toList());
    var mapper = JacksonConfiguration.newObjectMapper();
    var constraint = org.integratedmodelling.common.services.client.engine.TableObservation.constraint(model.model());
    var payload = mapper.writeValueAsBytes(constraint);
    var restored = mapper.readValue(payload, ResolutionConstraint.class)
        .payload(org.integratedmodelling.klab.api.lang.kim.KimModel.class).getFirst();
    assertTrue(model.matches(restored));
    ((org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl) restored).setDependencies(List.of());
    assertFalse(model.matches(restored));
    System.out.printf("table model constraint ports=%d bytes=%d%n", model.ports().size(), payload.length);
  }

  @Test void oneAlignedReadPerPortForNestedMeasureAndRetriesWholeVector() throws Exception {
    String sourceText;
    try (var stream = getClass().getResourceAsStream("/tables/dependency_counts.kim")) {
      sourceText = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
    var def = definition(sourceText);
    try (var primary = fourCells(); var secondary = new ConformantScanTest.Fixture(2, Storage.Type.DOUBLE,
        Data.FillCurve.D2_YX, ConformantScanTest.grid(2, 2, 0, 2, 0, 2))) {
      var firstStorage = spy(primary.storage);
      var secondStorage = spy(secondary.storage);
      var first = bind(primary, def, firstStorage);
      var second = (ObservationImpl) secondary.storage.temporalOwner();
      second.setId(43);
      second.setUrn("test:secondary");
      second.setResolvedCoverage(1);
      ((org.integratedmodelling.common.knowledge.ObservableImpl)second.getObservable()).setUrn("test:slope");
      when(primary.scope.getObservation(43L)).thenReturn(second);
      when(primary.scope.getDigitalTwin().getStorageManager().getStorage(second)).thenReturn(secondStorage);
      var reasoner = primary.scope.getService(Reasoner.class);
      when(reasoner.declareObservable(any())).thenAnswer(call -> ((KimObservable) call.getArgument(0))
          .getUrn().contains("Slope") ? second.getObservable() : first.getObservable());
      overwrite(primary, 400, Double.NaN, 500, 700);
      overwrite(secondary, 1, Double.NaN, 2, 3);
      // The first complete acquisition races the second port. Neither the old lease nor a partial count survives.
      doThrow(new org.integratedmodelling.klab.api.data.StorageScan.StalePlanException("write"))
          .doCallRealMethod().when(secondStorage).open(any());
      var result = ObservationTableProcessor.prepare(def.getUrn(), primary.scope)
          .compute(List.of(first, second), primary.scope, () -> false, 99);
      assertEquals(99, result.planId());
      assertEquals(List.of(42L,43L), result.inputs().stream().map(Input::observationId).toList());
      assertEquals(List.of("elevation","height"), result.inputs().getFirst().aliases());
      assertEquals(4, result.locations());
      assertEquals(3L, result.root().cells().get(result.root().cells().size()-2).scalar().integerValue());
      verify(firstStorage, times(2)).plan(any());
      verify(secondStorage, times(2)).plan(any());
      verify(firstStorage, times(2)).open(any());
      verify(secondStorage, times(2)).open(any());
      overwrite(primary, 0, 1, 2, 3);
    }
  }

  private static ConformantScanTest.Fixture fourCells() {
    return new ConformantScanTest.Fixture(1, Storage.Type.DOUBLE, Data.FillCurve.D2_XY,
        ConformantScanTest.grid(2, 2, 0, 2, 0, 2));
  }

  @Test void compilePublishedDefinitionAndReturnNestedSnapshotThroughTheContextActor() throws Exception {
    var definition = definition(example());
    CoreActorLibrary.Table handle;
    try (var f = fourCells()) {
      overwrite(f, 400, 500, 1500, Double.NaN);
      var storage = spy(f.storage);
      var source = bind(f, definition, storage);
      var actorScope = mock(AgentScope.class, RETURNS_DEEP_STUBS);
      when(actorScope.getAgent().getName()).thenReturn("table-fixture");
      when(actorScope.getAgent().sendToConsole(any(), anyString())).thenReturn(true);
      var runtime = f.scope.getService(RuntimeService.class);
      doReturn(f.scope).when(f.scope).withResolutionConstraints(any(ResolutionConstraint[].class));
      var submission = new CompletableFuture<Observation>();
      doReturn(submission).when(runtime).submit(any(), same(f.scope));
      var options = Metadata.create("print", true);
      var future = new CoreActorLibrary.Context(f.scope).table(actorScope, definition.getUrn(), options);
      assertEquals(true, options.get("print"));
      assertFalse(future.isDone());
      var target = org.mockito.ArgumentCaptor.forClass(Observation.class);
      verify(runtime).submit(target.capture(), same(f.scope));
      assertTrue(org.integratedmodelling.common.services.client.engine.TableObservation.isTable(target.getValue().getObservable()));
      assertEquals(org.integratedmodelling.klab.api.provenance.Activity.Type.ACKNOWLEDGEMENT,
          org.integratedmodelling.klab.api.provenance.Activity.Type.forContextualization(target.getValue().getObservable().getContextualization()));
      var constraints = org.mockito.ArgumentCaptor.forClass(ResolutionConstraint[].class);
      verify(f.scope).withResolutionConstraints(constraints.capture());
      assertTrue(java.util.Arrays.stream(constraints.getValue()).anyMatch(c -> c.getType() == ResolutionConstraint.Type.Model
          && new org.integratedmodelling.common.services.client.engine.TableModel(definition).matches(
              c.payload(org.integratedmodelling.klab.api.lang.kim.KimModel.class).getFirst())));
      verify(f.scope.getDigitalTwin().getKnowledgeGraph()).requireAgent("table-fixture");
      verify(storage, never()).open(any());
      var resolved = (ObservationImpl) target.getValue();
      resolved.setId(83);
      resolved.setResolvedCoverage(1);
      when(runtime.readTable(83, f.scope)).thenAnswer(ignored -> CompletableFuture.completedFuture(
          ObservationTableProcessor.prepare(definition.getUrn(), f.scope).compute(source, f.scope, () -> false)));
      submission.complete(resolved);
      handle = future.get(10, java.util.concurrent.TimeUnit.SECONDS);
      verify(actorScope.getAgent()).sendToConsole(RuntimeAgent.ConsoleMessageType.STDOUT,
          handle.markdown() + System.lineSeparator());
      verify(storage, times(1)).plan(any());
      verify(storage, times(1)).open(any());
      var literal = org.mockito.ArgumentCaptor.forClass(KimObservable.class);
      verify(f.scope.getService(Reasoner.class)).declareObservable(literal.capture());
      assertEquals("m", literal.getValue().getUnit());
      verify(f.scope.getService(ResourcesService.class), times(2)).retrieve(definition.getUrn(), KimSymbolDefinition.class, f.scope);
      var result = handle.result();
      assertEquals(4, result.locations());
      assertEquals(3, result.validLocations());
      assertEquals(42, result.sourceId());
      assertEquals("twin", result.contextId());
      assertFalse(result.sourceRevision().isBlank());
      assertEquals(Scheduler.Event.Type.INITIALIZATION, result.slice().type());
      var root = result.root();
      assertEquals(List.of("Low", "Upper", "Missing", "All"), root.rows().stream().map(Header::title).toList());
      assertEquals(12, root.cells().size());
      assertEquals(2L, at(root, 1, 0).scalar().integerValue());
      assertEquals(1, at(root, 2, 0).scalar().valid());
      assertEquals(0L, at(root, 2, 1).scalar().integerValue());
      assertEquals(0, at(root, 2, 1).scalar().valid());
      assertEquals(1, at(root, 2, 1).scalar().eligible());
      assertEquals(Status.VALUE, at(root, 2, 1).scalar().status());
      var upper = at(root, 1, 2).table();
      assertEquals(2, upper.columns().get(1).span());
      assertTrue(upper.columns().getLast().total());
      assertEquals("% of row", upper.columns().getFirst().children().get(1).subtitle());
      assertEquals(Status.EMPTY, at(upper, 0, 0).scalar().status());
      assertEquals(1L, at(upper, 0, 2).scalar().integerValue());
      assertEquals(1L, at(upper, 0, 4).scalar().integerValue());
      assertEquals(50.0, at(upper, 0, 3).scalar().realValue());
      assertEquals(100.0, at(upper, 0, 7).scalar().realValue());
      assertEquals(3L, at(at(root, 3, 2).table(), 0, 6).scalar().integerValue());
      assertEquals(Status.EMPTY, at(at(root, 2, 2).table(), 0, 7).scalar().status());
      var mapper = JacksonConfiguration.newObjectMapper();
      byte[] payload = mapper.writeValueAsBytes(result);
      assertEquals(result, mapper.readValue(payload, ObservationTableResult.class));
      System.out.printf("table fixture definitionJsonBytes=%d resultJsonBytes=%d%n",
          mapper.writeValueAsBytes(definition).length, payload.length);
    }
    assertTrue(handle.markdown().contains("| Upper | 2 | 2 | Detail 2 |"));
    assertTrue(handle.markdown().contains("### Detail 2 (Upper / Bands) — Distribution"));
    assertTrue(handle.csv().contains("/rows/~1level~011/columns/~1detail,/,/band~11/pct,pct,50.0,%,VALUE,1,1\r\n"), handle::csv);
    var console = mock(RuntimeAgent.Scope.class);
    var agent = mock(RuntimeAgent.class);
    when(console.getAgent()).thenReturn(agent);
    when(agent.sendToConsole(any(), anyString())).thenReturn(true);
    handle.print(console);
    verify(agent).sendToConsole(RuntimeAgent.ConsoleMessageType.STDOUT, handle.markdown() + System.lineSeparator());
  }

  @Test void rejectsUnsupportedClausesBeforeResolutionAndReleasesPinnedScanOnCancellation() throws Exception {
    try (var f = fourCells()) {
      var invalid = definition(example().replace("version: 1", "version: 1 refresh: \"on_commit\""));
      var storage = spy(f.storage);
      bind(f, invalid, storage);
      assertTrue(assertThrows(IllegalArgumentException.class,
          () -> ObservationTableProcessor.prepare(invalid.getUrn(), f.scope)).getMessage().contains("refresh"));
      verify(f.scope.getService(Reasoner.class), never()).declareObservable(any());
      verify(storage, never()).plan(any());
      var ok = definition(example());
      var source = bind(f, ok, storage);
      var processor = ObservationTableProcessor.prepare(ok.getUrn(), f.scope);
      var polls = new AtomicInteger();
      assertThrows(CancellationException.class, () -> processor.compute(source, f.scope, () -> polls.incrementAndGet() == 3));
      verify(storage).open(any());
      overwrite(f, 0, 1, 2, 3);
      assertEquals(4, processor.compute(source, f.scope, () -> false).validLocations());
    }
  }

  @Test void aDetachedQueryUsesItsAuthorizedDurableSourceAndEachRequestPinsOneRevision() throws Exception {
    var def = definition(example().replace("cuts: (500, 1500)", "missing: \"bucket\", cuts: (500, 1500)"));
    try (var f = fourCells()) {
      overwrite(f, 400, 500, 1500, Double.NaN);
      var source = bind(f, def, f.storage);
      var query = new ObservationImpl();
      query.setId(Observation.QUERY_ID);
      query.setObservable(source.getObservable());
      query.setGeometry(source.getGeometry());
      query.setResolvedCoverage(1);
      query.getMetadata().put(Metadata.IM_QUERY_SOURCE_IDS, List.of(42L));
      var processor = ObservationTableProcessor.prepare(def.getUrn(), f.scope);
      var first = processor.compute(query, f.scope, () -> false);
      var missing = at(at(first.root(), 2, 2).table(), 0, 7).scalar();
      assertEquals(Status.UNDEFINED, missing.status());
      assertNull(missing.realValue());
      assertEquals(1, missing.eligible());
      overwrite(f, 400, 500, 1500, 1501);
      var second = processor.compute(query, f.scope, () -> false);
      assertNotEquals(first.sourceRevision(), second.sourceRevision());
      assertEquals(3, first.validLocations());
      assertEquals(4, second.validLocations());
      query.setGeometry(org.integratedmodelling.klab.api.geometry.Geometry.create(
          ConformantScanTest.grid(1, 1, 0, 1, 0, 1)));
      assertThrows(IllegalArgumentException.class, () -> processor.compute(query, f.scope, () -> false));
      query.getMetadata().put(Metadata.IM_QUERY_SOURCE_IDS, List.of(42L, 43L));
      assertThrows(IllegalArgumentException.class, () -> processor.compute(query, f.scope, () -> false));
    }
  }

  @Test void failedOrCancelledDependencyNeverOpensStorageOrReturnsAHandle() throws Exception {
    var def = definition(example());
    try (var f = fourCells()) {
      var storage = spy(f.storage);
      bind(f, def, storage);
      var actorScope = mock(AgentScope.class, RETURNS_DEEP_STUBS);
      var runtime = f.scope.getService(RuntimeService.class);
      doReturn(f.scope).when(f.scope).withResolutionConstraints(any(ResolutionConstraint[].class));
      var context = new CoreActorLibrary.Context(f.scope);
      doReturn(CompletableFuture.completedFuture(Observation.empty())).when(runtime).submit(any(), same(f.scope));
      var failure = assertThrows(CompletionException.class,
          () -> context.table(actorScope, def.getUrn(), Metadata.create()).join());
      assertInstanceOf(IllegalArgumentException.class, failure.getCause());
      var dependency = new CompletableFuture<Observation>();
      doReturn(dependency).when(runtime).submit(any(), same(f.scope));
      var cancelled = context.table(actorScope, def.getUrn(), Metadata.create());
      assertTrue(cancelled.cancel(false));
      assertTrue(dependency.isCancelled());
      verify(storage, never()).open(any());
      when(f.scope.getCurrentTransaction()).thenReturn(mock(DigitalTwin.Transaction.class));
      assertThrows(IllegalStateException.class, () -> context.table(actorScope, def.getUrn(), Metadata.create()));
      verify(runtime, times(2)).submit(any(), same(f.scope));
    }
  }

  @Test void partitionedFloatAndIntegerCursorsPreserveCutBoundariesAndNativeValidity() throws Exception {
    var def = definition(example());
    int[] values = {400, 500, 1500, Integer.MIN_VALUE};
    for (var type : List.of(Storage.Type.FLOAT, Storage.Type.INTEGER)) {
      try (var f = new ConformantScanTest.Fixture(2, type, Data.FillCurve.D2_YX,
          ConformantScanTest.grid(2, 2, 0, 2, 0, 2))) {
        var event = Scheduler.Event.initialization();
        int n = 0;
        for (var factory : f.storage.partitionWriters(event, f.strategy, f.storage.writeLayout(event))) {
          var writer = factory.get();
          while (writer.hasNext()) {
            int value = values[n++];
            if (writer instanceof Storage.IntScanner ints) ints.add(value);
            else ((Storage.FloatScanner) writer).add(value == Integer.MIN_VALUE ? Float.NaN : value);
          }
          f.storage.finalizeRun(writer);
        }
        assertEquals(4, n);
        var source = bind(f, def, f.storage);
        var result = ObservationTableProcessor.prepare(def.getUrn(), f.scope).compute(source, f.scope, () -> false);
        var all = at(result.root(), 3, 2).table();
        // The native planned integer reader marks its full signed range valid. Float uses NaN.
        var counts = type == Storage.Type.INTEGER ? List.of(2L, 1L, 1L, 4L) : List.of(1L, 1L, 1L, 3L);
        assertEquals(counts.getLast(), result.validLocations());
        assertEquals(counts, all.cells().stream().filter(c -> c.field().equals("n"))
            .map(c -> c.scalar().integerValue()).toList());
      }
    }
  }

  @Test void rejectsExcessiveLayoutAndAmbiguousTimeBeforeStoragePlanning() throws Exception {
    String cuts = java.util.stream.IntStream.range(0, 128).mapToObj(Integer::toString)
        .collect(java.util.stream.Collectors.joining(", "));
    var large = definition("""
        namespace reports.terrain;
        define table too_large as {
          version: 1 inputs: { height: {{ geography:Elevation in m }} }
          dimensions: { band: { bins: "height", cuts: (%s) } }
          measures: { n: { op: "count" } }
          rows: ("band") columns: ("band") cells: ({ id: "n", value: "n" })
        };
        """.formatted(cuts));
    try (var f = fourCells()) {
      var storage = spy(f.storage);
      bind(f, large, storage);
      assertTrue(assertThrows(IllegalArgumentException.class,
          () -> ObservationTableProcessor.prepare(large.getUrn(), f.scope)).getMessage().contains("16384"));
      verify(f.scope.getService(Reasoner.class), never()).declareObservable(any());
      var ok = definition(example());
      var source = bind(f, ok, storage);
      var processor = ObservationTableProcessor.prepare(ok.getUrn(), f.scope);
      source.setGeometry(org.integratedmodelling.klab.api.geometry.Geometry.create(
          "T1(2){ttype=GRID,tstart=1000,tend=3000,tscope=1,tunit=SECOND}S2(2,2)"));
      assertTrue(assertThrows(IllegalArgumentException.class,
          () -> processor.compute(source, f.scope, () -> false)).getMessage().contains("temporal slice"));
      verify(storage, never()).plan(any());
    }
  }
}
