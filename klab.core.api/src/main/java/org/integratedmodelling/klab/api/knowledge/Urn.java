package org.integratedmodelling.klab.api.knowledge;

import java.io.Serial;
import java.io.Serializable;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.organization.Project;
import org.integratedmodelling.klab.api.utils.Utils;

/**
 * Simple helper to decompose a URN into its constituents and access them with proper semantics.
 *
 * <p>URN is formatted as <node name>:<originator>:<namespace>:<resource id>[#params][@version]
 *
 * @author Ferd
 */
public class Urn implements Serializable {

  @Serial private static final long serialVersionUID = 4878712419393326978L;

  /**
   * A URN to pass to a service when submitting a resource, to indicate that the service is expected
   * to generate a complete URN from scratch.
   */
  public static final String UNDEFINED_URN = "X:X:X:X";

  public static final String SINGLE_PARAMETER_KEY = "value";

  private static final String RESOURCE_PATH = "[A-Za-z_][A-Za-z0-9_-]*(?:\\.[A-Za-z_][A-Za-z0-9_-]*)*";
  public static final Pattern URN_RESOURCE_PATTERN =
      Pattern.compile("(?:urn:klab:)?(?:" + RESOURCE_PATH + ":){3}" + RESOURCE_PATH
          + "(?:[@:][^\\s:#]+)?(?:#.+)?");
  public static final Pattern URN_KIM_OBJECT_PATTERN = Pattern.compile("[a-z]+(\\.[a-z]+)+");
  public static final Pattern URN_CONCEPT_PATTERN = Pattern.compile("[a-z]+:[A-Z]+");

  private String urn;
  private String fullUrn;
  private List<String> tokens = new ArrayList<>();
  private Map<String, String> parameters = new HashMap<>();

  public enum Type {
    /** A resource URN */
    RESOURCE,
    /** A model, acknowledgement, namespace/scenario, project or define */
    KIM_OBJECT,
    /** A concept or observable (no guarantee that it's meaningful) */
    OBSERVABLE,
    /** An http-based URL, observable only when it points to a remote observation (no guarantee) */
    REMOTE_URL,
    /** An non-http-based URL */
    URL,
    /** Returned by classify() when the passed string cannot be understood as one of the above */
    UNKNOWN
  }

  // for the deserializer - don't remove
  public Urn() {}

  /**
   * Pass a valid URN string. For now does no validation.
   *
   * @param urn
   */
  private Urn(String urn) {
    fullUrn = urn;
    if (urn.startsWith(KLAB_URN_PREFIX)) {
      urn = urn.substring(KLAB_URN_PREFIX.length());
    }
    int fragment = urn.indexOf('#');
    if (fragment >= 0) {
      readParameters(urn.substring(fragment + 1), parameters, true);
      urn = urn.substring(0, fragment);
    }
    this.urn = urn;
    this.tokens = Arrays.asList(urn.split(":"));
  }

  private Urn(String urn, Map<String, String> urnParameters) {
    this(urn);
    if (urnParameters != null && !urnParameters.isEmpty()) {
      this.parameters.putAll(urnParameters);
      this.fullUrn = applyParameters(urn, new TreeMap<>(parameters));
    }
  }

  /**
   * Node name, mandatory in all URNs. In universal ones it will be "klab". In local ones, it will
   * be "local".
   *
   * @return the node name.
   */
  public String getNodeName() {
    return tokens.getFirst();
  }

  /**
   * Length is the number of colon-separated tokens in the URN.
   *
   * @return
   */
  public int length() {
    return tokens.size();
  }

  /**
   * Whether the URN should be processed by the same engine that generates it.
   *
   * @return true if local
   */
  public boolean isLocal() {
    return getNodeName().equals("local");
  }

  /**
   * Return either an empty array for no parameter present, or an array of values with one or more
   * values for the passed parameter set in the url as independent parts. E.g. url#a&b&C would
   * return a, b, C.
   *
   * @param parameter
   * @return
   */
  public String[] getSplitParameter(String parameter) {
    if (parameters.containsKey(parameter)) {
      String ss = parameters.get(parameter);
      if (ss == null) {
        ss = "";
      }
      return ss.split(",");
    }
    return new String[] {};
  }

