package org.integratedmodelling.klab.services.reasoner.internal;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.*;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistResponse.CodelistPolicy;

/** Public format of a binding's codelists.json. Only published data belongs here. */
public record RepositoryCodelists(int format, Map<String, Definition> codelists,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> catalogNames) {
  public RepositoryCodelists(int format, Map<String, Definition> codelists) { this(format, codelists, Map.of()); }
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
  public static final RepositoryCodelists EMPTY = new RepositoryCodelists(1, Map.of());

  public record Definition(String listId, boolean providerDeclared, boolean acceptsProposals,
                           Map<String, String> entries,
                           @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                           Map<String, com.fasterxml.jackson.databind.node.ObjectNode> definitions,
                           @JsonInclude(JsonInclude.Include.NON_NULL) String proposalKey) {
    public Definition(String listId, boolean providerDeclared, boolean acceptsProposals, Map<String,String> entries,
                      Map<String, com.fasterxml.jackson.databind.node.ObjectNode> definitions) {
      this(listId, providerDeclared, acceptsProposals, entries, definitions, null);
    }
    public Definition(String listId, boolean providerDeclared, boolean acceptsProposals, Map<String, String> entries) {
      this(listId, providerDeclared, acceptsProposals, entries, Map.of());
    }
    public Definition {
      if (listId == null || listId.isBlank() || entries == null)
        throw new IllegalArgumentException("Invalid codelist definition");
      entries.forEach((alias, code) -> {
        AuthorityCodelists.alias(alias);
        if (code == null || code.isBlank()) throw new IllegalArgumentException("An authority code is required");
      });
      entries = Collections.unmodifiableMap(new TreeMap<>(entries));
      definitions = definitions == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(definitions));
    }

    Definition withEntries(Map<String, String> values) {
      return new Definition(listId, providerDeclared, acceptsProposals, values, definitions, proposalKey);
    }

