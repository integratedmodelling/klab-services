package org.integratedmodelling.common.services.client.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl;

/** Named, non-semantic model projection of the reachable scientific dependencies of a table. */
public final class TableModel {
  public static final int MAX_DEPTH = 16;
  private static final String DEFINITION_REVISION = "klab.table.definitionRevision";
  public record Port(KimObservable observable, List<String> aliases) {}

  private final KimModelImpl model = new KimModelImpl();
  private final List<Port> ports;
  private final Set<String> dimensions = new LinkedHashSet<>();
  private final Set<String> measures = new LinkedHashSet<>();
  private final Map<?, ?> inputs;
  private final Map<?, ?> dimensionDefinitions;
  private final Map<?, ?> measureDefinitions;
  private final Set<String> aliases = new java.util.TreeSet<>();
  private final Set<String> visiting = new LinkedHashSet<>();

  public TableModel(KimSymbolDefinition definition) {
    if (!"table".equals(definition.getDefineClass())) throw invalid("expected define table");
    var spec = map(definition.getValue(), "table");
    if (!(spec.get("version") instanceof Number v) || v.doubleValue() != 1)
      throw invalid("expected version 1");
    inputs = map(spec.get("inputs"), "inputs");
    dimensionDefinitions = map(spec.containsKey("dimensions") ? spec.get("dimensions") : Map.of(), "dimensions");
    measureDefinitions = map(spec.get("measures"), "measures");
    layout(spec, 0);
    if (spec.containsKey("support")) input(spec.get("support"));
    // Geometry-only measures can use a sole declared input as their sampling support.
    if (aliases.isEmpty() && inputs.size() == 1) input(inputs.keySet().iterator().next());
    if (aliases.isEmpty()) throw invalid("sampling support is ambiguous for a table without source operands");
    var byMeaning = new LinkedHashMap<String, List<String>>();
    for (var alias : aliases) {
      var literal = (KimObservable) inputs.get(alias);
      byMeaning.computeIfAbsent(literal.getUrn(), ignored -> new ArrayList<>()).add(alias);
    }
    ports = byMeaning.values().stream()
        .map(names -> new Port((KimObservable) inputs.get(names.getFirst()), List.copyOf(names))).toList();
    model.setUrn(definition.getUrn());
    model.setNamespace(definition.getNamespace());
    model.setProjectName(definition.getProjectName());
    model.setScope(definition.getScope());
    model.setType(Artifact.Type.VOID);
    model.getMetadata().put(DEFINITION_REVISION, revision(definition));
    var output = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl();
    output.setNonSemanticType(Artifact.Type.VOID);
    output.setUrn(org.integratedmodelling.common.services.client.engine.TableObservation.PREFIX + definition.getUrn());
    model.setObservables(List.of(output));
    model.setDependencies(ports.stream().map(Port::observable).toList());
  }

  public KimModelImpl model() { return model; }
  public List<Port> ports() { return ports; }
  public boolean usesDimension(String name) { return dimensions.contains(name); }
  public boolean usesMeasure(String name) { return measures.contains(name); }
  public String revision() { return (String) model.getMetadata().get(DEFINITION_REVISION); }

  /** Verify the submitted port signature against the currently readable published definition. */
  public boolean matches(org.integratedmodelling.klab.api.lang.kim.KimModel submitted) {
    return TableObservation.isTable(submitted) && model.getUrn().equals(submitted.getUrn())
        && revision().equals(submitted.getMetadata().get(DEFINITION_REVISION))
        && model.getDependencies().stream().map(KimObservable::getUrn).toList().equals(
            submitted.getDependencies().stream().map(KimObservable::getUrn).toList());
  }

  public List<org.integratedmodelling.klab.api.knowledge.Observable> resolvePorts(
      org.integratedmodelling.klab.api.scope.ContextScope scope) {
    var reasoner = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
    var cycle = scope.getResolutionCycleBinding();
    var resolved = cycle != null && cycle.semanticBinding() != null
        ? reasoner.resolveModelPorts(model.getDependencies(), false).ports()
        : model.getDependencies().stream().map(reasoner::declareObservable).toList();
    if (resolved.size() != ports.size() || resolved.stream().anyMatch(o -> o == null
        || o.is(org.integratedmodelling.klab.api.knowledge.SemanticType.NOTHING)))
      throw invalid("unresolved observable declaration in " + model.getUrn());
    return resolved;
  }

