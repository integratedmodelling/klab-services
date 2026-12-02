package org.integratedmodelling.klab.api.services.reasoner.objects;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.knowledge.Codelist;

/** Published lists contain approved mappings only. Review history is separate and immutable. */
public record AuthorityCodelistResponse(long revision, Map<String, Codelist> codelists,
    List<Proposal> proposals, Map<String, CodelistPolicy> policies, RepositoryStatus repository,
    org.integratedmodelling.klab.api.services.Authority.EntryEditor editor, Map<String, String> catalogNames) {
  public AuthorityCodelistResponse(long revision, Map<String, Codelist> codelists, List<Proposal> proposals,
      Map<String, CodelistPolicy> policies, RepositoryStatus repository,
      org.integratedmodelling.klab.api.services.Authority.EntryEditor editor) {
    this(revision, codelists, proposals, policies, repository, editor, Map.of());
  }
  /** Absent on legacy service-local lists. The revision is the published Git blob. */
  public record RepositoryStatus(String revision, boolean writable) {}
  public AuthorityCodelistResponse(long revision, Map<String, Codelist> codelists,
      List<Proposal> proposals, Map<String, CodelistPolicy> policies) {
    this(revision, codelists, proposals, policies, null, null);
  }
  public AuthorityCodelistResponse {
    policies = policies == null ? Map.of() : Map.copyOf(policies);
    catalogNames = catalogNames == null ? Map.of() : Map.copyOf(catalogNames);
  }
  public AuthorityCodelistResponse(long revision, Map<String, Codelist> codelists, List<Proposal> proposals) {
    this(revision, codelists, proposals, Map.of());
  }
  /** Keyed by bound namespace. listId is the published catalog name for this binding. */
  public record CodelistPolicy(String listId, boolean providerDeclared, boolean acceptsProposals, boolean entryEditor) {
    public CodelistPolicy(String listId, boolean providerDeclared, boolean acceptsProposals) {
      this(listId, providerDeclared, acceptsProposals, false);
    }
  }
  public enum Status { PENDING, ACCEPTED, REDIRECTED, REJECTED, DELETED, MANAGED }
  public record Proposal(String id, String namespace, String alias, String identity,
      Status status, String approvedAlias, String message, String submittedBy, String reviewedBy,
      long revision, List<AuthorityCodelistRequest.Source> sources) {}
}
