package org.integratedmodelling.klab.api.services.resources;

import java.util.regex.Pattern;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.utils.Utils;

/** The editable components of a published resource URN. The destination sets the service name. */
public record PublicationCoordinates(String catalog, String namespace, String resourceId) {
  private static final Pattern COMPONENT = Pattern.compile("[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_-]*)*");

  public static PublicationCoordinates fromSourceUrn(String urn) {
    if (urn == null) return new PublicationCoordinates("", "", "");
    var value = urn.startsWith(Urn.KLAB_URN_PREFIX) ? urn.substring(Urn.KLAB_URN_PREFIX.length()) : urn;
    var parts = value.split("[@#]", 2)[0].split(":", -1);
    if (parts.length != 4) return new PublicationCoordinates("", "", "");
    return new PublicationCoordinates("staging".equalsIgnoreCase(parts[1]) ? "" : parts[1], parts[2], parts[3]);
  }

  public static String serviceComponent(String serviceName) {
    return Utils.Urns.sanitizeUrnComponent(serviceName);
  }

  public static String componentError(String value) {
    if (value == null || value.isEmpty()) return "Enter a value.";
    return COMPONENT.matcher(value).matches()
        ? null
        : "Use lowercase letters, digits, hyphens, and underscores. Start each dot-separated part with a letter.";
  }

  public String catalogError() {
    return "staging".equals(catalog) ? "Choose a catalog other than staging." : componentError(catalog);
  }

  public void validate() {
    requireValid("Catalog", catalogError());
    requireValid("Namespace", componentError(namespace));
    requireValid("Resource ID", componentError(resourceId));
  }

  public String urn(String serviceName) {
    validate();
    return String.join(":", serviceComponent(serviceName), catalog, namespace, resourceId);
  }

  private static void requireValid(String field, String error) {
    if (error != null) throw new KlabIllegalArgumentException(field + ": " + error);
  }
}