  /** Map order is immaterial. List order, full observable syntax and display literals are significant. */
  public static String revision(KimSymbolDefinition definition) {
    try {
      var mapper = org.integratedmodelling.common.utils.Utils.Json.newObjectMapper();
      var bytes = mapper.writeValueAsBytes(canonical(definition.getValue()));
      return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("Cannot fingerprint table definition", e);
    }
  }

  private static Object canonical(Object value) {
    if (value instanceof KimObservable observable) return List.of("observable", observable.getUrn());
    if (value instanceof Map<?, ?> map) {
      var ordered = new java.util.TreeMap<String, Object>();
      map.forEach((key, item) -> ordered.put((String) key, canonical(item)));
      return ordered;
    }
    if (value instanceof List<?> list) return list.stream().map(TableModel::canonical).toList();
    return value;
  }

  private void layout(Map<?, ?> layout, int depth) {
    if (depth > MAX_DEPTH) throw invalid("layout nesting limit exceeded");
    filters(layout);
    for (var key : List.of("rows", "columns")) axis(items(layout, key), depth);
    var cells = items(layout, "cells");
    if (cells.isEmpty()) throw invalid("expected fields in cells");
    for (var item : cells) {
      var field = map(item, "cells");
      if (field.containsKey("table") == field.containsKey("value"))
        throw invalid("each cell needs one table or measure");
      if (field.containsKey("table")) layout(map(field.get("table"), "table"), depth + 1);
      else measure(field.get("value"));
    }
  }

  private void axis(List<?> nodes, int depth) {
    if (depth > MAX_DEPTH) throw invalid("axis nesting limit exceeded");
    for (var node : nodes) {
      if (node instanceof String) dimension(node);
      else {
        var group = map(node, "axis node");
        if (group.containsKey("by")) dimension(group.get("by"));
        filters(group);
        axis(items(group, "children"), depth + 1);
      }
    }
  }

  private void filters(Map<?, ?> spec) {
    for (var entry : items(spec, "where")) dimension(map(entry, "where").get("dim"));
  }

  private void dimension(Object key) {
    if ("period".equals(key) || key instanceof String name && dimensions.contains(name)) return;
    var spec = map(dimensionDefinitions.get(key), "dimension " + key);
    dimensions.add((String) key);
    for (var kind : List.of("bins", "objects", "categories"))
      if (spec.containsKey(kind)) input(spec.get(kind));
    for (var part : items(spec, "allocate")) {
      var allocation = map(part, "allocate");
      if (allocation.containsKey("fraction")) input(allocation.get("fraction"));
    }
  }

  private void measure(Object key) {
    if (!(key instanceof String name)) throw invalid("expected a measure name");
    if (measures.contains(name)) return;
    if (!visiting.add(name)) throw invalid("cyclic measure " + name);
    var spec = map(measureDefinitions.get(name), "measure " + name);
    filters(spec);
    if (spec.containsKey("source")) input(spec.get("source"));
    if (spec.containsKey("weight") && !Set.of("area", "sample").contains(spec.get("weight")))
      input(spec.get("weight"));
    for (var operand : List.of("of", "left", "right"))
      if (spec.containsKey(operand)) measure(spec.get(operand));
    visiting.remove(name);
    measures.add(name);
  }

  private void input(Object key) {
    if (!(key instanceof String alias) || !(inputs.get(alias) instanceof KimObservable observable)
        || observable.getUrn() == null || observable.getUrn().isBlank())
      throw invalid("expected an observable literal for input " + key);
    aliases.add(alias);
  }

  private static List<?> items(Map<?, ?> spec, String key) {
    if (!spec.containsKey(key)) return List.of();
    if (spec.get(key) instanceof List<?> list) return list;
    throw invalid("expected a list for " + key);
  }

  private static Map<?, ?> map(Object value, String name) {
    if (value instanceof Map<?, ?> map) return map;
    throw invalid("missing or invalid " + name);
  }

  private static IllegalArgumentException invalid(String message) {
    return new IllegalArgumentException("Table model: " + message);
  }
}
