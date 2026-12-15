package org.integratedmodelling.klab.api.documentation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.services.runtime.Actuator;

/** The display-only topology carried by a bound openEO resource computation. */
public final class OpenEOProcessGraph {
  public static final String DATA_KEY = "openeo.processGraphs";
  public static final String RESOURCE_GRAPH = "openeo.processGraph";
  public static final String RESOURCE_DIGEST = "openeo.definitionSha256";

  private OpenEOProcessGraph() {}

  /** Whitelist the versioned topology before retaining resource metadata in a plan. */
  public static void capture(Actuator actuator, int index, String urn, Object digest, Map<?, ?> document) {
    Map<Object, Object> entries = new LinkedHashMap<>(entries(actuator.getData()));
    String key = Integer.toString(index);
    // Rebinding a saved actuator must keep the graph of its original computation.
    if (entries.containsKey(key) || !Integer.valueOf(1).equals(document.get("version"))) return;
    if (!(digest instanceof String hash) || !hash.matches("[a-f0-9]{64}")) return;
    try {
      var graph = topology(document.get("graph"), new Budget(), 0);
      entries.put(key, Map.of("resource", urn.split("#", 2)[0], "definitionSha256", hash,
          "graph", graph));
      actuator.getData().put(DATA_KEY, entries);
    } catch (IllegalArgumentException ignored) {
      // Invalid optional display metadata must not fail the resource computation.
    }
  }

  private static Map<?, ?> entries(Map<?, ?> data) {
    return data.get(DATA_KEY) instanceof Map<?, ?> graphs ? graphs : Map.of();
  }

  static void addComputation(FlowChart.NodeBuilder parent, String id, Actuator actuator, int index) {
    var entry = entries(actuator.getData()).get(Integer.toString(index));
    if (entry instanceof Map<?, ?> process) addProcess(parent, id + "-openeo", process);
  }

  /** Project only display topology from the stored actuator data for the twin explorer. */
  public static FlowChart chart(Map<?, ?> data) {
    var processes = entries(data);
    if (processes.isEmpty()) return null;
    return FlowChart.builder("openEO").root(root -> {
      root.label("openEO processes");
      int i = 0;
      for (var entry : processes.values()) {
        if (entry instanceof Map<?, ?> process) addProcess(root, "openeo-" + i++, process);
      }
    }).build();
  }

  private static void addProcess(FlowChart.NodeBuilder parent, String id, Map<?, ?> process) {
    try {
      var graph = topology(process.get("graph"), new Budget(), 0);
      parent.node(id, group -> {
        group.label("openEO process graph").metadata("expandable", true);
        if (process.get("resource") instanceof String resource) group.metadata("resource", resource);
        if (process.get("definitionSha256") instanceof String hash) group.metadata("definitionSha256", hash);
        draw(group, id, graph);
      });
    } catch (IllegalArgumentException ignored) {
      // Older or incompatible snapshots can be inspected without their process graph.
    }
  }

  private record Step(String id, String process, boolean result, Map<?, ?> callbacks) {}
  private record Connection(String source, String target, String argument) {}

  private static final class Budget {
    int nodes = 256;
    int edges = 2048;
  }

  private static Map<String, Object> topology(Object value, Budget budget, int depth) {
    if (depth > 32 || !(value instanceof Map<?, ?> graph)
        || !(graph.get("nodes") instanceof List<?> nodes) || nodes.isEmpty()
        || !(graph.get("edges") instanceof List<?> edges)
        || (budget.nodes -= nodes.size()) < 0 || (budget.edges -= edges.size()) < 0) {
      throw new IllegalArgumentException("Invalid openEO topology");
    }
    List<Map<String, Object>> steps = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for (var valueNode : nodes) {
      var node = asMap(valueNode);
      var id = identifier(node.get("id"), "[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}");
      var process = identifier(node.get("process"), "[a-z0-9_]{1,128}");
      if (!ids.add(id) || !(node.get("result") instanceof Boolean result)) {
        throw new IllegalArgumentException("Invalid openEO node");
      }
      Map<String, Object> callbacks = new LinkedHashMap<>();
      if (node.get("callbacks") instanceof Map<?, ?> nested) {
        for (var callback : nested.entrySet()) {
          callbacks.put(argument(callback.getKey()), topology(callback.getValue(), budget, depth + 1));
        }
      }
      steps.add(Map.of("id", id, "process", process, "result", result, "callbacks", callbacks));
    }
    List<Map<String, String>> links = new ArrayList<>();
    for (var valueEdge : edges) {
      var edge = asMap(valueEdge);
      if (!ids.contains(edge.get("source")) || !ids.contains(edge.get("target"))) {
        throw new IllegalArgumentException("Invalid openEO dependency");
      }
      links.add(Map.of("source", (String) edge.get("source"), "target", (String) edge.get("target"),
          "argument", argument(edge.get("argument"))));
    }
    return Map.of("nodes", steps, "edges", links);
  }

  private static Map<?, ?> asMap(Object value) {
    if (value instanceof Map<?, ?> map) return map;
    throw new IllegalArgumentException("Invalid openEO graph object");
  }

  private static String identifier(Object value, String pattern) {
    if (value instanceof String text && text.matches(pattern)) return text;
    throw new IllegalArgumentException("Invalid openEO identifier");
  }

  private static String argument(Object value) {
    if (value instanceof String text && text.length() <= 512) return text;
    throw new IllegalArgumentException("Invalid openEO argument path");
  }

  private static void draw(FlowChart.NodeBuilder parent, String prefix, Map<?, ?> graph) {
    Map<String, String> ids = new LinkedHashMap<>();
    for (var item : (List<?>) graph.get("nodes")) {
      var node = asMap(item);
      var step = new Step((String) node.get("id"), (String) node.get("process"),
          (Boolean) node.get("result"), asMap(node.get("callbacks")));
      String id = prefix + "-step-" + ids.size();
      ids.put(step.id(), id);
      parent.node(id, child -> {
        child.label(step.process() + " (" + step.id() + ")" + (step.result() ? " · result" : ""));
        int i = 0;
        for (var callback : step.callbacks().entrySet()) {
          String callbackId = id + "-callback-" + i++;
          child.node(callbackId, nested -> {
            nested.label("Callback: " + callback.getKey()).metadata("expandable", true);
            draw(nested, callbackId, asMap(callback.getValue()));
          });
        }
      });
    }
    int i = 0;
    for (var item : (List<?>) graph.get("edges")) {
      var edge = asMap(item);
      var connection = new Connection((String) edge.get("source"), (String) edge.get("target"),
          (String) edge.get("argument"));
      parent.link(prefix + "-edge-" + i++, ids.get(connection.source()), ids.get(connection.target()),
          link -> link.getLabels().add(FlowChart.labelOf(connection.argument())));
    }
  }
}
