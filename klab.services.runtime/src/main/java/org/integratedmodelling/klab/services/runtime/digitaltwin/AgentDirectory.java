package org.integratedmodelling.klab.services.runtime.digitaltwin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.collections.Constant;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.digitaltwin.ContextEvent;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Semantics;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.knowledge.observation.scale.space.Shape;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.lang.Quantity;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.UnitService;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.kactors.TwinCommunication;
import org.integratedmodelling.klab.runtime.scale.space.ProjectionImpl;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.integratedmodelling.klab.services.runtime.digitaltwin.ObservationBehaviors.Live;
import org.integratedmodelling.klab.services.runtime.neo4j.ContextEventJournal;
import org.integratedmodelling.klab.services.runtime.neo4j.ContextEventJournal.Host;

/**
 * Contact capabilities belong to one binding incarnation. All geometry reads are side-effect free.
 */
final class AgentDirectory {
  private final Map<Long, Live> live;
  private final Map<String, Live> byHandle = new java.util.concurrent.ConcurrentHashMap<>();
  private final ContextEventJournal journal;
  private final Predicate<Live> authorized;
  private final Map<String, Permit> permits = new LinkedHashMap<>();

  private record Permit(Live source, Live target, ContextScope focus, String type, long expires) {}

  AgentDirectory(Map<Long, Live> live, ContextEventJournal journal, Predicate<Live> authorized) {
    this.live = live;
    this.journal = journal;
    this.authorized = authorized;
  }

  void connected(Live instance) {
    byHandle.put(instance.handle.getUrn(), instance);
  }

  void disconnected(Live instance) {
    if (instance.handle != null && instance.handle.getUrn() != null)
      byHandle.remove(instance.handle.getUrn(), instance);
  }

  private static String text(Object value) {
    if (value instanceof Constant c) return c.getValue();
    if (value instanceof Semantics s) return s.getUrn();
    if (value instanceof KimObservable o) return o.getUrn();
    if (value instanceof KimConcept c) return c.getUrn();
    return Objects.toString(value, null);
  }

  private static String selector(Object value) {
    if (value instanceof Semantics || value instanceof KimObservable || value instanceof KimConcept)
      return ContextEvent.EVENT_LITERAL + text(value);
    return text(value);
  }

  private static String selector(Object value, Metadata options) {
    var key = selector(value);
    if (options != null && (options.containsKey("phase") || options.containsKey("offset"))) {
      if (key == null
          || !key.startsWith(ContextEvent.EVENT_LITERAL)
          || !options.containsKey("phase"))
        throw new IllegalArgumentException("A phase selector requires event semantics and a phase");
      key =
          ContextEvent.Selector.of(
                  ContextEvent.Selector.parse(key).concept(),
                  text(options.get("phase")),
                  options.get("offset"))
              .key();
    }
    return key;
  }

  private static boolean semantic(Live caller, String actual, String expected, boolean subtypes) {
    if (expected == null || expected.equals(actual)) return true;
    if (!subtypes || actual == null || actual.isEmpty()) return false;
    var reasoner = caller.scope.getService(Reasoner.class);
    var parent = reasoner.resolveConcept(expected);
    var child = reasoner.resolveObservable(actual);
    return child != null && parent != null && reasoner.is(child.getSemantics(), parent);
  }

  Scale domain(Live caller) {
    if (caller.binding.id() == 0) return null;
    return domain(
        caller, journal.hosts(List.of(caller.binding.id()), null).get(caller.binding.id()));
  }

  private static Scale domain(Live caller, Host host) {
    return host == null
        ? null
        : AgentPerception.scale(
            "TASK".equals(caller.binding.kind()) ? host.occupied() : host.perceived());
  }

  private static boolean visible(Live caller, Scale perceived, Host target) {
    return target != null
        && (caller.binding.id() == 0
            || caller.binding.id() == target.id()
            || AgentPerception.sees(perceived, AgentPerception.scale(target.occupied())));
  }

  private static Long id(Object value) {
    if (value instanceof Observation o) return o.getId();
    if (value instanceof Number n && n.longValue() >= 0) return n.longValue();
    throw new IllegalArgumentException("Expected a committed observation or its permanent ID");
  }

