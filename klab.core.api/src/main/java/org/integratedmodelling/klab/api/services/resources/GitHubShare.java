package org.integratedmodelling.klab.api.services.resources;

import java.util.List;

/** Only CREATE may change the project or GitHub. Credentials stay on the hosting service. */
public final class GitHubShare {
  private GitHubShare() {}

  public enum Action { CREDENTIALS, OWNERS, CHECK, CREATE }

  public record Credential(String id, String label) {
    @Override public String toString() { return label; }
  }

  /** login binds confirmation to the account discovered with the selected credential. */
  public record Request(Action action, String credentialId, String login, String owner,
                        Boolean privateRepository) {}

  /** A partial publication may have both a repository metadata update and an error. */
  public record Result(List<Credential> credentials, List<String> owners, String login,
                       String error, List<ResourceSet> changes) {
    public static Result failure(String message) {
      return new Result(List.of(), List.of(), null, message, List.of());
    }
  }
}
