package org.integratedmodelling.klab.services.resources.persistence;

import static com.mongodb.client.model.Filters.*;

import com.mongodb.WriteConcern;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.gridfs.GridFSBuckets;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReplaceOptions;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.dizitart.no2.repository.EntityDecorator;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.services.resources.CommentThread;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.resources.workflow.impl.FlowImpl;
import org.integratedmodelling.klab.resources.ResourcesKBox;
import org.integratedmodelling.klab.resources.TypedResourceDatabase;

/** Mongo repositories store indexed query fields alongside the lossless JSON payload. */
final class MongoResourceDatabase extends TypedResourceDatabase {
  private static final String ORIGINAL_URN = "metadata.delegate." + Metadata.IM_ORIGINAL_URN;
  private static final int INLINE_LIMIT = 8 * 1024 * 1024;
  private final MongoDatabase database;
  private final String prefix;

  MongoResourceDatabase(MongoDatabase database, String prefix) {
    this.database = database.withWriteConcern(WriteConcern.MAJORITY);
    this.prefix = prefix;
  }

  @Override
  protected <T> Repository<T> open(EntityDecorator<T> entity) {
    var name = entity.getEntityName();
    var documents = database.getCollection(prefix + name);
    var largePayloads = GridFSBuckets.create(database, prefix + "payload");
    var idField = entity.getIdField().getFieldName();
    var fields = switch (name) {
      case "resources" -> List.of(ORIGINAL_URN);
      case "workflowFlows" -> List.of("assetUrn", "revision");
      case "commentThreads" -> List.of("project", "version");
      default -> List.<String>of();
    };
    for (var field : fields) if (!field.equals("revision") && !field.equals("version")) {
      documents.createIndex(Indexes.ascending(column(field, idField)));
    }

    return new Repository<>() {
      private Document document(T value) {
        try {
          byte[] payload = mapper.writeValueAsBytes(value);
          var id = identifier(value);
          if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing identifier for " + name);
          }
          var document = new Document("_id", id);
          switch (value) {
            case ResourceImpl resource -> document.append("originalUrn",
                resource.getMetadata() == null ? null : resource.getMetadata().get(Metadata.IM_ORIGINAL_URN));
            case FlowImpl flow -> document.append("assetUrn", flow.getAssetUrn())
                .append("revision", flow.getRevision());
            case CommentThread thread -> document.append("project", thread.project())
                .append("version", thread.version());
            default -> { }
          }
          if (payload.length <= INLINE_LIMIT) {
            document.append("payload", new Binary(payload));
          } else {
            // Write the immutable blob first. Readers may still hold the previous pointer.
            document.append("blob", largePayloads.uploadFromStream(id,
                new ByteArrayInputStream(payload)));
          }
          return document;
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }

      private T decode(Document document) {
        if (document == null) return null;
        try {
          var binary = document.get("payload", Binary.class);
          if (binary != null) return mapper.readValue(binary.getData(), entity.getEntityType());
          var bytes = new ByteArrayOutputStream();
          largePayloads.downloadToStream(document.get("blob", ObjectId.class), bytes);
          return mapper.readValue(bytes.toByteArray(), entity.getEntityType());
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }

      private List<T> select(Bson filter) {
        var matches = new ArrayList<T>();
        try (var cursor = documents.find(filter).iterator()) {
          while (cursor.hasNext()) matches.add(decode(cursor.next()));
        }
        return matches;
      }

      @Override public T getById(String id) { return decode(documents.find(eq("_id", id)).first()); }

      @Override public Set<String> existingIds(Collection<String> ids) {
        if (ids.isEmpty()) return Set.of();
        var matches = documents.find(com.mongodb.client.model.Filters.in("_id", ids))
            .projection(new Document("_id", 1));
        return matches.map(document -> document.getString("_id")).into(new HashSet<>());
      }

      @Override public boolean put(T value) {
        var document = document(value);
        var result = documents.replaceOne(eq("_id", document.getString("_id")), document,
            new ReplaceOptions().upsert(true));
        return result.getMatchedCount() == 1 || result.getUpsertedId() != null;
      }

      @Override public boolean remove(T value) {
        return documents.deleteOne(eq("_id", identifier(value))).getDeletedCount() == 1;
      }

      @Override public boolean replace(String id, String revisionField, long expected, T value) {
        var document = document(value);
        var result = documents.replaceOne(and(eq("_id", id), eq(column(revisionField, idField), expected)),
            document);
        if (result.getMatchedCount() == 1) return true;
        if (document.getObjectId("blob") != null) largePayloads.delete(document.getObjectId("blob"));
        return false;
      }

      @Override public List<T> find() { return select(new Document()); }
      @Override public void visit(Visitor<T> visitor) throws IOException {
        try (var cursor = documents.find().iterator()) {
          while (cursor.hasNext()) visitor.accept(decode(cursor.next()));
        }
      }
      @Override public List<T> equal(String field, Object value) {
        return select(eq(column(field, idField), value));
      }
      @Override public List<T> in(String field, Collection<String> values) {
        return values.isEmpty() ? List.of()
            : select(com.mongodb.client.model.Filters.in(column(field, idField), values));
      }
      @Override public List<T> regex(String field, String expression) {
        return select(com.mongodb.client.model.Filters.regex(column(field, idField),
            Pattern.compile(expression).pattern()));
      }
    };
  }

  private static String column(String field, String idField) {
    if (field.equals(idField)) return "_id";
    return field.equals(ORIGINAL_URN) ? "originalUrn" : field;
  }

  private static String identifier(Object value) {
    return switch (value) {
      case ResourceInfo status -> status.getUrn();
      case ResourceImpl resource -> resource.getUrn();
      case FlowImpl flow -> flow.getId();
      case CommentThread thread -> thread.id();
      case ResourcesKBox.WorkflowRecord workflow -> workflow.getStorageId();
      case ResourcesKBox.WorkflowAttachmentPayload attachment -> attachment.getId();
      default -> throw new IllegalArgumentException("Unknown Resources record type");
    };
  }

  @Override public void close() {
    // The generation owns the Mongo client shared with the model catalog.
  }
}
