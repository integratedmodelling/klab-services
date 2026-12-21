package org.integratedmodelling.klab.runtime.language;

import static org.integratedmodelling.klab.api.services.resources.MappingProjection.*;

import java.util.*;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.impl.CodelistImpl;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.kim.KimClassifier;
import org.integratedmodelling.klab.api.lang.kim.KimLookupTable;
import org.integratedmodelling.klab.api.lang.kim.impl.*;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.resources.MappingProjection;
import org.integratedmodelling.klab.api.view.modeler.visualization.ColorRamp;

/** Resolution-attempt-local reads. Neither source ASTs nor shared model descriptors hold table rows. */
public final class MappingActions {
  private record Key(ResourcesService owner, Scope scope, Object user, String transaction, Request request) {}
  private record Binding(Key source, Reference reference, List<String> ports, String output,
                         boolean prior, ModelValidationGate.SemanticSnapshot semantics) {}
  private final Map<Key,MappingProjection> projections = new HashMap<>();
  private final Map<Binding,ServiceCall> bindings = new HashMap<>();

  private static String name(Observable observable) {
    return observable.getStatedName() == null ? observable.getName() : observable.getStatedName();
  }

  private static KlabValidationException invalid(String message) {
    return new KlabValidationException(message);
  }

  private static void enabled(int version) {
    if (!Boolean.parseBoolean(System.getProperty("klab.mapping.resources.enabled","true"))
        || version == 2 && !Boolean.parseBoolean(System.getProperty("klab.mapping.classifiers.enabled","true")))
      throw invalid("Resource mapping action disabled on this service");
    if (version != 1 && version != 2) throw invalid("Unsupported mapping plan version");
  }

