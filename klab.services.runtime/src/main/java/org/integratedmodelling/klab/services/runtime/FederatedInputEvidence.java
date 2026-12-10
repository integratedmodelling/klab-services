package org.integratedmodelling.klab.services.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.SemanticContentFingerprint;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.klab.services.resolver.ResolutionCompiler;

/** Revalidates the producing cycles' obligations in C's retained semantic actor, once per distinct proof request. */
final class FederatedInputEvidence {
  private FederatedInputEvidence() {}

  /** Model declarations and authority proofs stay on the coordinator. Only verified source receipts leave it. */
  static void verifyDependency(TwinDelegation.DependencyReply dependency,SourceValues.VerifiedInputs inputs,ServiceContextScope scope) {
    var selected = dependency.dependency();
    if (selected.kind()==TwinDelegation.Kind.MODEL) {
      var declarations = dependency.model().getDependencies();
      if (declarations.isEmpty()) return;
      var projected = scope.getService(Reasoner.class).resolveModelPorts(declarations,false);
      verifyPorts(inputs,declarations,projected==null ? null : projected.ports(),false);
    } else {
      for (var input : inputs.ports()) {
        for (var use : input.evidence().production().semantics().witness().authorities()) {
          if (selected.name().equals(use.authority()) && (use.kind()!=SemanticDependencyWitness.Kind.SNAPSHOT
              || !selected.revision().equals(use.proof()) || !selected.provider().equals(inputs.reasoner())))
            throw new TwinComposition.Conflict("The selected authority differs from the producing evidence");
        }
      }
    }
  }

  private static void verifyPorts(SourceValues.VerifiedInputs inputs,List<KimObservable> declarations,List<Observable> projected,boolean exact) {
    if (projected==null || projected.size()!=declarations.size()) throw new TwinComposition.Conflict("Incomplete model port projection");
    var selected = new HashMap<String,SourceValues.Production>();
    for (var port : inputs.ports()) selected.put(port.port().name(),port.evidence().production());
    for (int i=0;i<declarations.size();i++) {
      var produced = selected.remove(declarations.get(i).getFormalName());
      var required = projected.get(i);
      if (produced==null || required==null || !java.util.Objects.equals(produced.observable(),required.getUrn())
          || exact && (required.getUnit()==null || produced.unit()==null)
          || required.getUnit()!=null && (!(required.getUnit() instanceof org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl unit)
              || !java.util.Objects.equals(unit.getDefinition(),produced.unit())))
        throw new TwinComposition.Conflict("The saved model requires an unbound named input");
    }
    if (exact && !selected.isEmpty()) throw new TwinComposition.Conflict("The requested ports differ from the selected model");
  }

  static ModelValidationGate.BoundModel admit(TwinDelegation.DependencyReply provider,SourceValues.VerifiedInputs inputs,
      List<TwinDelegation.Dependency> dependencies,ServiceContextScope scope,Observation selectedFocus) {
    if (!(selectedFocus instanceof ObservationImpl focus) || focus.getObservable()==null)
      throw new TwinComposition.Conflict("The study-area observation is unavailable in C");
    String meaning = focus.getObservable().getUrn();
    if (inputs.ports().stream().anyMatch(port -> port.evidence().bearer()==null || !meaning.equals(port.evidence().bearer().observable())))
      throw new TwinComposition.Conflict("The declared bearers require a semantic mediation");
    var actual = scope.getService(Reasoner.class).resolveObservable(meaning);
    if (actual==null || !meaning.equals(actual.getUrn()) || actual.getSemantics()==null || actual.getSemantics().getUrn()==null)
      throw new TwinComposition.Conflict("The retained Reasoner could not resolve the observed bearer");
    focus.setObservable(actual);
    var bound = ModelValidationGate.admitProviderModel(provider,scope.within(focus));
    verifyPorts(inputs,provider.model().getDependencies(),bound.model().getDependencies(),true);
    for (var use : bound.admission().semanticWitness().authorities()) {
      if (use.kind()!=SemanticDependencyWitness.Kind.SNAPSHOT || dependencies.stream().noneMatch(d -> d.kind()==TwinDelegation.Kind.AUTHORITY
          && inputs.reasoner().equals(d.provider()) && d.name().equals(use.authority()) && d.revision().equals(use.proof())))
        throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    }
    return bound;
  }

