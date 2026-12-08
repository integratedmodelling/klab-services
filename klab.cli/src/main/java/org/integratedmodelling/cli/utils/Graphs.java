package org.integratedmodelling.cli.utils;

import java.util.HashSet;
import java.util.Set;
import org.jgrapht.Graph;

/** Render a directed graph as an indented ASCII outline, expanding each vertex once. */
public final class Graphs {
  private Graphs() {}

  public static <V, E> String dump(Graph<V, E> graph) {
    var output = new StringBuilder();
    var visited = new HashSet<V>();
    for (var vertex : graph.vertexSet()) {
      if (graph.inDegreeOf(vertex) == 0) dump(vertex, graph, output, visited, 0);
    }
    for (var vertex : graph.vertexSet()) {
      if (!visited.contains(vertex)) dump(vertex, graph, output, visited, 0);
    }
    return output.toString();
  }

  private static <V, E> void dump(
      V vertex, Graph<V, E> graph, StringBuilder output, Set<V> visited, int depth) {
    output.append("  ".repeat(depth));
    if (depth > 0) output.append("+- ");
    output.append(vertex);
    if (!visited.add(vertex)) {
      output.append(" (see above)").append('\n');
      return;
    }
    output.append('\n');
    for (var edge : graph.outgoingEdgesOf(vertex)) {
      dump(graph.getEdgeTarget(edge), graph, output, visited, depth + 1);
    }
  }
}
