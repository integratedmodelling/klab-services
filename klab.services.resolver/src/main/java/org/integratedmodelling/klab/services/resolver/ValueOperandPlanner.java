package org.integratedmodelling.klab.services.resolver;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SingularContextBinding;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.runtime.storage.StorageReads;

/** Exists only during one resolution attempt. No negative or cross-candidate results are shared. */
final class ValueOperandPlanner {
  private record Support(String context, Long bearer, Long observer, Object transaction,
      Object cycle, Object schedule, String geometry, Map<ResolutionConstraint.Type, List<?>> constraints) {}
  private record Domain(ResolutionGraph branch, boolean direct, Support support) {}
  private record Field(Domain domain, StorageScan.Semantics semantics) {}
  private record Declaration(Domain domain, String source) {}

  private final Map<Field, ResolutionGraph> completed = new HashMap<>();
  private final Map<Declaration, Observable> declarations = new HashMap<>();
  private static final int MAX_REQUESTS = 256;
  private int requests;
  private Field groupingInput;

  private static Support support(ContextScope scope, ResolutionGraph graph, Scale scale) {
    var context = scope.getContextObservation();
    var restrictions = new java.util.EnumMap<ResolutionConstraint.Type, List<?>>(
        ResolutionConstraint.Type.class);
    // Model scopes rebind the same namespace and project using new constraint instances.
    for (var c : scope.getResolutionConstraints()) {
      if (c.getType() != ResolutionConstraint.Type.Geometry
          && c.getType() != ResolutionConstraint.Type.Provenance)
        restrictions.put(c.getType(), List.copyOf(c.payload(c.getType().dataClass)));
    }
    return new Support(scope.getId(), context == null ? null : context.getId(), scope.getObserverId(),
        scope.getCurrentTransaction(), scope.getResolutionCycleBinding(), graph.scheduleRequest,
        Geometry.forTransport(scale).encode(), restrictions);
  }

  /** A classifier reading the very measurement it partitions must depend on its chosen producer.
   * This is a reference to a mandatory input, never a new candidate or a cross-attempt cache. */
  ResolutionGraph groupingInput(Observable dependency, Scale scale, ResolutionGraph graph,
      ContextScope scope) {
    if (groupingInput == null || !groupingInput.semantics().observable().equals(dependency.getUrn())
        || !groupingInput.semantics().equals(StorageScan.semantics(dependency))) return null;
    var transaction = scope.getCurrentTransaction();
    if (transaction != null && transaction.isFailed()) return null;
    return groupingInput.domain().support().equals(support(scope, graph, scale))
        ? completed.get(groupingInput) : null;
  }

  void enter(ContextScope scope, String path) {
    checkCancellation(scope);
    if (++requests > MAX_REQUESTS)
      throw new KlabValidationException("Value dependency budget exceeded at " + path);
  }

  private static void checkCancellation(ContextScope scope) {
    if (scope.isInterrupted() || Thread.currentThread().isInterrupted())
      throw new java.util.concurrent.CancellationException("Value resolution interrupted");
  }

  private static MemberQualityRequest memberRequest(Observation context, Scale scale,
      ResolutionGraph transform, ContextScope scope, String owner, String members, String quality) {
    if (!SingularContextBinding.spatialMember(context) || scale.getSpace() == null
        || scale.getTime() != null && scale.getTime().size() > 1)
      throw new KlabValidationException("Member footprints require one spatial context and time slice");
    StorageReads.requireAligned(scale, context, owner);
    transform.requireSemanticSnapshot(scope);
    var container = new SingularContextBinding(
        context.getId(), context.getUrn(), context.getObservable().getUrn(),
        Geometry.forTransport(context.getGeometry()).encode(), quality,
        transform.semanticReasonerId(), transform.semanticRevision(), transform.semanticFingerprint(),
        transform.semanticSessionId());
    return new MemberQualityRequest(container, members, quality);
  }

