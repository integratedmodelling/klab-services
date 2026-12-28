package org.integratedmodelling.klab.runtime.libraries;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection;
import org.integratedmodelling.klab.runtime.kactors.TestCaseBase;
import org.integratedmodelling.klab.runtime.storage.StorageReads;

/**
 * Event boundary recording and deterministic native testcase functions.
 * Testcase permits are local to the owning runtime and context.
 */
@Library(
    name = "klab.tests.fixtures",
    description = "Native event boundary recording and permit-gated testcase operations")
public final class NativeTestFixtures {
  private static final String KEY = NativeTestFixtures.class.getName() + ".permit";
  static final String EVENT_START = "test.fixture:event-start";
  static final String EVENT_END = "test.fixture:event-end";

  private NativeTestFixtures() {}

  /** Local test barrier only. A remote twin cannot attest to completion of causal work. */
  public interface PendingResolution {
    void awaitPendingResolution();
  }

  @KlabFunction(
      name = "eventboundary",
      description = "Record the actual START and END callback instants on the event itself.",
      type = Artifact.Type.EVENT)
  public static void eventboundary(
      Data.Builder builder,
      @KlabFunction.Output(name = "self") Observation event,
      Scheduler.Event transition,
      TimeInstant instant,
      ContextScope scope) {
    var observed = transition.getEvent();
    var transaction = scope.getCurrentTransaction();
    if (transaction == null
        || observed == null
        || event.getId() <= 0
        || event.getId() != observed.getId())
      throw new IllegalStateException(
          "Boundary recording requires the event's own scheduled transaction");
    var key =
        switch (transition.getBoundary()) {
          case START -> {
            if (event.getMetadata().containsKey(EVENT_START)
                || event.getMetadata().containsKey(EVENT_END))
              throw new IllegalStateException("The event START callback already ran");
            yield EVENT_START;
          }
          case END -> {
            if (!event.getMetadata().containsKey(EVENT_START)
                || event.getMetadata().containsKey(EVENT_END))
              throw new IllegalStateException("The event END callback requires one earlier START");
            yield EVENT_END;
          }
          case NONE -> throw new IllegalStateException("Expected an individual event boundary");
        };
    transaction.afterRollback(() -> event.getMetadata().remove(key));
    builder.metadata(key, instant.getMilliseconds());
  }

  /** Deliberately not serializable, with no public constructor or bean accessors. */
  private static final class Permit implements AutoCloseable {
    final TestCaseBase.TestCaseScope owner;
    final Object agent;
    final DigitalTwin twin;
    final String context;
    final Map<String, AtomicLong> counts = new ConcurrentHashMap<>();
    final AtomicLong sequence = new AtomicLong();
    final Map<String, Map<String, Long>> classified = new ConcurrentHashMap<>();
    volatile boolean closed;

    Permit(TestCaseBase.TestCaseScope owner, ContextScope context) {
      this.owner = owner;
      this.agent = owner.getAgent();
      this.twin = context.getDigitalTwin();
      this.context = context.getId();
    }

    void add(String name, long value) {
      counts.computeIfAbsent(name, key -> new AtomicLong()).addAndGet(value);
    }

    @Override
    public synchronized void close() {
      closed = true;
    }
  }

  static boolean grant(RuntimeAgent.Scope caller, ContextScope context) {
    var test = caller(caller);
    if (!test.ownsContext(context)
        || !(context.getService(RuntimeService.class) instanceof RuntimeService.Testing)
        || test.getAgent() == null
        || "stopped".equals(test.getAgent().status()))
      throw new IllegalArgumentException(
          "Native fixtures require a live testcase-owned native digital twin");
    var previous = context.getData().get(KEY);
    if (previous instanceof Permit permit && !permit.closed)
      throw new IllegalStateException("Native fixtures already granted for this context");
    var permit = new Permit(test, context);
    context.getData().put(KEY, permit);
    test.disposeWith(() -> release(context, permit));
    return true;
  }