  /**
   * Whether the URN can be processed by any node. In this case, the URN has no attached data and
   * the catalog name is the ID of the adapter that will process it. If we don't have the adapter,
   * we will choose a node among those that do, using the load factor or some other criterion.
   *
   * @return true if universal.
   */
  public boolean isUniversal() {
    return getNodeName().equals("klab");
  }

  /**
   * Return the catalog for the resource. In local resources, this is the originator ID. In
   * universal resources, this is the adapter ID. Never null.
   *
   * @return the originator
   */
  public String getCatalog() {
    return tokens.size() > 1 ? tokens.get(1) : null;
  }

  /** Return the namespace of the resource. */
  public String getNamespace() {
    return tokens.size() > 2 ? tokens.get(2) : null;
  }

  /**
   * Return the resource ID. Never null.
   *
   * @return the resource id.
   */
  public String getResourceId() {
    return tokens.size() > 3 ? tokens.get(3) : null;
  }

  /**
   * Return the version, if any.
   *
   * @return
   */
  public Version getVersion() {
    return tokens.size() > 4 ? new Version(tokens.get(4)) : Version.ANY_VERSION;
  }

  /**
   * Unmodified URN string without parameters
   *
   * @return the unmodified URN.
   */
  public String getUrn() {
    return urn;
  }

  @Override
  public String toString() {
    return fullUrn;
  }

  /** Text passed to an adapter, including explicit k.IM map entries on retained models. */
  public String toInvocationString() {
    if (parameters.isEmpty()) return fullUrn;
    int fragment = fullUrn.indexOf('#');
    Map<String, String> original = new HashMap<>();
    if (fragment >= 0) {
      readParameters(fullUrn.substring(fragment + 1), original, true);
      if (original.equals(parameters)) return fullUrn;
    }
    // Older saved k.IM models stored explicit literals only in the map, including the
    // pair of display quotes added by ParsedLiteral.encode().
    var effective = new TreeMap<>(parameters);
    effective.replaceAll((key, value) -> !Objects.equals(original.get(key), value)
        && value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
            ? value.substring(1, value.length() - 1) : value);
    return applyParameters(fullUrn, effective);
  }

  public Map<String, String> getParameters() {
    return parameters;
  }

  public static Type classify(String urn) {

    /** FIXME many of these tests are weak */
    if (urn.startsWith("http") && urn.contains("//:") && !urn.contains(" ")) {
      return Type.REMOTE_URL;
    } else if (urn.contains("/:") && !urn.contains(" ")) {
      return Type.URL;
    } else if (URN_RESOURCE_PATTERN.matcher(urn).matches()) {
      return Type.RESOURCE;
    } else if (URN_KIM_OBJECT_PATTERN.matcher(urn).find()) {
      return Type.KIM_OBJECT;
    } else if (URN_CONCEPT_PATTERN.matcher(urn).find()) {
      return Type.OBSERVABLE;
    }

    return Type.UNKNOWN;
  }

  public static final String KLAB_URN_PREFIX = "urn:klab:";
  public static final String LOCAL_URN_PREFIX = "urn:klab:local:";
  public static final String VOID_URN_PREFIX = "urn:klab:void:";
  public static final String LOCAL_FILE_PREFIX = "file:";
  public static final String INLINE_SERVICE_ID = "inline";
  public static final String RESOURCES_CATALOG_ID = "resources";

  public static boolean isLocal(String urn) {
    return urn.startsWith(LOCAL_URN_PREFIX)
        || urn.startsWith("local:")
        || urn.startsWith(LOCAL_FILE_PREFIX);
  }

  public static boolean isAtomicConcept(String urn) {
    return !urn.trim().contains(" ") && URN_CONCEPT_PATTERN.matcher(urn).find();
  }

  public static boolean isUniversal(String urn) {
    return urn.startsWith(KLAB_URN_PREFIX) || urn.startsWith("klab:");
  }

