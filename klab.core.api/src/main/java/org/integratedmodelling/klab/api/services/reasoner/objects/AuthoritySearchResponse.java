package org.integratedmodelling.klab.api.services.reasoner.objects;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.services.resources.objects.AuthorityIdentity;
import org.integratedmodelling.klab.api.services.runtime.Notification;

/** OK with an empty matches list is distinct from unsupported, unavailable and failed searches.
 * total counts the provider-returned candidate list, not its underlying catalog. nextOffset is -1
 * at the end of that list. Documentation is obtained through the authenticated documentation API. */
public record AuthoritySearchResponse(Status status, List<AuthorityIdentity> matches,
    int total, int nextOffset, List<Notification> notifications,
    Map<String, String> catalogs, List<String> codelists, Map<String, List<String>> memberships) {
  public enum Status { OK, UNSUPPORTED, UNAVAILABLE, FAILED }
  public AuthoritySearchResponse(Status status, List<AuthorityIdentity> matches, int total,
      int nextOffset, List<Notification> notifications) {
    this(status, matches, total, nextOffset, notifications, Map.of(), List.of(), Map.of());
  }

  public AuthoritySearchResponse {
    matches = matches == null ? List.of() : List.copyOf(matches);
    notifications = notifications == null ? List.of() : List.copyOf(notifications);
    catalogs = catalogs == null ? Map.of() : Map.copyOf(catalogs);
    codelists = codelists == null ? List.of() : List.copyOf(codelists);
    memberships = memberships == null ? Map.of() : Map.copyOf(memberships);
  }
  public static AuthoritySearchResponse failure(Status status, String message) {
    return new AuthoritySearchResponse(status, List.of(), 0, -1, List.of(Notification.error(message)));
  }
}