  static boolean clear(RuntimeAgent.Scope caller, ContextScope context) {
    var test = caller(caller);
    var permit = require(context);
    if (test.getAgent() != permit.agent || !test.ownsContext(context))
      throw new IllegalArgumentException("Native fixture permit belongs to another testcase");
    release(context, permit);
    return true;
  }

  static long count(RuntimeAgent.Scope caller, ContextScope context, String name) {
    var permit = evidencePermit(caller, context);
    if (!java.util.Set.of(
            "empty",
            "classifier",
            "prior",
            "consumer",
            "consumerMembers",
            "classification",
            "measured",
            "projected",
            "projectedMembers",
            "ordered",
            "discovery",
            "explained2",
            "characterized1",
            "characterized2",
            "cessation")
        .contains(name)) throw new IllegalArgumentException("Unknown native fixture counter");
    return permit.counts.getOrDefault(name, new AtomicLong()).get();
  }

  static void requireEvidenceAccess(RuntimeAgent.Scope caller, ContextScope context) {
    evidencePermit(caller, context);
  }

  private static Permit evidencePermit(RuntimeAgent.Scope caller, ContextScope context) {
    var test = caller(caller);
    var permit = require(context);
    if (test.getAgent() != permit.agent || !test.ownsContext(context))
      throw new IllegalArgumentException("Native fixture evidence belongs to another testcase");
    return permit;
  }

  private static TestCaseBase.TestCaseScope caller(RuntimeAgent.Scope caller) {
    if (!(caller instanceof TestCaseBase.TestCaseScope test) || test.isDone())
      throw new IllegalArgumentException("Native fixtures require an actual active testcase scope");
    return test;
  }

  private static Permit require(Scope scope) {
    if (!(scope instanceof ContextScope context)
        || context.isInterrupted()
        || !(context.getService(RuntimeService.class) instanceof RuntimeService.Testing)
        || !(context.getData().get(KEY) instanceof Permit permit)
        || permit.closed
        || permit.twin != context.getDigitalTwin()
        || !Objects.equals(permit.context, context.getId())
        || permit.owner.isDone()
        || permit.owner.getAgent() != permit.agent
        || !permit.owner.ownsContext(context)
        || "stopped".equals(permit.owner.getAgent().status()))
      throw new IllegalArgumentException("No live native testcase fixture permit");
    return permit;
  }

  private static void release(ContextScope context, Permit permit) {
    synchronized (permit) {
      permit.close();
      context.getData().remove(KEY, permit);
    }
  }

