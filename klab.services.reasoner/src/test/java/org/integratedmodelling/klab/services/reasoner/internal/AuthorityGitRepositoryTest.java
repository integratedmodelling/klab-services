package org.integratedmodelling.klab.services.reasoner.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ConcurrentModificationException;
import java.util.Map;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.transport.RefSpec;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest.Operation;
import org.integratedmodelling.klab.api.services.resources.objects.AuthorityIdentity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuthorityGitRepositoryTest {
  @TempDir Path temp;
  final String path = "authorities/test.provider/imod/TEST/codelists.json";
  final Authority provider = mock(Authority.class);
  final AuthorityBindings.Binding binding = new AuthorityBindings.Binding(
      new Authority.ConfigurationRequest("imod", "TEST", "example:Root", Map.of(
          "urn", "test.provider", "repository", "https://example.org/shared", "credentialSet", "writer")),
      provider, "configuration");

  String seedRemote() throws Exception {
    var remote = temp.resolve("remote.git");
    try (var bare = Git.init().setDirectory(remote.toFile()).setBare(true).setInitialBranch("main").call();
         var git = Git.init().setDirectory(temp.resolve("seed").toFile()).setInitialBranch("main").call()) {
      var file = temp.resolve("seed").resolve(path);
      Files.createDirectories(file.getParent());
      Files.write(file, RepositoryCodelists.EMPTY.replace("test.codes", new RepositoryCodelists.Definition(
          "codes", true, false, Map.of("Initial", "123"))).bytes());
      Files.writeString(temp.resolve("seed/README.md"), "Other repository content");
      git.add().addFilepattern(".").call();
      git.commit().setMessage("Initial").setAuthor("test","test@example.org").call();
      git.push().setRemote(remote.toUri().toString()).setRefSpecs(new RefSpec("refs/heads/main:refs/heads/main")).call();
    }
    return remote.toUri().toString();
  }

  AuthorityCodelists open(AuthorityGitRepository git, boolean writable) {
    var version = git.read(git.head(true), path);
    return AuthorityCodelists.editing(binding, temp.resolve("ledger"), version, writable
        ? (doc, message) -> git.commit(path, version, doc, message, null) : null);
  }
  AuthorityCodelistRequest command(Operation op, String ns, String alias, String renamed, String code, long revision) {
    return new AuthorityCodelistRequest(op, "TEST", ns, alias, code, null, revision, null, renamed, null, null);
  }
  AuthorityCodelistRequest rename(Operation op, String from, String to, long revision) {
    return new AuthorityCodelistRequest(op, "TEST", op == Operation.RENAME_LIST ? from : null, null, null, null,
        revision, null, null, null, null, null, op == Operation.RENAME_CATALOG ? from : null, to);
  }

  @Test void catalogRenameUpdatesEveryPublishedReferenceInOneCommitAndKeepsProviderRulesReachable() throws Exception {
    var url = seedRemote();
    var writer = new AuthorityGitRepository(temp.resolve("writer"), url);
    var reader = new AuthorityGitRepository(temp.resolve("reader"), url);
    var base = writer.read(writer.head(true), path);
    var primary = base.document().codelists().get("test.codes").withDefinition("123", "{\"minimum\":0.75}");
    var seed = base.document().replace("test.codes", primary).replace("test.other", primary)
        .replace("test.separate", new RepositoryCodelists.Definition("separate", true, false, Map.of()));
    writer.commit(path, base, seed, "Seed second namespace and rule", null);
    var before = writer.head(true);
    var lists = open(writer, true);
    long revision = lists.revision();
    for (String invalid : java.util.List.of("separate", "bad/catalog"))
      assertThrows(IllegalArgumentException.class, () -> lists.execute(rename(Operation.RENAME_CATALOG, "codes", invalid, revision), "admin"));
    lists.execute(rename(Operation.RENAME_CATALOG, "codes", "codes", revision), "admin");
    assertEquals(before, writer.head(true));
    var command = rename(Operation.RENAME_CATALOG, "codes", "records", revision);
    assertThrows(SecurityException.class, () -> open(reader, false).execute(command, "reader"));
    var renamed = lists.execute(command, "admin");
    assertEquals(Map.of("codes", "records", "separate", "separate"), renamed.catalogNames());
    var namesOnly = open(reader, false).execute(command(Operation.LIST_CATALOGS, null, null, null, null, 0), "reader");
    assertEquals(renamed.catalogNames(), namesOnly.catalogNames());
    assertTrue(namesOnly.codelists().isEmpty());
    assertTrue(namesOnly.proposals().isEmpty());
    var published = reader.read(reader.head(true), path);
    assertEquals("records", published.document().codelists().get("test.codes").listId());
    assertEquals("records", published.document().codelists().get("test.other").listId());
    assertEquals("separate", published.document().codelists().get("test.separate").listId());
    assertEquals(seed.entryDefinitions(), published.document().entryDefinitions());
    long oldRevision = new AuthorityCodelists(binding, null, seed).revision();
    var accepted = new AuthorityCodelists(binding, null, published.document());
    assertNotEquals(oldRevision, accepted.revision());
    assertEquals(accepted.revision(), new AuthorityCodelists(binding, null, RepositoryCodelists.parse(published.json())).revision());
    assertEquals(primary.entries(), published.document().codelists().get("test.other").entries());
    assertThrows(ConcurrentModificationException.class, () -> open(reader, true).execute(command, "stale"));
    try (var remote = Git.open(temp.resolve("remote.git").toFile())) {
      assertEquals(before, remote.getRepository().resolve("refs/heads/main^"));
    }
    verifyNoInteractions(provider);
    // A public catalog name can also be a valid free-text provider query.
    var searchable = new AuthorityBindings();
    var live = mock(Authority.Capabilities.class);
    when(provider.getCapabilities()).thenReturn(live);
    when(live.isSearchable()).thenReturn(true);
    when(provider.configure(AuthorityBindings.providerRequest(binding.request()))).thenReturn("configuration");
    var term = new AuthorityIdentity(); term.setId("other"); term.setLabel("Records");
    var member = new AuthorityIdentity(); member.setId("123"); member.setLabel("Example member");
    when(provider.search("records", null, "configuration")).thenReturn(java.util.List.of(term));
    when(provider.resolveIdentity("configuration","123")).thenReturn(member);
    searchable.configure(binding.request(), provider, published.document());
    var search = searchable.search(new org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchRequest(
        "TEST","records",null,0,10));
    assertEquals(java.util.Set.of("other","123"), search.matches().stream().map(AuthorityIdentity::getId)
        .collect(java.util.stream.Collectors.toSet()));
    verify(provider, never()).search("codes", null, "configuration");
    when(provider.codelistEntryEditor("configuration", "codes", "123")).thenReturn(new Authority.EntryEditor("Minimum", "{}", "{}"));
    assertEquals("{\"minimum\":0.75}", open(reader, false).execute(
        command(Operation.GET_DEFINITION, "test.other", "Initial", null, null, 0), "reader").editor().value());
    var fresh = open(reader, true);
    fresh.execute(rename(Operation.RENAME_CATALOG, "records", "codes", fresh.revision()), "admin");
    assertEquals(seed, writer.read(writer.head(true), path).document());
  }

  @Test void pendingAndReviewedProposalsFollowRepeatedGitRenamesEvenWhenOldNamespaceIsReused() throws Exception {
    var url = seedRemote();
    var writer = new AuthorityGitRepository(temp.resolve("writer"), url);
    var reader = new AuthorityGitRepository(temp.resolve("reader"), url);
    var start = writer.read(writer.head(true), path);
    var list = new RepositoryCodelists.Definition("records", true, true, Map.of("Initial","123"));
    writer.commit(path, start, start.document().replace("test.requests", list), "Original format without proposal keys", null);
    var identity = new AuthorityIdentity(); identity.setId("123");
    when(provider.resolveIdentity("configuration", "123")).thenReturn(identity);
    var first = open(writer, true);
    var submit = command(Operation.SUBMIT, "test.requests", "Next", null, "123", 0);
    String id = first.execute(submit, "contributor").proposals().getFirst().id();
    clearInvocations(provider);
    var saved = first.execute(rename(Operation.RENAME_LIST, "test.requests", "test.new", first.revision()), "admin");
    assertEquals("test.new", saved.proposals().getFirst().namespace());
    var fresh = open(reader, true);
    assertFalse(fresh.namespaces().contains("test.requests"));
    var beforeRename = new AuthorityCodelists(binding, null, start.document().replace("test.requests", list)).revision();
    assertNotEquals(beforeRename, new AuthorityCodelists(binding, null, reader.read(reader.head(false), path).document()).revision());
    assertEquals(java.util.List.of("test.codes:Initial","test.new:Initial"), fresh.aliases("123"));
    assertEquals("test.new", fresh.snapshot().codelists().get("test.new").getUrn());
    assertEquals("records", fresh.snapshot().policies().get("test.new").listId());
    assertThrows(IllegalArgumentException.class, () -> fresh.execute(rename(Operation.RENAME_LIST,"test.new","test.codes",fresh.revision()),"admin"));
    fresh.execute(command(Operation.CREATE_LIST, "test.requests", null, null, null, fresh.revision()), "admin");
    verifyNoInteractions(provider);
    var afterReuse = open(reader, true);
    assertEquals(id, afterReuse.execute(command(Operation.SUBMIT, "test.new", "Next", null, "123", 0), "contributor")
        .proposals().getFirst().id());
    assertEquals(2, afterReuse.execute(submit, "other").proposals().size());
    var wrong = new AuthorityCodelistRequest(Operation.REVIEW, "TEST", "test.requests", null, null, id, afterReuse.revision(),
        AuthorityCodelistRequest.Decision.ACCEPT, null, null, null);
    var reviewer = open(writer, true);
    assertThrows(IllegalArgumentException.class, () -> reviewer.execute(wrong, "admin"));
    reviewer.execute(new AuthorityCodelistRequest(Operation.REVIEW, "TEST", "test.new", null, null, id, reviewer.revision(),
        AuthorityCodelistRequest.Decision.ACCEPT, null, null, null), "admin");
    var last = open(reader, true);
    last.execute(rename(Operation.RENAME_LIST, "test.new", "test.reviewed", last.revision()), "admin");
    var reopened = open(writer, false);
    assertEquals("123", reopened.resolve("test.reviewed", "Next"));
    assertNull(reopened.resolve("test.requests", "Next"));
    var history = reopened.snapshot().proposals();
    assertEquals("test.reviewed", history.getFirst().namespace());
    assertEquals("ACCEPTED", history.getFirst().status().name());
    assertEquals("test.requests", history.getLast().namespace());
    assertFalse(writer.read(writer.head(true), path).json().contains("contributor"));
  }

  @Test void advertisedCatalogWithoutAnAliasListCanBeRenamedAndReservesItsProviderId() throws Exception {
    var git = new AuthorityGitRepository(temp.resolve("writer"), seedRemote());
    var base = git.read(git.head(true), path);
    var editor = AuthorityCodelists.editing(binding, null, base, (doc, message) -> git.commit(path, base, doc, message, null),
        java.util.List.of("codes", "groups"));
    var revision = editor.revision();
    assertThrows(IllegalArgumentException.class, () -> editor.execute(rename(Operation.RENAME_CATALOG, "codes", "groups", revision), "admin"));
    assertThrows(IllegalArgumentException.class, () -> editor.execute(rename(Operation.RENAME_CATALOG, "unknown", "soils", revision), "admin"));
    assertEquals("soils", editor.execute(rename(Operation.RENAME_CATALOG, "groups", "soils", revision), "admin").catalogNames().get("groups"));
    var repos = spy(new AuthorityRepositories(temp));
    doReturn(git).when(repos).mirror("https://example.org/shared");
    assertEquals("soils", repos.previewData(binding.request(), true).catalogName("groups"));
    var lists = repos.publicLists(binding.request());
    assertEquals("groups", lists.providerCatalog("soils"));
    assertEquals("unrelated", lists.providerCatalog("unrelated"));
    verifyNoInteractions(provider);
  }
  @Test void replicasCommitToMainWithoutOverwritingConcurrentEditsAndFrozenReadersStayPinned() throws Exception {
    String url = seedRemote();
    var a = new AuthorityGitRepository(temp.resolve("a"), url);
    var b = new AuthorityGitRepository(temp.resolve("b"), url);
    var frozen = new AuthorityCodelists(binding, null, a.read(a.head(false), path).document());
    for (int i = 0; i < 100; i++) assertEquals("123", frozen.resolve("test.codes", "Initial"));
    verifyNoInteractions(provider);
    var first = open(a, true);
    var stale = open(b, true);
    assertThrows(IllegalArgumentException.class, () -> first.execute(
        command(Operation.CREATE_LIST, "test.working_v1", null, null, null, first.revision()), "admin"));
    var create = command(Operation.CREATE_LIST, "test.working", null, null, null, first.revision());
    first.execute(create, "admin");
    var competing = command(Operation.CREATE_LIST, "test.competing", null, null, null, stale.revision());
    assertThrows(ConcurrentModificationException.class, () -> stale.execute(competing, "admin"));
    var reader = open(b, false);
    assertTrue(reader.namespaces().contains("test.working"));
    assertFalse(reader.snapshot().repository().writable());
    assertThrows(SecurityException.class, () -> reader.execute(
        command(Operation.DELETE_LIST, "test.codes", null, null, null, reader.revision()), "admin"));
    var identity = new AuthorityIdentity(); identity.setId("456");
    when(provider.resolveIdentity("configuration", "456")).thenReturn(identity);
    var replica = open(b, true);
    replica.execute(command(Operation.UPDATE, "test.codes", "Initial", "Renamed", "456", replica.revision()), "admin");
    var restarted = open(new AuthorityGitRepository(temp.resolve("c"), url), true);
    assertEquals("456", restarted.resolve("test.codes", "Renamed"));
    assertNull(restarted.resolve("test.codes", "Initial"));
    assertEquals("123", frozen.resolve("test.codes", "Initial"));
    assertFalse(frozen.namespaces().contains("test.working"));
    restarted.execute(command(Operation.DELETE_LIST, "test.codes", null, null, null, restarted.revision()), "admin");
    assertFalse(open(a, false).namespaces().contains("test.codes"));
    try (var git = Git.open(temp.resolve("remote.git").toFile())) {
      var log = git.log().add(git.getRepository().resolve("refs/heads/main")).call();
      assertEquals(4, java.util.stream.StreamSupport.stream(log.spliterator(), false).count());
      assertNotNull(git.getRepository().resolve("refs/heads/main:README.md"));
    }
  }

  @Test void onePublicFetchSuppliesBootstrapAndPollingWithoutCredentials() throws Exception {
    var url = seedRemote();
    var mirror = spy(new AuthorityGitRepository(temp.resolve("public-cache"), url));
    var repos = spy(new AuthorityRepositories(temp));
    doReturn(mirror).when(repos).mirror("https://example.org/shared");
    var world = new org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl();
    world.setUrn("imod");
    var ontology = new org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl();
    ontology.setUrn("example"); world.getOntologies().add(ontology);
    for (String name : java.util.List.of("TEST","SECOND")) {
      var root = new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl();
      root.setUrn("Root" + name); root.setNamespace("example"); root.setAuthorityRequired(name);
      root.setAuthorityParameters(binding.request().parameters()); ontology.getStatements().add(root);
    }
    repos.freeze(world);
    verify(mirror, times(1)).head(false);
    for (int i = 0; i < 5; i++) assertEquals(world.getMetadata().get(AuthorityRepositories.REVISION), repos.currentRevision());
    verify(mirror, times(2)).read(any(), anyString());
    var frozen = AuthorityRepositories.frozen(ontology.getStatements().getFirst());
    var bindings = new AuthorityBindings();
    when(provider.configure(AuthorityBindings.providerRequest(binding.request()))).thenReturn("configuration");
    bindings.configure(binding.request(), provider, frozen);
    var host = mock(org.integratedmodelling.klab.services.base.BaseService.class);
    var vault = mock(org.integratedmodelling.common.authentication.CredentialVault.class);
    var user = mock(org.integratedmodelling.klab.services.scopes.ServiceUserScope.class, RETURNS_DEEP_STUBS);
    when(user.isAuthorized(org.integratedmodelling.klab.api.authentication.CRUDOperation.ADMINISTER)).thenReturn(true);
    when(host.credentialVault()).thenReturn(vault);
    when(vault.resolveNamed("writer", "https://example.org/shared", user)).thenThrow(new SecurityException());
    var read = repos.execute(command(Operation.LIST, null, null, null, null, 0), bindings, world, user, host, temp.resolve("private"));
    assertFalse(read.repository().writable());
    assertEquals("123", read.codelists().get("test.codes").value("Initial"));
    assertThrows(SecurityException.class, () -> repos.execute(
        command(Operation.DELETE_LIST, "test.codes", null, null, null, read.revision()),
        bindings, world, user, host, temp.resolve("private")));
    var beforeRename = mirror.head(false);
    var second = new Authority.ConfigurationRequest("imod", "SECOND", "example:RootSECOND", binding.request().parameters());
    when(provider.configure(AuthorityBindings.providerRequest(second))).thenReturn("second");
    var route = AuthorityRepositories.Route.of(second);
    var other = RepositoryCodelists.EMPTY.replace("other.codes",
        new RepositoryCodelists.Definition("codes", true, false, Map.of()));
    mirror.commit(route.path(), mirror.read(beforeRename, route.path()), other, "Second binding", null);
    bindings.configure(second, provider, other);
    var both = mirror.head(true);
    for (String occupied : java.util.List.of("example", "other.codes")) {
      assertThrows(IllegalArgumentException.class, () -> repos.execute(
          rename(Operation.RENAME_LIST, "test.codes", occupied, read.revision()), bindings, world, user, host, temp.resolve("private")));
    }
    assertEquals(both, mirror.head(true));
    verify(provider, never()).getCodelistDefinitions(anyString());
    verify(provider, never()).resolveIdentity(anyString(), anyString());
  }

  @Test void reopeningAPreviewReadsRulesCommittedByAnotherMirrorImmediately() throws Exception {
    String url = seedRemote();
    var reader = new AuthorityGitRepository(temp.resolve("reader"), url);
    var writer = new AuthorityGitRepository(temp.resolve("writer"), url);
    var repos = spy(new AuthorityRepositories(temp));
    doReturn(reader).when(repos).mirror("https://example.org/shared");
    var before = repos.previewData(binding.request(), true);
    assertTrue(before.entryDefinitions().isEmpty());
    var current = writer.read(writer.head(true), path);
    String rule = "{\"minimum\":0.75000000000000000001}";
    var edited = current.document().codelists().get("test.codes").withDefinition("123", rule);
    writer.commit(path, current, current.document().replace("test.codes", edited), "Edit rule", null);
    var reopened = repos.previewData(binding.request(), true);
    assertNotEquals(before.revision(), reopened.revision());
    assertEquals(Map.of("codes", Map.of("123", rule)), reopened.entryDefinitions());
    assertEquals(reopened, repos.previewData(binding.request(), false));
  }

  @Test void providerValidatesRuleBeforeCommitAndOnlyTheRequestedFormIsTransported() throws Exception {
    var git = new AuthorityGitRepository(temp.resolve("rules"), seedRemote());
    var base = git.read(git.head(true), path);
    var list = base.document().codelists().get("test.codes").withDefinition("123", "{\"minimum\":0.5}");
    git.commit(path, base, base.document().replace("test.codes", list), "Seed provider rule", null);
    var editor = new Authority.EntryEditor("Minimum", "{\"type\":\"object\"}", "{}");
    when(provider.codelistEntryEditor("configuration", "codes", "123")).thenReturn(editor);
    var form = command(Operation.GET_DEFINITION, "test.codes", "Initial", null, null, 0);
    var reader = open(git, false).execute(form, "reader");
    assertTrue(reader.codelists().isEmpty());
    assertEquals("{\"minimum\":0.5}", reader.editor().value());
    var change = new AuthorityCodelistRequest(Operation.UPDATE_DEFINITION, "TEST", "test.codes", "Initial",
        null, null, reader.revision(), null, null, null, null, "{\"minimum\":0.70000000000000000001}");
    when(provider.validateCodelistEntry("configuration", "codes", "123", change.definition()))
        .thenThrow(new IllegalArgumentException("Invalid interval")).thenReturn(change.definition());
    assertThrows(IllegalArgumentException.class, () -> open(git, true).execute(change, "admin"));
    var saved = open(git, true).execute(change, "admin");
    assertNull(saved.editor());
    assertTrue(saved.policies().get("test.codes").entryEditor());
    assertEquals(change.definition(), open(git, false).execute(form, "reader").editor().value());
    assertThrows(ConcurrentModificationException.class, () -> open(git, true).execute(change, "admin"));
  }
}
