package org.integratedmodelling.klab.api.services.reasoner.objects;

/** Commands use worldview-local authority and namespace names; revisions protect review decisions. */
public record AuthorityCodelistRequest(
    Operation operation, String authority, String namespace, String alias, String identity,
    String proposalId, long expectedRevision, Decision decision, String approvedAlias,
    String message, Source source, String definition, String catalog, String newName) {
  public AuthorityCodelistRequest(Operation operation, String authority, String namespace, String alias, String identity,
      String proposalId, long expectedRevision, Decision decision, String approvedAlias, String message, Source source,
      String definition) {
    this(operation, authority, namespace, alias, identity, proposalId, expectedRevision, decision, approvedAlias,
        message, source, definition, null, null);
  }
  public AuthorityCodelistRequest(Operation operation, String authority, String namespace, String alias, String identity,
      String proposalId, long expectedRevision, Decision decision, String approvedAlias, String message, Source source) {
    this(operation, authority, namespace, alias, identity, proposalId, expectedRevision, decision, approvedAlias, message, source, null);
  }
  public enum Operation {
    LIST, SUBMIT, REVIEW, CREATE, UPDATE, DELETE, CREATE_LIST, DELETE_LIST, GET_DEFINITION, UPDATE_DEFINITION,
    RENAME_LIST, RENAME_CATALOG, LIST_CATALOGS, RELOAD_REPOSITORY;

    public boolean listsNames() { return this == LIST || this == LIST_CATALOGS; }
    public boolean requiresAdministrator() { return !listsNames() && this != SUBMIT && this != GET_DEFINITION; }
  }
  public enum Decision { ACCEPT, REJECT }
  /** Hash binds a marker to the parsed source; offsets alone are not stable identities. */
  public record Source(String document, String sourceHash, int offset, int length) {}
  public AuthorityCodelistRequest {
    if (operation == null || authority == null || authority.isBlank())
      throw new IllegalArgumentException("Operation and authority are required");
  }
}