  /** Explicit testcase SETUP of an existing durable catalog, never an observation operation. */
  static boolean prepareCatalog(
      RuntimeAgent.Scope caller, ContextScope context, String definition) {
    var owner = caller(caller);
    var permit = require(context);
    synchronized (permit) {
      require(context);
      if (owner.getAgent() != permit.agent || !owner.ownsContext(context))
        throw new IllegalArgumentException("Native catalog setup belongs to another testcase");
      if (context.getCurrentTransaction() != null)
        throw new IllegalStateException(
            "Native catalog setup cannot run inside an observation transaction");
      var reasoner = context.getService(Reasoner.class);
      var concept = reasoner.resolveConcept(definition);
      if (concept == null
          || concept.isCollective()
          || concept.getQualifier() != null
          || concept.isAbstract()
          || concept.is(SemanticType.ABSTRACT)
          || concept.is(SemanticType.NOTHING)
          || !(concept.is(SemanticType.SUBJECT) || concept.is(SemanticType.AGENT))
          || concept.getUrn() == null
          || !concept.getUrn().matches("[a-z][a-z0-9_.]*:[A-Z][A-Za-z0-9_]*")
          || !reasoner.satisfiable(concept)
          || !concept.equals(reasoner.baseSubstantialType(concept, context)))
        throw new IllegalArgumentException(
            "Catalog setup requires a concrete singular native Subject or Agent concept");
      var runtime = context.getService(RuntimeService.class);
      final java.lang.reflect.Method method;
      try {
        // Core cannot depend on the Runtime implementation. This exact method is already public
        // on native Runtime; do not add a service endpoint or override Java accessibility.
        method =
            runtime
                .getClass()
                .getMethod("getCohortFor", Semantics.class, ContextScope.class, boolean.class);
        if (method.getReturnType() != Cohort.class)
          throw new NoSuchMethodException("Unexpected native catalog return type");
      } catch (NoSuchMethodException unavailable) {
        throw new IllegalStateException(
            "The existing public native catalog routine is unavailable", unavailable);
      }
      var before = ObservationInspector.nativeSnapshot(context);
      var existing =
          before.cohorts().entrySet().stream()
              .filter(entry -> concept.getUrn().equals(entry.getValue().semantics()))
              .toList();
      if (existing.size() > 1
          || existing.stream()
              .anyMatch(
                  entry ->
                      !entry.getValue().members().isEmpty()
                          || !entry.getValue().contributors().isEmpty()))
        throw new IllegalStateException(
            "Catalog setup requires an absent or already empty native catalog");
      final Cohort catalog;
      try {
        catalog = (Cohort) method.invoke(runtime, concept, context, true);
      } catch (java.lang.reflect.InvocationTargetException failed) {
        if (failed.getCause() instanceof RuntimeException runtimeFailure) throw runtimeFailure;
        throw new IllegalStateException("Native catalog setup failed", failed.getCause());
      } catch (IllegalAccessException inaccessible) {
        throw new IllegalStateException(
            "The public native catalog routine is not accessible", inaccessible);
      }
      if (catalog == null
          || catalog.getId() <= 0
          || catalog.getObservable() == null
          || !concept.equals(catalog.getObservable().getSemantics()))
        throw new IllegalStateException("Native catalog setup returned no valid persisted catalog");
      var graph = context.getDigitalTwin().getKnowledgeGraph();
      var persisted =
          graph
              .query(Cohort.class, context)
              .source(RuntimeAsset.CONTEXT_ASSET)
              .along(GraphModel.Relationship.HAS_CHILD)
              .where(
                  GraphModel.Cohort.OBSERVABLE_FIELD,
                  KnowledgeGraph.Query.Operator.EQUALS,
                  concept.getUrn())
              .run(context);
      if (persisted.size() != 1
          || persisted.getFirst().getId() != catalog.getId()
          || !graph
              .query(Observation.class, context)
              .source(catalog)
              .along(GraphModel.Relationship.HAS_MEMBER)
              .run(context)
              .isEmpty()
          || !graph
              .query(Observation.class, context)
              .target(catalog)
              .along(GraphModel.Relationship.CONTRIBUTED_TO)
              .run(context)
              .isEmpty())
        throw new IllegalStateException(
            "Native catalog setup did not produce one empty persisted catalog");
      var after = ObservationInspector.nativeSnapshot(context);
      var prepared = after.cohorts().get(catalog.getId());
      boolean existingPreserved =
          before.cohorts().entrySet().stream()
              .allMatch(
                  entry -> Objects.equals(entry.getValue(), after.cohorts().get(entry.getKey())));
      int expectedSize =
          before.cohorts().size() + (before.cohorts().containsKey(catalog.getId()) ? 0 : 1);
      if (!before.context().equals(after.context())
          || !before.observations().equals(after.observations())
          || !before.contextualizations().equals(after.contextualizations())
          || !existingPreserved
          || after.cohorts().size() != expectedSize
          || prepared == null
          || !concept.getUrn().equals(prepared.semantics())
          || !prepared.members().isEmpty()
          || !prepared.contributors().isEmpty()
          || context.getCurrentTransaction() != null)
        throw new IllegalStateException(
            "Catalog setup changed native observations, work or unrelated catalogs");
      require(context);
      return true;
    }
  }

  @KlabFunction(
      name = "empty",
      type = Artifact.Type.OBJECT,
      geometry = "*",
      description = "Execute a permitted native instantiator without generating any members")
  public static void empty(
      Data.Builder builder, Geometry geometry, Observable observable, Scope scope) {
    require(scope).add("empty", 1);
    // Normal contextualizer execution owns Data.Builder, transactions and INSTANTIATION evidence.
    // No observation, graph link, completion receipt or provenance activity is fabricated here.
  }

