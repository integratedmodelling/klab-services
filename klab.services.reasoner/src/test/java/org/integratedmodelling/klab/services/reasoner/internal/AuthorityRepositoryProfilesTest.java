package org.integratedmodelling.klab.services.reasoner.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.api.Git;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;
import org.integratedmodelling.klab.api.services.Authority;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuthorityRepositoryProfilesTest {
  @TempDir Path temp;
  private static final String PARAMETER = AuthorityRepositoryProfiles.PARAMETER;
  private static final String PATH = "authorities/klab.authority.land/imod/LAND/codelists.json";

  @Test void onlyExplicitValidNamesAreResolvedAndInlineMapsRemainSupported() {
    var inline = Map.of("id", "legacy");
    var names = List.of("snow", inline, "water");
    assertEquals(List.of("snow", "water"), AuthorityRepositoryProfiles.names(land(names, true)));
    assertEquals(List.of(), AuthorityRepositoryProfiles.names(land(inline, false)));
    assertSame(inline, AuthorityRepositoryProfiles.resolve(inline, Map.of()));
    for (String invalid : List.of("../snow", "profiles/snow", "snow.json", "Snow"))
      assertThrows(IllegalArgumentException.class, () -> AuthorityRepositoryProfiles.names(land(invalid, true)));
    assertThrows(IllegalArgumentException.class, () -> AuthorityRepositoryProfiles.names(land("snow", false)));
    assertThrows(IllegalArgumentException.class,
        () -> AuthorityRepositoryProfiles.names(land(List.of("snow", "snow"), true)));
    var anotherProvider = new Authority.ConfigurationRequest(
        "imod", "TEST", "example:Root", Map.of("urn","test.provider", PARAMETER, "unrelated"));
    assertTrue(AuthorityRepositoryProfiles.names(anotherProvider).isEmpty());
  }

  @Test void gitReloadCapturesProfilesAndListsAtOneCommitAndInvalidEditsDoNotAffectPriorCapture() throws Exception {
    Path seed = temp.resolve("remote");
    try (var git = Git.init().setInitialBranch("main").setDirectory(seed.toFile()).call()) {
      Files.createDirectories(seed.resolve(PATH).getParent());
      Files.writeString(seed.resolve(PATH), "{\"format\":1,\"codelists\":{}}");
      Path snow = Files.createDirectories(seed.resolve("profiles")).resolve("snow.json");
      Files.writeString(snow, "{\"id\":\"snow\",\"revision\":\"1\"}");
      // An unselected invalid profile must not prevent admission.
      Files.writeString(snow.resolveSibling("unselected.json"), "not JSON");
      commit(git, "Initial");
      String url = seed.toUri().toString();
      var route = new AuthorityRepositories.Route(url, PATH, List.of("snow"));
      var repositories = new AuthorityRepositories(temp.resolve("mirrors"));
      var mirror = repositories.mirror(url);
      var start = mirror.head(false);
      var accepted = repositories.capture(route, start);
      var oldRevision = AuthorityRepositories.revision(Map.of("LAND", accepted));
      var oldProfile = AuthorityRepositoryProfiles.resolve("snow", accepted.profiles());
      assertEquals(Map.of("id", "snow", "revision", "1"), oldProfile);

      Files.writeString(snow, "{\"id\":\"snow\",\"revision\":\"2\"}");
      commit(git, "Profile-only edit");
      assertEquals(start, mirror.head(false), "Normal polling still uses its cached ref");
      repositories.forceFetch(url);
      var updated = repositories.capture(route, mirror.head(false));
      assertEquals(accepted.lists().blob(), updated.lists().blob());
      assertNotEquals(oldRevision, AuthorityRepositories.revision(Map.of("LAND", updated)));
      assertEquals(List.of(Map.of("id", "snow", "revision", "2"), Map.of("id", "legacy")),
          AuthorityRepositoryProfiles.resolve(List.of("snow", Map.of("id", "legacy")), updated.profiles()));
      assertEquals(oldProfile, AuthorityRepositoryProfiles.resolve("snow", repositories.capture(route, start).profiles()));

      for (String invalid : List.of("{", "null", "{\"id\":\"other\"}",
          "{\"id\":\"snow\",\"id\":\"snow\"}", "{\"id\":\"snow\"} {}")) {
        Files.writeString(snow, invalid);
        commit(git, "Invalid profile edit");
        repositories.forceFetch(url);
        var rejected = repositories.capture(route, mirror.head(false));
        assertThrows(IllegalArgumentException.class, () -> AuthorityRepositoryProfiles.resolve("snow", rejected.profiles()));
        assertEquals(oldProfile, AuthorityRepositoryProfiles.resolve("snow", accepted.profiles()));
      }

      git.rm().addFilepattern("profiles/snow.json").call();
      git.commit().setMessage("Remove selected profile").setAuthor("test","test@example.org").call();
      repositories.forceFetch(url);
      var missing = repositories.capture(route, mirror.head(false));
      assertThrows(IllegalArgumentException.class, () -> AuthorityRepositoryProfiles.resolve("snow", missing.profiles()));
    }
  }

  @Test void freezeEnrichesTheOwnedRequestAndKeepsTheAcceptedPreviewOnItsExactCapture() throws Exception {
    Path seed = temp.resolve("remote");
    try (var git = Git.init().setInitialBranch("main").setDirectory(seed.toFile()).call()) {
      var lists = seed.resolve(PATH);
      Files.createDirectories(lists.getParent());
      Files.writeString(lists, "{\"format\":1,\"codelists\":{}}");
      Path snow = Files.createDirectories(seed.resolve("profiles")).resolve("snow.json");
      Path water = snow.resolveSibling("water.json");
      Files.writeString(snow, "{\"id\":\"snow\",\"revision\":\"1\"}");
      Files.writeString(water, "{\"id\":\"water\",\"revision\":\"1\"}");
      commit(git, "Initial");
      var repositories = new AuthorityRepositories(
          url -> new AuthorityGitRepository(temp.resolve("mirror"), seed.toUri().toString()));

      var old = worldview(List.of("snow", "water"));
      repositories.freeze(old);
      var accepted = old.allConceptStatements().getFirst();
      var frozenSettings = accepted.getAuthorityParameters().get(PARAMETER);
      var preview = AuthorityRepositories.frozenProfilePreview(accepted);
      assertNotNull(preview);
      assertEquals(List.of(Map.of("id","snow", "revision","1"), Map.of("id","water", "revision","1")), frozenSettings);
      assertEquals(old.getMetadata().get(AuthorityRepositories.REVISION), repositories.currentRevision());

      Files.writeString(water, "{\"id\":\"water\",\"revision\":\"2\"}");
      commit(git, "Update only water profile");
      repositories.forceFetch("https://example.org/shared");
      var candidate = worldview(List.of("snow", "water"));
      repositories.freeze(candidate);
      assertNotEquals(old.getMetadata().get(AuthorityRepositories.REVISION), candidate.getMetadata().get(AuthorityRepositories.REVISION));
      assertNotEquals(preview.revision(),
          AuthorityRepositories.frozenProfilePreview(candidate.allConceptStatements().getFirst()).revision());
      assertEquals(preview, AuthorityRepositories.frozenProfilePreview(accepted));
      assertEquals(frozenSettings, accepted.getAuthorityParameters().get(PARAMETER));

      Files.writeString(lists, "{\"format\":1,\"catalogNames\":{\"example\":\"renamed\"},\"codelists\":{}}");
      Files.writeString(water, "{\"id\":\"some-other-profile\"}");
      commit(git, "Mixed valid codelist and invalid profile changes");
      repositories.forceFetch("https://example.org/shared");
      assertThrows(IllegalArgumentException.class, () -> repositories.freeze(worldview(List.of("snow", "water"))));
      assertEquals(preview, AuthorityRepositories.frozenProfilePreview(accepted));
      assertEquals(frozenSettings, accepted.getAuthorityParameters().get(PARAMETER));
    }
  }

  private static Worldview worldview(Object selection) {
    var worldview = mock(Worldview.class);
    when(worldview.getUrn()).thenReturn("imod");
    when(worldview.getMetadata()).thenReturn(Metadata.create());
    var declaration = mock(KimConceptStatement.class);
    when(declaration.getNamespace()).thenReturn("land");
    when(declaration.getUrn()).thenReturn("LandCover");
    when(declaration.getAuthorityRequired()).thenReturn("LAND");
    when(declaration.getMetadata()).thenReturn(Metadata.create());
    when(declaration.getAuthorityParameters()).thenReturn(new java.util.LinkedHashMap<>(land(selection, true).parameters()));
    when(worldview.allConceptStatements()).thenReturn(List.of(declaration));
    return worldview;
  }

  private static void commit(Git git, String message) throws Exception {
    git.add().addFilepattern(".").call();
    git.commit().setMessage(message).setAuthor("test","test@example.org").call();
  }

  private static Authority.ConfigurationRequest land(Object selection, boolean repository) {
    var parameters = new java.util.LinkedHashMap<String,Object>();
    parameters.put("urn", "klab.authority.land");
    parameters.put(PARAMETER, selection);
    if (repository) parameters.put("repository", "https://example.org/shared");
    return new Authority.ConfigurationRequest("imod", "LAND", "land:LandCover", parameters);
  }
}
