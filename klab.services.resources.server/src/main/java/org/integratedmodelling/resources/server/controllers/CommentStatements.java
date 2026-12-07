package org.integratedmodelling.resources.server.controllers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.integratedmodelling.klab.api.lang.Statement;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;
import org.integratedmodelling.klab.api.lang.kim.KlabDocument;
import org.integratedmodelling.klab.api.lang.kim.KlabStatement;

/** Resolves statement identities and their current source ranges within a document. */
final class CommentStatements {
  record Location(String urn, String label, int start, int end) {}
  private record Declaration(Location location, int depth) {}

  private final List<Declaration> ordered = new ArrayList<>();
  private final Map<String, Location> locations = new HashMap<>();

  CommentStatements(KlabDocument<?> document) {
    var duplicates = new HashSet<String>();
    int length = Objects.requireNonNullElse(document.getSourceCode(), "").length();
    collect(document.getUrn(), document.getStatements(), 0, length, duplicates);
    duplicates.forEach(locations::remove);
    ordered.sort(Comparator.comparingInt((Declaration value) -> value.location().start())
        .thenComparingInt(Declaration::depth));
  }

  private void collect(String documentUrn, List<? extends Statement> statements, int depth, int sourceLength,
      HashSet<String> duplicates) {
    if (statements == null) return;
    for (var element : statements) {
      if (!(element instanceof KlabStatement statement)) continue;
      int start = statement.getOffsetInDocument();
      int length = statement.getLength();
      var label = statement.getUrn();
      if (label != null && !label.isBlank() && start >= 0 && length > 0 && length <= sourceLength - start) {
        var urn = urn(documentUrn, label);
        var location = new Location(urn, label, start, start + length);
        ordered.add(new Declaration(location, depth));
        if (locations.put(urn, location) != null) duplicates.add(urn);
      }
      if (statement instanceof KimConceptStatement concept)
        collect(documentUrn, concept.getChildren(), depth + 1, sourceLength, duplicates);
    }
  }

  static String urn(String documentUrn, String statementUrn) {
    return statementUrn.startsWith(documentUrn + ":") || statementUrn.startsWith(documentUrn + ".")
        ? statementUrn : documentUrn + ":" + statementUrn;
  }

  Location find(String urn) {
    return locations.get(urn);
  }

  String atCursor(int offset) {
    if (ordered.isEmpty() || offset < ordered.getFirst().location().start()) return null;
    Declaration containing = null;
    for (var declaration : ordered) {
      var location = declaration.location();
      if (location.start() > offset)
        return uniqueUrn(containing == null ? declaration : containing);
      if (offset < location.end() && (containing == null || declaration.depth() > containing.depth()))
        containing = declaration;
    }
    return uniqueUrn(containing);
  }

  private String uniqueUrn(Declaration declaration) {
    return declaration != null && locations.containsKey(declaration.location().urn()) ? declaration.location().urn() : null;
  }
}