  public ServiceCall bind(Model model, Contextualizable action, Scope scope) {
    enabled(1);
    var ref = action.getMappingReference();
    var owner = scope.getService(ResourcesService.class);
    if (owner == null || scope.isInterrupted()) throw invalid("Mapping owner unavailable");
    var key = new Key(owner, scope,
        scope instanceof org.integratedmodelling.klab.api.scope.UserScope user ? user.getUser() : null,
        scope instanceof ContextScope c ? c.getTransactionId() : null,
        new Request(ref.invocation(),ref.role(),null));
    var output = model.getObservables().getFirst();
    var table = projections.computeIfAbsent(key,
        k -> k.request.check(k.owner.readMapping(k.request,k.scope)));
    if (table.version() == 2) enabled(2);
    boolean semantic = ref.role() == Role.CODES || table.version() == 2
        && table.columns().stream().anyMatch(c -> c.kind() == Kind.CONCEPT);
    var semantics = semantic ? ModelValidationGate.semanticSnapshot(scope) : null;
    var ports = model.getDependencies().stream().map(p -> name(p) + ":" + p.getArtifactType()).toList();
    var binding = new Binding(key,ref,ports,output.getUrn()+":"+output.getArtifactType(),
        model.getComputation().indexOf(action) > 0,semantics);
    return bindings.computeIfAbsent(binding, ignored -> {
      if (semantic && (semantics == null || semantics.semanticFingerprint() == null
          || semantics.semanticFingerprint().isBlank())) throw invalid("Mapping requires a committed worldview");
      var params = new LinkedHashMap<String,Object>();
      params.put("mappingUrn",table.invocation());
      params.put("mappingRevision",table.revision());
      params.put("mappingRole",table.role().name());
      if (table.version() == 2) params.put("mappingVersion",2);
      if (semantic) params.put("mappingWorldview",semantics.semanticFingerprint());
      if (table.role() == Role.CODES) {
        codes(table,model,binding.prior,scope,params);
      } else {
        params.put("lookupTable",lookup(table,ref,model,scope));
      }
      return new ServiceCallImpl(RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),params);
    });
  }

  /** Called by Runtime while building a scalar plan, including restored occurrence plans. */
  public static void verify(ServiceCall call, ContextScope scope) {
    var parameters = call.getParameters();
    String urn = parameters.get("mappingUrn",String.class);
    if (urn == null) return;
    int version = parameters.get("mappingVersion",1);
    enabled(version);
    var role = Role.valueOf(parameters.get("mappingRole",String.class));
    var pin = Objects.requireNonNull(parameters.get("mappingRevision",String.class));
    var request = new Request(urn,role,pin);
    var proof = request.check(scope.getService(ResourcesService.class).readMapping(request,scope));
    if (proof.version() != version) throw invalid("Incompatible mapping plan and owner");
    if (role == Role.CODES || version == 2 && proof.columns().stream().anyMatch(c -> c.kind() == Kind.CONCEPT)) {
      var semantic = ModelValidationGate.semanticSnapshot(scope);
      if (semantic == null || semantic.semanticFingerprint() == null
          || !semantic.semanticFingerprint().equals(parameters.get("mappingWorldview")))
        throw invalid("Mapping worldview changed. Resolve the model again");
    }
  }

  private static void codes(MappingProjection table, Model model, boolean prior, Scope scope,
                            Map<String,Object> params) {
    String input = "self";
    if (!prior) {
      if (model.getDependencies().size()!=1 || model.getDependencies().getFirst().getArtifactType()!=Artifact.Type.NUMBER)
        throw invalid("Classification requires one numeric input");
      input = name(model.getDependencies().getFirst());
      if (input == null || !input.matches("[a-zA-Z_][a-zA-Z_0-9]*") || input.equals("self"))
        throw invalid("Give the numeric input a local name");
    }
    var semantics = model.getObservables().getFirst().getSemantics();
    if (semantics == null || !semantics.is(SemanticType.CLASS)) throw invalid("Expected type of X output");
    var reasoner = scope.getService(Reasoner.class);
    var root = reasoner.describedType(semantics);
    if (root == null || !root.is(SemanticType.PREDICATE)
        || table.root() != null && !table.root().equals(root.getUrn()))
      throw invalid("Mapping root differs from the model's described predicate");
    var authority = "table-" + table.revision();
    var list = new CodelistImpl();
    list.setUrn(table.invocation());
    list.setRootConceptId(root.getUrn());
    list.setType(Artifact.Type.CONCEPT);
    var keys = new HashSet<Long>();
    var targets = new HashMap<String,KimConceptImpl>();
    var colors = new TreeMap<String,Integer>();
    var preferred = new HashSet<String>();
    for (var row : table.rows()) {
      if (row.stream().anyMatch(Cell::wildcard)) throw invalid("Codes cannot contain wildcards");
      long code = Long.parseLong(row.get(0).value());
      if (!keys.add(code)) throw invalid("Duplicate mapping code");
      var target = targets.computeIfAbsent(Objects.requireNonNull(row.get(1).value()), urn -> {
        var resolved = reasoner.resolveConcept(urn);
        if (resolved == null || !resolved.is(SemanticType.PREDICATE) || resolved.is(SemanticType.NOTHING)
            || resolved.is(SemanticType.ABSTRACT) || resolved.isGeneric() || !reasoner.is(resolved,root))
          throw invalid("Unknown or incompatible category " + urn);
        var concept = new KimConceptImpl();
        concept.setUrn(resolved.getUrn());
        concept.setName(resolved.getUrn().substring(resolved.getUrn().indexOf(':')+1));
        return concept;
      });
      var canonical = target.getUrn();
      list.getEntries().add(new CodelistImpl.Entry(authority,code,target,canonical,preferred.add(canonical)));
      if (row.size()==3 && row.get(2).value()!=null) {
        int argb = ColorRamp.color(row.get(2).value());
        if (colors.computeIfAbsent(canonical,k -> argb) != argb) throw invalid("Conflicting category colors");
      }
    }
    params.put("accordingTo",authority);
    params.put("codelist",list);
    params.put("mappingInput",input);
    if (!colors.isEmpty()) {
      var encoded = new StringBuilder(table.revision());
      colors.forEach((urn,color)->encoded.append('\n').append(urn).append('\t').append(color));
      params.put("mappingPalette",encoded.toString());
    }
  }

  private static Artifact.Type type(Kind kind) {
    return switch (kind) {
      case TEXT -> Artifact.Type.TEXT;
      case BOOLEAN -> Artifact.Type.BOOLEAN;
      case NUMBER,INTEGER,INTERVAL -> Artifact.Type.NUMBER;
      case CONCEPT -> Artifact.Type.CONCEPT;
    };
  }

  private static KimLookupTable lookup(MappingProjection source, Reference ref, Model model, Scope scope) {
    var columns = source.columns();
    if (columns.size()!=ref.arguments().size()) throw invalid("Lookup width does not match model arguments");
    var table = new KimTableImpl();
    table.setHeaders(columns.stream().map(Column::name).toList());
    var lookup = new KimLookupTableImpl();
    lookup.setTable(table);
    lookup.setUrn(source.invocation());
    var args = new ArrayList<KimLookupTable.Argument>();
    for (int i=0;i<columns.size();i++) {
      String id = ref.arguments().get(i);
      var argument = new KimLookupTable.Argument();
      argument.id = id;
      args.add(argument);
      if (id.equals("?") && columns.get(i).kind().classifier())
        throw invalid("Classifier columns cannot supply lookup results");
      if (id.equals("*") || id.equals("?")) continue;
      var matches = model.getDependencies().stream().filter(input -> id.equals(name(input))).toList();
      if (matches.size()!=1 || !id.matches("[a-zA-Z_][a-zA-Z_0-9]*") || id.equals("self")
          || type(columns.get(i).kind())!=matches.getFirst().getArtifactType())
        throw invalid("Missing, ambiguous or incompatible lookup input " + id);
    }
    lookup.setArguments(args);
    var rows = new ArrayList<KimClassifier[]>();
    var seen = new ArrayList<Map<Cell,BitSet>>();
    boolean warned = false;
    var concepts = new HashMap<String,String>();
    for (var row : source.rows()) {
      var cells = new KimClassifier[columns.size()];
      var pattern = new ArrayList<Cell>();
      for (int i=0;i<cells.length;i++) {
        String id = args.get(i).id;
        var cell = row.get(i);
        if (!id.equals("*") && !id.equals("?")) pattern.add(cell);
        if (cell.wildcard() && id.equals("?") || !cell.wildcard() && cell.value()==null && !id.equals("*"))
          throw invalid("Missing lookup literal or wildcard result at row " + (rows.size()+1));
        cells[i] = literal(columns.get(i).kind(),cell,scope,concepts);
      }
      if (!warned && shadowed(seen,pattern,rows.size())) {
        scope.warn("Shadowed lookup rule at row " + (rows.size()+1));
        warned = true;
      }
      rows.add(cells);
    }
    table.setRows(rows);
    KimValueMappingValidator.validateAndNormalize(lookup,false);
    if (lookup.getLookupType()!=model.getObservables().getFirst().getArtifactType())
      throw invalid("Incompatible lookup result type");
    return lookup;
  }

  /** Intersect the earlier rows that cover each input, including partial wildcard patterns. */
  private static boolean shadowed(List<Map<Cell,BitSet>> index, List<Cell> pattern, int row) {
    var candidates = new BitSet();
    candidates.set(0,row);
    var any = new Cell(null,true);
    for (int i=0;i<pattern.size();i++) {
      if (i==index.size()) index.add(new HashMap<>());
      var column = index.get(i);
      var value = pattern.get(i);
      var equal = column.computeIfAbsent(value,k -> new BitSet());
      var wildcard = column.get(any);
      if (wildcard == null || value.wildcard()) candidates.and(equal);
      else {
        var matches = (BitSet)equal.clone();
        matches.or(wildcard);
        candidates.and(matches);
      }
      equal.set(row);
    }
    return !candidates.isEmpty();
  }

  private static KimClassifier literal(Kind kind, Cell cell, Scope scope, Map<String,String> concepts) {
    var result = new KimClassifierImpl();
    result.setType(type(kind));
    if (cell.wildcard()) result.setCatchAll(true);
    else if (cell.value()==null) result.setNullMatch(true);
    else switch (kind) {
      case INTEGER, NUMBER -> {
        double n = Double.parseDouble(cell.value());
        if (!Double.isFinite(n) || kind==Kind.INTEGER && Math.abs(n)>=0x1.0p53)
          throw invalid("Lookup literal outside the exact numeric domain");
        result.setNumberMatch(n);
      }
      case BOOLEAN -> {
        if (!Set.of("true","false").contains(cell.value())) throw invalid("Invalid lookup boolean");
        result.setBooleanMatch(Boolean.valueOf(cell.value()));
      }
      case TEXT -> result.setStringMatch(cell.value());
      case INTERVAL -> result.setIntervalMatch(MappingProjection.interval(cell.value()));
      case CONCEPT -> result.setExactConceptUrn(concepts.computeIfAbsent(cell.value(), urn -> {
        if (!urn.matches("[^\\s:]+:[^\\s:]+")) throw invalid("Expected an atomic lookup concept");
        var concept = scope.getService(Reasoner.class).resolveConcept(urn);
        if (concept == null || concept.is(SemanticType.NOTHING) || concept.isGeneric()
            || concept.getUrn() == null || concept.getUrn().isBlank()) throw invalid("Unknown lookup concept");
        return concept.getUrn();
      }));
    }
    return result;
  }
}
