package org.integratedmodelling.common.data.jackson;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.module.SimpleAbstractTypeResolver;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.module.paramnames.ParameterNamesModule;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Array;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.net.URI;
import java.net.URL;
import java.util.*;
import org.integratedmodelling.klab.api.services.resources.workflow.impl.FlowImpl;
import org.integratedmodelling.klab.api.services.resources.workflow.impl.WorkflowImpl;
import org.integratedmodelling.common.lang.TernaryImpl;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.collections.*;
import org.integratedmodelling.klab.api.data.Histogram;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.mediation.Currency;
import org.integratedmodelling.klab.api.data.mediation.NumericRange;
import org.integratedmodelling.klab.api.data.mediation.Unit;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabIOException;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.identities.Group;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.organization.Project;
import org.integratedmodelling.klab.api.knowledge.organization.Workspace;
import org.integratedmodelling.klab.api.lang.*;
import org.integratedmodelling.klab.api.lang.kactors.KActorsAction;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kactors.KActorsStatement;
import org.integratedmodelling.klab.api.lang.kactors.KActorsValue;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsActionImpl;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsStatementImpl;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsValueImpl;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.provenance.Agent;
import org.integratedmodelling.klab.api.provenance.Provenance;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.api.services.resources.workflow.Workflow;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinPublication;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition;
import org.integratedmodelling.klab.api.view.modeler.navigation.NavigableAsset;

public class JacksonConfiguration {

  public static final String CLASS_FIELD = "@CLASS";

  /** A distinct diagnostic type, retained even in logs that redact exception messages. */
  public static class LocalViewSerializationException extends JsonMappingException {
    LocalViewSerializationException(JsonGenerator generator, Object value) {
      super(generator, "Cannot serialize an in-process view or dynamic proxy implementing "
          + Arrays.stream(value.getClass().getInterfaces()).map(Class::getName).sorted().toList()
          + ". Create an explicit transport representation before crossing a service boundary"
          + " (Observation.forTransport or Geometry.forTransport for observation/geometry views).");
    }
  }

