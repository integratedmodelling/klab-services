package org.integratedmodelling.common.services.client.engine;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;

/** Client-side translation of a named table into an ordinary constrained observation submission. */
public final class TableObservation {
  private TableObservation() {}
  public static final String PREFIX = "table named ";
  public static final String PLAN = "klab.table.model";
  public static final String BINDING = "klab.table.binding";

  public static Observable observable(String modelUrn) {
    if (modelUrn == null || modelUrn.isBlank()) throw new IllegalArgumentException("Expected a table model URN");
    var meaning = new ConceptImpl();
    meaning.setNonSemanticId(ConceptImpl.NONSEMANTIC_TABLE_ID);
    meaning.setName("table");
    meaning.setUrn("table");
    meaning.setReferenceName("table");
    meaning.setType(EnumSet.of(SemanticType.OBSERVABLE));
    // The terminal acknowledges a view bound to its resolved inputs. Values are read from that binding.
    meaning.setDescriptionType(Contextualization.ACKNOWLEDGEMENT);
    var head = new ObservableImpl();
    head.setSemantics(meaning);
    head.setArtifactType(Artifact.Type.VOID);
    head.setDescriptionType(Contextualization.ACKNOWLEDGEMENT);
    head.setUrn(PREFIX + modelUrn);
    head.setName(modelUrn);
    head.setStatedName(modelUrn);
    head.setReferenceName(modelUrn);
    return head;
  }

  public static boolean isTable(Observable observable) {
    return observable != null && observable.getArtifactType() == Artifact.Type.VOID
        && observable.getUrn() != null && observable.getUrn().startsWith(PREFIX)
        && observable.getSemantics() != null && "table".equals(observable.getSemantics().getUrn());
  }

  public static boolean isTable(KimModel model) {
    return model != null && model.getType() == Artifact.Type.VOID && model.getObservables().size() == 1
        && (PREFIX + model.getUrn()).equals(model.getObservables().getFirst().getUrn());
  }

  /** Resolve the user's named asset at the client before submitting the table observation. */
  public static KimModel model(String urn, ContextScope scope) {
    var definition = scope.getService(ResourcesService.class).retrieve(urn, KimSymbolDefinition.class, scope);
    if (definition == null || !urn.equals(definition.getUrn()) || !"table".equals(definition.getDefineClass()))
      throw new IllegalArgumentException("Table definition unavailable: " + urn);
    return new TableModel(definition).model();
  }

  public static Observation.NaiveBuilder builder(KimModel model, ContextScope scope) {
    if (!isTable(model)) throw new IllegalArgumentException("Expected a named table model");
    var support = ContextScope.getResolutionGeometry(scope);
    if (scope.getContextObservation() == null || support == null || support.isEmpty())
      throw new IllegalArgumentException("Focus the context on an observation with table support");
    var builder = new Observation.NaiveBuilder(observable(model.getUrn()), scope);
    builder.geometry(support);
    return builder;
  }

  public static ResolutionConstraint constraint(KimModel model) {
    return ResolutionConstraint.of(ResolutionConstraint.Type.Model, model);
  }

  /** Source identity and ordered names carried by the compiled terminal actuator. */
  public record Plan(String model, String revision, List<String> ports) {
    public Plan {
      Objects.requireNonNull(model);
      Objects.requireNonNull(revision);
      ports = List.copyOf(ports);
      if (ports.isEmpty() || ports.stream().distinct().count() != ports.size())
        throw new IllegalArgumentException("Invalid table model ports");
    }
  }

  /** Positive IDs are written only after native input observations and the actuator receive IDs. */
  public record Binding(Plan model, long actuator, List<Long> sources,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      Long objectObserver) {
    public Binding(Plan model, long actuator, List<Long> sources) {
      this(model, actuator, sources, null);
    }

    public Binding {
      sources = List.copyOf(sources);
      if (actuator <= 0 || sources.size() != model.ports().size() || sources.stream().anyMatch(id -> id <= 0))
        throw new IllegalArgumentException("Incomplete table dataflow binding");
      if (objectObserver != null && objectObserver < 0)
        throw new IllegalArgumentException("Object tables require a committed observer");
    }
  }
}
