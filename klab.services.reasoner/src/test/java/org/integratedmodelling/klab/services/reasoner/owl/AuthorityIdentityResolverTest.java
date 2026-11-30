package org.integratedmodelling.klab.services.reasoner.owl;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.integratedmodelling.common.lang.Axiom;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.services.reasoner.internal.AuthorityBindings;
import org.integratedmodelling.klab.services.reasoner.internal.AuthorityIdentityResolver;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;

class AuthorityIdentityResolverTest {
  @Test void lookupFailureNamesAuthoredIdentityWithoutProviderSecrets() {
    var owl = new TestOWL();
    var provider = mock(Authority.class);
    var request = new Authority.ConfigurationRequest("wv", "TAXA", "bio:Root", Map.of("urn", "test"));
    when(provider.configure(request)).thenReturn("bridge");
    when(provider.resolveIdentity("bridge", "unseen")).thenThrow(new IllegalStateException("HTTP 429 token=private-token"));
    var bindings = new AuthorityBindings(); bindings.configure(request, provider);
    var resolver = new AuthorityIdentityResolver(owl, bindings);
    var failure = assertThrows(AuthorityIdentityResolver.LookupFailure.class,
        () -> resolver.resolve("TAXA", "unseen"));
    failure.atDeclaration("society:Human");
    assertTrue(failure.getMessage().contains("society:Human -> TAXA:unseen"));
    assertFalse(failure.getMessage().contains("private-token"));
    assertTrue(failure.getMessage().contains("HTTP 429"));
    assertInstanceOf(IllegalStateException.class, failure.getCause());
    doReturn(null).when(provider).resolveIdentity("bridge", "unseen");
    assertTrue(assertThrows(AuthorityIdentityResolver.LookupFailure.class,
        () -> resolver.resolve("TAXA", "unseen")).getMessage().contains("provider returned no identity"));
  }
  @Test void mappedBoundaryDefersAndLaterEnrichesTheSameConceptWithoutLosingItOnFailure() {
    var owl = new TestOWL();
    var roots = owl.requireOntology("biology");
    roots.define(List.of(Axiom.ClassAssertion("Taxon", EnumSet.of(SemanticType.IDENTITY)),
        Axiom.ClassAssertion("Species", EnumSet.of(SemanticType.IDENTITY))));
    var provider = mock(Authority.class);
    when(provider.getSemanticBoundaries()).thenReturn(Set.of("SPECIES"));
    var request = new Authority.ConfigurationRequest("worldview", "TAXA", "biology:Taxon",
        Map.of("urn", "test.authority", "semanticBoundaries", Map.of("SPECIES", "biology:Species")));
    when(provider.configure(request)).thenReturn("bridge");
    var leafIdentity = identity("Leaf", null);
    when(leafIdentity.getHierarchyStatus()).thenReturn(Authority.HierarchyStatus.DEFERRED);
    when(leafIdentity.getSemanticBoundaries()).thenReturn(Set.of("SPECIES"));
    when(provider.resolveIdentity("bridge", "Alias")).thenReturn(leafIdentity);
    var bindings = new AuthorityBindings(); bindings.configure(request, provider);
    var expansions = new java.util.concurrent.atomic.AtomicInteger();
    var resolver = new AuthorityIdentityResolver(owl, bindings, expansions::incrementAndGet);
    when(leafIdentity.getSemanticBoundaries()).thenReturn(Set.of("UNKNOWN"));
    assertThrows(KlabValidationException.class, () -> resolver.resolve("TAXA", "Alias"));
    assertNull(owl.getOntology(AuthorityBindings.ontologyId(bindings.get("TAXA"))));
    when(leafIdentity.getSemanticBoundaries()).thenReturn(Set.of("SPECIES"));
    var leaf = resolver.resolve("TAXA", "Alias");
    var ontology = owl.getOntology(leaf.getNamespace()).getOWLOntology();
    assertTrue(ontology.containsAxiom(owl.manager.getOWLDataFactory().getOWLSubClassOfAxiom(
        owl.getOWLClass(leaf), owl.getOWLClass(roots.getConcept("Species")))));
    assertEquals("DEFERRED", leaf.getMetadata().get(Authority.HIERARCHY_STATUS));
    assertFalse(resolver.acceptedFor(leaf, bindings.get("TAXA")));
    long count = ontology.getAxiomCount();
    assertThrows(KlabValidationException.class, () -> resolver.resolve("TAXA", "Leaf", true));
    assertEquals(count, ontology.getAxiomCount());
    assertSame(leaf, resolver.resolve("TAXA", "Leaf"));
    var full = identity("Leaf", null, "Parent");
    when(provider.resolveIdentity("bridge", "Leaf", Authority.ResolutionMode.FULL_HIERARCHY)).thenReturn(full);
    var parent = identity("Parent", "biology:Taxon");
    when(provider.resolveIdentity("bridge", "Parent", Authority.ResolutionMode.FULL_HIERARCHY)).thenReturn(parent);
    when(parent.getParentIds()).thenReturn(List.of("Leaf"));
    assertThrows(KlabValidationException.class, () -> resolver.resolve("TAXA", "Leaf", true));
    assertEquals(count, ontology.getAxiomCount());
    when(parent.getParentIds()).thenReturn(List.of());
    assertSame(leaf, resolver.resolve("TAXA", "Leaf", true));
    assertEquals("COMPLETE", leaf.getMetadata().get(Authority.HIERARCHY_STATUS));
    assertTrue(resolver.acceptedFor(leaf, bindings.get("TAXA")));
    assertFalse(resolver.acceptedFor(new org.integratedmodelling.common.knowledge.ConceptImpl(
        (org.integratedmodelling.common.knowledge.ConceptImpl) leaf), bindings.get("TAXA")),
        "A caller-provided copy is not captured resolver admission evidence");
    assertEquals(1, expansions.get());
    resolver.ensureHierarchy(leaf);
    assertEquals(1, expansions.get());
    verify(provider, never()).resolveIdentity("bridge", "Parent");
  }