  record Prepared(ModelValidationGate.BoundModel producer, Actuator actuator, SourceValues.ModelAdmission evidence) {}

  static org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding resultProof(Prepared prepared,SourceValues.VerifiedInputs inputs,
      List<TwinDelegation.Dependency> dependencies) {
    var scope=prepared.producer().context();
    var cycle=scope.getResolutionCycleBinding().semanticBinding();
    var obligations=new java.util.TreeSet<>(prepared.producer().admission().semanticObligations());
    for (var port : inputs.ports()) obligations.addAll(port.evidence().production().semantics().obligations());
    obligations.add(inputs.commonBearer().conceptUrn());
    var request=new SemanticDependencyRequest(cycle.reasonerServiceId(),cycle.knowledgeRevision(),cycle.semanticFingerprint(),List.copyOf(obligations));
    var current=scope.getService(Reasoner.class).semanticDependencies(request,scope);
    if (current==null || !current.completeAt(System.currentTimeMillis()) || !request.inputHash().equals(current.inputHash())
        || !cycle.reasonerServiceId().equals(current.serviceId()) || cycle.knowledgeRevision()!=current.knowledgeRevision()
        || !cycle.semanticFingerprint().equals(current.baseFingerprint()))
      throw new TwinComposition.Conflict("The result requires a complete semantic witness in its producing cycle");
    var declared=inputs.ports().getFirst().evidence().bearerIdentity().authority();
    if (current.authorities().stream().noneMatch(a -> a.authority().equals(declared.name()) && a.proof().equals(declared.revision())))
      throw new TwinComposition.Conflict("The result lacks its admitted bearer authority");
    for (var use : current.authorities()) {
      if (use.kind()!=SemanticDependencyWitness.Kind.SNAPSHOT || dependencies.stream().noneMatch(d -> d.kind()==TwinDelegation.Kind.AUTHORITY
          && d.provider().equals(current.serviceId()) && d.name().equals(use.authority()) && d.revision().equals(use.proof())))
        throw new SourceExport.Failure(SourceExport.Reason.FORBIDDEN);
    }
    return new org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding(
        org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding.VERSION,true,request.obligations(),current);
  }

  static Prepared compile(ModelValidationGate.BoundModel bound,TwinDelegation.Dependency model,SourceValues.VerifiedInputs verified) {
    var scope = bound.context();
    var required = new HashMap<String,Observable>();
    for (var dependency : bound.model().getDependencies()) required.put(dependency.getStatedName(),dependency);
    Map<String,Observation> references = new LinkedHashMap<>();
    for (var input : verified.ports()) {
      var source = input.evidence().production();
      var port = input.port();
      var meaning = required.get(port.name());
      if (meaning == null || meaning.getObserverSemantics()!=null || source.support()==null || source.coverage()!=1)
        throw new TwinComposition.Conflict("The selected model requires a completed observation on each named port");
      var ref = new ObservationImpl();
      ref.setId(port.observationId());
      ref.setUrn(scope.getId()+"."+ref.getId());
      ref.setName(port.name());
      ref.setObservable(meaning);
      ref.setStorageRevision(port.revision());
      ref.setResolvedCoverage(source.coverage());
      ref.setGeometry(Geometry.create(source.support()));
      references.put(port.name(),ref);
    }
    var output = bound.model().getObservables().getFirst();
    var target = new ObservationImpl();
    target.setId(-2);
    target.setName(output.getName());
    target.setObservable(output);
    target.setParentId(scope.getContextObservation().getId());
    target.setGeometry(references.values().iterator().next().getGeometry());
    var flow = ResolutionCompiler.compileSelectedModel(bound,target,references);
    if (flow.getComputation().size()!=1)
      throw new TwinComposition.Conflict("The selected model requires one output actuator");
    var actuator = flow.getComputation().getFirst();
    var bindings = new LinkedHashMap<String,Long>();
    var receipts = new HashMap<String,SourceValues.VerifiedPort>();
    for (var port : verified.ports()) receipts.put(port.port().name(),port);
    for (var child : actuator.getChildren()) {
      var pinned = receipts.get(child.getName());
      if (child.getActuatorType()!=Actuator.Type.REFERENCE || pinned==null || pinned.port().observationId()!=child.getId()
          || !(child.getObservation() instanceof ObservationImpl observed) || bindings.put(child.getName(),child.getId())!=null)
        throw new TwinComposition.Conflict("The compiled model requires an unselected dependency");
      observed.setStorageRevision(pinned.port().revision());
      child.getData().put(SourceValues.REFERENCE_EVIDENCE,org.integratedmodelling.common.utils.Utils.Json.asString(pinned));
    }
    var receipt = new SourceValues.ModelAdmission(model,target.getParentId(),output.getUrn(),bound.admission().executableHash(),
        bound.admission().semanticWitness(),actuator.getStrategyUrn(),bindings);
    return new Prepared(bound,actuator,receipt);
  }

