package org.integratedmodelling.klab.api.services.runtime.objects;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Hub grant reference and independent, source-owned export consent for one composed twin. */
public interface TwinDelegation {
  String HUB_PATH = "/api/v2/twin-delegations";
  enum Permission { HEADERS, VALUES, PROVENANCE, DERIVE, RETAIN, HISTORY, EVENTS }
  enum Kind { MODEL, AUTHORITY }
  enum Use { CHECK, READ, PREPARE }
  /** Exactly one asset at its provider's content revision. No wildcard or "latest" selectors. */
  record Dependency(Kind kind,String provider,String name,String revision) {
    public Dependency {
      if (kind == null || provider == null || !provider.matches("[A-Za-z0-9._-]{1,128}")
          || name == null || name.isBlank() || name.length()>512 || !name.equals(name.trim())
          || name.chars().anyMatch(Character::isISOControl) || name.contains("*")
          || revision == null || !revision.matches("[0-9a-f]{64}"))
        throw new IllegalArgumentException("Invalid named dependency revision");
      if (kind == Kind.AUTHORITY)
        org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityIdentitySyntax.validateAuthority(name);
    }
  }
  record Selection(TwinComposition.Source source,UUID twin,UUID generation,Set<Permission> permissions) {
    public Selection {
      if (source == null || twin == null || generation == null || permissions == null || permissions.isEmpty()
          || source.focusPath().size() > 64) throw new IllegalArgumentException("Invalid delegation selection");
      permissions = Set.copyOf(permissions);
    }
  }
  record Issue(int version,UUID requestId,String host,String context,long expires,List<Selection> sources,
               List<Dependency> dependencies) {
    public Issue(int version,UUID requestId,String host,String context,long expires,List<Selection> sources) {
      this(version,requestId,host,context,expires,sources,List.of());
    }
    public Issue {
      dependencies = dependencies==null ? List.of() : List.copyOf(dependencies);
      if (version != (dependencies.isEmpty()?1:2) || dependencies.size()>32
          || requestId == null || host == null || host.isBlank() || context == null || context.isBlank()
          || expires <= 0 || sources == null || sources.isEmpty() || sources.size()>TwinComposition.MAX_SOURCES)
        throw new IllegalArgumentException("Invalid composition delegation");
      if (dependencies.stream().map(d -> List.of(d.kind().name(),d.provider(),d.name())).distinct().count()!=dependencies.size())
        throw new IllegalArgumentException("A dependency may name only one revision per grant");
      sources = List.copyOf(sources);
    }
  }
  record Issued(UUID grant,long expires) {}
  record Check(UUID grant,String coordinatorCertificate,String context,String sourceContext,Permission permission) {}
  record DependencyCheck(UUID grant,String coordinatorCertificate,String context,Dependency dependency) {}
  record DependencyDecision(UUID grant,String issuer,String subject,String host,String context,long expires,
                            Dependency dependency,List<String> groups) {
    public DependencyDecision { groups = List.copyOf(groups); }
  }
  record Binding(UUID grant,List<Dependency> dependencies) {
    public Binding {
      if (grant==null || dependencies==null || dependencies.size()>32)
        throw new IllegalArgumentException("Invalid dependency manifest");
      dependencies = dependencies.stream().sorted(java.util.Comparator.comparing(Dependency::kind)
          .thenComparing(Dependency::provider).thenComparing(Dependency::name)).toList();
      if (dependencies.stream().map(d -> List.of(d.kind().name(),d.provider(),d.name())).distinct().count()!=dependencies.size())
        throw new IllegalArgumentException("Duplicate dependency binding");
    }
  }
  /** Reasoner allowed to receive a private model's declarations from C for semantic processing. */
  record SemanticRecipient(String service,java.net.URI endpoint) {
    public SemanticRecipient {
      if (service==null || service.isBlank() || endpoint==null || !"https".equals(endpoint.getScheme())
          || endpoint.getHost()==null || endpoint.getRawUserInfo()!=null || endpoint.getRawQuery()!=null || endpoint.getRawFragment()!=null)
        throw new IllegalArgumentException("Expected a named HTTPS semantic service");
      endpoint=java.net.URI.create(endpoint.normalize().toASCIIString().replaceFirst("/$",""));
    }
  }
  record DependencyRead(UUID grant,String context,Dependency dependency,String code,Use use,SemanticRecipient semanticRecipient) {
    public DependencyRead(UUID grant,String context,Dependency dependency,String code,Use use) {
      this(grant,context,dependency,code,use,null);
    }
    public DependencyRead(UUID grant,String context,Dependency dependency,String code) {
      this(grant,context,dependency,code,Use.READ);
    }
    public DependencyRead {
      if (grant == null || context == null || context.isBlank() || context.length()>256 || dependency == null
          || use==null || use==Use.PREPARE && dependency.kind()!=Kind.MODEL
          || semanticRecipient!=null && dependency.kind()!=Kind.MODEL
          || code != null && (use!=Use.READ || dependency.kind()!=Kind.AUTHORITY || code.isBlank() || code.length()>2048
                || code.chars().anyMatch(Character::isISOControl)))
        throw new IllegalArgumentException("Invalid scoped dependency read");
    }
  }
  String DEPENDENCY_PATH = "/api/v1/federation/dependency-reads";
  String DEPENDENCY_PROTOCOL = "dependency-revisions-v1";
  record AuthorityTerm(String canonical,String conceptUrn) {}
  /** The named model's installed catalog entry, issued by Resources over the provider channel. */
  record ModelPublication(String sourceVersion,String sourceHash,String reasoner,String semanticFingerprint,String executableHash,
                          boolean scenario,java.util.Map<String,Integer> resolutionCriteria) {
    public ModelPublication {
      if (sourceVersion==null || sourceVersion.isBlank() || sourceHash==null || !sourceHash.matches("[0-9a-f]{64}")
          || reasoner==null || reasoner.isBlank() || !org.integratedmodelling.klab.api.knowledge.SemanticContentFingerprint.scoped(semanticFingerprint)
          || executableHash==null || !executableHash.matches("[0-9a-f]{64}"))
        throw new IllegalArgumentException("Invalid published model admission");
      resolutionCriteria=resolutionCriteria==null ? java.util.Map.of() : java.util.Map.copyOf(resolutionCriteria);
    }
  }
  record DependencyReply(Dependency dependency,org.integratedmodelling.klab.api.lang.kim.KimModel model,String code,
                         AuthorityTerm term,ModelPublication publication) {
    public DependencyReply(Dependency dependency,org.integratedmodelling.klab.api.lang.kim.KimModel model,String code,AuthorityTerm term) {
      this(dependency,model,code,term,null);
    }
    public DependencyReply verify(DependencyRead read) {
      if (!read.dependency().equals(dependency) || !java.util.Objects.equals(code,read.code())
          || read.use()==Use.CHECK && (model!=null || term!=null)
          || (read.use()==Use.PREPARE)!=(publication!=null)
          || dependency.kind()==Kind.MODEL && read.use()!=Use.CHECK && (model==null || !dependency.name().equals(model.getUrn()) || term!=null)
          || dependency.kind()==Kind.AUTHORITY && (model!=null || (code==null)!=(term==null))
          || term!=null && (!org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityIdentitySyntax
               .encode(dependency.name(),code).equals(term.canonical()) || term.conceptUrn()==null || term.conceptUrn().isBlank()))
        throw new IllegalStateException("The response belongs to a different dependency or revision");
      return this;
    }
  }
  record Decision(UUID grant,String issuer,String subject,String host,String context,long expires,Selection selection,
                  Permission permission,List<String> groups) {
    public Decision { groups = List.copyOf(groups); }
    public TwinLinkPolicy.Identity reader() {
      return TwinLinkPolicy.Identity.verified(
          org.integratedmodelling.klab.api.knowledge.DefaultObserver.accountIdentity(subject,issuer),issuer,groups);
    }
  }
  /** A source owner identifies this native participant under one immutable authority dataset. */
  record BearerDeclaration(SourceValues.Participant participant,SourceValues.AuthorityIdentity identity) {
    public BearerDeclaration {
      if (participant==null || identity==null) throw new IllegalArgumentException("Incomplete bearer declaration");
    }
  }
  /** Source owner opts in to specific operations on exactly this selected source. */
  record Policy(UUID grant,String issuer,String subject,String host,String context,long expires,Selection selection,
                List<BearerDeclaration> bearers,List<TwinLinkPolicy.Account> publishTo,String group) {
    public Policy(UUID grant,String issuer,String subject,String host,String context,long expires,Selection selection,
                  List<BearerDeclaration> bearers,List<TwinLinkPolicy.Account> publishTo) {
      this(grant,issuer,subject,host,context,expires,selection,bearers,publishTo,null);
    }
    /** The grant still belongs to one Hub subject. Check their current membership on every use. */
    public Policy(UUID grant,TwinLinkPolicy.Account reader,String host,String context,long expires,Selection selection,
                  List<BearerDeclaration> bearers,List<TwinLinkPolicy.Account> publishTo) {
      this(grant,reader.issuer(),reader.subject(),host,context,expires,selection,bearers,publishTo,reader.group());
    }
    public TwinLinkPolicy.Account reader() { return new TwinLinkPolicy.Account(issuer,subject,group); }
    public Policy(UUID grant,String issuer,String subject,String host,String context,long expires,Selection selection,
                  List<BearerDeclaration> bearers) {
      this(grant,issuer,subject,host,context,expires,selection,bearers,List.of());
    }
    public Policy(UUID grant,String issuer,String subject,String host,String context,long expires,Selection selection) {
      this(grant,issuer,subject,host,context,expires,selection,List.of());
    }
    /** Changing only downstream publication consent keeps the producer's input leases. */
    public Policy withPublishTo(List<TwinLinkPolicy.Account> recipients) {
      return new Policy(grant,issuer,subject,host,context,expires,selection,bearers,recipients,group);
    }

    public Policy {
      new TwinLinkPolicy.Account(issuer,subject,group);
      if (grant == null || host == null || host.isBlank() || context == null || context.isBlank() || expires <= 0 || selection == null)
        throw new IllegalArgumentException("Incomplete source export policy");
      publishTo = publishTo==null ? List.of() : publishTo.stream().distinct()
          .sorted(java.util.Comparator.comparing(TwinLinkPolicy.Account::principal)).toList();
      if (publishTo.size()>128 || !publishTo.isEmpty() && !selection.permissions().containsAll(
          Set.of(Permission.DERIVE,Permission.RETAIN)))
        throw new IllegalArgumentException("Only a retained derivation can have external readers");
      bearers = bearers==null ? List.of() : bearers.stream().sorted(java.util.Comparator.comparingLong(b -> b.participant().id())).toList();
      if (bearers.size()>32 || bearers.stream().map(b -> b.participant().id()).distinct().count()!=bearers.size()
          || !bearers.isEmpty() && !selection.permissions().contains(Permission.PROVENANCE))
        throw new IllegalArgumentException("Invalid bearer declarations for this selection");
    }
  }
  record Export(UUID grant,String context,SourceExport.Request request) {}
  record Values(UUID grant,String context,SourceValues.Request request,Long sequence) {
    public Values(UUID grant,String context,SourceValues.Request request) { this(grant,context,request,null); }
    public Values {
      if (sequence!=null && sequence<0) throw new IllegalArgumentException("Invalid source journal sequence");
    }
  }
  record Provenance(UUID grant,String context,SourceValues.Revision revision,SourceValues.AuthorityIdentity bearer,Long sequence) {
    public Provenance(UUID grant,String context,SourceValues.Revision revision) { this(grant,context,revision,null,null); }
    public Provenance {
      if (sequence!=null && sequence<0) throw new IllegalArgumentException("Invalid source journal sequence");
    }
  }
  /** Only authenticated hosts forward the final reader's keys on a producer grant. */
  record Authorization(UUID grant,String context,String sourceContext,Permission permission,String resultReader,
                       List<String> resultGroups) {
    public Authorization(UUID grant,String context,String sourceContext,Permission permission) {
      this(grant,context,sourceContext,permission,null,List.of());
    }
    public Authorization(UUID grant,String context,String sourceContext,Permission permission,String resultReader) {
      this(grant,context,sourceContext,permission,resultReader,List.of());
    }
    public static Authorization release(UUID grant,String context,String sourceContext,Permission permission,
                                        TwinLinkPolicy.Identity recipient) {
      return recipient==null ? new Authorization(grant,context,sourceContext,permission)
          : new Authorization(grant,context,sourceContext,permission,recipient.principal(),recipient.groups());
    }
    public Authorization {
      resultGroups=resultGroups==null ? List.of() : List.copyOf(resultGroups);
      if (resultReader==null ? !resultGroups.isEmpty()
          : permission!=Permission.HEADERS && permission!=Permission.RETAIN
              || !resultReader.matches("klab\\.user:[a-f0-9-]{36}")
              || resultGroups.stream().anyMatch(key -> !key.matches("klab\\.group:[a-f0-9-]{36}")))
        throw new IllegalArgumentException("Invalid downstream reader");
    }
    public TwinLinkPolicy.Identity recipient() {
      return resultReader==null ? null : new TwinLinkPolicy.Identity(resultReader,resultGroups);
    }
  }
}
