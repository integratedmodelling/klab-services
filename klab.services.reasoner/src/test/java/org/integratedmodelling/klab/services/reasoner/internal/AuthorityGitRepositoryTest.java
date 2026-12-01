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
    verify(provider, never()).getCodelistDefinitions(anyString());
    verify(provider, never()).resolveIdentity(anyString(), anyString());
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
