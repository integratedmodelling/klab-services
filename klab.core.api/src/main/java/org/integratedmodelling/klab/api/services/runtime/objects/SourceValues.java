package org.integratedmodelling.klab.api.services.runtime.objects;

import java.util.Objects;
import java.util.List;
import java.util.UUID;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.knowledge.SemanticEvidenceBinding;

/** An online source owner's bounded read of one published immutable numeric partition. */
public interface SourceValues {
  String REFERENCE_EVIDENCE = "federation.referenceEvidence";
  String CALCULATION = "federation.calculation";
  int MAX_CELLS = 8192;

  record ProjectedRevision(long observationId,long projectionRevision,String revision) {
    public ProjectedRevision {
      if (observationId <= 0 || projectionRevision <= 0 || revision == null || !revision.matches("[0-9a-f]{64}"))
        throw new IllegalArgumentException("Invalid projected revision");
    }
  }

  /** A submitted scientific port names the C-local input and exact publication the caller inspected. */
  record Port(String name,long observationId,String revision) {
    public Port {
      if (name == null || name.isBlank() || name.length() > 128 || observationId <= 0
          || revision == null || !revision.matches("[0-9a-f]{64}"))
        throw new IllegalArgumentException("Invalid federated input port");
    }
  }

  record AuthorityIdentity(TwinDelegation.Dependency authority,String code) {
    public AuthorityIdentity {
      if (authority==null || authority.kind()!=TwinDelegation.Kind.AUTHORITY || code==null || code.isBlank()
          || code.length()>2048 || code.chars().anyMatch(Character::isISOControl))
        throw new IllegalArgumentException("Invalid qualified authority identity");
    }
    public String declaration() {
      return org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityIdentitySyntax.encode(authority.name(),code);
    }
  }

  record Inputs(long projectionRevision,List<Port> ports,AuthorityIdentity bearer,TwinDelegation.Dependency model) {
    public Inputs(long projectionRevision,List<Port> ports) { this(projectionRevision,ports,null,null); }
    public Inputs(long projectionRevision,List<Port> ports,AuthorityIdentity bearer) { this(projectionRevision,ports,bearer,null); }
    public Inputs {
      if (projectionRevision <= 0 || ports == null || ports.isEmpty() || ports.size() > 32)
        throw new IllegalArgumentException("Expected 1 to 32 named ports at a published cut");
      ports = List.copyOf(ports);
      if (ports.stream().map(Port::name).distinct().count() != ports.size())
        throw new IllegalArgumentException("Duplicate input port name");
      if (model!=null && (bearer==null || model.kind()!=TwinDelegation.Kind.MODEL))
        throw new IllegalArgumentException("Model admission requires a named model revision and a common bearer");
    }
  }

