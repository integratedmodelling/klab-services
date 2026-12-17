package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.integratedmodelling.klab.services.statistics.CreditPolicy.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;

/** Pure shadow-credit calculation. All divisions until the single receipt rounding are rational. */
final class CreditCalculator {
  private CreditCalculator() {}

  record Assessment(String version,String credits,List<String> pending,List<Line> lines) {
    boolean complete() { return credits != null; }
  }

  record Line(int ordinal, Meter meter, String quantity, List<Asset> assets, Rate rate,
              List<Selection> factors, String exactMicros, boolean residual, String credits) {}

  private record Fraction(BigInteger numerator,BigInteger denominator) {
    Fraction add(Fraction other) {
      var common = denominator.gcd(other.denominator);
      var scale = other.denominator.divide(common);
      return new Fraction(numerator.multiply(scale).add(other.numerator.multiply(denominator.divide(common))),
          denominator.multiply(scale));
    }

    BigInteger floor() { return numerator.divide(denominator); }
    BigInteger remainder() { return numerator.remainder(denominator); }

    BigInteger rounded() {
      var floor = floor();
      int half = remainder().shiftLeft(1).compareTo(denominator);
      return half > 0 || (half == 0 && floor.testBit(0)) ? floor.add(BigInteger.ONE) : floor;
    }

    int compareRemainder(Fraction other) {
      return remainder().multiply(other.denominator).compareTo(other.remainder().multiply(denominator));
    }
  }

  private static String credits(BigInteger micros) { return new BigDecimal(micros,6).toPlainString(); }

  static Assessment assess(Event event,CreditPolicy policy) {
    check(event.kind()==Kind.COMMIT,"Only successful roots accrue credits");
    var gaps = new LinkedHashSet<String>();
    if (policy == null) gaps.add("policy");
    var m = event.measurement();
    if (m == null) gaps.add("headerOnly");
    else {
      gaps.addAll(m.gaps());
      if (m.authority().account() == null) gaps.add("identity");
      if (m.authority().groups() == null) gaps.add("groups");
      if (m.work().isEmpty() && !Set.of("bookkeeping","reuse","noModel").contains(m.emptyReason()))
        gaps.add("unmeasured");
    }
    String version = policy == null ? null : policy.version();
    if (m == null || policy == null || m.authority().account() == null || m.authority().groups() == null)
      return new Assessment(version,null,List.copyOf(gaps),List.of());

    var choices = policy.new Choices(m.authority());
    var subject = choices.subject();
    var deployment = choices.deployment(event.twin());
    var candidates = new ArrayList<List<Selection>>();
    for (var line : m.work()) {
      if (line.quantity()==null) gaps.add("quantity");
      if (!policy.rates().containsKey(line.meter())) gaps.add("rate:"+line.meter());
      var roles = new EnumMap<Role,Asset>(Role.class);
      for (var asset : line.assets()) {
        var previous = roles.put(asset.role(),asset);
        if (previous != null && !previous.equals(asset)) gaps.add("allocation");
        if (asset.revision()==null) gaps.add("revision");
      }
      Role direct = switch (line.meter()) {
        case deliveredByte,resourceUse -> Role.RESOURCE;
        case render,page -> Role.REPORT;
        default -> roles.containsKey(Role.MODEL) ? Role.MODEL : Role.FUNCTION;
      };
      if (!roles.containsKey(direct)) gaps.add("asset:"+direct);
      if (direct != Role.REPORT && roles.containsKey(Role.TEMPLATE)) gaps.add("templateWithoutReport");
      var factors = new ArrayList<>(List.of(subject,deployment));
      for (var role : List.of(direct,Role.APPLICATION,Role.TEMPLATE))
        if (roles.containsKey(role) && roles.get(role).revision()!=null)
          factors.add(choices.asset(roles.get(role)));
      candidates.add(List.copyOf(factors));
    }
    // Never present a partially priced receipt as final, even when a multiplier would waive it.
    if (!gaps.isEmpty()) return new Assessment(version,null,List.copyOf(gaps),List.of());

    var exact = new ArrayList<Fraction>();
    var order = new ArrayList<Integer>();
    var sum = new Fraction(BigInteger.ZERO,BigInteger.ONE);
    var floors = BigInteger.ZERO;
    for (int i=0;i<m.work().size();i++) {
      var line = m.work().get(i);
      var rate = policy.rates().get(line.meter());
      var product = new BigDecimal(line.quantity()).multiply(new BigDecimal(rate.credits()));
      for (var factor : candidates.get(i)) product = product.multiply(factor.multiplier());
      var amount = new Fraction(product.unscaledValue().multiply(BigInteger.valueOf(1_000_000)),
          BigInteger.TEN.pow(product.scale()).multiply(BigInteger.valueOf(rate.per())));
      exact.add(amount);
      sum = sum.add(amount);
      floors = floors.add(amount.floor());
      order.add(i);
    }
    var rounded = sum.rounded();
    int residual = rounded.subtract(floors).intValueExact();
    order.sort((i,j) -> {
      int compare = exact.get(j).compareRemainder(exact.get(i));
      return compare != 0 ? compare : Integer.compare(i,j);
    });
    var extra = new HashSet<>(order.subList(0,residual));
    var lines = new ArrayList<Line>();
    for (int i=0;i<exact.size();i++) {
      var amount = exact.get(i);
      var line = m.work().get(i);
      var allocation = extra.contains(i) ? amount.floor().add(BigInteger.ONE) : amount.floor();
      lines.add(new Line(i,line.meter(),line.quantity(),line.assets(),policy.rates().get(line.meter()),
          candidates.get(i),amount.numerator+"/"+amount.denominator,extra.contains(i),credits(allocation)));
    }
    return new Assessment(version,credits(rounded),List.of(),List.copyOf(lines));
  }
}
