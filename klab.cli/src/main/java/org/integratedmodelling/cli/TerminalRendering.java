package org.integratedmodelling.cli;

import java.util.Collection;
import java.util.Map;
import java.util.stream.Collectors;
import org.integratedmodelling.cli.utils.Graphs;
import org.integratedmodelling.klab.api.cli.MarkdownDocument;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.jgrapht.Graph;

final class TerminalRendering {
  private TerminalRendering() {}

  static String render(Object result) {
    return switch (result) {
      case MarkdownDocument markdown -> markdown.content();
      case Notification notice -> notice.getLevel() + ": " + notice.getMessage();
      case Graph<?, ?> graph -> Graphs.dump(graph);
      case Map<?, ?> map -> map.entrySet().stream()
          .map(entry -> entry.getKey() + " = " + render(entry.getValue()))
          .collect(Collectors.joining(System.lineSeparator()));
      case Collection<?> collection -> collection.stream()
          .map(TerminalRendering::render)
          .collect(Collectors.joining(System.lineSeparator()));
      default -> String.valueOf(result);
    };
  }
}