  /**
   * Finite test emitter: all semantic input is the explicit resolved target dependency. It performs
   * no lookup, semantic query, graph mutation or receipt issuance. The private testcase permit
   * gates invocation; Builder/Runtime/native publication own all effect checks.
   */
  @KlabFunction(
      name = "cease",
      type = Artifact.Type.OBJECT,
      geometry = "*",
      description = "Report cessation of one explicitly resolved native testcase input")
  public static void cease(
      Data.Builder builder,
      @KlabFunction.Input(
              name = "target",
              type = Artifact.Type.OBJECT,
              description = "Exact current substantial supplied by the admitted model input")
          Observation target,
      ContextScope scope) {
    reportCessation(require(scope), builder, target);
  }

  private static void reportCessation(Permit permit, Data.Builder builder, Observation target) {
    if (builder == null || target == null)
      throw new IllegalArgumentException(
          "Cessation requires its actual builder and resolved input");
    builder.cease(target);
    permit.add("cessation", 1);
  }

  /** The fixture's model declares the durable ID of one input in its own testcase twin. */
  @KlabFunction(
      name = "ceaseid",
      type = Artifact.Type.OBJECT,
      geometry = "*",
      description = "Request modeled cessation of a committed testcase input",
      parameters = @KlabFunction.Argument(name = "target", type = Artifact.Type.NUMBER,
          description = "Permanent ID of the observation to retire in this twin"))
  public static void ceaseById(Data.Builder builder, ContextScope scope, ServiceCall call) {
    var permit = require(scope);
    var supplied = call.getParameters().get("target");
    if (!(supplied instanceof Integer || supplied instanceof Long) || ((Number) supplied).longValue() <= 0)
      throw new IllegalArgumentException("Expected a positive integer observation ID");
    long id = ((Number) supplied).longValue();
    if (scope.getObservation(id) == null)
      throw new IllegalArgumentException("The selected observation is unavailable in this twin");
    var target = scope.getDigitalTwin().getKnowledgeGraph().getAsset(id, scope, Observation.class);
    reportCessation(permit, builder, target);
  }

  public static void fixed(
      Data.Builder builder, Geometry geometry, Observable observable, ContextScope scope) {
    fixed(builder, geometry, observable, scope, null);
  }

  @KlabFunction(
      name = "sourceobjects", type = Artifact.Type.OBJECT, geometry = "*",
      description = "Emit three native testcase rows with different source predicate sets",
      parameters = {
          @KlabFunction.Argument(name = "attribute", type = Artifact.Type.TEXT,
              description = "Attribute URN for rows one and two"),
          @KlabFunction.Argument(name = "role", type = Artifact.Type.TEXT,
              description = "Additional role URN for row two")
      })
  public static void sourceObjects(Data.Builder builder, Geometry geometry, Observable observable,
      ContextScope scope, ServiceCall call) {
    var permit = require(scope);
    var base = observable.builder(scope).collective(false).buildObservable();
    var attribute = call.getParameters().get("attribute", String.class);
    var role = call.getParameters().get("role", String.class);
    var rows = java.util.List.of(java.util.List.<String>of(), java.util.List.of(attribute),
        java.util.List.of(attribute, role));
    for (int i = 0; i < rows.size(); i++) {
      var name = "source_" + i;
      builder.object(name, base, geometry, Urn.of("native.fixture:" + name), rows.get(i))
          .metadata("sourceRow", i);
    }
    permit.add("discovery", rows.size());
  }

  @KlabFunction(name = "sourceexplanation", type = Artifact.Type.OBJECT, geometry = "*",
      description = "Count actual testcase explanations on their source object")
  public static boolean sourceExplanation(Observable observable, ContextScope scope,
      @KlabFunction.Output(name = "self") Observation member) {
    var permit = require(scope);
    boolean characterization = observable.getContextualization() == Contextualization.CHARACTERIZATION;
    if (characterization && (scope.getContextObservation() == null
        || scope.getContextObservation().getId() != member.getId())) return false;
    permit.add((characterization ? "characterized" : "explained") + member.getMetadata().get("sourceRow"), 1);
    return true;
  }