  record VerifiedPort(Port port,Evidence evidence) {}
  /** One aligned window of a named, admitted model. The cut and both source publications are explicit. */
  record Calculation(Inputs inputs,int partition,long offset,int count) {
    public Calculation {
      if (inputs==null || inputs.model()==null || partition<0 || offset<0 || count<1 || count>MAX_CELLS || offset>Long.MAX_VALUE-count)
        throw new IllegalArgumentException("Invalid federated model window");
    }
    public InProjection range(Port port) {
      return new InProjection(port.observationId(),inputs.projectionRevision(),port.revision(),partition,offset,count);
    }
  }
  /** One logical output. Retry the same key and publish later input revisions under the same observation ID. */
  record Output(UUID key,Calculation calculation) {
    public Output {
      if (key==null || calculation==null || calculation.partition()!=0 || calculation.offset()!=0)
        throw new IllegalArgumentException("Expected a complete output partition and a stable output key");
    }
  }
  record ResultLookup(UUID key,String revision) {
    public ResultLookup {
      if (key==null || revision!=null && !revision.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid result lookup");
    }
  }
  record ResultVersion(UUID key,long observationId,long activityId,String revision,String predecessor,String operation,
                       VerifiedInputs evidence,int cells,String unit,SemanticEvidenceBinding semantics) {}
  record RetainedResult(ResultVersion version,CalculatedWindow window) {
    public RetainedResult verify(ResultLookup request) {
      if (version==null || window==null || !request.key().equals(version.key()) || version.observationId()<=0 || version.activityId()<=0
          || version.revision()==null || !version.revision().matches("[0-9a-f]{64}")
          || request.revision()!=null && !request.revision().equals(version.revision())
          || !Objects.equals(window.evidence(),version.evidence()) || !Objects.equals(window.unit(),version.unit()) || window.count()!=version.cells())
        throw new IllegalStateException("The response belongs to a different derived publication");
      return this;
    }
  }
  record CalculatedWindow(VerifiedInputs evidence,int partition,long offset,int count,String unit,String support,
                          String partitionGeometry,String slice,long timestamp,String curve,byte[] doubles) {
    public CalculatedWindow {
      if (evidence==null || evidence.admission()==null || count<1 || count>MAX_CELLS || doubles==null || doubles.length!=count*Double.BYTES)
        throw new IllegalArgumentException("Incomplete federated result");
      doubles=doubles.clone();
    }
    @Override public byte[] doubles() { return doubles.clone(); }
    public CalculatedWindow verify(Calculation request) {
      evidence.verify(request.inputs());
      if (partition!=request.partition() || offset!=request.offset() || count!=request.count() || unit==null || support==null
          || partitionGeometry==null || slice==null || curve==null)
        throw new IllegalStateException("The selected model window changed");
      return this;
    }
  }
  record ModelAdmission(TwinDelegation.Dependency model,long focus,String observable,String executableHash,
                        org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness semantics,
                        String strategy,java.util.Map<String,Long> references) {
    public ModelAdmission { references=java.util.Map.copyOf(references); }
  }
  /** Source receipts and any requested admission in C's retained semantic cycle. */
  record VerifiedInputs(String context,long projectionRevision,String reasoner,String semanticFingerprint,List<VerifiedPort> ports,
                        TwinDelegation.AuthorityTerm commonBearer,ModelAdmission admission) {
    public VerifiedInputs(String context,long projectionRevision,String reasoner,String fingerprint,List<VerifiedPort> ports) {
      this(context,projectionRevision,reasoner,fingerprint,ports,null,null);
    }
    public VerifiedInputs { ports = List.copyOf(ports); }
    public VerifiedInputs verify(Inputs request) {
      if (!TwinComposition.isProjection(context) || projectionRevision != request.projectionRevision()
          || reasoner == null || reasoner.isBlank()
          || !org.integratedmodelling.klab.api.knowledge.SemanticContentFingerprint.scoped(semanticFingerprint)
          || !ports.stream().map(VerifiedPort::port).toList().equals(request.ports())
          || (request.bearer()==null)!=(commonBearer==null)
          || (request.model()==null)!=(admission==null)
          || admission!=null && (!request.model().equals(admission.model()) || admission.focus()<=0
              || admission.observable()==null || admission.observable().isBlank() || admission.executableHash()==null
              || !admission.executableHash().matches("[0-9a-f]{64}") || admission.semantics()==null
              || admission.strategy()==null || admission.strategy().isBlank() || admission.references().size()!=ports.size()
              || ports.stream().anyMatch(port -> !Objects.equals(admission.references().get(port.port().name()),port.port().observationId()))
              || !reasoner.equals(admission.semantics().serviceId()) || !semanticFingerprint.equals(admission.semantics().baseFingerprint())
              || !admission.semantics().completeAt(System.currentTimeMillis()))
          || commonBearer!=null && (!request.bearer().declaration().equals(commonBearer.canonical())
              || !request.bearer().authority().provider().equals(reasoner) || commonBearer.conceptUrn()==null || commonBearer.conceptUrn().isBlank())
          || ports.stream().anyMatch(port -> port.evidence() == null || port.evidence().twin()==null
              || port.evidence().generation()==null || port.evidence().observationId()<=0
              || !Objects.equals(request.bearer(),port.evidence().bearerIdentity())
              || port.evidence().production() == null || port.evidence().production().semantics()==null
              || !port.evidence().production().semantics().complete()
              || !port.port().revision().equals(port.evidence().revision())))
        throw new IllegalStateException("The verified inputs differ from the requested cut");
      return this;
    }
  }

  /** The source revision and live selection for metadata-only operations. */
  record Revision(TwinComposition.Source source,UUID twin,UUID generation,UUID lease,long observationId,String revision) {
    public Revision {
      if (source == null || !source.focusPath().isEmpty() || source.observerId() != null
          || twin == null || generation == null || lease == null || observationId < 1
          || revision == null || !revision.matches("[0-9a-f]{64}"))
        throw new IllegalArgumentException("Invalid immutable source revision");
    }
  }