  @Test void distanceDispatchUsesCanonicalCodesAndExactLiveBindingsAndFailsClosed() {
    var owl=new TestOWL(); owl.requireOntology("bio").define(List.of(Axiom.ClassAssertion("Root",EnumSet.of(SemanticType.IDENTITY))));
    var provider=mock(Authority.class); var bindings=new AuthorityBindings();
    for(String name:List.of("AA","BB")) {
      var request=new Authority.ConfigurationRequest("wv",name,"bio:Root",Map.of("urn","test"));
      when(provider.configure(request)).thenReturn("bridge-"+name); bindings.configure(request,provider);
      var canonicalIdentity=identity("Canonical",null); var otherIdentity=identity("Other",null);
      when(provider.resolveIdentity("bridge-"+name,"alias")).thenReturn(canonicalIdentity);
      when(provider.resolveIdentity("bridge-"+name,"Other")).thenReturn(otherIdentity);
    }
    var resolver=new AuthorityIdentityResolver(owl,bindings);
    var a=resolver.resolve("AA","alias"); var other=resolver.resolve("AA","Other"); var b=resolver.resolve("BB","alias");
    when(provider.semanticDistance("bridge-AA","Canonical","Other")).thenReturn(new Authority.SemanticDistance(Authority.DistanceStatus.COMPATIBLE,3,List.of()));
    assertEquals(3,resolver.semanticDistance(a,other).distance());
    assertEquals(Authority.DistanceStatus.UNKNOWN,resolver.semanticDistance(a,b).status());
    verify(provider,never()).semanticDistance(eq("bridge-BB"),anyString(),anyString());
    when(provider.semanticDistance("bridge-AA","Canonical","Other")).thenThrow(new IllegalStateException("unavailable"));
    assertEquals(Authority.DistanceStatus.UNKNOWN,resolver.semanticDistance(a,other).status());
    bindings.clear(); assertEquals(Authority.DistanceStatus.UNSUPPORTED,resolver.semanticDistance(a,other).status());
  }

  private static class TestOWL extends OWL {
    TestOWL() {
      super(mock(Scope.class));
      manager = OWLManager.createOWLOntologyManager();
    }
    @Override public synchronized void registerWithReasoner(Ontology ontology) {}
    @Override public synchronized void flushReasoner() {}
  }

  @Test void codelistAliasesReuseCanonicalConceptWithoutAddingAxioms() {
    var owl = new TestOWL();
    owl.requireOntology("biology").define(List.of(Axiom.ClassAssertion("Species", EnumSet.of(SemanticType.IDENTITY))));
    var provider = mock(Authority.class);
    var seed = new org.integratedmodelling.klab.api.knowledge.impl.CodelistImpl();
    seed.getEntries().add(new org.integratedmodelling.klab.api.knowledge.impl.CodelistImpl.Entry(
        "TAXA", "DomesticCat", "Cat", null, true));
    var request = new Authority.ConfigurationRequest("worldview", "TAXA", "biology:Species",
        Map.of("urn", "test.authority", "codelists", Map.of("species", "taxonomy.species")));
    when(provider.configure(AuthorityBindings.providerRequest(request))).thenReturn("bridge");
    when(provider.getCodelists("bridge")).thenReturn(Map.of("species", seed));
    when(provider.getCodelistDefinitions("bridge")).thenCallRealMethod();
    var cat = identity("Cat", null);
    when(provider.resolveIdentity("bridge", "Cat")).thenReturn(cat);
    var bindings = new AuthorityBindings(); bindings.configure(request, provider);
    var resolver = new AuthorityIdentityResolver(owl, bindings); owl.setAuthorityResolver(resolver::resolve);
    var canonical = owl.getConcept("TAXA:[Cat]");
    var ontology = owl.getOntology(canonical.getNamespace()).getOWLOntology();
    long axioms = ontology.getAxiomCount();
    assertSame(canonical, owl.getConcept("taxonomy.species:DomesticCat"));
    assertEquals(axioms, ontology.getAxiomCount());
    assertNull(owl.getOntology("taxonomy.species"));
    assertThrows(KlabValidationException.class, () -> owl.getConcept("taxonomy.species:PendingCat"));
  }