  private static String geometry(Object value) {
    if (value instanceof Geometry g) return g.encode();
    if (value instanceof String s) return Geometry.create(s).encode();
    throw new IllegalArgumentException("Expected a geometry");
  }

  private static long instant(Object value) {
    if (value instanceof TimeInstant i) return i.getMilliseconds();
    if (value instanceof Number n) return n.longValue();
    if (value instanceof Instant i) return i.toEpochMilli();
    return Instant.parse(text(value)).toEpochMilli();
  }

  private static List<Long> interval(Object value) {
    if (value instanceof List<?> list && list.size() == 2) {
      long start = instant(list.getFirst()), end = instant(list.getLast());
      if (end <= start) throw new IllegalArgumentException("Expected a nonempty modeled interval");
      return List.of(start, end);
    }
    var scale = AgentPerception.scale(geometry(value));
    if (scale == null || scale.getTime() == null)
      throw new IllegalArgumentException("Expected a modeled interval");
    return List.of(
        scale.getTime().getStart().getMilliseconds(), scale.getTime().getEnd().getMilliseconds());
  }

  private static String choice(Object value, String... choices) {
    String name = text(value);
    if (!List.of(choices).contains(name))
      throw new IllegalArgumentException("Expected one of " + List.of(choices));
    return name;
  }

  private static Map<String, Object> filters(Metadata options) {
    var ret = new TreeMap<String, Object>();
    if (options != null)
      options.forEach(
          (key, value) -> {
            if (key.equals("phase") || key.equals("offset")) return;
            ret.put(
                key,
                switch (key) {
                  case "subject" ->
                      value instanceof org.integratedmodelling.klab.api.knowledge.Cohort cohort
                          ? cohort.getId()
                          : id(value);
                  case "semantics" -> Objects.requireNonNull(text(value));
                  case "match" -> choice(value, "EXACT", "SUBTYPES");
                  case "intersects" -> geometry(value);
                  case "during" -> interval(value);
                  default ->
                      throw new IllegalArgumentException("Unknown subscription filter " + key);
                });
          });
    return ret;
  }

  boolean matches(Live caller, String key, ContextEventJournal.Delivery next) {
    if (key.startsWith(ContextEvent.EVENT_LITERAL)
        && !semantic(caller, next.observable(), ContextEvent.Selector.parse(key).concept(), true))
      return false;
    if (!(next.filters().get(key) instanceof Map<?, ?> options)) return true;
    // The projected number is in the delivering composition's namespace.
    if (options.containsKey("subject") && next.event().data().containsKey("sourceEventId")) return false;
    if (options.get("subject") instanceof Number id
        && id.longValue() != next.subject()
        && !(next.event().data().get("cohortId") instanceof Number cohort
            && id.longValue() == cohort.longValue())) return false;
    if (!semantic(
        caller,
        next.observable(),
        text(options.get("semantics")),
        "SUBTYPES".equals(options.get("match")))) return false;
    var scale = AgentPerception.scale(next.geometry());
    if (options.get("intersects") instanceof String area
        && !AgentPerception.sees(AgentPerception.scale(area), scale)) return false;
    if (options.get("during") instanceof List<?> bounds) {
      long from = instant(bounds.getFirst()), to = instant(bounds.getLast());
      if (next.event().type().equals(ContextEvent.ADVANCED)) {
        var data = next.event().data();
        return from < instant(data.get("to")) && instant(data.get("from")) < to;
      }
      if (ContextEvent.BOUNDARY.equals(next.event().type())) {
        long boundary = instant(next.event().data().get("instant"));
        return from <= boundary && boundary < to;
      }
      if (next.event().data().containsKey("sourceContextId")
          && next.event().data().get("modelTime") instanceof Number at
          && !next.event().data().containsKey("offset"))
        return from <= at.longValue() && at.longValue() < to;
      return scale != null && AgentPerception.overlaps(scale.getTime(), from, to);
    }
    return true;
  }

