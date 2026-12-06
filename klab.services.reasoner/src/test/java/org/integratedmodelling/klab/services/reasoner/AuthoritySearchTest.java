package org.integratedmodelling.klab.services.reasoner;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.knowledge.impl.CodelistImpl;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.api.services.reasoner.objects.*;
import org.integratedmodelling.klab.api.services.resources.objects.AuthorityIdentity;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.services.reasoner.internal.AuthorityBindings;
import org.junit.jupiter.api.Test;

class AuthoritySearchTest {
  Authority provider = mock(Authority.class);
  Authority.Capabilities capabilities = mock(Authority.Capabilities.class);
  AuthorityBindings bindings = new AuthorityBindings();
  AuthoritySearchTest() {
    when(provider.getCapabilities()).thenReturn(capabilities);
    when(capabilities.isSearchable()).thenReturn(true);
    when(provider.configure(any())).thenReturn("private-provider-configuration");
    bindings.configure(new Authority.ConfigurationRequest("test", "TAXA", "test:Species",
        Map.of("urn", "provider.taxa")), provider);
  }
  AuthorityIdentity identity(String code) {
    var identity = new AuthorityIdentity(); identity.setId(code); identity.setLabel("Taxon " + code);
    identity.setAuthorityName("provider.taxa"); identity.setScore(.8f); return identity;
  }
  @Test void pagesCanonicalCandidatesWithoutExposingProviderMetadata() {
    var a = identity("123"); var b = identity("A:B"); b.setNotifications(List.of(Notification.warning("Uncertain")));
    when(provider.search("tree", null, "private-provider-configuration")).thenReturn(List.of(a, a, b));
    var first = bindings.search(new AuthoritySearchRequest("TAXA", "tree", null, 0, 1));
    assertEquals(AuthoritySearchResponse.Status.OK, first.status()); assertEquals(2, first.total());
    assertEquals(1, first.nextOffset()); assertEquals("TAXA", first.matches().getFirst().getAuthorityName());
    var second = bindings.search(new AuthoritySearchRequest("TAXA", "tree", null, 1, 1));
    assertEquals("TAXA:[A:B]", second.matches().getFirst().getLocator());
    assertEquals(1, second.matches().getFirst().getNotifications().size());
    assertEquals(-1, second.nextOffset()); assertTrue(second.matches().getFirst().getDocumentation().isEmpty());
  }
  @Test void failuresUnsupportedAndEmptySuccessAreDistinct() {
    var request = new AuthoritySearchRequest("TAXA", "tree", null, 0, 10);
    when(provider.search(anyString(), isNull(), anyString())).thenReturn(List.of());
    assertEquals(AuthoritySearchResponse.Status.OK, bindings.search(request).status());
    when(provider.search(anyString(), isNull(), anyString())).thenThrow(new IllegalArgumentException("secret"));
    assertEquals(AuthoritySearchResponse.Status.FAILED, bindings.search(request).status());
    assertFalse(bindings.search(request).notifications().toString().contains("secret"));
    when(capabilities.isSearchable()).thenReturn(false);
    assertEquals(AuthoritySearchResponse.Status.UNSUPPORTED, bindings.search(request).status());
    assertEquals(AuthoritySearchResponse.Status.UNAVAILABLE,
        bindings.search(new AuthoritySearchRequest("OTHER", "tree", null, 0, 10)).status());
  }
  @Test void filtersRequireExplicitProviderSemanticsAndAliasesAreNotBindings() {
    when(capabilities.getSubAuthorities()).thenReturn(List.of(Pair.of("GENUS", "Genus")));
    var request = new AuthoritySearchRequest("TAXA", "tree", "GENUS", 0, 10);
    assertEquals(AuthoritySearchResponse.Status.UNSUPPORTED, bindings.search(request).status());
    verify(provider, never()).search(any(), any(), any());
    when(capabilities.areSubAuthoritiesSearchFilters()).thenReturn(true);
    when(provider.search("tree", "GENUS", "private-provider-configuration")).thenReturn(List.of(identity("123")));
    assertEquals(1, bindings.search(request).matches().size());
    assertEquals(AuthoritySearchResponse.Status.UNAVAILABLE,
        bindings.search(new AuthoritySearchRequest("TAXA.GENUS", "tree", null, 0, 10)).status());
  }

  @Test void dashboardBrowsesSelectedCatalogAndReportsMembershipAcrossLists() {
    var listed = identity("123");
    when(provider.resolveIdentity("private-provider-configuration", "123")).thenReturn(listed);
    var catalog = new CodelistImpl();
    catalog.getEntries().add(new CodelistImpl.Entry("TAXA", "Tree", "123", null, true));
    when(provider.getCodelistDefinitions("private-provider-configuration")).thenReturn(
        Map.of("trees", new Authority.CodelistDefinition(catalog, false),
            "plants", new Authority.CodelistDefinition(catalog, false)));
    var options = bindings.search(new AuthoritySearchRequest("TAXA", "", null, 0, 20, null, true));
    assertEquals(Map.of("trees", "trees", "plants", "plants"), options.catalogs());
    assertTrue(options.matches().isEmpty());
    var scoped = bindings.search(new AuthoritySearchRequest("TAXA", "", null, 0, 20, "trees", true));
    assertEquals(List.of("123"), scoped.matches().stream().map(AuthorityIdentity::getId).toList());
    assertEquals(List.of("plants", "trees"), scoped.memberships().get("123"));
    verify(provider, never()).search(any(), any(), any());
    var all = bindings.search(new AuthoritySearchRequest("TAXA", "Tree", null, 0, 20, null, true));
    assertEquals(1, all.total());
    assertEquals(scoped.memberships(), all.memberships());
    verify(provider, times(1)).getCodelistDefinitions("private-provider-configuration");
    verify(provider, times(1)).search("Tree", null, "private-provider-configuration");
  }
}
