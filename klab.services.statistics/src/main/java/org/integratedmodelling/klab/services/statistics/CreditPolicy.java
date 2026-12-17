package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;

/** A published version has no mutable selectors. The rule order supplies stable IDs for legacy drafts. */
record CreditPolicy(String version, String validFrom, String validUntil, Map<Meter,Rate> rates,
                    List<Rule> factors) {
  record Rate(long per, String credits) {}
  record Rule(String id, String user, String group, Integer priority, String factor, List<String> asset,
              String twin, boolean inherit, String project) {
    Rule {
      if (asset != null) asset = List.copyOf(asset);
    }

    private Scope scope() {
      check((asset == null ? 0 : 1) + (twin == null ? 0 : 1) + (project == null ? 0 : 1) <= 1,
          "Select only one target per rule");
      check(!inherit || twin != null, "Only twin rules can be inherited");
      if (twin != null) {
        check(url(twin),"Invalid twin URL");
        return new Scope("twin",twin,null);
      }
      if (project != null) {
        check(label(project,512),"Invalid project URN");
        return new Scope("project",project,null);
      }
      if (asset == null) return GENERAL;
      check((asset.size()==2 || asset.size()==3) && label(asset.get(1),2048)
          && (asset.size()==2 || label(asset.get(2),512)), "Use asset kind, URN and optional revision");
      String kind = asset.getFirst();
      Role role;
      try {
        role = kind.equals("reportTemplate") ? Role.TEMPLATE : Role.valueOf(kind.toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException unknown) { throw new IllegalArgumentException("Invalid asset kind"); }
      return new Scope(role.name(),asset.get(1),asset.size()==3 ? asset.get(2) : null);
    }
  }

  private record Scope(String kind,String key,String revision) {}
  private static final Scope GENERAL = new Scope("subject",null,null);

  CreditPolicy {
    check(key(version) && version.matches("[A-Za-z0-9][A-Za-z0-9._-]*"),"Invalid version identifier");
    check(millis(validFrom) < (validUntil == null ? Long.MAX_VALUE : millis(validUntil)),
        "Validity must have positive duration");
    check(rates != null && !rates.isEmpty(),"Specify at least one base rate");
    rates = Map.copyOf(rates);
    for (var rate : rates.values())
      check(rate.per > 0 && rate.per <= 9007199254740991L && decimal(rate.credits),
          "Rates require a positive unit size and nonnegative decimal credits");
    check(factors != null && factors.size() <= 2048,"Supply an array of up to 2048 rules");
    var ids = new HashSet<String>();
    var normalized = new ArrayList<Rule>();
    var seen = new HashMap<Scope,Set<String>>();
    for (var rule : factors) {
      check(rule != null && decimal(rule.factor),"Use a nonnegative decimal multiplier");
      String id = rule.id == null ? "r"+(normalized.size()+1) : rule.id;
      check(key(id) && ids.add(id),"Duplicate or invalid rule ID");
      var scope = rule.scope();
      var selectors = seen.computeIfAbsent(scope,k -> new HashSet<>());
      check(rule.user == null || (label(rule.user,256) && rule.group == null),"Invalid user selector");
      check((rule.group == null) == (rule.priority == null),"Only group rules require priority");
      if (rule.group != null) {
        check(label(rule.group,256) && selectors.add("priority:"+rule.priority),
            "Each group priority must be unique within its target");
      }
      String selector = rule.user != null ? "user:"+rule.user
          : rule.group != null ? "group:"+rule.group : "default";
      check(selectors.add(selector),"Duplicate selector within a target");
      normalized.add(new Rule(id,rule.user,rule.group,rule.priority,rule.factor,rule.asset,rule.twin,
          rule.inherit,rule.project));
    }
    factors = List.copyOf(normalized);
  }

  static void check(boolean condition,String message) {
    if (!condition) throw new IllegalArgumentException(message);
  }

  static boolean label(String value,int length) {
    return value != null && !value.isBlank() && value.equals(value.strip()) && value.length()<=length
        && value.chars().noneMatch(Character::isISOControl);
  }

  private static boolean decimal(String value) {
    return value != null && value.matches("(0|[1-9][0-9]{0,11})(\\.[0-9]{1,12})?");
  }

  static long millis(String timestamp) {
    try {
      if (timestamp != null) {
        var instant = Instant.parse(timestamp);
        if (instant.getNano()%1_000_000 == 0) return instant.toEpochMilli();
      }
    } catch (DateTimeParseException | ArithmeticException ignored) {}
    throw new IllegalArgumentException("Use an ISO instant with millisecond precision");
  }

  record Selection(String role, String matchedTarget, String winner, String factor, List<String> matches) {
    BigDecimal multiplier() { return new BigDecimal(factor); }
  }

  /** Filter once per receipt. Every eligible tier is retained for explanations. */
  final class Choices {
    private final Map<Scope,List<Rule>> index = new HashMap<>();

    Choices(Authority authority) {
      var groups = new HashSet<>(authority.groups());
      for (var rule : factors)
        if ((rule.user == null || rule.user.equals(authority.account()))
            && (rule.group == null || groups.contains(rule.group)))
          index.computeIfAbsent(rule.scope(),s -> new ArrayList<>()).add(rule);
    }

    Selection subject() { return pick("subject",GENERAL); }

    Selection deployment(Twin twin) {
      return pick("deployment",new Scope("twin",twin.url(),null),
          new Scope("parent",twin.parentUrl(),null),new Scope("project",twin.project(),null));
    }

    Selection asset(Asset asset) {
      return pick(asset.role().name(),new Scope(asset.role().name(),asset.urn(),asset.revision()),
          new Scope(asset.role().name(),asset.urn(),null));
    }

    private Selection pick(String role, Scope... tiers) {
      String target = null;
      Rule winner = null;
      var matches = new ArrayList<String>();
      for (var tier : tiers) {
        boolean parent = "parent".equals(tier.kind);
        var scope = parent ? new Scope("twin",tier.key,null) : tier;
        Rule best = null;
        for (var candidate : index.getOrDefault(scope,List.of())) {
          if (parent && !candidate.inherit) continue;
          matches.add(candidate.id);
          if (best == null || candidate.user != null || (candidate.group != null && best.user == null
              && (best.group == null || candidate.priority > best.priority))) best = candidate;
        }
        if (winner == null && best != null) {
          winner = best;
          target = tier.revision == null ? tier.kind : tier.kind+"@revision";
        }
      }
      return new Selection(role,target,winner == null ? null : winner.id,
          winner == null ? "1" : winner.factor,List.copyOf(matches));
    }
  }
}
