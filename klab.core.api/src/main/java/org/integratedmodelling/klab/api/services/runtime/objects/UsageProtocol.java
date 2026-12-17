package org.integratedmodelling.klab.api.services.runtime.objects;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Stage 1 headers remain replayable. Stage 2 attaches measured evidence only to successful roots. */
public final class UsageProtocol {
  private UsageProtocol() {}

  public static final int VERSION = 1;
  public static final int MAX_EVENTS = 64;
  public static final int MAX_BYTES = 1024 * 1024;
  public static final String BATCHES = "/v1/usage/batches";
  public static final String RECONCILE = "/v1/usage/reconcile";
  public enum Kind { COMMIT, INCIDENT, ATTEMPT, DOWNLOAD }
  public enum Outcome { SUCCESS, EMPTY, FAILED, REJECTED, CANCELLED, UNKNOWN }
  public record Sample(Outcome outcome,long elapsedMs,Long bytes) {}
  public enum Status { ACCEPTED, DUPLICATE, MISSING, CONFLICT, INVALID, RETRY }

  public record Producer(String issuer, String runtime, String epoch) {}
  public record Twin(String url, String project, String revision, String template, String parentUrl) {}
  public record Fault(String build, String phase, String code, String type, List<String> frames,
                      String fingerprint, String commit) {
    public Fault {
      frames = List.copyOf(frames);
    }

    public static String signature(String phase, String code, String type, List<String> frames) {
      return digest(phase, code, type, String.join("\n", frames));
    }
  }

  public enum Meter { cellStep, memberStep, relationshipStep, scalarCall, deliveredByte, resourceUse, page, render }
  public enum Role { MODEL, RESOURCE, FUNCTION, APPLICATION, REPORT, TEMPLATE }
  public enum Principal { USER, GUEST, ANONYMOUS, UNKNOWN }
  public record Authority(Principal principal, String account, List<String> groups, String actor,
                          boolean automatic) {
    public Authority { if (groups != null) groups = List.copyOf(groups); }
  }
  public record Asset(Role role, String urn, String revision, String provider) {}
  public record Observed(String id, String observable, int support) {}
  /** Quantity is exact decimal text. Null means missing evidence. Equal endpoints denote an instant. */
  public record Work(String operation, Meter meter, String quantity, List<Asset> assets,
                     List<String> outputs, int support, Long start, Long end, long elapsedMs) {
    public Work { assets = List.copyOf(assets); outputs = List.copyOf(outputs); }
  }

  public record Measurement(int version, Authority authority, List<String> geometries,
                            List<Observed> observations, List<Work> work, List<String> gaps,
                            String emptyReason) {
    public Measurement {
      geometries = List.copyOf(geometries);
      observations = List.copyOf(observations);
      work = List.copyOf(work);
      gaps = List.copyOf(gaps);
    }

    private boolean valid(String subject) {
      if (version != 1 || authority == null || authority.principal == null
          || !java.util.Objects.equals(subject, authority.account)
          || (subject == null) != (authority.principal == Principal.UNKNOWN)
          || (subject != null && !subject.matches("(user|anonymous|guest):[0-9a-f]{64}"))
          || !optional(authority.actor,256) || (subject == null && !gaps.contains("identity"))
          || (authority.groups == null ? !gaps.contains("groups") :
              !authority.groups.equals(authority.groups.stream().sorted().distinct().toList())
              || authority.groups.stream().anyMatch(g -> !optional(g,256)))
          || work.isEmpty() != (emptyReason != null)
          || (emptyReason != null && !symbol(emptyReason))
          || gaps.stream().anyMatch(g -> !symbol(g))
          || geometries.stream().anyMatch(g -> !optional(g,MAX_BYTES))
          || geometries.stream().distinct().count() != geometries.size()) return false;
      var ids = new java.util.HashSet<String>();
      for (var o : observations)
        if (!key(o.id) || !ids.add(o.id) || !optional(o.observable,4096) || !support(o.support)) return false;
      for (var line : work) {
        if (!symbol(line.operation) || line.meter == null || line.elapsedMs < 0 || !support(line.support)
            || (line.start == null) != (line.end == null) || (line.start != null && line.end < line.start)
            || !ids.containsAll(line.outputs) || line.outputs.stream().distinct().count() != line.outputs.size()
            || (line.quantity == null ? !gaps.contains("quantity") :
                !line.quantity.matches("0|[1-9][0-9]{0,18}") ||
                (line.quantity.length() == 19 && line.quantity.compareTo("9223372036854775807") > 0)))
          return false;
        for (var a : line.assets)
          if (a.role == null || a.urn == null || !optional(a.urn,2048)
              || !optional(a.revision,512) || !optional(a.provider,256)) return false;
      }
      return true;
    }

    private boolean support(int index) {
      return index == -1 ? gaps.contains("geometry") : index >= 0 && index < geometries.size();
    }

    /** Frame list lengths too, so no change of boundaries can reuse a digest. */
    private String fingerprint() {
      var fields = new java.util.ArrayList<String>();
      java.util.Collections.addAll(fields, Integer.toString(version), authority.principal.name(),
          authority.account, authority.actor, Boolean.toString(authority.automatic), emptyReason);
      for (var list : java.util.Arrays.asList(authority.groups, geometries, gaps)) {
        fields.add(list == null ? null : Integer.toString(list.size()));
        if (list != null) fields.addAll(list);
      }
      fields.add(Integer.toString(observations.size()));
      for (var o : observations)
        java.util.Collections.addAll(fields, o.id, o.observable, Integer.toString(o.support));
      for (var w : work) {
        java.util.Collections.addAll(fields, w.operation, w.meter.name(), w.quantity,
            Integer.toString(w.support), String.valueOf(w.start), String.valueOf(w.end),
            Long.toString(w.elapsedMs), Integer.toString(w.assets.size()));
        for (var a : w.assets) java.util.Collections.addAll(fields, a.role.name(), a.urn, a.revision, a.provider);
        fields.add(Integer.toString(w.outputs.size()));
        fields.addAll(w.outputs);
      }
      return digest(fields.toArray(String[]::new));
    }
  }