  @KlabFunction(
      name = "fixed",
      type = Artifact.Type.OBJECT,
      geometry = "*",
      description = "Emit a permitted native testcase member or a fixed row of normalized cells",
      parameters = @KlabFunction.Argument(
          name = "members", type = Artifact.Type.NUMBER, optional = true,
          description = "Member count. Omit for one member with the original support."))
  public static void fixed(
      Data.Builder builder, Geometry geometry, Observable observable, ContextScope scope,
      ServiceCall call) {
    var permit = require(scope);
    if (builder == null
        || geometry == null
        || geometry.isUniversal()
        || geometry.isEmpty()
        || geometry.size() == 0
        || observable == null
        || observable.getSemantics() == null
        || !observable.getSemantics().isCollective())
      throw new IllegalArgumentException(
          "Fixed discovery requires a builder, concrete geometry and collective observable");
    var count = call == null ? null : call.getParameters().get("members");
    if (count != null && (!(count instanceof Number number)
        || number.intValue() < 1 || number.doubleValue() != number.intValue()))
      throw new IllegalArgumentException("Fixed discovery members must be a positive integer");
    int members = count == null ? 1 : ((Number) count).intValue();
    var individual = observable.builder(scope).collective(false).buildObservable();
    if (individual == null
        || individual.getSemantics() == null
        || individual.getSemantics().isCollective())
      throw new IllegalStateException("Fixed discovery requires the declared singular observable");
    boolean profileGrid = Boolean.getBoolean("klab.profile.characterization")
        || org.integratedmodelling.common.diagnostics.SemanticOperationTrace.enabled("buildObservable");
    StringBuilder grid = members > 1 && profileGrid ? new StringBuilder() : null;
    var scale = members == 1 ? null
        : org.integratedmodelling.klab.api.knowledge.observation.scale.Scale.create(geometry);
    var space = scale == null ? null : scale.getSpace();
    if (members > 1 && (space == null || space.getEnvelope() == null))
      throw new IllegalArgumentException("Fixed discovery grid requires spatial support");
    for (int index = 0; index < members; index++) {
      Geometry support = geometry;
      if (space != null) {
        var envelope = space.getEnvelope();
        double width = envelope.getMaxX() - envelope.getMinX();
        double height = envelope.getMaxY() - envelope.getMinY();
        var cell = org.integratedmodelling.klab.runtime.scale.space.ShapeImpl.create(
            envelope.getMinX() + width * (index + 0.1) / members,
            envelope.getMinY() + height * 0.2,
            envelope.getMinX() + width * (index + 0.9) / members,
            envelope.getMinY() + height * 0.8, space.getProjection());
        support = scale.with(cell);
      }
      var encoded = Geometry.forTransport(support).encode();
      var name = members == 1 ? "fixed_member" : "fixed_member_" + index;
      var key = scope.getId() + "|" + observable.getUrn() + "|"
          + (members == 1 ? "" : index + "|") + encoded;
      var identity = Urn.of("native.fixture:" + java.util.UUID.nameUUIDFromBytes(
          key.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      if (builder.object(name, individual, support, identity) == null)
        throw new IllegalStateException("Fixed discovery did not acknowledge its object builder");
      if (grid != null) grid.append(name).append(':').append(encoded).append('\n');
    }
    // Normal execution owns native creation, transactions and INSTANTIATION completion.
    permit.add("discovery", members);
    if (grid != null)
      org.integratedmodelling.common.diagnostics.SemanticOperationTrace.emit(
          "FIXED_FIXTURE_GRID", java.util.Map.of("members", members, "geometryHash",
              org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest
                  .sourceHash(grid.toString())));
  }

  /** Existing fixed discovery assigns this name before the actual object is submitted. */
  private static int fixedIndex(Observation member) {
    String name = member == null ? null : member.getName();
    if ("fixed_member".equals(name)) return 0;
    if (name != null && name.startsWith("fixed_member_")) {
      int index = Integer.parseInt(name.substring("fixed_member_".length()));
      if (index >= 0) return index;
    }
    throw new IllegalArgumentException("Expected a member from the fixed discovery fixture");
  }

  private static double fixedValue(Observation member) {
    return 10.0 * (1.0 + fixedIndex(member));
  }

  @KlabFunction(name = "measure", type = Artifact.Type.NUMBER, geometry = "*",
      description = "Write ten times the one-based discovery index on the actual native member")
  public static void measure(
      @KlabFunction.Output(name = "self") Storage.Scanner output, ContextScope scope) {
    var permit = require(scope);
    fill(output, fixedValue(scope.getContextObservation()));
    if (output.shard().getShardIndex() == 0) permit.add("measured", 1);
  }

  @KlabFunction(name = "projectmax", type = Artifact.Type.NUMBER, geometry = "*",
      description = "Test projection of the maximum across the native measurements")
  public static void projectmax(
      @KlabFunction.Input(name = "measurements") MemberQualityCollection measurements,
      @KlabFunction.Output(name = "self") Storage.Scanner output,
      Scheduler.Event event, ContextScope scope) {
    var permit = require(scope);
    if (measurements == null || measurements.getEntries().isEmpty())
      throw new IllegalArgumentException("A maximum requires at least one native measurement");
    double maximum = Double.NEGATIVE_INFINITY;
    for (var entry : measurements.getEntries()) {
      var quality = entry.getQuality();
      if (entry.getMember().getId() <= 0 || quality.getParentId() != entry.getMember().getId())
        throw new IllegalArgumentException("Native measurement lost its parent");
      maximum = Math.max(maximum, uniformValue(quality, scope, event));
    }
    fill(output, maximum);
    // Calls run once per output partition. Count each logical measurement or projection once.
    if (output.shard().getShardIndex() == 0) {
      permit.add("projected", 1);
      permit.add("projectedMembers", measurements.getEntries().size());
    }
  }

  private static void fill(Storage.Scanner output, double value) {
    if (output instanceof Storage.FloatScanner floats) {
      while (floats.hasNext()) floats.add((float) value);
    } else if (output instanceof Storage.DoubleScanner doubles) {
      while (doubles.hasNext()) doubles.add(value);
    } else throw new IllegalArgumentException("Expected numeric fixture output storage");
  }

  /** Check every covered cell through the ordinary read path, including the requested slice. */
  static double uniformValue(Observation observation, ContextScope scope, Scheduler.Event event) {
    try (var read = StorageReads.open(observation, scope, event, Data.FillCurve.UNSPECIFIED,
        Storage.DoubleScanner.class)) {
      var scanner = read.scanners().getFirst();
      double first = Double.NaN;
      while (scanner.hasNext()) {
        double value = scanner.get();
        if (!Double.isFinite(value) || !Double.isNaN(first) && value != first)
          throw new IllegalStateException("Expected one finite fixture value on every covered cell");
        first = value;
      }
      if (Double.isNaN(first)) throw new IllegalStateException("Missing native fixture measurement");
      return first;
    }
  }

  static boolean distributed(ContextScope scope, Observation result, int count, double maximum) {
    if (result == null || result.isEmpty()
        || !result.getMetadata().containsKey(DistributedQualityBinding.VIEW_KEY)) return false;
    var view = DistributedQualityView.from(result);
    if (view.size() != count) return false;
    double actual = Double.NEGATIVE_INFINITY;
    for (int offset = 0; offset < count; offset += 64) {
      for (var entry : view.page(scope, offset, 64)) {
        var value = uniformValue(entry.getQuality(), scope, Scheduler.Event.initialization());
        if (value != fixedValue(entry.getMember())) return false;
        actual = Math.max(actual, value);
      }
    }
    return count == 0 || actual == maximum;
  }

  @KlabFunction(
      name = "classify",
      type = Artifact.Type.CONCEPT,
      geometry = "*",
      description =
          "Return a concrete predicate through normal classification and record its actual member invocation",
      parameters = {
          @KlabFunction.Argument(
              name = "result",
              type = Artifact.Type.CONCEPT,
              description = "Concrete predicate returned to the normal classifier executor"),
          @KlabFunction.Argument(
              name = "alternate", type = Artifact.Type.CONCEPT, optional = true,
              description = "Predicate returned for odd zero-based fixed member indices")})
  public static Concept classify(Observable observable, ContextScope scope, ServiceCall call) {
    var permit = require(scope);
    var member = scope.getContextObservation();
    var identity =
        member == null
            ? null
            : org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl
                .logicalUrn(member.getUrn());
    if (identity == null || identity.isBlank())
      throw new IllegalStateException("Classifier fixture requires an identified actual member");
    var reasoner = scope.getService(Reasoner.class);
    var alternate = call.getParameters().get("alternate");
    var predicate = alternate != null && fixedIndex(member) % 2 == 1
        ? alternate : call.getParameters().get("result");
    var result =
        reasoner.resolveConcept(
            CoreActorLibrary.Inspector.semanticConceptDefinition(predicate));
    if (result == null
        || !result.is(SemanticType.PREDICATE)
        || result.is(SemanticType.ABSTRACT)
        || result.isAbstract()
        || result.is(SemanticType.NOTHING)
        || !reasoner.satisfiable(result))
      throw new IllegalArgumentException("Classifier fixture requires a valid concrete predicate");
    var family = reasoner.lexicalRoot(result);
    if (family == null || family.getUrn() == null)
      throw new IllegalArgumentException("Predicate has no lexical family");
    permit
        .classified
        .computeIfAbsent(family.getUrn(), ignored -> new ConcurrentHashMap<>())
        .put(identity, permit.sequence.incrementAndGet());
    permit.add("classification", 1);
    // The real MemberClassifierExecutor validates this result and stages the attribution.
    return result;
  }

  @KlabFunction(
      name = "discoverafter",
      type = Artifact.Type.OBJECT,
      geometry = "*",
      description =
          "Emit one native object only after independently invoked classification is visible on its actual members",
      parameters = {
        @KlabFunction.Argument(
            name = "members",
            type = Artifact.Type.CONCEPT,
            description = "Native substantial type whose completed discovery is required"),
        @KlabFunction.Argument(
            name = "family",
            type = Artifact.Type.CONCEPT,
            description = "Required earlier classification family")
      })
  public static void discoverAfter(
      Data.Builder builder,
      Geometry geometry,
      Observable observable,
      ContextScope scope,
      ServiceCall call) {
    var permit = require(scope);
    if (builder == null
        || geometry == null
        || geometry.isUniversal()
        || geometry.isEmpty()
        || geometry.size() == 0
        || observable == null
        || !observable.getSemantics().isCollective())
      throw new IllegalArgumentException(
          "Ordered discovery requires a real builder, bounded support and a collective target");
    var reasoner = scope.getService(Reasoner.class);
    var family =
        reasoner.resolveConcept(
            CoreActorLibrary.Inspector.semanticConceptDefinition(
                call.getParameters().get("family")));
    var nativeObservable =
        reasoner.resolveObservable(
            CoreActorLibrary.Inspector.semanticConceptDefinition(
                call.getParameters().get("members")));
    if (family == null || !family.is(SemanticType.PREDICATE) || nativeObservable == null)
      throw new IllegalArgumentException("Invalid ordered discovery family or native members");
    nativeObservable = nativeObservable.builder(scope).collective(true).buildObservable();
    var runtime = scope.getService(RuntimeService.class);
    var request =
        new Observation.NaiveBuilder(nativeObservable, scope).geometry(geometry).query().build();
    var completed = runtime.submit(request, scope).join();
    if (completed == null
        || completed.isEmpty()
        || completed.getObservable() == null
        || !completed.getObservable().getSemantics().equals(nativeObservable.getSemantics())
        || !Double.isFinite(completed.getResolvedCoverage())
        || Math.abs(completed.getResolvedCoverage() - 1) > 1e-9)
      throw new IllegalStateException("Earlier native discovery has not completed");
    var members = runtime.getMembers(completed, scope);
    var invocations = permit.classified.getOrDefault(family.getUrn(), Map.of());
    long ordinal = permit.sequence.incrementAndGet();
    var identities = new java.util.HashSet<String>();
    if (members == null || members.isEmpty())
      throw new IllegalStateException("Ordered discovery requires actual earlier members");
    for (var member : members) {
      var identity =
          member == null
              ? null
              : org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl
                  .logicalUrn(member.getUrn());
      if (identity == null)
        throw new IllegalStateException("Earlier native member has no identity");
      var invoked = invocations.get(identity);
      if (!identities.add(identity)
          || invoked == null
          || invoked >= ordinal
          || member.getObservable() == null)
        throw new IllegalStateException(
            "No earlier classifier invocation for this actual native member");
      var predicates = new java.util.ArrayList<>(reasoner.directTraits(member.getObservable()));
      predicates.addAll(reasoner.directRoles(member.getObservable()));
      if (predicates.stream()
          .noneMatch(
              p ->
                  !p.is(SemanticType.ABSTRACT)
                      && !p.isAbstract()
                      && !p.is(SemanticType.NOTHING)
                      && reasoner.satisfiable(p)
                      && (p.equals(family) || reasoner.is(p, family))))
        throw new IllegalStateException(
            "Earlier classifier result has not been staged on its actual member");
    }
    var individual = observable.builder(scope).collective(false).buildObservable();
    var key =
        scope.getId() + "|" + observable.getUrn() + "|" + Geometry.forTransport(geometry).encode();
    var identity =
        Urn.of(
            "native.fixture:"
                + java.util.UUID.nameUUIDFromBytes(
                    key.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    if (builder.object("ordered_member", individual, geometry, identity) == null)
      throw new IllegalStateException("Native discovery did not acknowledge its object builder");
    permit.add("ordered", 1);
    permit.add("discovery", 1);
  }

  @KlabFunction(
      name = "failclassifier",
      type = Artifact.Type.CONCEPT,
      geometry = "*",
      description =
          "Fail classification only after observing a concrete predicate from an earlier family",
      parameters =
          @KlabFunction.Argument(
              name = "after",
              type = Artifact.Type.CONCEPT,
              description = "Earlier family that must already be present on the current member"))
  public static Concept failClassifier(Observable observable, Scope scope, ServiceCall call) {
    var permit = require(scope);
    if (!(scope instanceof ContextScope context) || context.getContextObservation() == null)
      throw new IllegalStateException("Failing classifier requires its actual member scope");
    var reasoner = scope.getService(Reasoner.class);
    var family =
        reasoner.resolveConcept(
            CoreActorLibrary.Inspector.semanticConceptDefinition(
                call.getParameters().get("after")));
    if (family == null || !family.is(SemanticType.PREDICATE))
      throw new IllegalArgumentException("Invalid earlier fixture family");
    var member = context.getContextObservation();
    var predicates = new java.util.ArrayList<>(reasoner.directTraits(member.getObservable()));
    predicates.addAll(reasoner.directRoles(member.getObservable()));
    if (predicates.stream()
        .noneMatch(
            p -> !p.is(SemanticType.ABSTRACT) && (p.equals(family) || reasoner.is(p, family))))
      throw new IllegalStateException("Earlier classification did not reach this member");
    permit.add("prior", 1);
    permit.add("classifier", 1);
    throw new IllegalStateException("DELIBERATE_NATIVE_TEST_CLASSIFIER_FAILURE");
  }

  @KlabFunction(
      name = "failconsumer",
      type = Artifact.Type.NUMBER,
      geometry = "*",
      description =
          "Validate the actual selected member input, then deliberately fail its ordinary consumer")
  public static void failConsumer(
      Data.Builder builder,
      Observable observable,
      Geometry geometry,
      ContextScope scope,
      @KlabFunction.Input(
              name = "selected",
              type = Artifact.Type.OBJECT,
              description = "Actual selected model input")
          Observation selected) {
    var permit = require(scope);
    if (selected == null || selected.isEmpty() || selected.getId() != Observation.QUERY_ID)
      throw new IllegalStateException("Failing consumer did not receive a virtual selection");
    var members = scope.getService(RuntimeService.class).getMembers(selected, scope);
    permit.add("consumerMembers", members.size());
    permit.add("consumer", 1);
    throw new IllegalStateException("DELIBERATE_NATIVE_TEST_CONSUMER_FAILURE");
  }
}
