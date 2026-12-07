package org.integratedmodelling.klab.resources;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import org.dizitart.no2.Nitrite;
import org.dizitart.no2.common.mapper.JacksonMapper;
import org.dizitart.no2.common.module.NitriteModule;
import org.dizitart.no2.rocksdb.RocksDBModule;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResourcesKBoxLegacyIdentityTest {
  @TempDir Path home;

  @Test
  void matchesStoredUrnAndOriginalUrnAfterRewritingWithoutMatchingUnrelatedResources() {
    var file = home.resolve("resources.db");
    var stored = new ResourceImpl();
    stored.setUrn("service:staging:namespace:item");
    stored.getMetadata().put(Metadata.IM_ORIGINAL_URN, "local:old:namespace:item");
    var mapper = TypedResourceDatabase.newMapper();
    try (var database = Nitrite.builder()
        .loadModule(RocksDBModule.withConfig().filePath(file.toString()).build())
        .loadModule(NitriteModule.module(new JacksonMapper() {
          @Override public com.fasterxml.jackson.databind.ObjectMapper getObjectMapper() { return mapper; }
        })).openOrCreate()) {
      var repository = database.getRepository(new ResourcesKBox.ResourceDecorator());
      repository.update(stored, true);
      var ordinary = new ResourceImpl();
      ordinary.setUrn("service:staging:namespace:ordinary");
      repository.update(ordinary, true);
    }
    // Opening the database must index resources persisted before the legacy identity index existed.
    try (var kbox = new ResourcesKBox(new NitriteResourceDatabase(file), false, null)) {
      assertEquals(stored.getUrn(), kbox.getResourceByOriginalUrn(stored.getUrn()).getUrn());
      assertEquals(stored.getUrn(), kbox.getResourceByOriginalUrn("local:old:namespace:item").getUrn());
      assertNull(kbox.getResourceByOriginalUrn("local:other:namespace:item"));
      assertNull(kbox.getResourceByOriginalUrn("service:staging:namespace:different"));
    }
  }
}