  /** Facts recorded with the source storage head. An unknown bearer, observer or unit stays absent. */
  record Production(long activityId,String activityUrn,String effect,String observable,String unit,String support,
                    double coverage,Long parentId,Long observerId,SemanticEvidenceBinding semantics) {}
  /** Source-local descriptive identity read from an actual participant edge at publication. */
  record Participant(long id,String urn,String observable) {
    public Participant {
      if (id <= 0 || urn == null || urn.isBlank() || observable == null || observable.isBlank())
        throw new IllegalArgumentException("Invalid production participant");
    }
  }
  record Evidence(UUID twin,UUID generation,long observationId,String revision,Production production,
                  Participant bearer,Participant observer,AuthorityIdentity bearerIdentity) {
    public Evidence(UUID twin,UUID generation,long observationId,String revision,Production production) {
      this(twin,generation,observationId,revision,production,null,null,null);
    }
    public Evidence(UUID twin,UUID generation,long observationId,String revision,Production production,Participant bearer,Participant observer) {
      this(twin,generation,observationId,revision,production,bearer,observer,null);
    }
    public Evidence verify(Revision selected) {
      return verify(selected,null);
    }
    public Evidence verify(Revision selected,AuthorityIdentity expectedBearer) {
      if (!Objects.equals(twin,selected.twin()) || !Objects.equals(generation,selected.generation())
          || observationId != selected.observationId() || !Objects.equals(revision,selected.revision()) || production == null
          || !Objects.equals(expectedBearer,bearerIdentity) || expectedBearer!=null && bearer==null)
        throw new IllegalStateException("The response belongs to a different source publication");
      return this;
    }
  }

  record InProjection(long observationId,long projectionRevision,String revision,int partition,long offset,int count) {
    public InProjection {
      if (observationId <= 0 || projectionRevision <= 0 || revision == null || !revision.matches("[0-9a-f]{64}")
          || partition < 0 || offset < 0 || count < 1 || count > MAX_CELLS || offset > Long.MAX_VALUE-count)
        throw new IllegalArgumentException("Invalid projected value window");
    }
    public ProjectedRevision publication() { return new ProjectedRevision(observationId,projectionRevision,revision); }
  }

  record Request(int version,TwinComposition.Source source,UUID twin,UUID generation,UUID lease,
                 long observationId,String revision,int partition,long offset,int count) {
    public Request {
      if (version != 1 || source == null || !source.focusPath().isEmpty() || source.observerId() != null
          || twin == null || generation == null || lease == null || observationId < 1
          || revision == null || !revision.matches("[0-9a-f]{64}")
          || partition < 0 || offset < 0 || count < 1 || count > MAX_CELLS || offset > Long.MAX_VALUE-count)
        throw new IllegalArgumentException("Invalid immutable source window");
    }
    public Revision publication() { return new Revision(source,twin,generation,lease,observationId,revision); }
  }

  /** Big-endian native cells. The manifest supplies the observable, geometry, slice and fill curve. */
  record Window(UUID twin,UUID generation,long observationId,String revision,int partition,long offset,
                int count,Storage.Type type,String observable,String geometry,String partitionGeometry,
                String slice,long timestamp,String curve,byte[] data) {
    public Window {
      if (type == null || !type.isNumber() || count < 1 || count > MAX_CELLS || data == null
          || data.length != count*type.size()) throw new IllegalArgumentException("Invalid numeric window payload");
      data = data.clone();
    }
    @Override public byte[] data() { return data.clone(); }
    /** The source observation ID can differ from its qualified ID in C. */
    public Window verify(InProjection request) {
      if (twin == null || generation == null || observationId <= 0 || !Objects.equals(revision,request.revision())
          || partition != request.partition() || offset != request.offset() || count != request.count())
        throw new IllegalStateException("The response belongs to a different projected value window");
      return this;
    }
    public Window verify(Request request) {
      if (!Objects.equals(twin,request.twin()) || !Objects.equals(generation,request.generation())
          || observationId != request.observationId() || !Objects.equals(revision,request.revision())
          || partition != request.partition() || offset != request.offset() || count != request.count())
        throw new IllegalStateException("The response belongs to a different source window");
      return this;
    }
  }
}
