package org.integratedmodelling.klab.services.reasoner.internal;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistResponse.CodelistPolicy;

/** Public format of a binding's codelists.json. Only published data belongs here. */
public record RepositoryCodelists(int format, Map<String, Definition> codelists) {
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
  public static final RepositoryCodelists EMPTY = new RepositoryCodelists(1, Map.of());

  public record Definition(String listId, boolean providerDeclared, boolean acceptsProposals,
                           Map<String, String> entries,
                           @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                           Map<String, com.fasterxml.jackson.databind.node.ObjectNode> definitions) {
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
      return new Definition(listId, providerDeclared, acceptsProposals, values, definitions);
    }

    Definition withDefinition(String code, String json) {
      var updated = new TreeMap<>(definitions);
      try {
        var value = JSON.readTree(json);
        if (!(value instanceof com.fasterxml.jackson.databind.node.ObjectNode object))
          throw new IllegalArgumentException("Expected an object for the entry definition");
        updated.put(code, object);
      } catch (IOException e) { throw new IllegalArgumentException("Invalid entry definition", e); }
      return new Definition(listId, providerDeclared, acceptsProposals, entries, updated);
    }
    CodelistPolicy policy() { return new CodelistPolicy(listId, providerDeclared, acceptsProposals, !definitions.isEmpty()); }
  }

  public RepositoryCodelists {
    if (format != 1 || codelists == null) throw new IllegalArgumentException("Unsupported authority codelist document");
    codelists.forEach((namespace, list) -> {
      requireNamespace(namespace);
      if (list == null) throw new IllegalArgumentException("Missing codelist definition");
    });
    codelists = Collections.unmodifiableMap(new TreeMap<>(codelists));
  }

  static void requireNamespace(String name) {
    if (name == null || !name.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_-]*)*"))
      throw new IllegalArgumentException("A lowercase codelist namespace is required");
  }

  RepositoryCodelists replace(String name, Definition replacement) {
    var lists = new TreeMap<>(codelists);
    if (replacement == null) lists.remove(name); else lists.put(name, replacement);
    return new RepositoryCodelists(1, lists);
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