  public String getLocalUrn(String resourceId, Project project, String owner) {
    return "local:" + owner + ":" + project.getUrn() + ":" + resourceId;
  }

  public static void main(String[] a) {
    Utils.CLI
        .create()
        .with(
            "classify",
            args -> {
              if (args.length <= 1) {
                System.out.println("Usage: classify <resourceId>");
                return;
              }
              String resourceId = String.join(" ", args);
              System.out.println(resourceId + " => " + classify(resourceId));
            })
        .run();
  }

  /**
   * Create a new local URN with the passed project instead of the original.
   *
   * @param urn
   * @param projectName
   * @return
   */
  public static String changeLocalProject(String urn, String projectName) {

    if (!isLocal(urn)) {
      throw new IllegalArgumentException("cannot change project name in non-local URN " + urn);
    }
    int fieldIndex = urn.startsWith(LOCAL_URN_PREFIX) ? 4 : 2;
    String ret = "";
    int i = 0;
    for (String field : urn.split(":")) {
      ret += (ret.isEmpty() ? "" : ":") + (i == fieldIndex ? projectName : field);
      i++;
    }
    return ret;
  }

  public static Map<String, String> parseParameters(String uu) {
    Map<String, String> ret = new HashMap<>();
    readParameters(uu, ret, false);
    return ret;
  }

  private static void readParameters(String fragment, Map<String, String> result, boolean joinFlags) {
    if (fragment.isEmpty()) return;
    // A '?' cannot begin a k.IM tag name. Mark form-encoded invocation maps so literal
    // percent escapes and plus signs in existing catalog fragments retain their meaning.
    boolean encoded = fragment.startsWith("?");
    if (encoded) fragment = fragment.substring(1);
    for (String part : fragment.split("&")) {
      int equals = part.indexOf('=');
      if (equals >= 0) {
        String key = part.substring(0, equals);
        String value = part.substring(equals + 1);
        result.put(encoded ? URLDecoder.decode(key, StandardCharsets.UTF_8) : key,
            encoded ? URLDecoder.decode(value, StandardCharsets.UTF_8) : value);
      } else if (joinFlags) {
        result.merge(SINGLE_PARAMETER_KEY, part, (left, right) -> left + "," + right);
      } else {
        result.put(SINGLE_PARAMETER_KEY, part);
      }
    }
  }

  /**
   * Split off the fragment and return the parsed parameter map along with the clean URN.
   *
   * @param urn
   * @return
   */
  public static Pair<String, Map<String, String>> resolveParameters(String urn) {
    Map<String, String> parameters = new HashMap<>();
    String clean = urn;
    if (urn.contains("#")) {
      int fragment = urn.indexOf('#');
      clean = urn.substring(0, fragment);
      readParameters(urn.substring(fragment + 1), parameters, false);
    }
    return Pair.of(clean, parameters);
  }

  public boolean isUrn(String urn) {
    // at least two colons in successive positions with something in the middle
    int ln = urn.indexOf(':');
    return ln > 0 && urn.lastIndexOf(':') > (ln + 1);
  }

  public static Urn of(String urn) {
    return new Urn(urn);
  }

  public static Urn of(String urn, Map<String, String> urnParameters) {
    return new Urn(urn, urnParameters);
  }

  public static String applyParameters(String urn, Map<String, String> urnParameters) {
    String base = removeParameters(urn);
    if (urnParameters == null || urnParameters.isEmpty()) return base;
    var parts = new StringJoiner("&");
    boolean encoded = false;
    for (var entry : urnParameters.entrySet()) {
      String key = URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8);
      String value = URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8);
      encoded |= !key.equals(entry.getKey()) || !value.equals(entry.getValue());
      parts.add(key + "=" + value);
    }
    return base + (encoded ? "#?" : "#") + parts;
  }

  public static String removeParameters(String urn) {
    int pound = urn.indexOf('#');
    return pound >= 0 ? urn.substring(0, pound) : urn;
  }
}