  static void verifyBearer(TwinDelegation.DependencyReply provider,ServiceContextScope scope) {
    var cycle = scope.getResolutionCycleBinding().semanticBinding();
    var asset = provider.dependency();
    if (provider.term()==null || !cycle.reasonerServiceId().equals(asset.provider()))
      throw new TwinComposition.Conflict("The common bearer requires the selected Reasoner and dataset");
    var request = new SemanticDependencyRequest(cycle.reasonerServiceId(),cycle.knowledgeRevision(),
        cycle.semanticFingerprint(),List.of(provider.term().conceptUrn()));
    var witness = scope.getService(Reasoner.class).semanticDependencies(request,scope);
    if (witness==null || !witness.completeAt(System.currentTimeMillis()) || !request.inputHash().equals(witness.inputHash())
        || !cycle.reasonerServiceId().equals(witness.serviceId()) || cycle.knowledgeRevision()!=witness.knowledgeRevision()
        || !cycle.semanticFingerprint().equals(witness.baseFingerprint()) || witness.authorities().stream().noneMatch(
            use -> asset.name().equals(use.authority()) && use.kind()==SemanticDependencyWitness.Kind.SNAPSHOT && asset.revision().equals(use.proof())))
      throw new TwinComposition.Conflict("The retained Reasoner could not verify the common bearer at the named revision");
  }

  static SourceValues.VerifiedInputs verify(ServiceContextScope scope, SourceValues.Inputs inputs,
                                            Map<Long,SourceValues.Evidence> evidence) {
    var cycle = scope.getResolutionCycleBinding();
    var semantic = cycle == null ? null : cycle.semanticBinding();
    if (semantic == null || !scope.getId().equals(cycle.contextId())
        || !SemanticContentFingerprint.scoped(semantic.semanticFingerprint()))
      throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE);
    var reasoner = scope.getService(Reasoner.class);
    var checked = new HashMap<List<String>,SemanticDependencyWitness>();
    var ports = new ArrayList<SourceValues.VerifiedPort>();
    for (var port : inputs.ports()) {
      var source = evidence.get(port.observationId());
      var production = source.production();
      var proof = production.semantics();
      if (!port.revision().equals(source.revision()) || proof == null || !proof.complete() || proof.witness() == null)
        throw new SourceExport.Failure(SourceExport.Reason.PROFILE);
      var current = checked.computeIfAbsent(proof.obligations(), obligations -> {
        var request = new SemanticDependencyRequest(semantic.reasonerServiceId(),semantic.knowledgeRevision(),
            semantic.semanticFingerprint(),obligations);
        var witness = reasoner.semanticDependencies(request,scope);
        if (witness == null || !witness.completeAt(System.currentTimeMillis())
            || witness.knowledgeRevision()!=semantic.knowledgeRevision()
            || !semantic.reasonerServiceId().equals(witness.serviceId())
            || !semantic.semanticFingerprint().equals(witness.baseFingerprint())
            || !request.inputHash().equals(witness.inputHash()))
          throw new TwinComposition.Conflict("The retained Reasoner could not confirm the source obligations");
        return witness;
      });
      if (!SemanticDependencyWitness.revalidates(proof.witness(),current))
        throw new TwinComposition.Conflict("The producing semantic evidence differs from the current input proof");
      ports.add(new SourceValues.VerifiedPort(port,source));
    }
    return new SourceValues.VerifiedInputs(scope.getId(),inputs.projectionRevision(),semantic.reasonerServiceId(),
        semantic.semanticFingerprint(),ports);
  }
}