  TwinCommunication forBinding(Live caller) {
    return new TwinCommunication() {
      public Map<String, Object> agents(ContextScope focus, Metadata options) {
        return search(caller, focus, options);
      }

      public Peer agent(ContextScope focus, Object reference) {
        check(caller, focus);
        if (reference == null) return null;
        long id;
        if ("CONTEXT".equals(text(reference))) id = 0;
        else if (reference instanceof Map<?, ?> ref) {
          if (!focus.getId().equals(ref.get("contextId"))
              || !(ref.get("observationId") instanceof Number n)) return null;
          id = n.longValue();
        } else id = id(reference);
        var target = live.get(id);
        if (!contactable(caller, target, focus, null)) return null;
        return message -> issue(caller, target, focus, message);
      }

      public boolean acceptsDirect(String sender) {
        if (sender == null || caller.handle == null || sender.equals(caller.handle.getUrn()))
          return true;
        var peer = byHandle.get(sender);
        return peer == null || caller.binding.authority().equals(peer.binding.authority());
      }

      public boolean accepts(String permit, String sender, String type) {
        Permit grant;
        synchronized (permits) {
          grant = permits.remove(permit);
        }
        return grant != null
            && grant.target == caller
            && grant.expires > System.nanoTime()
            && grant.type.equals(type)
            && grant.source.handle.getUrn().equals(sender)
            && contactable(grant.source, caller, grant.focus, type);
      }

      public void grantContact(String principal, Object classes) {
        if (!authorized.test(caller))
          throw new SecurityException("Original contact authority is unavailable");
        if (principal == null || !principal.startsWith("klab.user:"))
          throw new IllegalArgumentException("Expected an issuer-qualified principal ID");
        UUID.fromString(principal.substring("klab.user:".length()));
        var names = new TreeSet<String>();
        for (var entry : classes instanceof Collection<?> list ? list : List.of(classes))
          names.add(text(entry));
        if (caller.runtime == null || !caller.runtime.getHandledMessageClasses().containsAll(names))
          throw new IllegalArgumentException(
              "Grantable classes must be declared direct message handlers");
        synchronized (caller) {
          caller.contacts = journal.grant(caller.binding, principal, List.copyOf(names));
        }
      }

      public void monitor(Object target, Object type, Metadata options) {
        if (caller.binding.id() != 0
            || !authorized.test(caller)
            || !Objects.equals(
                caller.scope.getConfiguration().getOwner(), caller.scope.getUser().getUsername()))
          throw new SecurityException(
              "A monitoring assignment requires the twin owner's context behavior");
        long targetId;
        if (target instanceof Map<?, ?> ref) {
          if (!caller.scope.getId().equals(ref.get("contextId")))
            throw new IllegalArgumentException("Foreign monitoring reference");
          targetId = id(ref.get("observationId"));
        } else targetId = id(target);
        journal.monitor(
            caller.binding,
            targetId,
            selector(type, options),
            options == null || !Boolean.FALSE.equals(options.get("enabled")));
      }

      public void subscribe(Object handler, Metadata options, boolean enabled) {
        String key = selector(handler, options);
        if (!authorized.test(caller))
          throw new SecurityException("Original twin authority is unavailable");
        if (!caller.binding.handlers().contains(key))
          throw new IllegalArgumentException("Undeclared context handler " + key);
        journal.configure(caller.binding, key, filters(options), enabled);
      }
    };
  }

  private String issue(
      Live caller, Live target, ContextScope focus, RuntimeAgent.CustomMessage message) {
    String type = message.type().getValue();
    if (!contactable(caller, target, focus, type))
      throw new IllegalStateException("Peer is unavailable for " + type);
    String token = UUID.randomUUID().toString();
    long now = System.nanoTime();
    synchronized (permits) {
      var pending = permits.values().iterator();
      while (pending.hasNext() && pending.next().expires <= now) pending.remove();
      if (permits.size() >= 65536)
        throw new IllegalStateException("Too many outstanding peer messages");
      permits.put(
          token,
          new Permit(
              caller, target, focus, type, now + java.util.concurrent.TimeUnit.MINUTES.toNanos(2)));
    }
    message.setContactPermit(token);
    return target.handle.getUrn();
  }

