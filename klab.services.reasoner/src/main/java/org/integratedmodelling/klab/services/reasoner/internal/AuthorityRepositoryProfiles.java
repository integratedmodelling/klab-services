package org.integratedmodelling.klab.services.reasoner.internal;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.lib.ObjectId;
import org.integratedmodelling.klab.api.services.Authority;

/** Resolve only profiles explicitly selected by the LAND worldview against its repository commit. */
final class AuthorityRepositoryProfiles {
  static final String PARAMETER = "harmonizedComparison";
  private static final String LAND = "klab.authority.land";
  private static final int MAX_BYTES = 128 * 1024;
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  static List<String> names(Authority.ConfigurationRequest request) {
    if (!LAND.equals(request.parameters().get("urn"))) return List.of();
    var value = request.parameters().get(PARAMETER);
    if (value == null) return List.of();
    var names = new ArrayList<String>();
    var unique = new HashSet<String>();
    for (var entry : entries(value)) {
      if (!(entry instanceof String name)) continue;
      if (!name.matches("[a-z0-9][a-z0-9-]{0,63}"))
        throw new IllegalArgumentException("Invalid LAND comparison profile name: " + name);
      if (!unique.add(name)) throw new IllegalArgumentException("Duplicate LAND comparison profile: " + name);
      names.add(name);
    }
    if (!names.isEmpty() && !request.parameters().containsKey("repository"))
      throw new IllegalArgumentException("Named LAND comparison profiles require a configured repository");
    return List.copyOf(names);
  }

  static Map<String, AuthorityGitRepository.Blob> read(
      AuthorityGitRepository git, ObjectId head, List<String> names) {
    var profiles = new LinkedHashMap<String, AuthorityGitRepository.Blob>();
    for (var name : names) {
      // Only names validated by names() are carried in a route.
      profiles.put(name, git.readBlob(head, "profiles/" + name + ".json", MAX_BYTES));
    }
    return profiles;
  }

  static Object resolve(Object value, Map<String, AuthorityGitRepository.Blob> profiles) {
    if (profiles.isEmpty()) return value;
    if (value instanceof String name) return parse(name, profiles.get(name));
    var resolved = new ArrayList<>();
    for (var entry : entries(value))
      resolved.add(entry instanceof String name ? parse(name, profiles.get(name)) : entry);
    return List.copyOf(resolved);
  }

  private static Collection<?> entries(Object value) {
    var entries = value instanceof Collection<?> values ? values : List.of(value);
    if (entries.isEmpty() || entries.size() > 16)
      throw new IllegalArgumentException("Expected 1 to 16 harmonized comparison profiles");
    return entries;
  }

  private static Map<String, Object> parse(String name, AuthorityGitRepository.Blob blob) {
    if (blob == null || blob.bytes() == null)
      throw new IllegalArgumentException("LAND comparison profile not found: profiles/" + name + ".json");
    try {
      var profile = JSON.readValue(blob.bytes(), new TypeReference<Map<String, Object>>() {});
      if (profile == null || !name.equals(profile.get("id")))
        throw new IllegalArgumentException("LAND comparison profile id must match its filename: " + name);
      return profile;
    } catch (IOException e) {
      throw new IllegalArgumentException("Invalid JSON in LAND comparison profile " + name, e);
    }
  }

  private AuthorityRepositoryProfiles() {}
}
