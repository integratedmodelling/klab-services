package org.integratedmodelling.klab.api.services.resources;

import java.util.Collection;
import java.util.Objects;
import java.util.TreeMap;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;

/**
 * Compact invalidation token for the caller's readable model sources. The envelope never
 * authorizes a model or grants access. Missing or incomplete catalogs cannot prove reuse.
 */
public record ValueSourceRevision(int version, String digest) implements java.io.Serializable {
  public static final int VERSION = 1;

  public ValueSourceRevision {
    if (version != VERSION || digest == null || !digest.matches("[0-9a-f]{64}"))
      throw new IllegalArgumentException("Invalid value source revision");
  }

  private static String hash(String source) {
    return SemanticValidationRequest.sourceHash(source);
  }

  public static ValueSourceRevision capture(String provider, Collection<KimNamespace> sources) {
    if (provider == null || provider.isBlank() || sources == null) return null;
    var ordered = new TreeMap<String, String>();
    for (var namespace : sources) {
      if (namespace == null || namespace.getUrn() == null) return null;
      var code = namespace.getSourceCode();
      if (code == null || code.isBlank()) return null;
      // Exact authored text includes nested operands, supplier literals and imported namespaces.
      // Editor timestamps and admission diagnostics are deliberately excluded.
      var fingerprint = hash(Objects.toString(namespace.getProjectName(), "") + "\n"
          + namespace.isInactive() + "\n" + namespace.isScenario() + "\n" + code);
      if (ordered.put(hash(namespace.getUrn()), fingerprint) != null) return null;
    }
    var token = new StringBuilder(hash(provider));
    ordered.forEach((urn, value) -> token.append(urn).append(value));
    return new ValueSourceRevision(VERSION, hash(token.toString()));
  }

  public static ValueSourceRevision merge(Collection<ValueSourceRevision> revisions) {
    if (revisions == null || revisions.isEmpty() || revisions.stream().anyMatch(Objects::isNull))
      return null;
    if (revisions.size() == 1) return revisions.iterator().next();
    return new ValueSourceRevision(VERSION,
        hash(String.join("", revisions.stream().map(ValueSourceRevision::digest).sorted().toList())));
  }
}