  ValueOperatorPlan plan(Observation target, Observable base, Scale scale, ResolutionGraph transform,
      ContextScope scope, boolean direct, Function<Observable, ResolutionGraph> resolve) {
    var output = target.getObservable();
    var expression = output.getValueExpression();
    StorageReads.requireValueSupport(expression, scale);
    var context = scope.getContextObservation();
    var domain = new Domain(transform.valueBranch(), direct, support(scope, transform, scale));
    var fields = new LinkedHashMap<StorageScan.Semantics, Observable>();
    var ports = new LinkedHashMap<StorageScan.Semantics, String>();
    var owners = new HashMap<String, Observable>();
    var bindings = new ArrayList<ValueOperatorPlan.Binding>();
    var input = StorageScan.semantics(base);
    var selector = expression.selection();
    MemberQualityRequest selection = null;
    MemberQualityRequest memberGroup = null;
    if (selector == null) {
      fields.put(input, base);
      ports.put(input, ValueOperatorPlan.INPUT);
    } else {
      var domainInput = org.integratedmodelling.klab.runtime.language.MemberPresence.declare(
          output, scope.getService(Reasoner.class));
      selection = memberRequest(context, scale, transform, scope, selector.owner(),
          domainInput.members().getUrn(), domainInput.quality().getUrn());
    }
    owners.put("semantics", base);

    // Declare once per distinct condition source. Resolve its raw quality, so a failed test
    // remains distinguishable from missing evidence. The test itself belongs to this plan.
    for (var op : expression.operations()) {
      if (op == selector || op.operand().kind() != ValueExpression.Kind.OBSERVABLE) continue;
      checkCancellation(scope);
      String source = op.operand().source();
      String path = op.operandOwner();
      var declared = declarations.computeIfAbsent(new Declaration(domain, source),
          key -> scope.getService(Reasoner.class).resolveObservable(key.source()));
      if (op.isGrouping() && expression.matchesOperand(op, declared)
          && !declared.is(SemanticType.CLASS)) {
        if (declared.isAbstract() || declared.getSemantics().isCollective()
            || !(declared.is(SemanticType.SUBJECT) || declared.is(SemanticType.AGENT))
            || declared.getValueExpression() != null || declared.getObserverSemantics() != null)
          throw new KlabValidationException("Expected a concrete grouping domain at " + path);
        memberGroup = memberRequest(context, scale, transform, scope, op.owner(),
            declared.getSemantics().collective().getUrn(), base.getUrn());
        continue;
      }
      if (!expression.matchesOperand(op, declared) || !declared.is(SemanticType.QUALITY)
          || declared.is(SemanticType.NOTHING))
        throw new KlabValidationException("Missing or inconsistent quality at " + path + " (" + source + ")");
      ValueOperatorGuard.requireExecutable(declared);
      ValueOperatorGuard.requireOperand(expression, op, declared.getArtifactType());
      var field = declared.getValueExpression() == null ? declared : ObservableImpl.valueInput(declared);
      var observer = owners.get(op.owner()).getObserverSemantics();
      if (observer != null && field.getObserverSemantics() == null)
        field = ObservableImpl.withObserverSemantics(field, observer);
      owners.put(path, field);
      var semantics = StorageScan.semantics(field);
      fields.putIfAbsent(semantics, field);
      int nextPort = ports.size() - (selector == null ? 1 : 0);
      String port = ports.computeIfAbsent(semantics, ignored -> "value_operand_" + nextPort);
      bindings.add(new ValueOperatorPlan.Binding(path, port, semantics, field.getArtifactType()));
    }
    for (var entry : fields.entrySet()) {
      checkCancellation(scope);
      var field = entry.getValue();
      var key = new Field(domain, entry.getKey());
      String port = ports.get(entry.getKey());
      var child = completed.get(key);
      if (child == null) {
        String path = bindings.stream().filter(b -> b.port().equals(port))
            .map(ValueOperatorPlan.Binding::owner).findFirst().orElse(port);
        var previous = groupingInput;
        try {
          if (expression.grouping() != null && expression.grouping().operandOwner().equals(path))
            groupingInput = new Field(domain, input);
          child = resolve.apply(field);
        } catch (UnsupportedOperationException | IllegalArgumentException rejected) {
          throw new KlabValidationException("Cannot resolve " + path + " (" + field.getUrn()
              + "): " + rejected.getMessage());
        } finally {
          groupingInput = previous;
        }
        checkCancellation(scope);
        if (child.isEmpty() || !child.getCoverage().isComplete())
          throw new KlabValidationException("Incomplete value input at " + path + " (" + field.getUrn() + ")");
        var bound = child.getResolved() != null ? child.getResolved()
            : child.target() instanceof Observation o ? o : null;
        StorageReads.requireAligned(scale, bound, path);
        if (!entry.getKey().equals(StorageScan.semantics(bound.getObservable()))
            || bound.getId() > 0 && bound.getResolvedCoverage() < 1)
          throw new KlabValidationException("Incompatible value input at " + path + " (" + field.getUrn() + ")");
        completed.put(key, child);
      }
      transform.merge(child, port);
    }
    return new ValueOperatorPlan(expression, input, StorageScan.semantics(output),
        StorageReads.valueOperatorRate(target), bindings, selection, memberGroup);
  }
}