  private void check(Live caller, ContextScope focus) {
    if (focus == null || !caller.scope.getId().equals(focus.getId()) || !authorized.test(caller))
      throw new SecurityException("Peer discovery requires the original binding's twin access");
  }

  private static boolean running(Live caller, Live target) {
    return target != null
        && !target.stopping
        && target.handle != null
        && target.runtime != null
        && target.handle.isAlive()
        && (caller.binding.authority().equals(target.binding.authority())
            || target.contacts.containsKey(caller.binding.authority()));
  }

  private Long focus(Live caller, ContextScope focus) {
    var observation = focus.getContextObservation();
    return observation == null || observation.getId() == caller.binding.id()
        ? null
        : observation.getId();
  }

  private boolean contactable(Live caller, Live target, ContextScope focus, String type) {
    check(caller, focus);
    if (!running(caller, target)
        || live.get(target.binding.id()) != target
        || type != null && !target.runtime.getHandledMessageClasses().contains(type)) return false;
    if (!caller.binding.authority().equals(target.binding.authority())
        && (!authorized.test(target)
            || type != null
                && !target
                    .contacts
                    .getOrDefault(caller.binding.authority(), List.of())
                    .contains(type))) return false;
    if (target.binding.id() == 0) return true;
    var within = focus(caller, focus);
    var visibleHosts =
        journal.hosts(List.of(target.binding.id()), within, caller.binding.id() != 0, false);
    return visible(caller, domain(caller), visibleHosts.get(target.binding.id()));
  }

  private static Shape shape(Scale scale) {
    return scale == null || scale.getSpace() == null ? null : scale.getSpace().getGeometricShape();
  }

  private static double distance(Shape anchor, Shape other) {
    var metric = ProjectionImpl.getUTM(anchor.getEnvelope());
    var a = ((ShapeImpl) anchor).transform(metric).getJTSGeometry();
    return a.distance(((ShapeImpl) other).transform(metric).getJTSGeometry());
  }

  private static double radius(Object value) {
    if (!(value instanceof Quantity q))
      throw new IllegalArgumentException("Radius requires a nonnegative length with units");
    var units = ServiceConfiguration.INSTANCE.getService(UnitService.class);
    var unit = units.getUnit(q.getUnit());
    if (unit == null || !units.isCompatible(unit, units.meters()))
      throw new IllegalArgumentException("Radius requires length units");
    double r = units.convert(q.getValue(), units.meters(), unit).doubleValue();
    if (!Double.isFinite(r) || r < 0) throw new IllegalArgumentException("Invalid radius");
    return r;
  }

  private static final Set<String> OPTIONS =
      Set.of(
          "kind",
          "semantics",
          "match",
          "behavior",
          "handles",
          "within",
          "relatedTo",
          "relationship",
          "direction",
          "intersects",
          "near",
          "radius",
          "at",
          "during",
          "cursor",
          "limit");

  private record Hit(long id, double distance, Map<String, Object> item) {}

