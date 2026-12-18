package org.integratedmodelling.klab.resources;

import static org.dizitart.no2.filters.FluentFilter.where;

import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.dizitart.no2.Nitrite;
import org.dizitart.no2.collection.UpdateOptions;
import org.dizitart.no2.common.mapper.JacksonMapper;
import org.dizitart.no2.common.module.NitriteModule;
import org.dizitart.no2.repository.EntityDecorator;
import org.dizitart.no2.rocksdb.RocksDBModule;
import org.dizitart.no2.spatial.SpatialModule;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;

public final class NitriteResourceDatabase extends TypedResourceDatabase {
  private final Nitrite database;

  public NitriteResourceDatabase(Path path) {
    database = Nitrite.builder()
        .loadModule(RocksDBModule.withConfig().filePath(path.toString()).build())
        .loadModule(new SpatialModule())
        .loadModule(NitriteModule.module(new JacksonMapper() {
          @Override public com.fasterxml.jackson.databind.ObjectMapper getObjectMapper() {
            return mapper;
          }
        }))
        .openOrCreate();
  }

  @Override
  @SuppressWarnings("unchecked")
  protected <T> Repository<T> open(EntityDecorator<T> entity) {
    var repository = database.getRepository(entity);
    if (entity.getEntityType() == ResourceImpl.class) {
      ResourcesKBox.ensureLegacyIdentityIndex(
          (org.dizitart.no2.repository.ObjectRepository<ResourceImpl>) repository);
    }
    return new Repository<>() {
      @Override public T getById(String id) { return repository.getById(id); }
      @Override public Set<String> existingIds(Collection<String> ids) {
        if (ids.isEmpty()) return Set.of();
        var field = entity.getIdField().getFieldName();
        var result = new HashSet<String>();
        var matches = repository.getDocumentCollection().find(where(field).in(ids.toArray(String[]::new)));
        for (var document : matches) result.add(document.get(field, String.class));
        return result;
      }
      @Override public boolean put(T value) {
        return repository.update(value, true).getAffectedCount() == 1;
      }
      @Override public boolean remove(T value) {
        return repository.remove(value).getAffectedCount() == 1;
      }
      @Override public boolean replace(String id, String revisionField, long expected, T value) {
        return repository.update(where("id").eq(id).and(where(revisionField).eq(expected)),
            value, UpdateOptions.updateOptions(false, true)).getAffectedCount() == 1;
      }
      @Override public List<T> find() { return repository.find().toList(); }
      @Override public void visit(Visitor<T> visitor) throws java.io.IOException {
        for (var value : repository.find()) visitor.accept(value);
      }
      @Override public List<T> equal(String field, Object value) {
        return repository.find(where(field).eq(value)).toList();
      }
      @Override public List<T> in(String field, Collection<String> values) {
        if (values.isEmpty()) return List.of();
        return repository.find(where(field).in(values.toArray(String[]::new))).toList();
      }
      @Override public List<T> regex(String field, String expression) {
        return repository.find(where(field).regex(expression)).toList();
      }
    };
  }

  @Override public void close() {
    if (!database.isClosed()) database.close();
  }
}
