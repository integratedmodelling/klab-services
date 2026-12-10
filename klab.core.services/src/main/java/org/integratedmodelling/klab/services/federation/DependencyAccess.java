package org.integratedmodelling.klab.services.federation;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.integratedmodelling.common.authentication.UserIdentityImpl;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.identities.Group;
import org.integratedmodelling.klab.api.identities.Identity;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.*;
import org.integratedmodelling.klab.rest.GroupImpl;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;

/** Provider-owned consent for a specific grant and revision. Read on use so an atomic file replacement revokes access. */
public final class DependencyAccess {
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
  public record Policy(UUID grant,String issuer,String subject,String host,String context,Dependency dependency,long expires,
                       SemanticRecipient semanticRecipient) {
    public Policy(UUID grant,String issuer,String subject,String host,String context,Dependency dependency,long expires) {
      this(grant,issuer,subject,host,context,dependency,expires,null);
    }
  }
  private final Path policy;
  private final Function<DependencyCheck,DependencyDecision> hub;

  public DependencyAccess(Path policy,Function<DependencyCheck,DependencyDecision> hub) {
    this.policy = policy;
    this.hub = hub;
  }

  public DependencyReply read(KlabService service,DependencyProvider provider,DependencyRead request,String certificate) {
    if (certificate==null || !certificate.matches("[a-f0-9]{64}") || !service.serviceId().equals(request.dependency().provider())
        || provider.dependencyKind()!=request.dependency().kind()) throw denied();
    var check = new DependencyCheck(request.grant(),certificate,request.context(),request.dependency());
    var before = authorize(check,request.semanticRecipient());
    var result = provider.readDependency(request,subject(service,before));
    var after = authorize(check,request.semanticRecipient());
    if (!before.issuer().equals(after.issuer()) || !before.subject().equals(after.subject()) || !before.host().equals(after.host()))
      throw denied();
    result.confirm().accept(subject(service,after));
    return result.publication().verify(request);
  }

  private DependencyDecision authorize(DependencyCheck check,SemanticRecipient recipient) {
    var decision = hub.apply(check);
    long now = System.currentTimeMillis();
    if (decision==null || !check.grant().equals(decision.grant()) || !check.context().equals(decision.context())
        || !check.dependency().equals(decision.dependency()) || decision.expires()<=now) throw denied();
    try (var stream = Files.newInputStream(policy)) {
      var bytes = stream.readNBytes(262145);
      if (bytes.length>262144) throw new SourceExport.Failure(SourceExport.Reason.TOO_LARGE);
      var entries = JSON.readValue(bytes,Policy[].class);
      if (entries==null || Arrays.stream(entries).noneMatch(p -> p!=null && p.expires()>now
          && decision.grant().equals(p.grant()) && decision.issuer().equals(p.issuer())
          && decision.subject().equals(p.subject()) && decision.host().equals(p.host())
          && decision.context().equals(p.context()) && decision.dependency().equals(p.dependency())
          && (recipient==null || recipient.equals(p.semanticRecipient())))) throw denied();
    } catch (IOException unavailable) { throw new SourceExport.Failure(SourceExport.Reason.UNAVAILABLE); }
    return decision;
  }

  /** This local policy-evaluation scope is never registered or forwarded to another service. */
  private static ServiceUserScope subject(KlabService service,DependencyDecision decision) {
    return localReader(service,decision.issuer(),decision.subject(),decision.groups());
  }

  /** Construct a read-only in-process actor after the provider or coordinator has verified current grants. */
  public static ServiceUserScope localReader(KlabService service,String issuer,String subject,java.util.List<String> groups) {
    var identity = new UserIdentityImpl();
    identity.setId(subject);
    identity.setIdentityType(Identity.Type.IM_USER);
    identity.setUsername(subject);
    identity.setAuthenticated(true);
    identity.setGroups(groups.stream().map(name -> {
      var group = new GroupImpl(); group.setName(name); return (Group) group;
    }).collect(java.util.stream.Collectors.toUnmodifiableSet()));
    var scope = new ServiceUserScope(identity,service,issuer);
    scope.setLocal(false);
    scope.setPermissions(Set.of(CRUDOperation.READ));
    return scope;
  }
  public static SourceExport.Failure denied() { return new SourceExport.Failure(SourceExport.Reason.FORBIDDEN); }
}
