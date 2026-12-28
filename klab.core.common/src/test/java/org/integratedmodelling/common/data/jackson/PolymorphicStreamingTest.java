package org.integratedmodelling.common.data.jackson;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.LocalView;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl;
import org.junit.jupiter.api.Test;

class PolymorphicStreamingTest {
  private record Pairing(Object left, Object right) {}

  private static ObjectMapper mapper(boolean legacy) {
    var module = new SimpleModule();
    if (legacy) {
      // The former per-field mapper calls for this exact schema.
      module.addSerializer(Pairing.class, new JsonSerializer<Pairing>() {
        @Override public void serialize(Pairing value, JsonGenerator gen, SerializerProvider provider)
            throws IOException {
          gen.writeStartObject();
          gen.writeObjectField(JacksonConfiguration.CLASS_FIELD, Pairing.class.getName());
          if (value.left() != null) gen.writeObjectField("left", value.left());
          if (value.right() != null) gen.writeObjectField("right", value.right());
          gen.writeEndObject();
        }
      });
    } else {
      module.addSerializer(Pairing.class, new JacksonConfiguration.PolymorphicSerializer<>());
    }
    return JacksonConfiguration.newObjectMapper().registerModule(module);
  }

  private static class Output extends ByteArrayOutputStream {
    int flushes;
    @Override public void flush() { flushes++; }
  }

  private static Output stream(ObjectMapper mapper, Object value, boolean flush) throws Exception {
    var target = new Output();
    var writer = mapper.writer();
    if (!flush) writer = writer.without(SerializationFeature.FLUSH_AFTER_WRITE_VALUE);
    try (var gen = mapper.createGenerator(target)) {
      writer.writeValue(gen, value);
    }
    return target;
  }

  @Test void identicalBytesWithOneTopLevelFlushAndNoneWhenDisabled() throws Exception {
    var meaning = new KimConceptImpl();
    meaning.setName("earth:Region");
    var observable = new KimObservableImpl();
    observable.setSemantics(meaning);
    observable.setUrn("earth:Region");
    var shared = new Pairing(observable, null);
    var root = new Pairing(java.util.Collections.nCopies(64, shared),
        Map.of("région", List.of(shared, 5, true)));
    var before = stream(mapper(true), root, true);
    var mapper = mapper(false);
    var current = stream(mapper, root, true);
    var buffered = stream(mapper, root, false);
    assertArrayEquals(before.toByteArray(), current.toByteArray());
    assertArrayEquals(before.toByteArray(), buffered.toByteArray());
    assertTrue(before.flushes > 128);
    assertEquals(1, current.flushes);
    assertEquals(0, buffered.flushes);
  }

  @Test void repeatedReadBindingsFollowCurrentIdentityAndOmitTheSourceLink() throws Exception {
    var source = new ObservationImpl();
    source.setId(42L);
    var concept = new ConceptImpl();
    concept.setName("Elevation");
    concept.setNamespace("geography");
    concept.setUrn("geography:Elevation");
    concept.getType().add(SemanticType.QUALITY);
    var read = source.copyForReadBinding(ObservableImpl.promote(concept, null));
    var root = new Pairing(read, List.of(read));
    var mapper = mapper(false);
    for (long id : List.of(43L, 44L)) {
      source.setId(id);
      var bytes = mapper.writeValueAsBytes(root);
      assertArrayEquals(mapper(true).writeValueAsBytes(root), bytes);
      var node = mapper.readTree(bytes);
      assertEquals(id, node.path("left").path("id").asLong());
      assertEquals(node.path("left"), node.path("right").get(0));
      assertFalse(node.path("left").has("storageSource"));
    }
  }

  @Test void nestedFailureRetainsTheBoundaryDiagnosticAndPath() {
    var payload = new Pairing("done", List.of(new Pairing(new LocalView() {}, "unused")));
    var failure = assertThrows(JsonMappingException.class, () -> mapper(false).writeValueAsBytes(payload));
    assertTrue(JacksonConfiguration.isLocalViewSerializationFailure(failure));
    assertEquals("right", failure.getPath().get(0).getFieldName());
    assertEquals(0, failure.getPath().get(1).getIndex());
    assertEquals("left", failure.getPath().get(2).getFieldName());
  }

  @Test void uncheckedSerializerFailureDoesNotLoseItsFieldPath() {
    var original = new IllegalStateException("broken");
    class Broken {}
    var module = new SimpleModule().addSerializer(Broken.class, new JsonSerializer<Broken>() {
      @Override public void serialize(Broken value, JsonGenerator gen, SerializerProvider provider)
          throws IOException {
        gen.writeStartArray();
        throw original;
      }
    });
    var mapper = mapper(false).registerModule(module);
    var failure = assertThrows(JsonMappingException.class,
        () -> mapper.writeValueAsBytes(new Pairing(new Broken(), 4)));
    assertSame(original, failure.getCause());
    assertEquals("left", failure.getPath().getFirst().getFieldName());
  }
}
