package org.integratedmodelling.klab.api.services.runtime.objects;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.integratedmodelling.klab.api.knowledge.DefaultObserver;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Permission;

/**
 * An owner's ceiling on exports to other accounts. Revision zero means no policy has
 * been installed. The first write opts into an explicit allowlist, including when empty.
 * A write supplies the last revision read. A changed rule invalidates that reader's leases.
 */
public record TwinLinkPolicy(long revision, List<Rule> rules) {

  /** A rule or an onward approval names exactly one Hub subject or group. */
  public record Account(String issuer, String subject, String group) {
    public Account(String issuer,String subject) { this(issuer,subject,null); }
    public static Account group(String issuer,String name) { return new Account(issuer,null,name); }

    public Account {
      if ((subject==null)==(group==null)) throw new IllegalArgumentException("Expected one subject or group");
      for (String part : new String[]{issuer,subject==null ? group : subject}) {
        if (part==null || part.isBlank() || part.length()>256 || !part.equals(part.strip())
            || part.contains("*") || part.chars().anyMatch(Character::isISOControl))
          throw new IllegalArgumentException("Expected an exact issuer and subject or group name");
      }
    }

    public String principal() {
      return group==null ? DefaultObserver.accountIdentity(subject,issuer) : groupKey(issuer,group);
    }
  }

  private static String groupKey(String issuer,String name) {
    String key=issuer.length()+":"+issuer+name;
    return "klab.group:"+java.util.UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  /**
   * Account and issuer-qualified group keys for one authorization decision. Only derive these
   * from a verified request or Hub inspection. They are never accepted in a user link request.
   */
  public record Identity(String principal,List<String> groups) {
    public Identity {
      if (principal==null || groups==null) throw new IllegalArgumentException("Missing reader identity");
      groups=List.copyOf(groups);
    }

    public static Identity verified(String principal,String issuer,java.util.Collection<String> names) {
      if (issuer==null || issuer.isBlank() || names.isEmpty()) return new Identity(principal,List.of());
      return new Identity(principal,names.stream().filter(name -> name!=null && !name.isBlank())
          .map(name -> groupKey(issuer,name)).distinct().sorted().toList());
    }

    public boolean matches(Account reader) {
      return reader.group()==null ? principal.equals(reader.principal()) : groups.contains(reader.principal());
    }
  }

  /** WITH_INPUTS also reveals the composed root's routes. Each input must independently consent. */
  public enum Exposure { PUBLISHED, WITH_INPUTS }

  /** Empty observations explicitly selects all current and future owned observations. */
  public record Rule(Account reader, long expires, Exposure exposure, Set<Permission> permissions,
                     List<Long> observations) {
    public Rule {
      if (reader==null || expires<=0 || exposure==null || permissions==null
          || !permissions.contains(Permission.HEADERS) || observations==null || observations.size()>256
          || observations.stream().anyMatch(id -> id==null || id<=0))
        throw new IllegalArgumentException("Invalid twin export rule");
      permissions=java.util.Collections.unmodifiableSet(java.util.EnumSet.copyOf(permissions));
      observations=observations.stream().distinct().sorted().toList();
    }
  }

  public TwinLinkPolicy {
    if (revision<0 || rules==null || rules.size()>128 || rules.stream().anyMatch(java.util.Objects::isNull)
        || rules.stream().map(rule -> rule.reader().principal()).distinct().count()!=rules.size())
      throw new IllegalArgumentException("Expected one rule per account or group and a valid policy revision");
    rules=rules.stream().sorted(Comparator.comparing((Rule rule) -> rule.reader().issuer())
        .thenComparing(rule -> rule.reader().group()!=null)
        .thenComparing(rule -> rule.reader().group()==null ? rule.reader().subject() : rule.reader().group())).toList();
  }
}