  public record Event(Kind kind, String id, long at, Twin twin, String subject, String operation,
                      Fault fault, Measurement measurement, Sample sample) {
    public Event(Kind kind, String id, long at, Twin twin, String subject, String operation, Fault fault,
                 Measurement measurement) {
      this(kind,id,at,twin,subject,operation,fault,measurement,null);
    }
    public Event(Kind kind, String id, long at, Twin twin, String subject, String operation, Fault fault) {
      this(kind,id,at,twin,subject,operation,fault,null);
    }
    /** Idempotency uses the producer and event key. The digest detects a conflicting replay. */
    public Item item(Producer source) {
      String header = digest(source.issuer, source.runtime, source.epoch, kind.name(), id,
          Long.toString(at), twin.url, twin.project, twin.revision, twin.template, twin.parentUrl,
          subject, operation, fault == null ? null : fault.build,
          fault == null ? null : fault.fingerprint, fault == null ? null : fault.commit);
      if (sample != null) header = digest(header,sample.outcome.name(),Long.toString(sample.elapsedMs),
          String.valueOf(sample.bytes));
      return new Item(kind,id,measurement == null ? header : digest(header,measurement.fingerprint()));
    }

    public boolean valid() {
      if (kind == null || !key(id) || at <= 0 || twin == null || !url(twin.url)
          || !optional(twin.project, 512) || !optional(twin.revision, 256)
          || !optional(twin.template, 256) || !optional(subject, 256)
          || !symbol(operation) || (twin.project == null) != (twin.revision == null)
          || (twin.parentUrl != null && (!url(twin.parentUrl) || twin.parentUrl.equals(twin.url)
              || twin.project == null || !base(twin.parentUrl).equals(base(twin.url))))) return false;
      if (kind == Kind.ATTEMPT || kind == Kind.DOWNLOAD)
        return fault == null && measurement != null && measurement.valid(subject) && measurement.work.isEmpty()
            && sample != null && sample.outcome != null && sample.elapsedMs >= 0
            && (kind == Kind.ATTEMPT ? sample.bytes == null :
                sample.outcome == Outcome.SUCCESS ? sample.bytes != null && sample.bytes >= 0 : sample.bytes == null);
      if (sample != null) return false;
      if (kind == Kind.COMMIT) return fault == null && (measurement == null || measurement.valid(subject));
      return measurement == null && fault != null && subject == null && symbol(fault.build) && symbol(fault.phase)
          && symbol(fault.code) && symbol(fault.type) && fault.frames.size() <= 8
          && fault.frames.stream().allMatch(UsageProtocol::symbol)
          && (fault.commit == null || key(fault.commit))
          && Fault.signature(fault.phase, fault.code, fault.type, fault.frames).equals(fault.fingerprint);
    }
  }

  public record Batch(int version, Producer source, List<Event> events) {}
  public record Item(Kind kind, String id, String digest) {}
  public record Manifest(int version, Producer source, List<Item> items) {}
  public record Ack(Item item, Status status) {}
  public record Reply(int version, Producer source, List<Ack> results) {}

  public static boolean key(String value) {
    return value != null && value.matches("[a-zA-Z0-9._:-]{1,128}");
  }

  public static boolean symbol(String value) {
    return value != null && value.matches("[a-zA-Z0-9_.$<>:-]{1,256}");
  }

  private static boolean optional(String value, int limit) {
    return value == null || (!value.isBlank() && value.length() <= limit
        && value.chars().noneMatch(Character::isISOControl));
  }

  private static String base(String url) {
    return url.substring(0, url.lastIndexOf("/dt/"));
  }

  public static boolean url(String value) {
    if (value == null || value.length() > 1024) return false;
    try {
      URI uri = URI.create(value);
      return uri.getHost() != null && ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
          && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
          && uri.normalize().equals(uri) && uri.getRawPath().matches(".*/dt/[a-zA-Z0-9._:~-]+");
    } catch (IllegalArgumentException ex) {
      return false;
    }
  }

  /** SHA-256 over length-prefixed UTF-8 fields, independent of JSON order and batch boundaries. */
  public static String digest(String... fields) {
    try {
      var md = MessageDigest.getInstance("SHA-256");
      for (String field : fields) {
        byte[] bytes = field == null ? null : field.getBytes(StandardCharsets.UTF_8);
        int n = bytes == null ? -1 : bytes.length;
        for (int shift = 24; shift >= 0; shift -= 8) md.update((byte) (n >>> shift));
        if (bytes != null) md.update(bytes);
      }
      return HexFormat.of().formatHex(md.digest());
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }
}
