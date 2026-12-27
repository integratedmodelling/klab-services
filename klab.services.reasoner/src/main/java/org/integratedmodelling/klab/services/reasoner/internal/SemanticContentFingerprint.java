package org.integratedmodelling.klab.services.reasoner.internal;

import com.fasterxml.jackson.databind.SerializationFeature;
import java.security.MessageDigest;
import java.util.*;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.services.AuthorityPreviewContext;

/** Versioned semantic input identity; distinct from admission keys and ontology commitments. */
public final class SemanticContentFingerprint {
  public static final String VERSION = "semantic-content-v2";
  private SemanticContentFingerprint() {}

  static String compute(Worldview worldview, Map<String,byte[]> core, Map<String,String> locators,
      String compiler, String operands, Object authorityContent, Object publishedCodelists) {
    return inputs(worldview, core, locators, compiler, operands).compute(authorityContent, publishedCodelists);
  }

  static Inputs inputs(Worldview worldview, Map<String,byte[]> core, Map<String,String> locators,
      String compiler, String operands) {
    if (worldview.getUrn() == null || worldview.getUrn().isBlank())
      throw new IllegalArgumentException("Semantic content requires a stable worldview namespace");
    var bindings = worldview.getAuthorityBindings().stream()
        .sorted(Comparator.comparing(Worldview.AuthorityBinding::localId))
        .map(b -> Arrays.asList(b.localId(), b.rootIdentity(), b.sourceOntology(), b.sourceHash(),
            b.provider(), b.componentUrn(), b.componentVersion())).toList();
    var coreHashes = new TreeMap<String,String>();
    core.forEach((name, bytes) -> coreHashes.put(name, sha256(bytes)));
    // Fixed typed fields only: arbitrary configuration/response fields are never stripped.
    // The Resources instance ID is generated on reconstruction. Keep it in commitment/
    // admission guards, not content identity. The semantic namespace and all typed inputs
    // below distinguish worldviews and changes within a worldview.
    return new Inputs(Arrays.asList(
        worldview.getUrn(), new TreeMap<>(SemanticEnvironmentFactory.sources(worldview)),
        SemanticEnvironmentFactory.sourceOrder(worldview), bindings, coreHashes,
        new TreeMap<>(locators), compiler, operands), List.copyOf(worldview.getAuthorityBindings()));
  }

  /** Reuse the source and core hashes computed at seal time. No provider projections or
   * additional canonical serialization until the first interactive preview for a provider. */
  record Inputs(List<Object> shared, List<Worldview.AuthorityBinding> bindings) {
    private static final String PREVIEW = "authority-preview-v1";

    String compute(Object authorityContent, Object publishedCodelists) {
      var fields = new ArrayList<Object>();
      fields.add(VERSION);
      fields.addAll(shared);
      fields.add(authorityContent);
      fields.add(publishedCodelists);
      return VERSION + ":" + sha256(canonical(fields));
    }

    AuthorityPreviewContext previews(CapturedAuthorityCatalog authorities, Object publishedCodelists) {
      var cache = new java.util.concurrent.ConcurrentHashMap<String,String>();
      return provider -> {
        if (provider == null || provider.isBlank() || !(publishedCodelists instanceof Map<?,?> lists))
          return null;
        return cache.computeIfAbsent(provider, urn -> {
          var mappings = new HashMap<>(lists);
          boolean bound = false;
          for (var binding : bindings) {
            if (binding.provider().urn().equals(urn)) {
              bound = true;
              mappings.remove(binding.localId());
            }
          }
          if (!bound) return null;
          var recipe = authorities.previewRecipe(bindings, urn);
          return PREVIEW + ":" + sha256(canonical(Arrays.asList(PREVIEW, urn, shared, recipe, mappings)));
        });
      };
    }
  }
  private static final com.fasterxml.jackson.databind.ObjectMapper CANONICAL = JacksonConfiguration.newObjectMapper()
      .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

  static byte[] canonical(Object value) {
    try { return CANONICAL.writeValueAsBytes(value); }
    catch (Exception e) { throw new IllegalArgumentException("Cannot encode semantic content", e); }
  }
  static String sha256(byte[] bytes) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    catch (Exception e) { throw new IllegalStateException(e); }
  }
}