  public static boolean isLocalViewSerializationFailure(Throwable failure) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    for (; failure != null && seen.add(failure); failure = failure.getCause()) {
      if (failure instanceof LocalViewSerializationException) return true;
    }
    return false;
  }

  private static void requireTransportValue(Object value, JsonGenerator generator)
      throws LocalViewSerializationException {
    if (value instanceof org.integratedmodelling.klab.api.data.LocalView
        || java.lang.reflect.Proxy.isProxyClass(value.getClass()))
      throw new LocalViewSerializationException(generator, value);
  }

  /** Keep the guard when a caller explicitly selects a plain API-interface bean serializer. */
  private static class InterfaceBoundarySerializer
      extends com.fasterxml.jackson.databind.ser.std.StdDelegatingSerializer {
    InterfaceBoundarySerializer(JavaType type, JsonSerializer<?> delegate) {
      super(new com.fasterxml.jackson.databind.util.StdConverter<Object, Object>() {
        @Override public Object convert(Object value) { return value; }
      }, type, delegate);
    }

    @Override protected com.fasterxml.jackson.databind.ser.std.StdDelegatingSerializer withDelegate(
        com.fasterxml.jackson.databind.util.Converter<Object, ?> converter,
        JavaType type, JsonSerializer<?> delegate) {
      return new InterfaceBoundarySerializer(type, delegate);
    }

    @Override public void serialize(Object value, JsonGenerator generator, SerializerProvider provider)
        throws IOException {
      requireTransportValue(value, generator);
      super.serialize(value, generator, provider);
    }

    @Override public void serializeWithType(Object value, JsonGenerator generator,
        SerializerProvider provider, com.fasterxml.jackson.databind.jsontype.TypeSerializer typeSerializer)
        throws IOException {
      requireTransportValue(value, generator);
      super.serializeWithType(value, generator, provider, typeSerializer);
    }
  }

  private static Class<?> workflowImplementation(Class<?> type) {
    if (type == Workflow.class) return WorkflowImpl.class;
    if (type == Workflow.AttachmentRule.class) return WorkflowImpl.AttachmentRuleImpl.class;
    if (type == Workflow.StateSchema.class) return WorkflowImpl.StateSchemaImpl.class;
    if (type == Workflow.TransitionSchema.class) return WorkflowImpl.TransitionSchemaImpl.class;
    if (type == Flow.class) return FlowImpl.class;
    if (type == Flow.State.class) return FlowImpl.StateImpl.class;
    if (type == Flow.Transaction.class) return FlowImpl.TransactionImpl.class;
    if (type == Flow.Attachment.class) return FlowImpl.AttachmentImpl.class;
    if (type == Flow.TransitionRequest.class) return FlowImpl.TransitionRequestImpl.class;
    if (type == Flow.AttachmentUpload.class) return FlowImpl.AttachmentUploadImpl.class;
    if (type == Flow.InitializationRequest.class) return FlowImpl.InitializationRequestImpl.class;
    return type;
  }

  @SuppressWarnings("rawtypes")
  static class PolymorphicSerializer<T> extends JsonSerializer<T> {

    private static final ClassValue<List<Field>> FIELDS = new ClassValue<>() {
      @Override protected List<Field> computeValue(Class<?> type) {
        var fields = new LinkedHashMap<String, Field>();
        var lineage = new ArrayDeque<Class<?>>();
        for (var cls = type; cls != null; cls = cls.getSuperclass()) lineage.push(cls);
        for (var cls : lineage) {
          for (var field : cls.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers())) continue;
            // A shadow keeps its parent's wire position and reads the subclass value.
            fields.put(field.getName(), field);
          }
        }
        fields.values().forEach(field -> field.setAccessible(true));
        return List.copyOf(fields.values());
      }
    };

    @Override
    public void serialize(Object value, JsonGenerator gen, SerializerProvider serializers)
        throws IOException {
      requireTransportValue(value, gen);
      if (value instanceof org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl binding
          && binding.storageSource() != null) {
        // Snapshot the current durable identity, never the copied temporary fields or live source link.
        serializers.defaultSerializeValue(Observation.forTransport(binding), gen);
        return;
      }
      if (value instanceof NavigableAsset navigableAsset) {
        var delegate = navigableAsset.getDelegate();
        if (delegate != null && delegate != value) {
          // Navigable assets are view-side decorators with bidirectional parent/children links.
          // Only their domain delegate belongs on the wire; reflecting over the decorator would
          // recurse indefinitely and emit a class that cannot be reconstructed by the receiver.
          serializers.defaultSerializeValue(delegate, gen);
          return;
        }
      }
      gen.writeStartObject();
      // Reuse the active provider. writeObjectField re-enters ObjectMapper.writeValue,
      // which flushes the transport after every field when FLUSH_AFTER_WRITE_VALUE is on.
      serializers.defaultSerializeField(CLASS_FIELD, value.getClass().getName(), gen);
      for (Field field : FIELDS.get(value.getClass())) {
        final Object fieldValue;
        try {
          fieldValue = field.get(value);
        } catch (IllegalAccessException e) {
          throw JsonMappingException.from(
              gen,
              "Cannot access field "
                  + field.getName()
                  + " while serializing "
                  + value.getClass().getName(),
              e);
        }
        if (fieldValue != null) {
          // Never swallow an exception from here: serializers may already have opened an array or
          // object in the generator. Continuing would corrupt its context and replace the useful
          // cause with errors such as "Current context not Object but Array".
          try {
            serializers.defaultSerializeField(field.getName(), fieldValue, gen);
          } catch (IOException | RuntimeException e) {
            throw JsonMappingException.wrapWithPath(e, value, field.getName());
          }
        }
      }
      gen.writeEndObject();
    }
  }

  static class PolymorphicDeserializer<T> extends JsonDeserializer<T>
      implements com.fasterxml.jackson.databind.deser.ContextualDeserializer {

    /** Class identity includes its loader; ClassValue does not retain unloaded plugin classes. */
    private static final ClassValue<Map<String, FieldMetadata>> FIELDS = new ClassValue<>() {
      @Override protected Map<String, FieldMetadata> computeValue(Class<?> type) {
        var fields = new HashMap<String, FieldMetadata>();
        for (var current = type; current != null; current = current.getSuperclass()) {
          for (var field : current.getDeclaredFields()) {
            // Match getDeclaredField followed by superclass lookup: the nearest field wins.
            fields.putIfAbsent(field.getName(), new FieldMetadata(field, field.getType()));
          }
        }
        return Map.copyOf(fields);
      }
    };

    record FieldMetadata(Field field, Class<?> rawType) {
      java.lang.reflect.Type genericType() {
        // The cached Field retains its lazily parsed generic signature. Do not resolve unused
        // field signatures or bind a TypeVariable outside its containing request's JavaType.
        return field.getGenericType();
      }
    }

    private final Class<?> interfaceClass;

    private final JavaType pairType;

    public PolymorphicDeserializer(Class<?> interfaceClass) {
      this(interfaceClass, null);
    }

    private PolymorphicDeserializer(Class<?> interfaceClass, JavaType pairType) {
      this.interfaceClass = interfaceClass;
      this.pairType = pairType;
    }

    @Override
    public JsonDeserializer<?> createContextual(DeserializationContext context, com.fasterxml.jackson.databind.BeanProperty property) {
      // A Pair which is itself a bean property (e.g. a builder operation) enters here
      // directly. Keep its enum binding just as for pairs nested in a tagged syntax tree.
      var type = context.getContextualType();
      return interfaceClass == Pair.class && type != null && type.hasGenericTypes()
          ? new PolymorphicDeserializer<>(interfaceClass, type) : this;
    }

    FieldMetadata findField(Class<?> cls, String name) {
      // Unknown input keys cannot grow the cache: only declared field names are indexed.
      return FIELDS.get(cls).get(name);
    }

    @SuppressWarnings("unchecked")
    @Override
    public T deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
      JsonNode node = p.getCodec().readTree(p);
      try {
        // Property imports send a plain JSON object from the dashboard and tagged Parameters from Java.
        if (interfaceClass == Parameters.class && node.isObject() && !node.has(CLASS_FIELD)) {
          return (T) Parameters.wrap(p.getCodec().treeToValue(node, LinkedHashMap.class));
        }
        // Browser workflow requests are ordinary JSON. They need the declared DTO implementation,
        // not a LinkedHashMap or a caller-selected JVM class. Tagged Java clients remain supported.
        var workflowType = workflowImplementation(interfaceClass);
        if (workflowType != interfaceClass) {
          if (node.has(CLASS_FIELD)) {
            String marker = node.get(CLASS_FIELD).asText();
            if (!marker.equals(interfaceClass.getName()) && !marker.equals(interfaceClass.getCanonicalName())
                && !marker.equals(workflowType.getName()) && !marker.equals(workflowType.getCanonicalName()))
              throw new IllegalArgumentException("Workflow transport type does not match the declared DTO");
            var plain = node.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) plain).remove(CLASS_FIELD);
            node = plain;
          }
          return (T) p.getCodec().treeToValue(node, workflowType);
        }
        if(interfaceClass==Semantics.class && node.isObject()) {
          var concrete=getObjectClass(node);
          if(concrete==null || !Semantics.class.isAssignableFrom(concrete))
            throw new IllegalArgumentException("Semantic transport requires a registered semantic implementation");
        }
        if (pairType != null && node.has(CLASS_FIELD))
          return (T) deserializeObject(node, p, getObjectClass(node), pairType);
        return (T) deserialize(node, p, (FieldMetadata) null);
      } catch (Exception e) {
        throw new KlabIOException(e);
      }
    }

    private Class<?> getObjectClass(JsonNode node) {

      if (!node.has(CLASS_FIELD)) {
        return LinkedHashMap.class;
      }

      var className = node.get(CLASS_FIELD).asText();
      Class<?> ret = null;

      try {
        ret = Class.forName(className);
      } catch (ClassNotFoundException e) {
        try {
          // this MAY fix some OSGI-related issues where the implementation sits along
          // the interface
          ret = interfaceClass.getClassLoader().loadClass(className);
        } catch (ClassNotFoundException ex) {

          // This error seems gone.
          // if this persists, we could build the object here after registering the
          // implementation and populate it using the object mapper

          Logging.INSTANCE.error(
              "Class loading problem with "
                  + className
                  + " as implementation "
                  + "of "
                  + interfaceClass.getCanonicalName());
        }
      }

      // Workflow/flow used to be concrete API classes. Accept their former discriminators after
      // the API/common split, while all newly serialized values name their implementation class.
      return workflowImplementation(ret);
    }

    private Object deserialize(JsonNode node, JsonParser parser, Class<?> type) throws Exception {

      // Concrete records in typed containers have no @class discriminator. Use their canonical
      // constructor rather than returning an untyped map (e.g. actuator occurrence schedules).
      if (type.isRecord() && node.isObject() && !node.has(CLASS_FIELD)) {
        return parser.getCodec().treeToValue(node, type);
      }
      if (node.isObject()) {
        return deserializeObject(node, parser, getObjectClass(node));
      } else if (node.isArray()) {
        return deserializeArray(node, parser, null);
      }
      return parser.getCodec().treeToValue(node, type);
    }

    private Object deserialize(JsonNode node, JsonParser parser, FieldMetadata field) throws Exception {

      if (field != null && field.genericType() instanceof ParameterizedType) {
        return deserializeTypedContainer(node, parser, field.genericType());
      }
      if (node.isObject()) {
        return deserializeObject(node, parser, getObjectClass(node));
      } else if (node.isArray()) {
        return deserializeArray(node, parser, field);
      }
      Class<?> targetType = field == null ? Object.class : field.rawType();
      return parser.getCodec().treeToValue(node, targetType);
    }

    private Object deserializeTypedContainer(
        JsonNode node, JsonParser parser, java.lang.reflect.Type type) throws Exception {
      if (type instanceof Class<?> arrayType && arrayType.isArray() && node.isArray()) {
        var componentType = arrayType.getComponentType();
        var ret = Array.newInstance(componentType, node.size());
        for (int i = 0; i < node.size(); i++) {
          Array.set(ret, i, deserialize(node.get(i), parser, componentType));
        }
        return ret;
      }
      if (type instanceof ParameterizedType generic
          && generic.getRawType() instanceof Class<?> raw) {
        if (raw == Map.class && node.isObject() && !node.has(CLASS_FIELD)) {
          var ret = new LinkedHashMap<Object, Object>();
          var fields = node.fields();
          while (fields.hasNext()) {
            var entry = fields.next();
            var key =
                deserializeTypedContainer(
                    new com.fasterxml.jackson.databind.node.TextNode(entry.getKey()),
                    parser,
                    generic.getActualTypeArguments()[0]);
            ret.put(
                key,
                deserializeTypedContainer(
                    entry.getValue(), parser, generic.getActualTypeArguments()[1]));
          }
          return ret;
        }
        if (Collection.class.isAssignableFrom(raw) && node.isArray()) {
          if (node.isEmpty()) return newCollection(raw);
          // Source revisions include the serialized semantic flags. Retain the producer's
          // order when detaching a namespace, irrespective of enum identity hash codes.
          var elementType = generic.getActualTypeArguments()[0];
          Collection<Object> ret = raw == Set.class
              && elementType == org.integratedmodelling.klab.api.knowledge.SemanticType.class
              ? LinkedHashSet.newLinkedHashSet(node.size()) : newCollection(raw);
          for (var element : node)
            ret.add(deserializeTypedContainer(element, parser, elementType));
          return ret;
        }
      }
      if (node.isObject() && node.has(CLASS_FIELD) && type instanceof ParameterizedType) {
        var declaredType = ((ObjectMapper) parser.getCodec()).getTypeFactory().constructType(type);
        return deserializeObject(node, parser, getObjectClass(node), declaredType);
      }
      // Preserve polymorphic @class handling for Object/interface values and existing bean maps.
      return deserialize(node, parser, type instanceof Class<?> cls ? cls : Object.class);
    }

    private Class<?> getGenericType(FieldMetadata field, int n) {
      Class<?> ret = Object.class;
      if (field != null && field.genericType() instanceof ParameterizedType type) {
        try {
          ret = Class.forName(type.getActualTypeArguments()[n].getTypeName());
        } catch (ClassNotFoundException e) {
          // just return Object
        }
      }
      return ret;
    }

    private Object deserializeArray(JsonNode node, JsonParser parser, FieldMetadata field)
        throws Exception {
      Collection<Object> ret = field == null ? new ArrayList<>() : newCollection(field.rawType());
      for (var elementNode : node) {
        ret.add(deserialize(elementNode, parser, getGenericType(field, 0)));
      }
      return ret;
    }

    private Object deserializeObject(JsonNode node, JsonParser parser, Class<?> cls)
        throws Exception {

      return deserializeObject(node, parser, cls, null);
    }

    private Object deserializeObject(JsonNode node, JsonParser parser, Class<?> cls,
        JavaType declaredType) throws Exception {
      if (cls == org.integratedmodelling.klab.api.digitaltwin.GridAlignment.class) {
        var grid = ((com.fasterxml.jackson.databind.node.ObjectNode) node).deepCopy();
        grid.remove(CLASS_FIELD);
        return parser.getCodec().treeToValue(grid, cls);
      }
      Iterator<String> fields = node.fieldNames();
      var constructor = cls.getDeclaredConstructor();
      constructor.setAccessible(true);
      var ret = constructor.newInstance();

      while (fields.hasNext()) {
        String field = fields.next();
        if (field.startsWith("@")) {
          continue;
        }

        // Plain JSON maps contain user keys, not implementation fields (e.g. "values", "size").
        // Typed Parameters/Metadata beans still use their explicitly serialized bean fields.
        if (ret instanceof Map map && !node.has(CLASS_FIELD)) {
          map.put(field, deserialize(node.get(field), parser, Object.class));
          continue;
        }
        var declaredField = findField(cls, field);
        if (declaredField == null && ret instanceof Map map) {
          // FIXME must pass the generic type for the field
          map.put(field, deserialize(node.get(field), parser, getGenericType(declaredField, 1)));
        } else if (declaredField != null) {
          declaredField.field().setAccessible(true);
          Object value;
          if (declaredType != null
              && declaredField.genericType() instanceof java.lang.reflect.TypeVariable<?>) {
            // Pair<T1,T2> and other generic beans must retain the containing field's bindings.
            var memberType = ((ObjectMapper) parser.getCodec()).getTypeFactory()
                .resolveMemberType(declaredField.genericType(), declaredType.getBindings());
            value = deserialize(node.get(field), parser, memberType.getRawClass());
          } else {
            value = deserialize(node.get(field), parser, declaredField);
          }
          declaredField.field().set(
              ret,
              checkField(
                  declaredField.rawType(), value));
        } else {
          throw new KlabInternalErrorException(
              "Unexpected field name " + field + " in " + "deserialization of " + cls);
        }
      }

      return ret;
    }

    private Collection<Object> newCollection(Class<?> type) {
      if (type == null || type == Object.class) {
        return new ArrayList<>();
      }
      if (!Modifier.isInterface(type.getModifiers())
          && !Modifier.isAbstract(type.getModifiers())
          && Modifier.isStatic(type.getModifiers())) {
        try {
          return (Collection<Object>) type.getDeclaredConstructor().newInstance();
        } catch (Exception e) {
          Logging.INSTANCE.error(e);
          // fall through
        }
      }
      if (List.class.isAssignableFrom(type)) {
        return new ArrayList<>();
      } else if (Set.class.isAssignableFrom(type)) {
        return new HashSet<>();
      } else if (Queue.class.isAssignableFrom(type)) {
        return new LinkedList<>();
      } else if (Collection.class.isAssignableFrom(type)) {
        // generic collection, just use an ArrayList
        return new ArrayList<>();
      }
      throw new KlabInternalErrorException(
          "Unpredicted collection type in custom deserializer: " + type.getCanonicalName());
    }

    private Object checkField(Class<?> type, Object val) {

      if (type.equals(Object.class)) {
        return val;
      } else if (type.isEnum() && val instanceof String) {
        val = Enum.valueOf((Class<? extends Enum>) type, (String) val);
      } else if ((type == Long.class || type == long.class) && val instanceof Integer integer) {
        val = integer.longValue();
      } else if ((type == Integer.class || type == int.class) && val instanceof Long integer) {
        val = integer.intValue();
      } else if (val instanceof Map map && !Map.class.isAssignableFrom(type)) {
        val = Utils.Json.convertMap(map, type);
      } else if (val instanceof String && URL.class.isAssignableFrom(type)) {
        try {
          val = new URI(val.toString()).toURL();
        } catch (Exception e) {
          val = null;
        }
      } else if (val instanceof String && URI.class.isAssignableFrom(type)) {
        try {
          val = new URI(val.toString());
        } catch (Exception e) {
          val = null;
        }
      }

      return val;
    }
  }

  public static ObjectMapper newObjectMapper() {
    var mapper = new ObjectMapper();
    configureObjectMapperForKlabTypes(mapper);
    return mapper;
  }

  private interface DistributedStrategyMixin {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding getDistributedQuality();
  }

  private interface ObservationTableHeaderMixin {
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    boolean nonAdditive();
  }

  // Keep the account-only wire format readable by earlier strict policy readers.
  private interface TwinReaderMixin {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    String subject();

    @JsonInclude(JsonInclude.Include.NON_NULL)
    String group();
  }

  private interface SourceReplyMixin {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    java.util.List<org.integratedmodelling.klab.api.services.runtime.objects.SourceExport.Origin> lineage();
  }

  private interface TwinCompositionMixin {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    String coordinatorId();

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    java.util.List<org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition.Source> additional();
  }

  // This is computed from the match and emitted as a hint for older clients.
  @com.fasterxml.jackson.annotation.JsonIgnoreProperties(value = "tokenClass", allowGetters = true)
  private interface SemanticMatchMixin {}

  private interface DigitalTwinDefinitionMixin {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    TwinPublication.Content publicationDraft();

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    java.util.List<String> dependencies();
  }

  private interface TwinPrepareMixin {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    java.util.List<String> dependencies();
  }

  private interface TwinSourceRequestMixin {
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    boolean dependency();
  }

  private interface TwinDependenciesMixin {
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    java.util.List<TwinDeployment.Dependency> dependencies();
  }

  private static void addTwinDeploymentMixins(SimpleModule module) {
    module.setMixInAnnotation(DigitalTwinDefinition.class, DigitalTwinDefinitionMixin.class);
    module.setMixInAnnotation(TwinDeployment.Prepare.class, TwinPrepareMixin.class);
    module.setMixInAnnotation(TwinDeployment.SourceRequest.class, TwinSourceRequestMixin.class);
    module.setMixInAnnotation(TwinDeployment.Preview.class, TwinDependenciesMixin.class);
    module.setMixInAnnotation(TwinDeployment.Source.class, TwinDependenciesMixin.class);
  }

  @SuppressWarnings({"unchecked"})
  public static void configureObjectMapperForKlabTypes(ObjectMapper mapper) {

    // needed to avoid some shit, provided we add and risk even more shit
    mapper.enable(DeserializationFeature.USE_LONG_FOR_INTS);
    mapper.configure(DeserializationFeature.ACCEPT_EMPTY_ARRAY_AS_NULL_OBJECT, true);

    SimpleModule module = new SimpleModule();
    module.setMixInAnnotation(ObservationTableResult.Header.class, ObservationTableHeaderMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.knowledge.ObservationStrategy.class,
        DistributedStrategyMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition.class,
        TwinCompositionMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.runtime.objects.SourceExport.Reply.class,
        SourceReplyMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy.Account.class,
        TwinReaderMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Policy.class,
        TwinReaderMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.reasoner.objects.SemanticMatch.class,
        SemanticMatchMixin.class);
    addTwinDeploymentMixins(module);
    module.setSerializerModifier(new com.fasterxml.jackson.databind.ser.BeanSerializerModifier() {
      @Override public JsonSerializer<?> modifySerializer(SerializationConfig config,
          BeanDescription bean, JsonSerializer<?> serializer) {
        return bean.getBeanClass().isInterface()
            && serializer instanceof com.fasterxml.jackson.databind.ser.std.BeanSerializerBase
            ? new InterfaceBoundarySerializer(bean.getType(), serializer) : serializer;
      }
    });
    for (var cls :
        new Class<?>[] {
          Group.class,
          Geometry.class,
          Pair.class,
          Notification.class,
          Project.Manifest.class,
          Identifier.class,
          Constant.class,
          Dataflow.class,
          Triple.class,
          Unit.class,
          Project.class,
          KlabAsset.class,
          Currency.class,
          Message.class,
          RuntimeAgent.Status.class,
          RuntimeAgent.CustomMessage.class,
          Worldview.class,
          Workspace.class,
          Concept.class,
          Semantics.class,
          Observable.class,
          Resource.class,
          Resource.Attribute.class,
          KimOntology.class,
          KimNamespace.class,
          KlabStatement.class,
          KimConceptStatement.class,
          KimConceptStatement.ApplicableConcept.class,
          KimObservationStrategy.class,
          org.integratedmodelling.klab.api.actors.Agent.class,
          KimObservationStrategyDocument.class,
          KimObservationPlan.Source.class,
          KimObservationPlan.Node.class,
          KimObservationPlan.SymbolReference.class,
          KimObservationPlan.StrategySelection.class,
          KimObservationPlan.MatchAlternative.class,
          KimObservationPlan.PatternBlock.class,
          KimObservationPlan.ExternalMatcher.class,
          KimObservationPlan.StrategySetup.class,
          KimObservationPlan.LetSetup.class,
          KimObservationPlan.SemanticBinding.class,
          KimObservationPlan.EnsureSetup.class,
          KimObservationPlan.StrategyExpression.class,
          KimObservationPlan.StrategyVariable.class,
          KimObservationPlan.StrategyCall.class,
          KimObservationPlan.StrategyArgument.class,
          KimObservationPlan.ClosedObservable.class,
          KimObservationPlan.StrategyScalar.class,
          KimObservationPlan.StrategyTarget.class,
          KimObservationPlan.PlanBody.class,
          KimObservationPlan.PlanStep.class,
          KimObservationPlan.GraphProducer.class,
          KimObservationPlan.GraphInput.class,
          KimObservationPlan.GraphReference.class,
          KimObservationPlan.GraphMerge.class,
          KimObservationPlan.ContextPlan.class,
          KimObservationPlan.MemberPlan.class,
          KimObservationPlan.PlanYield.class,
          KimObservationPlan.PatternExpression.class,
          KimObservationPlan.NodePattern.class,
          KimObservationPlan.PatternField.class,
          KimObservationPlan.KindPatternField.class,
          KimObservationPlan.KindConstraint.class,
          KimObservationPlan.ActivityPatternField.class,
          KimObservationPlan.FlagPatternField.class,
          KimObservationPlan.ChildPatternField.class,
          KimObservationPlan.BooleanPattern.class,
          KimObservationPlan.NotPattern.class,
          KimObservationPlan.CapturePattern.class,
          KimObservationPlan.SamePattern.class,
          KimObservationPlan.PresencePattern.class,
          KimObservationPlan.CollectionPattern.class,
          KimObservationPlan.ExactCollectionPattern.class,
          KimObservationPlan.AnyPattern.class,
          KimObservationPlan.AbsentPattern.class,
          KimObservationPlan.ScalarPattern.class,
          KimObservationPlan.SemanticPatternTest.class,
          KimObservationPlan.LogicalPattern.class,
          KimObservationPlan.RemainderCapture.class,
          KimObservationPlan.ValueOperatorPattern.class,
          KimObservationPlan.OperatorPatternSlot.class,
          KActorsBehavior.class,
          KActorsBehavior.Import.class,
          KActorsAction.class,
          KActorsAction.Argument.class,
          KActorsActionImpl.ArgumentImpl.class,
          KActorsStatement.Arguments.class,
          KActorsStatement.CallArgument.class,
          KActorsStatementImpl.CallArgumentImpl.class,
          KActorsStatement.Assert.class,
          KActorsStatement.Assert.Assertion.class,
          KActorsStatement.Assignment.class,
          KActorsStatement.Break.class,
          KActorsStatement.Do.class,
          KActorsStatement.Fail.class,
          KActorsStatement.Fire.class,
          KActorsStatement.For.class,
          KActorsStatement.Group.class,
          KActorsStatement.If.class,
          KActorsStatement.Return.class,
          KActorsStatement.Text.class,
          KActorsStatement.Verb.class,
          KActorsStatement.While.class,
          KActorsStatement.Yield.class,
          KActorsStatement.Switch.class,
          KActorsValue.class,
          KActorsValueImpl.class,
          KActorsStatementImpl.VerbImpl.class,
          KActorsStatementImpl.SwitchImpl.class,
          Ternary.class,
          TernaryImpl.class,
          KimModel.class,
          Activity.class,
          Agent.class,
          Provenance.Node.class,
          Provenance.class,
          KimSymbolDefinition.class,
          Contextualizable.class,
          Identifier.class,
          KimConcept.class,
          KimClassifier.class,
          KimClassification.class,
          KimLookupTable.class,
          KimLookupTable.Argument.class,
          Codelist.class,
          org.integratedmodelling.klab.api.knowledge.impl.CodelistImpl.Entry.class,
          KimTable.class,
          KimDate.class,
          KimQuantity.class,
          KimObservable.class,
          Quantity.class,
          Model.ResolutionInfo.class,
          Model.class,
          ServiceCall.class,
          Observation.class,
          org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection.class,
          org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection.Entry.class,
          Histogram.class,
          Histogram.Bin.class,
          NumericRange.class,
          Annotation.class,
          Metadata.class,
          org.integratedmodelling.klab.api.documentation.FlowChart.class,
          Geometry.Dimension.class,
          Parameters.class,
          Actuator.class,
          Actuator.TargetBinding.class,
          KnowledgeGraph.Commit.class,
          Adapter.class,
          Cohort.class,
          Storage.Shard.class,
          KnowledgeGraph.LinkInfo.class,
          Adapter.Parameter.class,
          Notification.LexicalContext.class,
          ResolutionConstraint.class,
          RuntimeAsset.class,
          Observation.ContextualizationData.class,
          ObservationStrategy.class,
          ObservationStrategy.Operation.class,
          ServiceInfo.class,
          ServiceInfo.Argument.class,
          KlabService.ServiceStatus.class,
          Urn.class,
          DomainObject.class,
          ExpressionCode.class,
          Federation.class,
          Scheduler.Event.class,
          DigitalTwin.Configuration.class,
          Workflow.class,
          Workflow.AttachmentRule.class,
          Workflow.StateSchema.class,
          Workflow.TransitionSchema.class,
          Flow.class,
          Flow.State.class,
          Flow.Transaction.class,
          Flow.Attachment.class,
          Flow.TransitionRequest.class,
          Flow.AttachmentUpload.class,
          Flow.InitializationRequest.class
        }) {
      module.addSerializer(cls, new PolymorphicSerializer<>());
      module.addDeserializer(cls, new PolymorphicDeserializer<>(cls));
    }

    // Also reject local views of interfaces that do not use our reflective serializer.
    module.addSerializer(org.integratedmodelling.klab.api.data.LocalView.class,
        new JsonSerializer<org.integratedmodelling.klab.api.data.LocalView>() {
          @Override public void serialize(org.integratedmodelling.klab.api.data.LocalView value,
              JsonGenerator generator, SerializerProvider serializers) throws IOException {
            throw new LocalViewSerializationException(generator, value);
          }
        });

    // Material is a concrete binary transport contract. Never instantiate a class supplied by
    // its discriminator, and run canonical-path validation for both tagged and plain JSON.
    module.addDeserializer(org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial.class,
        new JsonDeserializer<org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial>() {
          @Override public org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial deserialize(
              JsonParser parser, DeserializationContext context) throws IOException {
            JsonNode node = parser.getCodec().readTree(parser);
            var material = new org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial(
                node.path("projectName").asText(null), node.path("path").asText(null),
                node.hasNonNull("content") ? node.get("content").binaryValue() : null);
            material.setServiceId(node.path("serviceId").asText(null));
            material.setDirectory(node.path("directory").asBoolean(false));
            material.setSize(node.path("size").asLong(0));
            if (node.hasNonNull("entries")) {
              if (!node.get("entries").isArray() || node.get("entries").size() > 10000)
                throw new IOException("Invalid material directory listing");
              for (var entry : node.get("entries"))
                material.getEntries().add(parser.getCodec().treeToValue(entry,
                    org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial.class));
            }
            if (node.hasNonNull("metadata")) {
              var metadata = node.get("metadata");
              material.setMetadata(metadata.has(CLASS_FIELD)
                  ? parser.getCodec().treeToValue(metadata, Metadata.class)
                  : Metadata.create(parser.getCodec().treeToValue(metadata, Map.class)));
            }
            return material;
          }
        });
    mapper.registerModule(module);
    mapper.registerModule(new ParameterNamesModule());
    mapper.registerModule(new JavaTimeModule());
  }

  /** Configure human-authored data formats whose documents do not contain {@value #CLASS_FIELD}. */
  public static void configureObjectMapperForKlabBeanTypes(ObjectMapper mapper) {
    var resolver = new SimpleAbstractTypeResolver();
    resolver.addMapping(Annotation.class, org.integratedmodelling.klab.api.lang.AnnotationImpl.class);
    resolver.addMapping(
        org.integratedmodelling.klab.api.lang.kim.KimConceptStatement.ApplicableConcept.class,
        org.integratedmodelling.klab.api.lang.kim.impl.ApplicableConceptImpl.class);
    resolver.addMapping(Workflow.class, WorkflowImpl.class);
    resolver.addMapping(Workflow.AttachmentRule.class, WorkflowImpl.AttachmentRuleImpl.class);
    resolver.addMapping(Workflow.StateSchema.class, WorkflowImpl.StateSchemaImpl.class);
    resolver.addMapping(Workflow.TransitionSchema.class, WorkflowImpl.TransitionSchemaImpl.class);
    resolver.addMapping(Flow.class, FlowImpl.class);
    resolver.addMapping(Flow.State.class, FlowImpl.StateImpl.class);
    resolver.addMapping(Flow.Transaction.class, FlowImpl.TransactionImpl.class);
    resolver.addMapping(Flow.Attachment.class, FlowImpl.AttachmentImpl.class);
    resolver.addMapping(Flow.TransitionRequest.class, FlowImpl.TransitionRequestImpl.class);
    resolver.addMapping(Flow.AttachmentUpload.class, FlowImpl.AttachmentUploadImpl.class);
    resolver.addMapping(Flow.InitializationRequest.class, FlowImpl.InitializationRequestImpl.class);
    var module = new SimpleModule();
    module.setAbstractTypes(resolver);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition.class,
        TwinCompositionMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.runtime.objects.SourceExport.Reply.class,
        SourceReplyMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy.Account.class,
        TwinReaderMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Policy.class,
        TwinReaderMixin.class);
    module.setMixInAnnotation(org.integratedmodelling.klab.api.services.reasoner.objects.SemanticMatch.class,
        SemanticMatchMixin.class);
    addTwinDeploymentMixins(module);
    mapper.registerModule(module);
    mapper.registerModule(new JavaTimeModule());
  }
}
