package org.integratedmodelling.klab.api.digitaltwin;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Host-issued notifications. Semantic handler keys are distinct from authorable message constants.
 */
public record ContextEvent(
    String type,
    int schemaVersion,
    String eventId,
    String contextId,
    long commitId,
    String recordedAt,
    Map<String, Object> data)
    implements java.io.Serializable {
  public ContextEvent {
    data = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(data));
  }

  /** A hint on the recipient's own AMQP exchange. Read values through the authorized graph. */
  public record UpstreamChange(String contextId, String sourceContextId, long revision)
      implements java.io.Serializable {}

  public static final String FEDERATION = "CONTEXT_FEDERATION_ADVANCED";
  public static final String COMMITTED = "CONTEXT_OBSERVATION_COMMITTED";
  public static final String CEASED = "CONTEXT_OBSERVATION_CEASED";
  public static final String ADVANCED = "CONTEXT_TIME_ADVANCED";
  public static final String MEMBERSHIP = "CONTEXT_COHORT_MEMBERSHIP_CHANGED";
  public static final String PERCEPTION = "CONTEXT_PERCEPTION_CHANGED";
  public static final String BOUNDARY = "CONTEXT_OCCURRENCE_BOUNDARY";
  public static final String EVENT_LITERAL = "@event:";

  /** Envelope type delivered exclusively through semantic handler declarations. */
  public static final String REGISTERED = "RESOLVED_EVENT";

  public static boolean isHandler(String key) {
    return key != null
        && (COMMITTED.equals(key)
            || CEASED.equals(key)
            || ADVANCED.equals(key)
            || FEDERATION.equals(key)
            || MEMBERSHIP.equals(key)
            || PERCEPTION.equals(key)
            || BOUNDARY.equals(key)
            || key.startsWith(EVENT_LITERAL));
  }

  public enum Phase {
    REGISTERED,
    START,
    END,
    BOTH,
    BEFORE_START,
    AFTER_END
  }

  /**
   * Effective handler key persisted with the source proof. Bare literals retain their original key.
   */
  public record Selector(String concept, Phase phase, long offset) {
    public Selector {
      if (concept == null || concept.isBlank())
        throw new IllegalArgumentException("Expected an event concept");
      boolean shifted = phase == Phase.BEFORE_START || phase == Phase.AFTER_END;
      if (shifted ? offset <= 0 : offset != 0)
        throw new IllegalArgumentException(
            "BEFORE_START and AFTER_END require a positive temporal offset");
    }

    public static Selector of(String concept, String when, Object duration) {
      long millis = 0;
      if (duration != null) {
        Number amount;
        String unit;
        if (duration instanceof org.integratedmodelling.klab.api.lang.Quantity q) {
          amount = q.getValue();
          unit = q.getUnit();
        } else if (duration instanceof Map<?, ?> m
            && m.get("value") instanceof Number n
            && m.get("unit") instanceof String u) {
          amount = n;
          unit = u;
        } else throw new IllegalArgumentException("Expected a time quantity for the event offset");
        var type =
            org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Resolution.Type
                .parse(unit);
        if (type == null
            || type.ordinal()
                < org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Resolution
                    .Type.WEEK
                    .ordinal())
          throw new IllegalArgumentException("Use a fixed duration in milliseconds through weeks");
        millis =
            new java.math.BigDecimal(amount.toString())
                .multiply(java.math.BigDecimal.valueOf(type.getMilliseconds()))
                .longValueExact();
      }
      return new Selector(concept, Phase.valueOf(when), millis);
    }

    public String key() {
      return EVENT_LITERAL
          + (phase == Phase.REGISTERED ? "" : "[" + phase + "," + offset + "]")
          + concept;
    }

    public boolean matches(String actual, long actualOffset) {
      return phase == Phase.BOTH
          ? actual.equals("START") || actual.equals("END")
          : phase.name().equals(actual) && offset == actualOffset;
    }

    public boolean scheduled() {
      return phase == Phase.BEFORE_START || phase == Phase.AFTER_END;
    }

    public static Selector parse(String key) {
      String value = key.substring(EVENT_LITERAL.length());
      if (!value.startsWith("[")) return new Selector(value, Phase.REGISTERED, 0);
      int end = value.indexOf(']');
      var parts = value.substring(1, end).split(",");
      return new Selector(
          value.substring(end + 1), Phase.valueOf(parts[0]), Long.parseLong(parts[1]));
    }
  }

  /**
   * A native write's fact and its event-time visibility evidence. Only the envelope reaches
   * handlers.
   */
  public record Fact(
      String type,
      long subject,
      String observable,
      String geometry,
      boolean resolvedEvent,
      Map<String, Object> data,
      String cohortGeometry) {
    public Fact(
        String type,
        long subject,
        String observable,
        String geometry,
        boolean resolvedEvent,
        Map<String, Object> data) {
      this(type, subject, observable, geometry, resolvedEvent, data, null);
    }

    /** Preserve the semantic handler key and event-time evidence in a downstream journal. */
    public Fact fromSource(String source, long revision) {
      var details = new LinkedHashMap<>(data);
      details.put("sourceContextId", source);
      details.put("sourceRevision", revision);
      return new Fact(type, subject, observable, geometry, resolvedEvent, details, cohortGeometry);
    }

    public ContextEvent envelope(String context, long commit, long timestamp) {
      String phase = (String) data.get("phase");
      String discriminator =
          phase == null || phase.equals("REGISTERED")
              ? type
              : type + "/" + phase + "/" + data.getOrDefault("offset", 0);
      if (MEMBERSHIP.equals(type)) discriminator += "/" + data.get("cohortId");
      if (BOUNDARY.equals(type)) discriminator += "/" + data.get("boundary");
      if (data.containsKey("sourceContextId")) discriminator += "/from/" + data.get("sourceContextId");
      if (data.containsKey("sourceEventId")) discriminator += "/event/" + data.get("sourceEventId");
      return new ContextEvent(
          type,
          1,
          context + "/" + commit + "/" + discriminator + "/" + subject,
          context,
          commit,
          Instant.ofEpochMilli(timestamp).toString(),
          data);
    }
  }

  public Map<String, Object> payload() {
    var envelope = new LinkedHashMap<String, Object>();
    envelope.put("type", type);
    envelope.put("schemaVersion", schemaVersion);
    envelope.put("eventId", eventId);
    envelope.put("contextId", contextId);
    envelope.put("commitId", commitId);
    envelope.put("recordedAt", recordedAt);
    Object modelTime =
        switch (type) {
          case ADVANCED -> data.get("to");
          case BOUNDARY -> data.get("instant");
          default -> data.get("modelTime");
        };
    if (modelTime != null) envelope.put("modelTime", modelTime);
    envelope.put("data", data);
    return Map.copyOf(envelope);
  }
}
