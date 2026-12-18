package org.integratedmodelling.klab.resources;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.indexing.ResourceIndexer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResourceCatalogStorageTest {
  @TempDir Path directory;

  @Test void searchesBeyondHiddenResultsAndKeepsDescriptorAndIndexConsistentAfterRestart() {
    String urn = "service:data:river:flow";
    var store = open();
    try {
      for (int i = 0; i < 35; i++) {
        put(store, resource("service:data:river:hidden" + i, "River flow hidden", 1), "private");
      }
      var first = resource(urn, "River flow", 1);
      first.setGeometry(Geometry.create("T1{ttype=grid,tstart=0,tunit=day,tpolicy=physical}"));
      put(store, first, "hydrology");
      assertEquals(urn, store.searchResourceHeaders("", 1,
          status -> "hydrology".equals(status.getOwner())).getFirst().getUrn());
      var updated = resource(urn, "River discharge", 2);
      updated.setGeometry(Geometry.create("T1{ttype=grid,tstart=0,tunit=day,tpolicy=logical}"));
      updated.setHistory(new ArrayList<>(java.util.List.of(first)));
      put(store, updated, "hydrology");
      assertEquals(1, store.searchResourceHeaders("discharge", 5, status -> true).size());
      assertTrue(store.recordEditorValidity(urn, true));
      var headers = store.getResourceHeaders(java.util.Set.of(urn, "service:data:river:missing"));
      assertEquals(1, headers.size());
      assertEquals("River discharge", headers.getFirst().getMetadata().get(Metadata.DC_LABEL));
    } finally {
      store.shutdown();
    }

    store = open();
    try {
      assertEquals("River discharge", store.getStatus(urn, null).getMetadata().get(Metadata.DC_LABEL));
      assertEquals(Boolean.TRUE, store.searchResourceHeaders("discharge", 5, status -> true).getFirst().getEditorValid());
      assertEquals("River flow", store.getResource(urn, Version.create("1.0.0")).getMetadata().get(Metadata.DC_LABEL));
      var time = ResourceGeometry.timeline(store.getResource(urn, Version.ANY_VERSION).getGeometry());
      assertEquals(0L, time.start());
      assertNull(time.end());
      assertTrue(time.logical());
      assertEquals(ResourceGeometry.Policy.PHYSICAL, ResourceGeometry.timeline(
          store.getResource(urn, Version.create("1.0.0")).getGeometry()).policy());
      assertTrue(store.removeCatalogResource(urn));
      assertNull(store.getResource(urn, Version.ANY_VERSION));
      assertNull(store.getStatus(urn, null));
      assertTrue(store.searchResourceHeaders("discharge", 5, status -> true).isEmpty());
    } finally {
      store.shutdown();
    }

    store = open();
    try {
      assertTrue(store.searchResourceHeaders("discharge", 5, status -> true).isEmpty());
      assertNull(store.getResource(urn, Version.create("1.0.0")));
    } finally {
      store.shutdown();
    }
  }

  private ResourcesKBox open() {
    var options = ServiceStartupOptions.create(KlabService.Type.RESOURCES,
        new String[] {"-dataDir", directory.toString()});
    // Rebuild an isolated index from the durable resource database on each open.
    return new ResourcesKBox(options, false, ResourceIndexer::create);
  }

  private static ResourceImpl resource(String urn, String label, int major) {
    var resource = new ResourceImpl();
    resource.setUrn(urn);
    resource.setVersion(Version.create(major + ".0.0"));
    resource.getMetadata().put(Metadata.DC_LABEL, label);
    return resource;
  }

  private static void put(ResourcesKBox store, ResourceImpl resource, String owner) {
    var status = new ResourceInfo();
    status.setUrn(resource.getUrn());
    status.setKnowledgeClass(KnowledgeClass.RESOURCE);
    status.setOwner(owner);
    status.setMetadata(Metadata.create(resource.getMetadata()));
    assertTrue(store.storeResource(resource, status));
  }
}
