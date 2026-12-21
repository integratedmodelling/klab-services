package org.integratedmodelling.klab.api.services.resources;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.scope.Scope;

/** Editor-only request. No server paths, credentials, data cells or executable queries. */
public record TableDraft(String adapter, String existingUrn, Map<String, String> parameters,
                         Map<String, String> invocation) {
  public static final List<String> ADAPTERS = List.of(
      "table.csv", "table.excel", "table.sql", "table.sdmx", "table.sparql");
  public static final Set<String> PARAMETERS = Set.of("source", "mode", "mapping", "profiles");

  public static boolean supports(String adapter) {
    return adapter != null && !adapter.isBlank() && ADAPTERS.contains(Version.splitVersion(adapter).getFirst());
  }

  public static boolean accepts(String adapter, String filename) {
    if (!supports(adapter)) return false;
    String name = filename == null ? "" : filename.toLowerCase(java.util.Locale.ROOT);
    return switch (Version.splitVersion(adapter).getFirst()) {
      case "table.csv" -> name.endsWith(".csv");
      case "table.excel" -> name.endsWith(".xls") || name.endsWith(".xlsx");
      default -> filename == null;
    };
  }

  /** A null invocation requests just the source columns. An empty map checks the default. */
  public interface Reader {
    Preview previewTable(Resource draft, Map<String,String> invocation, Scope scope) throws Exception;
  }

  public record Column(int position, String label, String candidate, int missing) {}
  public record Preview(List<Column> columns, int rows, boolean truncated, String type,
                        String coverage, String invocation, String problem) {
    public static Preview error(String problem) {
      return new Preview(List.of(), 0, false, null, null, null, problem);
    }
  }

  /** Creation or a revision-checked replacement. Parameters remain separate from invocation. */
  public record Save(TableDraft draft, String urn, String version, String localName,
                     Map<String,Object> metadata, String previousVersion, long previousTimestamp,
                     boolean temporary) {}
}