    Definition withDefinition(String code, String json) {
      var updated = new TreeMap<>(definitions);
      try {
        var value = JSON.readTree(json);
        if (!(value instanceof com.fasterxml.jackson.databind.node.ObjectNode object))
          throw new IllegalArgumentException("Expected an object for the entry definition");
        updated.put(code, object);
      } catch (IOException e) { throw new IllegalArgumentException("Invalid entry definition", e); }
      return new Definition(listId, providerDeclared, acceptsProposals, entries, updated, proposalKey);
    }
    String proposalKey(String namespace) { return proposalKey == null ? namespace : proposalKey; }
    Definition withProposalKey(String key) {
      return new Definition(listId, providerDeclared, acceptsProposals, entries, definitions, key);
    }
    Definition withCatalog(String catalog) {
      return new Definition(catalog, providerDeclared, acceptsProposals, entries, definitions, proposalKey);
    }
    CodelistPolicy policy() { return new CodelistPolicy(listId, providerDeclared, acceptsProposals, !definitions.isEmpty()); }
  }

  public RepositoryCodelists {
    if (format != 1 || codelists == null) throw new IllegalArgumentException("Unsupported authority codelist document");
    catalogNames = catalogNames == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(catalogNames));
    var destinations = new HashSet<String>();
    for (var entry : catalogNames.entrySet()) {
      requireCatalogName(entry.getValue());
      if (entry.getKey().isBlank() || catalogNames.containsKey(entry.getValue()) || !destinations.add(entry.getValue()))
        throw new IllegalArgumentException("Ambiguous catalog name");
    }
    var keys = new HashSet<String>();
    for (var entry : codelists.entrySet()) {
      requireNamespace(entry.getKey());
      var list = entry.getValue();
      if (list == null) throw new IllegalArgumentException("Missing codelist definition");
      if (catalogNames.containsKey(list.listId())) throw new IllegalArgumentException("Codelist uses a superseded catalog name");
      if (!keys.add(list.proposalKey(entry.getKey()))) throw new IllegalArgumentException("Duplicate proposal key");
    }
    codelists = Collections.unmodifiableMap(new TreeMap<>(codelists));
  }

  static void requireNamespace(String name) {
    if (name == null || !name.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_-]*)*"))
      throw new IllegalArgumentException("A lowercase codelist namespace is required");
  }

  static void requireNewNamespace(String name) {
    requireNamespace(name);
    if (!name.matches("[a-z][a-z_]*(\\.[a-z][a-z_-]*)*"))
      throw new IllegalArgumentException("Use lowercase namespace words separated by dots. k.IM concept namespaces do not support digits.");
  }

  private static void requireCatalogName(String name) {
    if (name == null || !name.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}"))
      throw new IllegalArgumentException("Use up to 128 letters, digits, dots, underscores or hyphens for the catalog name.");
  }

  /** Git stores published catalog names in every listId. Only the provider boundary uses native IDs. */
  String providerCatalog(String published) {
    for (var entry : catalogNames.entrySet())
      if (entry.getValue().equals(published)) return entry.getKey();
    return published;
  }

  Map<String, String> catalogs(Collection<String> advertised) {
    var names = new TreeMap<>(catalogNames);
    advertised.forEach(id -> names.putIfAbsent(id, id));
    for (var list : codelists.values())
      if (!catalogNames.containsValue(list.listId())) names.putIfAbsent(list.listId(), list.listId());
    return names;
  }

  RepositoryCodelists renameList(String oldName, String newName) {
    var list = codelists.get(oldName);
    if (list == null) throw new IllegalArgumentException("Codelist namespace is not configured");
    if (oldName.equals(newName)) return this;
    requireNewNamespace(newName);
    if (codelists.containsKey(newName)) throw new IllegalArgumentException("Codelist already exists");
    var lists = new TreeMap<>(codelists);
    lists.remove(oldName);
    lists.put(newName, list.withProposalKey(list.proposalKey(oldName)));
    return new RepositoryCodelists(format, lists, catalogNames);
  }

  RepositoryCodelists renameCatalog(String oldName, String newName, Collection<String> advertised) {
    var known = catalogs(advertised);
    String nativeId = providerCatalog(oldName);
    if (oldName == null || !oldName.equals(known.get(nativeId))) throw new IllegalArgumentException("Unknown catalog");
    if (oldName.equals(newName)) return this;
    if (!nativeId.equals(newName)) {
      requireCatalogName(newName);
      if (known.containsKey(newName) || known.containsValue(newName)) throw new IllegalArgumentException("Catalog name already exists");
    }
    var names = new TreeMap<>(catalogNames);
    if (nativeId.equals(newName)) names.remove(nativeId); else names.put(nativeId, newName);
    var lists = new TreeMap<>(codelists);
    lists.replaceAll((ns, list) -> oldName.equals(list.listId()) ? list.withCatalog(newName) : list);
    return new RepositoryCodelists(format, lists, names);
  }

  /** Canonical provider codes own interpretations, independently of namespace aliases. */
  Map<String,Map<String,String>> entryDefinitions() {
    var result = new TreeMap<String,Map<String,String>>();
    for (var list : codelists.values()) {
      if (list.definitions().isEmpty()) continue;
      var codes = result.computeIfAbsent(providerCatalog(list.listId()), ignored -> new TreeMap<>());
      list.definitions().forEach((code, node) -> {
        var value = node.toString();
        var old = codes.putIfAbsent(code, value);
        if (old != null && !old.equals(value)) throw new IllegalArgumentException("Conflicting provider entry definitions");
      });
    }
    result.replaceAll((id, values) -> Map.copyOf(values));
    return Map.copyOf(result);
  }

  RepositoryCodelists replace(String name, Definition replacement) {
    var lists = new TreeMap<>(codelists);
    if (replacement == null) lists.remove(name); else lists.put(name, replacement);
    return new RepositoryCodelists(format, lists, catalogNames);
  }

  public static RepositoryCodelists parse(String json) {
    try { return JSON.readValue(json, RepositoryCodelists.class); }
    catch (IOException e) { throw new IllegalArgumentException("Invalid authority codelist document", e); }
  }

  byte[] bytes() throws IOException {
    return (JSON.writerWithDefaultPrettyPrinter().writeValueAsString(this).replace("\r\n", "\n") + "\n")
        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
  }
}
