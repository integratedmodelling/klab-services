package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityView;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.SingularContextBinding;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollectionImpl;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DistributedQualityViewTest {
  ContextScope scope;
  MemberQualityCollectionImpl collection;
  ObservationImpl request;

  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  @BeforeEach void setup() {
    scope = mock(ContextScope.class);
    when(scope.getId()).thenReturn("test:context");
    collection = new MemberQualityCollectionImpl();
    request = observation(-12, "test:Gradient of each test:Stream", SemanticType.QUALITY);
    for (long id = 1; id <= 13; id++) {
      var member = observation(id, "test:Stream", SemanticType.SUBJECT);
      var quality = observation(id + 100, "test:Gradient", SemanticType.QUALITY);
      quality.setParentId(id);
      collection.getEntries().add(new MemberQualityCollectionImpl.EntryImpl(member, quality));
      when(scope.getObservation(id)).thenReturn(member);
      when(scope.getObservation(id + 100)).thenReturn(quality);
    }
  }

  private static ObservationImpl observation(long id, String urn, SemanticType type) {
    var concept = new ConceptImpl();
    concept.setUrn(urn);
    concept.setType(EnumSet.of(type));
    concept.setName(urn);
    concept.setReferenceName(urn.replace(':', '_').replace(' ', '_'));
    var observable = new ObservableImpl();
    observable.setUrn(urn);
    observable.setSemantics(concept);
    var result = new ObservationImpl();
    result.setId(id);
    result.setObservable(observable);
    result.setUrn("observation:" + id);
    result.setGeometry(Geometry.create("t0(1){tstart=0,tend=10,ttype=PHYSICAL}"));
    result.setResolvedCoverage(1);
    result.setEventTimestamps(List.of(0L));
    return result;
  }

  @Test void roundTripReadsOnlyTheRequestedPairs() {
    var result = DistributedQualityView.create(request, collection, scope);
    assertEquals(Observation.QUERY_ID, result.getId());
    assertEquals(-12, request.getId());
    assertNull(result.getValue());
    var encoded = Utils.Json.asString(result.getMetadata().get(DistributedQualityBinding.VIEW_KEY));
    assertTrue(encoded.length() < 1400, () -> "Unexpected pair payload " + encoded.length());
    assertFalse(encoded.contains("tstart"));
    var wire = Utils.Json.asString(Observation.forTransport(result));
    var view = DistributedQualityView.from(Utils.Json.parseObject(wire, Observation.class));
    assertEquals(13, view.size());
    assertTrue(view.page(scope, Integer.MAX_VALUE, Integer.MAX_VALUE).isEmpty());
    assertTrue(view.page(scope, 2, 0).isEmpty());
    assertThrows(IllegalArgumentException.class, () -> view.page(scope, -1, 0));
    verify(scope, never()).getObservation(anyLong());
    var page = view.page(scope, 11, Integer.MAX_VALUE);
    assertEquals(List.of(12L, 13L), page.stream().map(entry -> entry.getMember().getId()).toList());
    assertEquals(List.of(112L, 113L), page.stream().map(entry -> entry.getQuality().getId()).toList());
    verify(scope, times(4)).getObservation(anyLong());
    assertNotSame(collection.getEntries().get(11).getMember(), page.getFirst().getMember());
    assertThrows(UnsupportedOperationException.class, page::clear);
  }

  @Test void pagingRejectsStaleAndInaccessiblePairs() {
    var view = DistributedQualityView.from(DistributedQualityView.create(request, collection, scope));
    when(scope.getId()).thenReturn("other");
    assertThrows(IllegalStateException.class, () -> view.page(scope, 0, 1));
    verify(scope, never()).getObservation(anyLong());
    when(scope.getId()).thenReturn("test:context");
    var quality = (ObservationImpl) collection.getEntries().getFirst().getQuality();
    quality.setParentId(5);
    assertThrows(IllegalStateException.class, () -> view.page(scope, 0, 1));
    quality.setParentId(1);
    quality.setGeometry(Geometry.create("t0(1){tstart=0,tend=12,ttype=PHYSICAL}"));
    assertThrows(IllegalStateException.class, () -> view.page(scope, 0, 1));
    when(scope.getObservation(2)).thenReturn(null);
    assertThrows(IllegalStateException.class, () -> view.page(scope, 1, 1));
    assertEquals(1, view.page(scope, 2, 1).size());
  }

  @Test void boundedGeneratedSubjectSurvivesTransportAndRequiresTheSameVisibleSupport() {
    var member = (ObservationImpl) collection.getEntries().getFirst().getMember();
    var quality = (ObservationImpl) collection.getEntries().getFirst().getQuality();
    var grid = StorageConsumerExecutionTest.GRID;
    var space = grid.substring(grid.indexOf("S2"));
    var support = GeometryRepository.INSTANCE.scale(
        Geometry.create("T0(1){tstart=1000,tend=11000,ttype=PHYSICAL}" + space));
    member.setGeometry(support);
    member.setEventTimestamps(List.of());
    quality.setGeometry(support);
    assertTrue(SingularContextBinding.discoveredMember(member));
    assertFalse(SingularContextBinding.spatialMember(member));
    var result = DistributedQualityView.create(request, collection, scope);
    var view = DistributedQualityView.from(result);
    var transported = view.page(scope, 0, 1).getFirst().getMember();
    assertTrue(SingularContextBinding.discoveredMember(transported));
    assertFalse(SingularContextBinding.eligible(transported));
    assertEquals(member.getId(), transported.getId());
    verify(scope, times(2)).getObservation(anyLong());
    member.setGeometry(Geometry.create("T0(1){tstart=1000,tend=12000,ttype=PHYSICAL}" + space));
    assertThrows(IllegalStateException.class, () -> view.page(scope, 0, 1));
  }

  @Test void aMissingLedgerCannotAuthorizeAnUnboundedOrNonspatialLifetime() {
    var member = (ObservationImpl) collection.getEntries().getFirst().getMember();
    member.setEventTimestamps(List.of());
    var grid = StorageConsumerExecutionTest.GRID;
    var space = grid.substring(grid.indexOf("S2"));
    for (String dimensions : List.of("", space)) {
      for (String bounds : List.of("", "tstart=1000,", "tend=11000,",
          "tstart=1000,tend=1000,", "tstart=11000,tend=1000,")) {
        var support = "T0(1){" + bounds + "ttype=PHYSICAL}" + dimensions;
        member.setGeometry(Geometry.create(support));
        assertFalse(SingularContextBinding.discoveredMember(member), support);
        assertThrows(IllegalStateException.class, () -> DistributedQualityView.create(request, collection, scope));
      }
    }
    member.setGeometry(Geometry.create("T0(1){tstart=1000,tend=11000,ttype=PHYSICAL}"));
    assertFalse(SingularContextBinding.discoveredMember(member));
    member.setGeometry(Geometry.create("T0(1){tstart=1000,tend=11000,ttype=PHYSICAL}" + space));
    assertTrue(SingularContextBinding.discoveredMember(member));
    for (long id : List.of(0L, -1L, Observation.QUERY_ID)) {
      member.setId(id);
      assertFalse(SingularContextBinding.discoveredMember(member));
    }
  }

  @Test void malformedDescriptorsAndProvisionalIdsCannotBeUsed() {
    var result = DistributedQualityView.create(request, collection, scope);
    var original = (Map<?, ?>) result.getMetadata().get(DistributedQualityBinding.VIEW_KEY);
    var changed = new java.util.HashMap<Object, Object>(original);
    result.getMetadata().put(DistributedQualityBinding.VIEW_KEY, changed);
    for (Object invalid : List.of(-1, 0L, 2, 1.5)) {
      var rows = new java.util.ArrayList<Object>((List<?>) original.get("pairs"));
      rows.set(0, List.of(invalid, 101, "x".repeat(43)));
      changed.put("pairs", rows);
      assertThrows(IllegalArgumentException.class, () -> DistributedQualityView.from(result));
    }
    ((ObservationImpl) collection.getEntries().getFirst().getQuality()).setId(-8);
    assertThrows(IllegalArgumentException.class, () -> DistributedQualityView.create(request, collection, scope));
    collection.getEntries().clear();
    var empty = DistributedQualityView.from(DistributedQualityView.create(request, collection, scope));
    assertEquals(0, empty.size());
    assertTrue(empty.page(scope, 0, 1).isEmpty());
  }
}
