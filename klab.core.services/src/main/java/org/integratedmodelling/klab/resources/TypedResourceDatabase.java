package org.integratedmodelling.klab.resources;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.dizitart.no2.repository.EntityDecorator;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;

public abstract class TypedResourceDatabase implements ResourceDatabase {
  private record Registered<T>(Class<T> type, Repository<T> repository) {}

  private final Map<String, Registered<?>> repositories = new LinkedHashMap<>();
  protected final ObjectMapper mapper = newMapper();

  static ObjectMapper newMapper() {
    var mapper = new ObjectMapper();
    JacksonConfiguration.configureObjectMapperForKlabTypes(mapper);
    mapper.setVisibility(mapper.getSerializationConfig().getDefaultVisibilityChecker()
        .withFieldVisibility(JsonAutoDetect.Visibility.ANY)
        .withGetterVisibility(JsonAutoDetect.Visibility.NONE)
        .withIsGetterVisibility(JsonAutoDetect.Visibility.NONE));
    mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    mapper.enable(JsonParser.Feature.ALLOW_UNQUOTED_FIELD_NAMES, JsonParser.Feature.ALLOW_SINGLE_QUOTES,
        JsonParser.Feature.ALLOW_COMMENTS, JsonParser.Feature.IGNORE_UNDEFINED);
    // Opaque workflow attachments can be 16 MiB before base64 encoding.
    mapper.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
        .maxStringLength(256 * 1024 * 1024).build());
    return mapper;
  }

  @Override
  public final <T> Repository<T> repository(EntityDecorator<T> entity) {
    var repository = open(entity);
    repositories.put(entity.getEntityName(), new Registered<>(entity.getEntityType(), repository));
    return repository;
  }

  protected abstract <T> Repository<T> open(EntityDecorator<T> entity);

  @Override
  public final void snapshot(SnapshotWriter writer) throws IOException {
    for (var entry : repositories.entrySet()) {
      entry.getValue().repository().visit(
          value -> writer.write(entry.getKey(), mapper.writeValueAsBytes(value)));
    }
  }

  @Override
  public final void load(String repository, byte[] payload) throws IOException {
    var registered = repositories.get(repository);
    if (registered == null) throw new IOException("Unknown Resources repository " + repository);
    load(registered, payload);
  }

  private <T> void load(Registered<T> registered, byte[] payload) throws IOException {
    if (!registered.repository().put(mapper.readValue(payload, registered.type()))) {
      throw new IOException("Could not import " + registered.type().getSimpleName());
    }
  }
}
