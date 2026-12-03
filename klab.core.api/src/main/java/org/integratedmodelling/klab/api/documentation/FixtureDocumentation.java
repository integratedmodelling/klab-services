package org.integratedmodelling.klab.api.documentation;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.knowledge.Urn;

/** Properties and fixture types used in a searchable documentation tree. */
public final class FixtureDocumentation {

  public static final String CATALOG = "fixture-documentation";
  public static final String KINDS = "fixtureKinds";
  public static final String TARGETS = "targets";
  public static final String MARKDOWN = "markdown";
  public static final String SYNTAX = "syntax";
  public static final String COMPONENT = "component";
  public static final String COMPONENT_VERSION = "componentVersion";
  public static final String SERVICE_IDS = "serviceIds";

  public enum Kind {
    COMPONENT,
    LIBRARY,
    FUNCTION,
    AGENT,
    VERB,
    ADAPTER,
    UNIVERSAL_ADAPTER,
    ANNOTATION,
    IMPORTER,
    EXPORTER,
    AUTHORITY,
    AGENT_ADAPTER;

    public String type() {
      return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
  }

  private FixtureDocumentation() {}

  /** Fixture kinds that can be documented through the Markdown information endpoint. */
  public static Set<Kind> infoKinds(KnowledgeClass knowledgeClass, String urn) {
    return switch (knowledgeClass) {
      case COMPONENT -> Set.of(Kind.COMPONENT);
      case RESOURCE_ADAPTER -> Set.of(Kind.ADAPTER, Kind.UNIVERSAL_ADAPTER);
      case SERVICE_IMPLEMENTATION -> Set.of(Kind.FUNCTION);
      case INFORMATION -> Set.of(Kind.values());
      case RESOURCE -> universalAdapter(urn) == null ? Set.of() : Set.of(Kind.UNIVERSAL_ADAPTER);
      default -> Set.of();
    };
  }

  /** Extract the adapter name from a concrete universal resource URN without resolving it. */
  public static String universalAdapter(String target) {
    if (target == null
        || !(target.startsWith("klab:") || target.startsWith(Urn.KLAB_URN_PREFIX + "klab:"))) {
      return null;
    }
    var urn = Urn.of(target.split("#", 2)[0]);
    return urn.length() >= 4 ? urn.getCatalog() : null;
  }

  public static DomainObject catalog() {
    return DomainObject.create(DomainObject.TYPE, CATALOG, DomainObject.NAME, "Fixture documentation");
  }

  /**
   * Combine matching entries and their descendants, retaining the contributing services. Entries
   * with different versions, signatures or documentation remain independently visible.
   */
  public static DomainObject merge(Collection<DomainObject> catalogs) {
    var result = catalog();
    result.getChildren().addAll(mergeEntries(
        catalogs.stream().flatMap(catalog -> catalog.getChildren().stream()).toList()));
    return result;
  }

  private static Collection<DomainObject> mergeEntries(Collection<DomainObject> entries) {
    var merged = new LinkedHashMap<Map<String, Object>, DomainObject>();
    for (var entry : entries) {
      var properties = new LinkedHashMap<String, Object>(entry);
      properties.remove(SERVICE_IDS);
      var target = merged.computeIfAbsent(properties, DomainObject::create);
      var suppliers = new LinkedHashSet<>(target.getList(SERVICE_IDS, String.class));
      suppliers.addAll(entry.getList(SERVICE_IDS, String.class));
      target.put(SERVICE_IDS, List.copyOf(suppliers));
      target.getChildren().addAll(entry.getChildren());
    }
    for (var entry : merged.values()) {
      if (!entry.getChildren().isEmpty()) {
        var children = mergeEntries(entry.getChildren());
        entry.getChildren().clear();
        entry.getChildren().addAll(children);
      }
    }
    return merged.values();
  }
}