  private Map<String, Object> search(Live caller, ContextScope focus, Metadata options) {
    check(caller, focus);
    Map<String, Object> opt = options == null ? Map.of() : options;
    for (var key : opt.keySet())
      if (!OPTIONS.contains(key))
        throw new IllegalArgumentException("Unknown peer criterion " + key);
    String kind = choice(opt.getOrDefault("kind", "AGENT"), "AGENT", "TASK");
    boolean subtypes =
        "SUBTYPES".equals(choice(opt.getOrDefault("match", "EXACT"), "EXACT", "SUBTYPES"));
    int limit = ((Number) opt.getOrDefault("limit", 32)).intValue();
    if (limit < 1 || limit > 128)
      throw new IllegalArgumentException("Page size must be between 1 and 128");
    var directory = new TreeMap<Long, Live>();
    var checkedAuthorities = new HashMap<String, Boolean>();
    live.forEach(
        (id, peer) -> {
          if (id != 0
              && id != caller.binding.id()
              && running(caller, peer)
              && kind.equals("TASK") == peer.binding.kind().equals("TASK")
              && (caller.binding.authority().equals(peer.binding.authority())
                  || checkedAuthorities.computeIfAbsent(
                          peer.binding.authority(), unused -> authorized.test(peer))
                      && (!opt.containsKey("handles")
                          || peer.contacts
                              .getOrDefault(caller.binding.authority(), List.of())
                              .contains(text(opt.get("handles")))))
              && (!opt.containsKey("behavior")
                  || peer.binding.urn().equals(text(opt.get("behavior"))))
              && (!opt.containsKey("handles")
                  || peer.runtime.getHandledMessageClasses().contains(text(opt.get("handles")))))
            directory.put(id, peer);
        });
    Long scopeFocus = focus(caller, focus);
    var ids = new TreeSet<>(directory.keySet());
    if (caller.binding.id() != 0) ids.add(caller.binding.id());
    for (var key : List.of("relatedTo", "within", "near")) {
      var value = opt.get(key);
      if (value instanceof Observation || value instanceof Number) ids.add(id(value));
    }
    boolean needsExtent =
        caller.binding.id() != 0
            || opt.containsKey("intersects")
            || opt.containsKey("near")
            || opt.containsKey("radius")
            || opt.containsKey("during")
            || opt.containsKey("at");
    var hosts =
        journal.hosts(ids, scopeFocus, needsExtent, caller.binding.id() != 0 && scopeFocus == null);
    var own = hosts.get(caller.binding.id());
    var perceived = scopeFocus == null ? domain(caller, own) : domain(caller);
    if (opt.containsKey("within")) {
      long within = id(opt.get("within"));
      if (!visible(caller, perceived, hosts.get(within)))
        throw new IllegalArgumentException("Containment anchor is unavailable");
      directory
          .keySet()
          .retainAll(journal.hosts(directory.keySet(), within, false, false).keySet());
    }
    Set<Long> related = new HashSet<>();
    if (opt.containsKey("relatedTo")) {
      long anchor = id(opt.get("relatedTo"));
      if (!visible(caller, perceived, hosts.get(anchor)))
        throw new IllegalArgumentException("Relationship anchor is unavailable");
      for (var link :
          journal.related(
              anchor,
              choice(
                  opt.getOrDefault("direction", "EITHER"),
                  "OUTGOING",
                  "INCOMING",
                  "BOND",
                  "EITHER"))) {
        if ((caller.binding.id() == 0
                || AgentPerception.sees(perceived, AgentPerception.scale(link.occupied())))
            && semantic(caller, link.observable(), text(opt.get("relationship")), false))
          related.add(link.peer());
      }
      directory.keySet().retainAll(related);
    } else if (opt.containsKey("relationship") || opt.containsKey("direction"))
      throw new IllegalArgumentException("A relationship criterion requires relatedTo");
    boolean near = opt.containsKey("near") || opt.containsKey("radius");
    Shape anchor = null;
    double radius =
        opt.containsKey("radius") ? radius(opt.get("radius")) : Double.POSITIVE_INFINITY;
    if (near) {
      Object origin = opt.get("near");
      if (origin instanceof Geometry g) anchor = shape(AgentPerception.scale(g));
      else {
        Host h = origin == null ? own : hosts.get(id(origin));
        if (visible(caller, perceived, h)) anchor = shape(AgentPerception.scale(h.occupied()));
      }
      if (anchor == null)
        throw new IllegalArgumentException("Distance requires an occupied anchor with space");
    }
    Shape area =
        opt.containsKey("intersects")
            ? shape(AgentPerception.scale(geometry(opt.get("intersects"))))
            : null;
    List<Long> bounds = opt.containsKey("during") ? interval(opt.get("during")) : null;
    Long at = null;
    if (opt.containsKey("at")) {
      if ("MODEL_NOW".equals(text(opt.get("at")))) {
        var clock = caller.scope.getDigitalTwin().getScheduler().currentModeledInstant();
        at = clock.isPresent() ? Long.valueOf(clock.getAsLong()) : journal.frontier();
        if (at == null) throw new IllegalStateException("No committed modeled frontier");
      } else at = instant(opt.get("at"));
    }
    String semantics = text(opt.get("semantics"));
    var hits = new ArrayList<Hit>();
    var proof =
        new StringBuilder(caller.handle.getUrn())
            .append('|')
            .append(scopeFocus)
            .append('|')
            .append(own);
    var normalized = new TreeMap<>(opt);
    normalized.remove("cursor");
    normalized.forEach(
        (k, v) ->
            proof
                .append('|')
                .append(k)
                .append('=')
                .append(v instanceof Observation o ? o.getId() : text(v)));
    for (var entry : directory.entrySet()) {
      long id = entry.getKey();
      var host = hosts.get(id);
      if (!visible(caller, perceived, host)) continue;
      if (semantics != null && !subtypes && !semantics.equals(host.observable())) continue;
      var scale = needsExtent ? AgentPerception.scale(host.occupied()) : null;
      if (at != null
          && (scale == null
              || !AgentPerception.overlaps(scale.getTime(), at, at)
              || perceived != null
                  && perceived.getTime() != null
                  && !AgentPerception.overlaps(perceived.getTime(), at, at))) continue;
      if (bounds != null) {
        long start = bounds.getFirst(), end = bounds.getLast();
        if (perceived != null && perceived.getTime() != null) {
          start = Math.max(start, perceived.getTime().getStart().getMilliseconds());
          end = Math.min(end, perceived.getTime().getEnd().getMilliseconds());
        }
        if (end <= start || scale == null || !AgentPerception.overlaps(scale.getTime(), start, end))
          continue;
      }
      double metres = 0;
      if (near || area != null) {
        Shape part = shape(scale);
        if (part == null) continue;
        if (shape(perceived) != null) part = part.intersection(shape(perceived));
        if (part == null || part.isEmpty() || area != null && !part.intersects(area)) continue;
        if (near && (metres = distance(anchor, part)) > radius) continue;
      }
      var item = new LinkedHashMap<String, Object>();
      item.put("ref", Map.of("contextId", focus.getId(), "observationId", id));
      item.put("observationId", id);
      item.put("observableUrn", host.observable());
      item.put("kind", kind);
      if (near) item.put("distance", metres);
      hits.add(new Hit(id, metres, item));
      proof
          .append('|')
          .append(host)
          .append('|')
          .append(entry.getValue().binding.generation())
          .append('|')
          .append(entry.getValue().contacts.get(caller.binding.authority()));
    }
    if (semantics != null && subtypes) {
      var unmatched = new TreeSet<String>();
      for (var hit : hits) {
        String urn = hosts.get(hit.id()).observable();
        if (!semantics.equals(urn)) unmatched.add(urn);
      }
      if (!unmatched.isEmpty()) {
        // Pin one worldview across this search. Only distinct surviving URNs cross the service
        // boundary.
        var twin = (DigitalTwinImpl) caller.scope.getDigitalTwin();
        try (var admission = twin.getResolutionCycles().admit(caller.scope, true).join()) {
          var reasoner = admission.scope().getService(Reasoner.class);
          var matched = reasoner.matchingObservationSubtypes(semantics, unmatched);
          hits.removeIf(
              hit -> {
                String urn = hosts.get(hit.id()).observable();
                return !semantics.equals(urn) && !matched.contains(urn);
              });
          proof.append('|').append(matched.stream().sorted().toList());
        }
      }
    }
    hits.sort(Comparator.comparingDouble(Hit::distance).thenComparingLong(Hit::id));
    String version = digest(proof.toString());
    int offset = 0;
    if (opt.containsKey("cursor")) {
      String[] cursor = text(opt.get("cursor")).split("\\.");
      if (cursor.length != 2 || !version.equals(cursor[0]))
        throw new IllegalArgumentException("Peer search cursor expired");
      offset = Integer.parseInt(cursor[1]);
      if (offset < 0 || offset >= hits.size())
        throw new IllegalArgumentException("Invalid peer search cursor");
    }
    int end = Math.min(offset + limit, hits.size());
    var result = new LinkedHashMap<String, Object>();
    result.put("items", hits.subList(offset, end).stream().map(Hit::item).toList());
    result.put("nextCursor", end < hits.size() ? version + "." + end : null);
    return result;
  }

  private static String digest(String value) {
    try {
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