  @Test void owlDispatchPreservesBracketPayloadAndEmbeddedColons() {
    var owl = new TestOWL();
    var seen = new java.util.concurrent.atomic.AtomicReference<String>();
    var concept = mock(org.integratedmodelling.klab.api.knowledge.Concept.class);
    owl.setAuthorityResolver((authority, code) -> { assertEquals("TAXA", authority); seen.set(code); return concept; });
    for (String code : List.of("A:B", "x] of test:Other", "x" + (char)92 + "y", "a b")) {
      var token = org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityIdentitySyntax.encode("TAXA", code);
      assertSame(concept, owl.getConcept(token)); assertEquals(code, seen.get());
    }
  }

  private Authority.Identity identity(String id, String base, String... parents) {
    var identity = mock(Authority.Identity.class);
    when(identity.getId()).thenReturn(id);
    when(identity.getConceptName()).thenReturn(id);
    when(identity.getBaseIdentity()).thenReturn(base);
    when(identity.getParentIds()).thenReturn(List.of(parents));
    when(identity.getLabel()).thenReturn(id);
    return identity;
  }

  @Test void fullLengthAuthorityDefinitionsRoundTripAsSingleTerminals() {
    var code = ("landcover:CoverPatch[soil\\water],").repeat(250);
    var terminal = org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityIdentitySyntax.encode("LAND", code);
    var parts = QualifiedName.splitIdentifier(terminal);
    assertNotNull(parts);
    assertEquals("LAND", parts[0]);
    assertEquals(code, org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityIdentitySyntax.decode(parts[1]));
    assertFalse(QualifiedName.validate(terminal + " of landcover:CoverPatch"));
  }

  @Test void compoundAuthorityExpressionsAreNotDispatchedAsIdentityCodes() {
    var owl = new TestOWL();
    owl.setAuthorityResolver((authority, code) -> {
      fail("Compound expression dispatched to authority: " + code);
      return null;
    });
    for (String terminal : List.of("TAXA:123", "TAXA:[a b]", "TAXA:[a:b]", "TAXA:[x\\]y]")) {
      for (String suffix : List.of(" biology:Subject", " of biology:Subject",
          " and TAXA:456", " or (TAXA:456)", " biology:Subject of biology:Habitat")) {
        assertFalse(QualifiedName.validate(terminal + suffix), terminal + suffix);
        assertNull(owl.getConcept(terminal + suffix));
      }
    }
  }

  @Test
  void baseIdentityCarriesTheWorldviewRootAndRecursionStopsAtKnownParents() {
    var owl = new TestOWL();
    var roots = owl.requireOntology("biology");
    roots.define(List.of(Axiom.ClassAssertion("Species", EnumSet.of(SemanticType.IDENTITY))));
    var provider = mock(Authority.class);
    var request = new Authority.ConfigurationRequest("worldview", "TAXA", "biology:Species",
        Map.of("urn", "test.authority"));
    when(provider.configure(request)).thenReturn("bridge");
    var baseIdentity = identity("Base", null);
    var parentIdentity = identity("Parent", "Base");
    var leafIdentity = identity("Leaf", "Base", "Parent");
    when(provider.resolveIdentity("bridge", "Base")).thenReturn(baseIdentity);
    when(provider.resolveIdentity("bridge", "Parent")).thenReturn(parentIdentity);
    when(provider.resolveIdentity("bridge", "Leaf")).thenReturn(leafIdentity);
    var bindings = new AuthorityBindings();
    bindings.configure(request, provider);
    var resolver = new AuthorityIdentityResolver(owl, bindings);
    var parent = resolver.resolve("TAXA", "Parent");
    clearInvocations(provider);
    var leaf = resolver.resolve("TAXA", "Leaf");
    assertNotNull(leaf);
    verify(provider).resolveIdentity("bridge", "Leaf");
    verify(provider, never()).resolveIdentity("bridge", "Parent");
    verify(provider, never()).resolveIdentity("bridge", "Base");
    var factory = owl.manager.getOWLDataFactory();
    var ontology = owl.getOntology(leaf.getNamespace()).getOWLOntology();
    assertTrue(ontology.containsAxiom(factory.getOWLSubClassOfAxiom(
        owl.getOWLClass(leaf), owl.getOWLClass(parent))));
    assertFalse(ontology.containsAxiom(factory.getOWLSubClassOfAxiom(
        owl.getOWLClass(leaf), owl.getOWLClass(roots.getConcept("Species")))));
    var base = owl.getOntology(leaf.getNamespace()).getConcept("Base");
    assertTrue(ontology.containsAxiom(factory.getOWLSubClassOfAxiom(
        owl.getOWLClass(base), owl.getOWLClass(roots.getConcept("Species")))));
    assertSame(leaf, resolver.resolve("TAXA", "Leaf"));
  }

  @Test
  void aKnownWorldviewBaseIdentityDoesNotCallTheProvider() {
    var owl = new TestOWL();
    var roots = owl.requireOntology("biology");
    roots.define(List.of(Axiom.ClassAssertion("Species", EnumSet.of(SemanticType.IDENTITY))));
    var provider = mock(Authority.class);
    var request = new Authority.ConfigurationRequest("worldview", "TAXA", "biology:Species",
        Map.of("urn", "test.authority"));
    when(provider.configure(request)).thenReturn("bridge");
    var leafIdentity = identity("Leaf", "biology:Species");
    when(provider.resolveIdentity("bridge", "Leaf"))
        .thenReturn(leafIdentity);
    var bindings = new AuthorityBindings();
    bindings.configure(request, provider);
    var leaf = new AuthorityIdentityResolver(owl, bindings).resolve("TAXA", "Leaf");
    assertNotNull(leaf);
    verify(provider, never()).resolveIdentity("bridge", "biology:Species");
  }

  @Test
  void searchOnlyRankSuffixUsesTheSameBindingAndCanonicalConcept() {
    var owl = new TestOWL();
    var roots = owl.requireOntology("biology");
    roots.define(List.of(Axiom.ClassAssertion("Species", EnumSet.of(SemanticType.IDENTITY))));
    var provider = mock(Authority.class);
    var capabilities = mock(Authority.Capabilities.class);
    when(provider.getCapabilities()).thenReturn(capabilities);
    when(capabilities.areSubAuthoritiesSearchFilters()).thenReturn(true);
    when(capabilities.getSubAuthorities()).thenReturn(List.of(
        org.integratedmodelling.klab.api.collections.Pair.of("SPECIES", "Species")));
    var request = new Authority.ConfigurationRequest("worldview", "TAXA", "biology:Species",
        Map.of("urn", "test.authority"));
    when(provider.configure(request)).thenReturn("bridge");
    var leafIdentity = identity("Leaf", "biology:Species");
    when(provider.resolveIdentity("bridge", "Leaf")).thenReturn(leafIdentity);
    var bindings = new AuthorityBindings();
    bindings.configure(request, provider);
    var resolver = new AuthorityIdentityResolver(owl, bindings);
    owl.setAuthorityResolver(resolver::resolve);
    var ranked = owl.getConcept("TAXA.SPECIES:Leaf");
    assertNotNull(ranked);
    assertSame(ranked, resolver.resolve("TAXA", "Leaf"));
    assertNull(resolver.resolve("TAXA.UNKNOWN", "Leaf"));
    verify(provider, times(1)).resolveIdentity("bridge", "Leaf");
    when(capabilities.areSubAuthoritiesSearchFilters()).thenReturn(false);
    assertNull(resolver.resolve("TAXA.SPECIES", "Leaf"));
  }

  @Test
  void providerErrorsPreventMaterializingTheRequestedGraph() {
    var owl = new TestOWL();
    var provider = mock(Authority.class);
    var request = new Authority.ConfigurationRequest("worldview", "TAXA", "biology:Species",
        Map.of("urn", "test.authority"));
    when(provider.configure(request)).thenReturn("bridge");
    var leafIdentity = identity("Leaf", "Bad");
    when(provider.resolveIdentity("bridge", "Leaf")).thenReturn(leafIdentity);
    var bad = identity("Bad", null);
    when(bad.getNotifications()).thenReturn(List.of(Notification.error("Unknown identity")));
    when(provider.resolveIdentity("bridge", "Bad")).thenReturn(bad);
    var bindings = new AuthorityBindings();
    bindings.configure(request, provider);
    assertThrows(KlabValidationException.class,
        () -> new AuthorityIdentityResolver(owl, bindings).resolve("TAXA", "Leaf"));
    assertNull(owl.getOntology(AuthorityBindings.ontologyId(bindings.get("TAXA"))));
  }
}
