package org.integratedmodelling.klab.services.resources.storage;

import org.integratedmodelling.common.diagnostics.DocumentValidationTrace;
import org.integratedmodelling.klab.api.exceptions.KlabIOException;
import static java.util.stream.Collectors.toList;

import com.google.common.collect.Sets;
import com.google.inject.Inject;
import com.google.inject.Injector;
import java.io.*;
import java.net.URL;
import org.integratedmodelling.klab.api.services.resources.AuthoringSource;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.GrammarUtil;
import org.eclipse.xtext.parser.IParseResult;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.collections.Triple;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.RepositoryState;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.knowledge.DefaultObserver;
import org.integratedmodelling.klab.api.settings.ProjectSettings;
import org.integratedmodelling.klab.resources.ProjectSettingsIO;
import org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.knowledge.organization.Project;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectStorage;
import org.integratedmodelling.klab.api.knowledge.organization.Workspace;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.knowledge.organization.impl.WorkspaceImpl;
import org.integratedmodelling.klab.api.lang.KlabLanguage;
import org.integratedmodelling.klab.api.lang.LanguageDescriptor;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kactors.KActorsVisitor;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsBehaviorImpl;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservationStrategiesImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KlabDocumentImpl;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.impl.NotificationImpl;
import org.integratedmodelling.klab.api.view.UIView;
import org.integratedmodelling.klab.resources.FileProjectStorage;
import org.integratedmodelling.klab.resources.ResourcesKBox;
import org.integratedmodelling.klab.resources.Templates;
import org.integratedmodelling.klab.runtime.language.KimNamespaceVisitor;
import org.integratedmodelling.klab.runtime.language.KimObservableVisitor;
import org.integratedmodelling.klab.runtime.language.KimObservationStrategyDocumentVisitor;
import org.integratedmodelling.klab.runtime.language.KimOntologyVisitor;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.configuration.ResourcesConfiguration;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.klab.api.services.resources.workflow.Flow;
import org.integratedmodelling.klab.services.resources.workflow.WorkspaceReviewTarget;
import org.integratedmodelling.klab.runtime.language.LanguageAdapter;
import org.integratedmodelling.klab.runtime.language.WorldviewValidationScope;
import org.integratedmodelling.klab.api.services.resources.GitHubShare;
import org.integratedmodelling.klab.utilities.GitHubPublisher;
import org.integratedmodelling.klab.utilities.Utils;
import org.integratedmodelling.languages.*;
import org.integratedmodelling.languages.api.*;
import org.integratedmodelling.languages.kActors.Behavior;
import org.integratedmodelling.languages.kim.Model;
import org.integratedmodelling.languages.observable.ConceptExpression;
import org.integratedmodelling.languages.observable.ObservableSemantics;
import org.integratedmodelling.languages.observable.ObservableSequence;
import org.integratedmodelling.languages.observation.ObservationDocument;
import org.integratedmodelling.languages.services.KActorsGrammarAccess;
import org.integratedmodelling.languages.services.KimGrammarAccess;
import org.integratedmodelling.languages.services.ObservableGrammarAccess;
import org.integratedmodelling.languages.services.ObservationGrammarAccess;
import org.integratedmodelling.languages.services.WorldviewGrammarAccess;
import org.integratedmodelling.languages.validation.LanguageValidationScope;
import org.integratedmodelling.languages.worldview.Ontology;
import org.jgrapht.Graph;
import org.jgrapht.alg.cycle.CycleDetector;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;
import org.jgrapht.traverse.TopologicalOrderIterator;

/**
 * Singleton that separates out all the logics in managing workspaces up to and not including the
 * loading of the actual knowledge into k.LAB beans. It is the only object that can parse the k.LAB
 * languages and knows about them.KimO
 */
public class WorkspaceManager {

  private final ServiceStartupOptions startupOptions;
  private final ResourcesProvider service;

  /** Default interval to check for changes in Git (15 minutes in milliseconds) */
  private int DEFAULT_GIT_SYNC_INTERVAL_MINUTES = 15;

  // Project name -> principal owner; credentials may rotate while the IDE reconnects.
  private final Map<String, String> projectLocks = new ConcurrentHashMap<>();
  private record DeferredDocument(String owner, String project, String workspace,
      ProjectStorage.ResourceType type, URL url, KlabDocument<?> baseline, KlabDocument<?> saved) {}
  private final Map<String, DeferredDocument> deferredDocuments = new LinkedHashMap<>();
  private final ThreadLocal<Boolean> syntaxOnly = ThreadLocal.withInitial(() -> false);

  private final AtomicBoolean loading = new AtomicBoolean(false);
  private List<Pair<ProjectStorage, Project>> _projectLoadOrder;
  private List<KimOntology> _ontologyOrder;
  private Map<String, KimOntology> _ontologyMap;
  // Rejected authoring sources belong to projects, never to the canonical semantic registry.
  private record RejectedOntology(KimOntology document, URL source) {}
  private Map<String, Map<String, List<RejectedOntology>>> rejectedOntologies;
  private List<KimNamespace> _namespaceOrder;
  private Map<String, KimNamespace> _namespaceMap;
  private List<KActorsBehavior> _behaviorOrder;
  private Map<String, KActorsBehavior> _behaviorMap;
  private List<KimOntology> _worldviewOntologies;
  private List<KimObservationStrategy> _observationStrategies;
  private List<KimObservationStrategyDocument> _observationStrategyDocuments;
  private Map<String, KimObservationStrategyDocument> _observationStrategyDocumentMap;
  // all docs that have been loaded through a URL remember the URL keyed by the document URN. No
  // guarantee that all URLs correspond to a document in the current catalogs.
  private Map<String, URL> documentURLs = new HashMap<>();
  private WorldviewImpl _worldview;
  //
  private AtomicBoolean consistent = new AtomicBoolean(true);

  // filled in at boot and maintained when changes happen
  private WorldviewValidationScope languageValidationScope;

  private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
  private boolean worldviewProvider = false;
  private String adoptedWorldview;

  /**
   * This includes the non-local projects, in load order
   *
   * @return
   */
  public List<Project> getProjects() {
    var ret = new ArrayList<Project>();
    for (var project : projects.values()) {
      ret.add(updateStatus(getProject(project.getUrn())));
    }
    return ret;
  }

  public Project getProject(String projectName) {
    var project = projects.get(projectName);
    var descriptor = projectDescriptors.get(projectName);
    if (project == null && descriptor != null) project = descriptor.externalProject;
    if (project != null && descriptor != null && descriptor.externalProject != null
        && !supportsProjectOntologies(projectName)) {
      var view = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper()
          .convertValue(project, Project.class);
      ((ProjectImpl) view).setOntologies(getOntologies(false).stream()
          .filter(document -> projectName.equals(document.getProjectName())).toList());
      return view;
    }
    return project;
  }

  /**
   * Retrieve a workspace-managed asset through the generic resources-service contract. Resource
   * assets are deliberately excluded because they are owned by the resource catalog, not the
   * workspace indexes.
   */
  public <T extends KlabAsset> T retrieve(String urn, Class<T> assetClass) {
    KlabAsset asset = null;
    if (Workspace.class.isAssignableFrom(assetClass)) {
      asset = getWorkspace(urn);
    } else if (Project.class.isAssignableFrom(assetClass)) {
      asset = getProject(urn);
    } else if (KimNamespace.class.isAssignableFrom(assetClass)) {
      asset = getNamespace(urn);
    } else if (KimOntology.class.isAssignableFrom(assetClass)) {
      asset = getOntology(urn);
    } else if (KimObservationStrategyDocument.class.isAssignableFrom(assetClass)) {
      asset = getStrategyDocument(urn);
    } else if (KActorsBehavior.class.isAssignableFrom(assetClass)) {
      asset = getBehavior(urn);
    } else if (KimModel.class.isAssignableFrom(assetClass)
        || KimSymbolDefinition.class.isAssignableFrom(assetClass)) {
      var namespace = getNamespace(Utils.Paths.getLeading(urn, '.'));
      if (namespace != null) {
        asset =
            namespace.getStatements().stream()
                .filter(assetClass::isInstance)
                .filter(statement -> urn.equals(statement.getUrn()))
                .findFirst()
                .orElse(null);
      }
    }
    return asset == null ? null : assetClass.cast(asset);
  }

  /** Single namespace lookup for an explicitly named native or projected model. */
  public KlabStatement modelSource(String urn) {
    var namespace = getNamespace(Utils.Paths.getLeading(urn, '.'));
    if (namespace == null) return null;
    return namespace.getStatements().stream().filter(s -> urn.equals(s.getUrn()))
        .filter(s -> s instanceof KimModel || s instanceof KimSymbolDefinition d && "table".equals(d.getDefineClass()))
        .findFirst().orElse(null);
  }

  /** Return all workspace-managed assets assignable to the requested API class. */
  public <T extends KlabAsset> List<T> list(Class<T> assetClass) {
    Collection<? extends KlabAsset> assets;
    if (Workspace.class.isAssignableFrom(assetClass)) {
      assets = getWorkspaces();
    } else if (Project.class.isAssignableFrom(assetClass)) {
      assets = getProjects();
    } else if (KimNamespace.class.isAssignableFrom(assetClass)) {
      assets = getNamespaces();
    } else if (KimOntology.class.isAssignableFrom(assetClass)) {
      assets = getOntologies(false);
    } else if (KimObservationStrategyDocument.class.isAssignableFrom(assetClass)) {
      assets = getStrategyDocuments();
    } else if (KActorsBehavior.class.isAssignableFrom(assetClass)) {
      assets = getBehaviors();
    } else if (KimModel.class.isAssignableFrom(assetClass)
        || KimSymbolDefinition.class.isAssignableFrom(assetClass)) {
      assets =
          getNamespaces().stream()
              .flatMap(namespace -> namespace.getStatements().stream())
              .filter(assetClass::isInstance)
              .toList();
    } else {
      return List.of();
    }
    return assets.stream().filter(assetClass::isInstance).map(assetClass::cast).toList();
  }

  private <T extends KlabAsset> T updateStatus(T container) {

    if (container instanceof Workspace workspace) {
      for (var project : workspace.getProjects()) {
        updateProjectStatus(project.getUrn(), null);
      }
    } else if (container instanceof Project) {
      updateProjectStatus(container.getUrn(), null);
    } else if (container instanceof KlabDocument<?> document) {
      updateProjectStatus(document.getProjectName(), document);
    }

    return container;
  }

  private void updateProjectStatus(String projectId, KlabDocument<?> resource) {
    var pd = projectDescriptors.get(projectId);
    var prj = projects.get(projectId);
    if (pd != null
        && pd.storage instanceof FileProjectStorage fps
        && prj instanceof ProjectImpl pimpl) {
      pimpl.setRepositoryState(fps.getRepositoryState());
      //            fps.updateMetadata(prj, resource, scope);
    }
  }

  public KimConcept.Descriptor describeConcept(String conceptUrn) {
    try {
      String[] split = conceptUrn.split(":");
      var ontology = getOntology(split[0]);
      if (ontology != null) {
        // we don't cache the concept map, so this is a potentially expensive operation and its
        // results should be cached.
        var declaration = conceptMap(ontology).get(split[1]);
        if (declaration != null) {
          var type = EnumSet.copyOf(declaration.getType());
          type.retainAll(SemanticType.DECLARABLE_TYPES);
          return new KimConcept.Descriptor(
              declaration.getNamespace(),
              declaration.getUrn(),
              type.size() == 1 ? type.iterator().next() : SemanticType.NOTHING,
              declaration.getMetadata().get(Metadata.DC_COMMENT, "No description provided"),
              declaration
                  .getMetadata()
                  .get(Metadata.DC_LABEL, ontology.getUrn() + ":" + declaration.getUrn()),
              declaration.isAbstract());
        }
      }
    } catch (Throwable throwable) {
      // just return null
      scope.error(throwable);
    }
    return null;
  }

  private Map<String, KimConceptStatement> conceptMap(KimOntology ontology) {
    Map<String, KimConceptStatement> ret = new HashMap<>();
    for (var conceptStatement : ontology.getStatements()) {
      collectConcepts(conceptStatement, ret);
    }
    return ret;
  }

  private void collectConcepts(
      KimConceptStatement conceptStatement, Map<String, KimConceptStatement> ret) {
    ret.put(conceptStatement.getUrn(), conceptStatement);
    for (var child : conceptStatement.getChildren()) {
      collectConcepts(child, ret);
    }
  }

  /**
   * Execute the passed operation as an atomic unit, handling any issue. All workspace-modifying
   * operations called after initialization should be wrapped in this.
   *
   * @param runnable
   */
  private synchronized void atomicOperation(Runnable runnable) {
    try {
      runnable.run();
    } catch (Throwable throwable) {
      scope.error(throwable, Klab.ErrorContext.RESOURCES_SERVICE, Klab.ErrorCode.INTERNAL_ERROR);
    }
  }

  public Collection<String> getNamespaceUrns() {
    return _namespaceMap == null ? Collections.emptySet() : _namespaceMap.keySet();
  }

  public Collection<String> getBehaviorUrns() {
    return _behaviorMap == null ? Collections.emptySet() : _behaviorMap.keySet();
  }

  /** Stable authenticated principal; anonymous and non-user identities remain credential-scoped. */
  public static String projectLockOwner(Scope requester) {
    if (requester == null || requester.getIdentity() == null) return null;
    var identity = requester.getIdentity();
    if (identity.getId() == null || identity.getId().isBlank()) return null;
    if (identity instanceof UserIdentity user && !user.isAnonymous()
        && user.getUsername() != null && !user.getUsername().isBlank()) {
      var federation = user.getData() == null ? null
          : user.getData().get(UserIdentity.FEDERATION_DATA_PROPERTY, Federation.class);
      // Length-prefix each part to avoid collisions between names and identity providers.
      var owner = new StringBuilder("principal:");
      for (var part : Arrays.asList(user.getServerURL(),
          federation == null ? null : federation.getId(), user.getUsername())) {
        String value = part == null ? "" : part.toString();
        owner.append(value.length()).append(':').append(value);
      }
      return owner.toString();
    }
    return "credential:" + identity.getId();
  }

  public record ProjectLockStatus(boolean supported, boolean locked, boolean owned,
                                  Long idleTimeoutMillis, Long remainingMillis) {}

  private static final class ProjectEditLease {
    final long timeoutNanos;
    long deadline;

    ProjectEditLease(long timeoutMillis) {
      timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
      deadline = System.nanoTime() + timeoutNanos;
    }
  }

  // Browser leases share the existing IDE lock table. Ordinary IDE locks keep their explicit lifecycle.
  private Map<String, ProjectEditLease> projectEditLeases;

  private ProjectEditLease activeLease(String urn) {
    var lease = projectEditLeases == null ? null : projectEditLeases.get(urn);
    if (lease != null && System.nanoTime() - lease.deadline >= 0) {
      releaseProjectLock(urn);
      return null;
    }
    return lease;
  }

  public synchronized ProjectLockStatus projectLockStatus(String urn, Scope requester) {
    var lease = activeLease(urn);
    var descriptor = projectDescriptors.get(urn);
    var owner = projectLockOwner(requester);
    var current = projectLocks.get(urn);
    boolean owned = owner != null && owner.equals(current);
    return new ProjectLockStatus(descriptor != null && descriptor.storage instanceof FileProjectStorage
        && owner != null, current != null, owned,
        owned && lease != null ? TimeUnit.NANOSECONDS.toMillis(lease.timeoutNanos) : null,
        lease == null ? null : Math.max(1, TimeUnit.NANOSECONDS.toMillis(lease.deadline - System.nanoTime())));
  }

  public synchronized boolean acquireProjectEditLease(String urn, UserScope requester, long timeoutMillis) {
    if (timeoutMillis <= 0) throw new IllegalArgumentException("Project lock timeout must be positive");
    var state = projectLockStatus(urn, requester);
    if (!lockProject(urn, requester)) return false;
    if (state.owned()) {
      renewProjectEditLease(urn, requester);
      return true;
    }
    if (projectEditLeases == null) projectEditLeases = new HashMap<>();
    var lease = new ProjectEditLease(timeoutMillis);
    projectEditLeases.put(urn, lease);
    scheduleLeaseExpiry(urn, lease, lease.timeoutNanos);
    return true;
  }

  public synchronized boolean renewProjectEditLease(String urn, Scope requester) {
    var lease = activeLease(urn);
    var owner = projectLockOwner(requester);
    if (owner == null || !owner.equals(projectLocks.get(urn))) return false;
    if (lease != null) lease.deadline = System.nanoTime() + lease.timeoutNanos;
    return true;
  }

  private void scheduleLeaseExpiry(String urn, ProjectEditLease lease, long delay) {
    scheduler.schedule(() -> expireProjectEditLease(urn, lease), delay, TimeUnit.NANOSECONDS);
  }

  private synchronized void expireProjectEditLease(String urn, ProjectEditLease expected) {
    var current = activeLease(urn);
    if (current == expected) {
      scheduleLeaseExpiry(urn, expected, Math.max(1, expected.deadline - System.nanoTime()));
    }
  }

  /** Run one browser write atomically with respect to release, expiry and other editors. */
  public synchronized <T> T withOwnedProjectLock(
      String urn, UserScope requester, java.util.function.Supplier<T> operation) {
    if (!renewProjectEditLease(urn, requester)) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
          "An owned project lock is required: " + urn);
    }
    var lease = projectEditLeases == null ? null : projectEditLeases.get(urn);
    try {
      return operation.get();
    } finally {
      if (lease != null) lease.deadline = System.nanoTime() + lease.timeoutNanos;
    }
  }

  public synchronized boolean lockProject(String urn, Scope requester) {
    activeLease(urn);
    var descriptor = projectDescriptors.get(urn);
    if (descriptor == null || !(descriptor.storage instanceof FileProjectStorage storage)) return false;
    var owner = projectLockOwner(requester);
    if (owner == null) return false;
    var current = projectLocks.get(urn);
    if (owner.equals(current)) return true;
    if (current != null) return false;

    projectLocks.put(urn, owner);
    storage.lock(true);
    scope.info("Project " + urn + " is locked");
    return true;
  }

  public synchronized boolean unlockProject(String urn, Scope requester) {
    activeLease(urn);
    var owner = projectLockOwner(requester);
    if (owner == null || !owner.equals(projectLocks.get(urn))) return false;
    releaseProjectLock(urn);
    return true;
  }

  private void releaseProjectLock(String urn) {
    var descriptor = projectDescriptors.get(urn);
    if (descriptor != null && descriptor.storage instanceof FileProjectStorage storage) storage.lock(false);
    projectLocks.remove(urn);
    if (projectEditLeases != null) projectEditLeases.remove(urn);
    scope.info("Project " + urn + " unlocked");
  }

  public boolean isWorldviewProvider() {
    return this.worldviewProvider;
  }

  public String getAdoptedWorldview() {
    return this.adoptedWorldview;
  }

  public GitHubShare.Result shareOnGitHub(
      String project, GitHubShare.Request request, UserScope caller) {
    if (request == null || request.action() == null)
      return GitHubShare.Result.failure("Missing GitHub sharing action.");
    try {
      var storage = shareableProject(project, caller);
      if (request.action() == GitHubShare.Action.CREDENTIALS) {
        var choices = GitHubPublisher.choices(service, caller);
        if (choices.isEmpty())
          return GitHubShare.Result.failure(
              "Install a Git access token for https://github.com on this Resources service.");
        return new GitHubShare.Result(choices, List.of(), null, null, List.of());
      }
      var publisher = GitHubPublisher.connect(service, caller, request);
      return switch (request.action()) {
        case OWNERS -> publisher.owners();
        case CHECK -> {
          publisher.check(project);
          yield new GitHubShare.Result(List.of(), List.of(), null, null, List.of());
        }
        case CREATE -> publishProject(project, storage, caller, publisher);
        default -> throw new IllegalArgumentException();
      };
    } catch (IOException failure) {
      return GitHubShare.Result.failure(failure.getMessage());
    } catch (SecurityException unavailable) {
      return GitHubShare.Result.failure("The selected GitHub credential is unavailable.");
    } catch (RuntimeException failure) {
      return GitHubShare.Result.failure("Cannot share this project. Check project access and credentials.");
    }
  }

  private synchronized FileProjectStorage shareableProject(String project, UserScope caller)
      throws IOException {
    var storage = materialStorage(project, caller, true);
    if (!configuration.getProjectConfiguration().containsKey(project))
      throw new IOException("Project is not configured on this service.");
    GitHubPublisher.requireUntracked(storage.getRootFolder().toPath(), project);
    return storage;
  }

  private GitHubShare.Result publishProject(String project, FileProjectStorage storage,
      UserScope caller, GitHubPublisher publisher) throws IOException {
    // Serialize competing shares of this project without blocking other projects on network I/O.
    synchronized (storage) {
      if (shareableProject(project, caller) != storage) throw new IOException("Project changed.");
      var root = storage.getRootFolder().toPath();
      var created = publisher.create(project);
      String error = null;
      boolean committed = false;
      synchronized (this) {
        try {
          if (shareableProject(project, caller) != storage) throw new IOException();
          publisher.initialize(root, created);
          committed = true;
        } catch (Exception failed) {
          error = "Created " + created.origin()
              + " but could not commit the project. Check the local checkout before retrying.";
          // Only record an origin that this checkout actually acquired.
          if (!storage.isTracked() || !created.origin().equals(
              Objects.toString(storage.getRepositoryState().getRepositoryUrl(), null)))
            return GitHubShare.Result.failure(error);
        }
        var config = configuration.getProjectConfiguration().get(project);
        config.setSourceUrl(created.origin() + "#" + created.branch());
        try {
          saveConfiguration();
        } catch (RuntimeException failed) {
          error = (error == null ? "" : error + " ")
              + "Could not save the repository URL in resources.yaml. Check service storage.";
        }
      }
      try {
        if (committed) publisher.push(root, created);
      } catch (Exception failed) {
        error = "Created " + created.origin() + " and committed locally. The initial push was not "
            + "confirmed. Check GitHub access and publish the local commit again."
            + (error == null ? "" : " " + error);
      }
      synchronized (this) {
        var descriptor = projectDescriptors.get(project);
        if (descriptor == null || descriptor.storage != storage)
          return GitHubShare.Result.failure("Project changed during publication. Check " + created.origin());
        var state = storage.getRepositoryState();
        if (projects.get(project) instanceof ProjectImpl impl) impl.setRepositoryState(state);
        var changes = new ArrayList<ResourceSet>();
        changes.add(ResourceSet.empty());
        addRepositoryState(changes, descriptor, state);
        if (error == null) changes.getFirst().getNotifications().add(Notification.info(
            "Shared " + project + " at " + created.origin(), UIView.Interactivity.DISPLAY));
        return new GitHubShare.Result(List.of(), List.of(), null, error, changes);
      }
    }
  }

  public List<ResourceSet> manageRepository(
      String projectName, RepositoryState.Operation operation, String[] arguments) {
    return manageRepository(projectName, operation, arguments, false);
  }

  /** Administrative action: reset each managed Git project, retaining per-project failures. */
  public synchronized Map<String, Object> resetAllGitProjects() {
    Map<String, List<ResourceSet>> results = new LinkedHashMap<>();
    for (var name : new TreeSet<>(projectDescriptors.keySet())) {
      var descriptor = projectDescriptors.get(name);
      if (descriptor.storage instanceof FileProjectStorage storage && storage.isTracked()) {
        try {
          results.put(name, manageRepository(name, RepositoryState.Operation.GET_LATEST, null, true));
        } catch (RuntimeException e) {
          results.put(name, List.of(ResourceSet.empty(Notification.error(e))));
        }
      }
    }
    boolean success = results.values().stream().flatMap(Collection::stream)
        .noneMatch(result -> Utils.Notifications.hasErrors(result.getNotifications()));
    return Map.of("result", success, "projects", results);
  }

  private List<ResourceSet> manageRepository(
      String projectName, RepositoryState.Operation operation, String[] arguments,
      boolean resetToOrigin) {

    List<ResourceSet> ret = new ArrayList<>();
    List<Notification> notifications = new ArrayList<>();

    var pd = projectDescriptors.get(projectName);

    if (pd != null && pd.storage instanceof FileProjectStorage fileProjectStorage) {

      if (operation == null) {
        return List.of(
            ResourceSet.empty(
                Notification.error(
                    "No repository operation was specified", UIView.Interactivity.DISPLAY)));
      }

      if ((operation == RepositoryState.Operation.COMMIT_AND_SWITCH
              || operation == RepositoryState.Operation.MERGE_CHANGES_FROM)
          && (arguments == null
              || arguments.length == 0
              || arguments[0] == null
              || arguments[0].isBlank())) {
        return List.of(
            ResourceSet.empty(
                Notification.error(
                    "Repository operation " + operation + " requires a branch name",
                    UIView.Interactivity.DISPLAY)));
      }

      var mods =
          switch (operation) {
            case SYNC_AND_PUBLISH ->
                Utils.Git.fetchCommitAndPush(
                    fileProjectStorage.getRootFolder(),
                    arguments == null || arguments.length == 0
                        ? "Committed by k.LAB resources " + "service"
                        : arguments[0],
                    scope);
            case GET_LATEST -> resetToOrigin
                ? Utils.Git.resetToOriginAndFetch(fileProjectStorage.getRootFolder(), scope)
                : Utils.Git.fetchAndMerge(fileProjectStorage.getRootFolder(), scope);
            case SAVE_CHANGES ->
                Utils.Git.commitChanges(
                    fileProjectStorage.getRootFolder(),
                    arguments == null || arguments.length == 0
                        ? "Committed by k.LAB resources service"
                        : arguments[0],
                    scope);
            case PUBLISH_CHANGES ->
                Utils.Git.pushChanges(fileProjectStorage.getRootFolder(), scope);
            case COMMIT_AND_SWITCH ->
                Utils.Git.commitAndSwitch(fileProjectStorage.getRootFolder(), arguments[0], scope);
            case DISCARD_LOCAL_CHANGES -> Utils.Git.hardReset(fileProjectStorage.getRootFolder());
            case MERGE_CHANGES_FROM ->
                Utils.Git.mergeChangesFrom(fileProjectStorage.getRootFolder(), arguments[0]);
            case STAGE_DOCUMENTS, UNSTAGE_DOCUMENTS -> {
              try {
                boolean stage = operation == RepositoryState.Operation.STAGE_DOCUMENTS;
                int count = updateRepositoryDocumentIndex(fileProjectStorage, arguments, stage);
                if (count > 0) {
                  var documents = count + (count == 1 ? " document" : " documents");
                  notifications.add(Notification.info(
                      stage ? "Added " + documents + " to version control" : "Unstaged " + documents,
                      UIView.Interactivity.DISPLAY));
                }
              } catch (RuntimeException e) {
                notifications.add(Notification.error(e, UIView.Interactivity.DISPLAY));
              }
              yield null;
            }
          };

      List<Triple<ProjectStorage.ResourceType, CRUDOperation, URL>> changes = new ArrayList<>();
      if (mods != null) {

        notifications.addAll(mods.getNotifications());

        if (resetToOrigin || !Utils.Notifications.hasErrors(mods.getNotifications())) {

          for (var path : mods.getRemovedPaths()) {
            addRepositoryPathChange(
                fileProjectStorage, changes, notifications, path, CRUDOperation.DELETE);
          }
          for (var path : mods.getAddedPaths()) {
            addRepositoryPathChange(
                fileProjectStorage, changes, notifications, path, CRUDOperation.CREATE);
          }
          for (var path : mods.getModifiedPaths()) {
            addRepositoryPathChange(
                fileProjectStorage, changes, notifications, path, CRUDOperation.UPDATE);
          }
        }
      }

      var repositoryState = fileProjectStorage.getRepositoryState();

      if (!changes.isEmpty()) {
        for (var result : handleFileChange(projectName, changes)) {
          result.getNotifications().addAll(notifications);
          ret.add(result);
        }
      } else {
        if (notifications.isEmpty()) {
          notifications.add(
              Notification.info("No repository changes", UIView.Interactivity.DISPLAY));
        }
        var result = ResourceSet.empty();
        result.getNotifications().addAll(notifications);
        ret.add(result);
      }

      addRepositoryState(ret, pd, repositoryState);

      return ret;
    }

    return List.of(
        ResourceSet.empty(
            Notification.create(
                "Project" + projectName + " not found or not " + "accessible",
                Notification.Level.Error)));
  }

  private synchronized int updateRepositoryDocumentIndex(
      FileProjectStorage storage, String[] paths, boolean stage) {
    return stage ? storage.stageDocuments(paths) : storage.unstageDocuments(paths);
  }

  private ResourceSet.Resource repositoryProjectResource(
      ProjectDescriptor projectDescriptor, RepositoryState repositoryState) {
    var projectResource = new ResourceSet.Resource();
    projectResource.setResourceVersion(projectDescriptor.manifest.getVersion());
    projectResource.setProjectUrn(projectDescriptor.name);
    projectResource.setResourceUrn(projectDescriptor.name);
    projectResource.setRepositoryState(repositoryState);
    projectResource.setServiceId(service.serviceId());
    projectResource.setKnowledgeClass(KlabAsset.KnowledgeClass.PROJECT);
    projectResource.setOperation(CRUDOperation.UPDATE_METADATA);
    projectResource.setLocal(service.isLocal());
    return projectResource;
  }

  private void addRepositoryState(
      List<ResourceSet> resourceSets,
      ProjectDescriptor projectDescriptor,
      RepositoryState repositoryState) {

    if (projectDescriptor == null || repositoryState == null) {
      return;
    }

    var projectWorkspace =
        projectDescriptor.workspace == null
            ? getWorkspaceForProject(projectDescriptor.name)
            : projectDescriptor.workspace;
    if (projectWorkspace == null) {
      projectWorkspace = Workspace.EXTERNAL_WORKSPACE_URN;
    }

    boolean projectStateAdded = false;
    for (var resourceSet : resourceSets) {
      if (resourceSet.getWorkspace() == null) {
        resourceSet.setWorkspace(projectWorkspace);
      }
      resourceSet.getServices().put(service.serviceId(), service.getUrl());
      if (projectWorkspace.equals(resourceSet.getWorkspace())) {
        resourceSet.setEmpty(false);
        addOrReplaceRepositoryProjectResource(
            resourceSet, repositoryProjectResource(projectDescriptor, repositoryState));
        projectStateAdded = true;
      }
    }
    if (!projectStateAdded) {
      var projectState = new ResourceSet();
      projectState.setWorkspace(projectWorkspace);
      projectState.setEmpty(false);
      projectState.getServices().put(service.serviceId(), service.getUrl());
      projectState.getProjects().add(repositoryProjectResource(projectDescriptor, repositoryState));
      resourceSets.add(projectState);
    }
  }

  private void addOrReplaceRepositoryProjectResource(
      ResourceSet resourceSet, ResourceSet.Resource projectResource) {

    resourceSet
        .getProjects()
        .removeIf(
            resource ->
                Objects.equals(resource.getResourceUrn(), projectResource.getResourceUrn())
                    && resource.getKnowledgeClass() == KlabAsset.KnowledgeClass.PROJECT
                    && resource.getRepositoryState() != null
                    && resource.getOperation() == CRUDOperation.UPDATE_METADATA);
    resourceSet.getProjects().add(projectResource);
  }

  private void addRepositoryPathChange(
      FileProjectStorage fileProjectStorage,
      List<Triple<ProjectStorage.ResourceType, CRUDOperation, URL>> changes,
      List<Notification> notifications,
      String path,
      CRUDOperation operation) {
    try {
      var documentData = ProjectStorage.getDocumentData(path, "/");
      if (documentData != null) {
        changes.add(
            Triple.of(
                documentData.getFirst(), operation, fileProjectStorage.getDocumentUrl(path, "/")));
      } else {
        notifications.add(Notification.info("Repository changed unmanaged path " + path));
      }
    } catch (Throwable t) {
      notifications.add(
          Notification.warning(
              "Repository path "
                  + path
                  + " could not be mapped to a managed document: "
                  + t.getMessage()));
    }
  }

  /**
   * Called by the service after checking that rights are OK, workspace exists and the project is
   * not already there.
   *
   * @param projectName
   * @return
   */
  public ResourceSet createProject(String projectName, String workspaceName, UserScope userScope) {

    File workspace = BaseService.getConfigurationSubdirectory(startupOptions, "workspaces");
    File projectHome = new File(workspace + File.separator + projectName);

    if (projectHome.exists()) {
      // shouldn't happen, but in case
      return ResourceSet.empty(Notification.error("Project already exists: " + projectName));
    }

    var manifest = new ProjectImpl.ManifestImpl();
    manifest.setPrivileges(ResourcePrivileges.create(userScope));
    manifest.setVersion(Version.EMPTY_VERSION);
    manifest.setWorldview(service.capabilities(userScope).getAdoptedWorldview());

    var result =
        Utils.Templates.builder(projectHome)
            // TODO other support files?
            .file("docs/documentation.json", "{}")
            .file("docs/references.json", "{}")
            .file("META-INF/manifest.json", Utils.Json.asString(manifest))
            .build();

    if (result != null) {

      var ret = new ResourceSet();
      var prj = new ResourceSet.Resource();
      prj.setResourceUrn(projectName);
      prj.setResourceVersion(manifest.getVersion());
      ret.setWorkspace(workspaceName);
      prj.setOperation(CRUDOperation.CREATE);
      prj.setServiceId(service.serviceId());
      prj.setKnowledgeClass(KlabAsset.KnowledgeClass.PROJECT);

      ret.getProjects().add(prj);
      ret.getNotifications().add(Notification.info("Project created: " + projectName));

      var configuration = new ResourcesConfiguration.ProjectConfiguration();
      configuration.setSourceUrl(projectName);
      configuration.setWorkspaceName(workspaceName);
      configuration.setSyncIntervalMinutes(DEFAULT_GIT_SYNC_INTERVAL_MINUTES);
      configuration.setStorageType(ProjectStorage.Type.FILE);
      configuration.setLocalPath(projectHome);
      this.configuration.getProjectConfiguration().put(projectName, configuration);
      // TODO   configuration.setWorldview(readManifest(ret).getDefinedWorldview() != null);

      this.configuration
          .getWorkspaces()
          .computeIfAbsent(workspaceName, k -> new LinkedHashSet<>())
          .add(projectName);

      var storage = new FileProjectStorage(projectHome, projectName, this::handleWatchedChange);

      ProjectDescriptor descriptor = new ProjectDescriptor();
      descriptor.storage = storage;
      descriptor.manifest = readManifest(storage);
      descriptor.workspace = workspaceName;
      descriptor.name = projectName;
      descriptor.updateInterval = configuration.getSyncIntervalMinutes();
      projectDescriptors.put(projectName, descriptor);

      this.lastProjectUpdates.put(projectName, System.currentTimeMillis());

      saveConfiguration();

      // register in catalog
      createProjectData(projectName, workspaceName);

      return ret;
    }

    return null;
  }

  public void notifyNewWorkspace(ResourceInfo resourceInfo) {
    var workspace = new WorkspaceImpl();
    workspace.setUrn(resourceInfo.getUrn());
    workspace.setPrivileges(resourceInfo.getRights());
    workspace.setMetadata(resourceInfo.getMetadata());
    this.workspaces.put(resourceInfo.getUrn(), workspace);
    this.configuration.getWorkspaces().put(resourceInfo.getUrn(), new LinkedHashSet<>());
    this.saveConfiguration();
  }

  public List<String> dependents(String namespaceId) {
    var ret = new ArrayList<String>();
    for (var asset : _namespaceMap.values()) {
      if (!namespaceId.equals(asset.getUrn())
          && asset.importedNamespaces(false).contains(namespaceId)) {
        ret.add(asset.getUrn());
      }
    }
    for (var asset : _ontologyMap.values()) {
      if (!namespaceId.equals(asset.getUrn())
          && asset.importedNamespaces(false).contains(namespaceId)) {
        ret.add(asset.getUrn());
      }
    }
    for (var asset : _behaviorMap.values()) {
      if (!namespaceId.equals(asset.getUrn())
          && asset.importedNamespaces(false).contains(namespaceId)) {
        ret.add(asset.getUrn());
      }
    }
    return ret;
  }

  public synchronized ResourceSet resolveWorldview(String urn, Scope scope) {

    getWorldview();

    if (urn != null && urn.equals(_worldview.getUrn())) {

      ResourceSet ret = new ResourceSet();
      _ontologyOrder.forEach(
          ontology -> {
            var resource = new ResourceSet.Resource();
            resource.setResourceUrn(ontology.getUrn());
            resource.setResourceVersion(ontology.getVersion());
            resource.setServiceId(service.serviceId());
            resource.setKnowledgeClass(KlabAsset.KnowledgeClass.ONTOLOGY);
            resource.setLocal(service.isLocal());
            resource.setTimestamp(ontology.getLastUpdateTimestamp());
            ret.getOntologies().add(resource);
          });
      _observationStrategyDocuments.forEach(
          strategy -> {
            var resource = new ResourceSet.Resource();
            resource.setResourceUrn(strategy.getUrn());
            resource.setResourceVersion(strategy.getVersion());
            resource.setServiceId(service.serviceId());
            resource.setKnowledgeClass(KlabAsset.KnowledgeClass.ONTOLOGY);
            resource.setLocal(service.isLocal());
            resource.setTimestamp(strategy.getLastUpdateTimestamp());
            ret.getObservationStrategies().add(resource);
          });

      var result = new ResourceSet.Resource();
      result.setResourceUrn(urn);
      result.setResourceVersion(Version.CURRENT_VERSION);
      result.setServiceId(service.serviceId());
      result.setKnowledgeClass(KlabAsset.KnowledgeClass.WORLDVIEW);
      result.getMetadata().putAll(_worldview.getMetadata());
      result.setLocal(service.isLocal());
      result.setTimestamp(System.currentTimeMillis());

      ret.getResults().add(result);
      ret.getNotifications().addAll(_worldview.getNotifications());

      return ret;
    }
    return new ResourceSet()
        .withNotification(
            Notification.info("This service does not provide the " + urn + " worldview"));
  }

  public List<ResourceSet> createDocument(
      KlabDocument<?> document, Project project, UserScope scope) {
    if (document.getMetadata().containsKey(AuthoringSource.ID))
      return List.of(ResourceSet.empty(Notification.error("New document creation cannot select an existing authoring source")));
    var pd = projectDescriptors.get(project.getUrn());
    if (pd == null || !(pd.storage instanceof FileProjectStorage fileProjectStorage)) {
      return List.of(
          ResourceSet.empty(
              Notification.error(
                  "Project " + project + " is not handled by this service. Update ignored.")));
    }

    try {
      var documentType = ProjectStorage.ResourceType.classify(document);
      if (documentType == ProjectStorage.ResourceType.ONTOLOGY && !supportsProjectOntologies(project.getUrn())) {
        if (!Objects.equals(document.getUrn(), editedOntologyUrn(document.getSourceCode(), document.getUrn()))
            || rejectedOntologyAlreadyExists(project.getUrn(), document.getUrn()))
          return List.of(ResourceSet.empty(Notification.error("DUPLICATE_OR_MISMATCHED_ONTOLOGY_SOURCE: No new file was created")));
      }
      var docUrl = fileProjectStorage.create(document, scope);
      if (docUrl != null) {
        return handleFileChange(
            project.getUrn(), List.of(Triple.of(documentType, CRUDOperation.CREATE, docUrl)));
      }
    } catch (Exception e) {
      return List.of(ResourceSet.empty(Notification.error(e.getMessage(), e)));
    }

    return List.of();
  }

  private ObservationSyntax.StrategyDocument adaptStrategySyntax(
      ObservationDocument parsed, List<Notification> notifications) {
    if (!(parsed instanceof org.integratedmodelling.languages.observation.StrategyDocument)) {
      notifications.add(Notification.error(
          "Expected a strategies document; executable dataflow adaptation is not implemented"));
      return null;
    }
    return (ObservationSyntax.StrategyDocument) new ObservationSyntaxAdapter() {
      @Override protected void logWarning(ParsedObject target, EObject object,
          EStructuralFeature feature, String message) {
        notifications.add(makeNotification(target, object, feature, message, Notification.Level.Warning));
      }
      @Override protected void logError(ParsedObject target, EObject object,
          EStructuralFeature feature, String message) {
        notifications.add(makeNotification(target, object, feature, message, Notification.Level.Error));
      }
    }.adapt(parsed, languageValidationScope);
  }

  class StrategyParser extends Parser<ObservationDocument> {

    StrategyParser() {}

    private StrategyParser(ObservationStandaloneSetup setup) {
      super(setup::createInjector, setup::register);
    }

    @Inject ObservationGrammarAccess grammarAccess;

    public Collection<String> getKeywords() {
      return GrammarUtil.getAllKeywords(grammarAccess.getGrammar());
    }

    @Override
    public Version getVersion() {
      var version = grammarAccess.getClass().getPackage().getImplementationVersion();
      return version == null ? Version.CURRENT_VERSION : Version.create(version);
    }

    @Override
    protected Injector createInjector() {
      return new ObservationStandaloneSetup().createInjectorAndDoEMFRegistration();
    }

    @Override
    public String getLanguageId() {
      return GrammarUtil.getLanguageId(grammarAccess.getGrammar());
    }

    @Override
    public String getLanguageSimpleName() {
      return GrammarUtil.getSimpleName(grammarAccess.getGrammar());
    }

    /**
     * Parse a concept definition into its syntactic peer, which should be inspected for errors
     * before turning into semantics.
     *
     * @param strategyUrl
     * @return the parsed semantic expression, or null if the parser cannot make sense of it.
     */
    public ObservationSyntax.StrategyDocument parseStrategies(
        URL strategyUrl, String projectName, List<Notification> errors) {

      try (var input = strategyUrl.openStream()) {
        var result = parse(input, errors);

        if (!errors.isEmpty()) {
          for (var error : errors) {
            scope.error(
                "Observation strategy resource has errors: "
                    + strategyUrl
                    + " "
                    + error.getMessage()
                    + "@"
                    + error.getLexicalContext(),
                Klab.ErrorCode.RESOURCE_VALIDATION,
                Klab.ErrorContext.OBSERVATION_STRATEGY);
          }
          return null;
        }

        if (result instanceof ObservationDocument strategies) {
          var syntax = adaptStrategySyntax(strategies, errors);
          if (errors.stream().anyMatch(n -> n.getLevel().severity >= Notification.Level.Error.severity)) {
            scope.error("Observation strategy resource has adaptation errors: " + strategyUrl);
            return null;
          }
          return syntax;
        }
      } catch (IOException e) {
        scope.error(
            "Error loading observation strategy " + strategyUrl,
            Klab.ErrorCode.READ_FAILED,
            Klab.ErrorContext.OBSERVATION_STRATEGY);
      }
      return null;
    }
  }

  class BehaviorParser extends Parser<Behavior> {

    BehaviorParser() {}

    private BehaviorParser(KActorsStandaloneSetup setup) {
      super(setup::createInjector, setup::register);
    }

    @Override
    protected Injector createInjector() {
      return new KActorsStandaloneSetup().createInjectorAndDoEMFRegistration();
    }

    @Inject KActorsGrammarAccess grammarAccess;

    @Override
    public Version getVersion() {
      var version = grammarAccess.getClass().getPackage().getImplementationVersion();
      return version == null ? Version.CURRENT_VERSION : Version.create(version);
    }

    @Override
    public Collection<String> getKeywords() {
      return GrammarUtil.getAllKeywords(grammarAccess.getGrammar());
    }

    @Override
    public String getLanguageId() {
      return GrammarUtil.getLanguageId(grammarAccess.getGrammar());
    }

    @Override
    public String getLanguageSimpleName() {
      return GrammarUtil.getSimpleName(grammarAccess.getGrammar());
    }

    /**
     * Parse a concept definition into its syntactic peer, which should be inspected for errors
     * before turning into semantics.
     *
     * @param conceptDefinition
     * @return the parsed semantic expression, or null if the parser cannot make sense of it.
     */
    public BehaviorSyntax parseBehavior(String conceptDefinition) {
      var result =
          parser.parse(
              grammarAccess.getConceptExpressionRule(), new StringReader(conceptDefinition));
      var ret = result.getRootASTElement();
      if (ret instanceof Behavior parsed) {
        return new BehaviorSyntaxImpl(parsed, languageValidationScope) {

          List<String> errors = new ArrayList<>();

          @Override
          protected void logWarning(
              ParsedObject target, EObject object, EStructuralFeature feature, String message) {
            getNotifications()
                .add(
                    new Notification(
                        object,
                        new LanguageValidationScope.ValidationMessage(
                            message, -1, LanguageValidationScope.Level.WARNING)));
          }

          @Override
          protected void logError(
              ParsedObject target, EObject object, EStructuralFeature feature, String message) {
            getNotifications()
                .add(
                    new Notification(
                        object,
                        new LanguageValidationScope.ValidationMessage(
                            message, -1, LanguageValidationScope.Level.ERROR)));
          }
        };
      }
      return null;
    }
  }

  class ObservableParser extends Parser<ObservableSequence> {

    @Inject ObservableGrammarAccess grammarAccess;

    @Override
    protected Injector createInjector() {
      return new ObservableStandaloneSetup().createInjectorAndDoEMFRegistration();
    }

    @Override
    public Version getVersion() {
      var version = grammarAccess.getClass().getPackage().getImplementationVersion();
      return version == null ? Version.CURRENT_VERSION : Version.create(version);
    }

    @Override
    public Collection<String> getKeywords() {
      return GrammarUtil.getAllKeywords(grammarAccess.getGrammar());
    }

    @Override
    public String getLanguageId() {
      return GrammarUtil.getLanguageId(grammarAccess.getGrammar());
    }

    @Override
    public String getLanguageSimpleName() {
      return GrammarUtil.getSimpleName(grammarAccess.getGrammar());
    }

    /**
     * Parse a concept definition into its syntactic peer, which should be inspected for errors
     * before turning into semantics.
     *
     * @param conceptDefinition
     * @return the parsed semantic expression, or null if the parser cannot make sense of it.
     */
    public SemanticSyntax parseConcept(String conceptDefinition) {
      var result =
          parser.parse(
              grammarAccess.getConceptExpressionRule(), new StringReader(conceptDefinition));
      var ret = result.getRootASTElement();
      if (ret instanceof ConceptExpression) {
        return new SemanticSyntaxImpl(
            (ConceptExpression) ret, false, null, languageValidationScope) {

          List<String> errors = new ArrayList<>();

          @Override
          protected void logWarning(
              ParsedObject target, EObject object, EStructuralFeature feature, String message) {
            getNotifications()
                .add(
                    new Notification(
                        object,
                        new LanguageValidationScope.ValidationMessage(
                            message, -1, LanguageValidationScope.Level.WARNING)));
          }

          @Override
          protected void logError(
              ParsedObject target, EObject object, EStructuralFeature feature, String message) {
            getNotifications()
                .add(
                    new Notification(
                        object,
                        new LanguageValidationScope.ValidationMessage(
                            message, -1, LanguageValidationScope.Level.ERROR)));
          }
        };
      }
      return null;
    }

    /**
     * Parse an observable definition into its syntactic peer, which should be inspected for errors
     * before turning into semantics.
     *
     * @param observableDefinition
     * @return the parsed semantic expression, or null if the parser cannot make sense of it.
     */
    public ObservableSyntax parseObservable(String observableDefinition) {
      var result =
          parser.parse(
              grammarAccess.getObservableSemanticsRule(), new StringReader(observableDefinition));
      var ret = result.getRootASTElement();
      if (ret instanceof ObservableSemantics) {
        return new ObservableSyntaxImpl((ObservableSemantics) ret, languageValidationScope) {

          List<String> errors = new ArrayList<>();

          @Override
          protected void logWarning(
              ParsedObject target, EObject object, EStructuralFeature feature, String message) {
            getNotifications()
                .add(
                    new Notification(
                        object,
                        new LanguageValidationScope.ValidationMessage(
                            message, -1, LanguageValidationScope.Level.WARNING)));
          }

          @Override
          protected void logError(
              ParsedObject target, EObject object, EStructuralFeature feature, String message) {
            getNotifications()
                .add(
                    new Notification(
                        object,
                        new LanguageValidationScope.ValidationMessage(
                            message, -1, LanguageValidationScope.Level.ERROR)));
          }
        };
      }
      return null;
    }
  }

  static class OntologyParser extends Parser<Ontology> {

    OntologyParser() {}

    private OntologyParser(WorldviewStandaloneSetup setup) {
      super(setup::createInjector, setup::register);
    }
    @Inject WorldviewGrammarAccess grammarAccess;

    public Collection<String> getKeywords() {
      return GrammarUtil.getAllKeywords(grammarAccess.getGrammar());
    }

    @Override
    public Version getVersion() {
      var version = grammarAccess.getClass().getPackage().getImplementationVersion();
      return version == null ? Version.CURRENT_VERSION : Version.create(version);
    }

    @Override
    public String getLanguageId() {
      return GrammarUtil.getLanguageId(grammarAccess.getGrammar());
    }

    @Override
    public String getLanguageSimpleName() {
      return GrammarUtil.getSimpleName(grammarAccess.getGrammar());
    }

    @Override
    protected Injector createInjector() {
      return new WorldviewStandaloneSetup().createInjectorAndDoEMFRegistration();
    }
  }

  static class KimParser extends Parser<Model> {

    KimParser() {}

    private KimParser(KimStandaloneSetup setup) {
      super(setup::createInjector, setup::register);
    }
    @Inject KimGrammarAccess grammarAccess;

    public Collection<String> getKeywords() {
      return GrammarUtil.getAllKeywords(grammarAccess.getGrammar());
    }

    @Override
    public Version getVersion() {
      var version = grammarAccess.getClass().getPackage().getImplementationVersion();
      return version == null ? Version.CURRENT_VERSION : Version.create(version);
    }

    @Override
    public String getLanguageId() {
      return GrammarUtil.getLanguageId(grammarAccess.getGrammar());
    }

    @Override
    public String getLanguageSimpleName() {
      return GrammarUtil.getSimpleName(grammarAccess.getGrammar());
    }

    @Override
    protected Injector createInjector() {
      return new KimStandaloneSetup().createInjectorAndDoEMFRegistration();
    }
  }

  // All four dependent Xtext setups call ObservableStandaloneSetup.doSetup() first.
  // Register that prerequisite once, then give each language its own injector and EMF services.
  private final ObservableParser observableParser = new ObservableParser();
  private final StrategyParser strategyParser = new StrategyParser(new ObservationStandaloneSetup());
  private final BehaviorParser behaviorParser = new BehaviorParser(new KActorsStandaloneSetup());
  private final OntologyParser ontologyParser = new OntologyParser(new WorldviewStandaloneSetup());
  private final KimParser namespaceParser = new KimParser(new KimStandaloneSetup());

  private class ProjectDescriptor {
    String name;
    String workspace;
    ProjectStorage storage;
    Project externalProject;
    Project.Manifest manifest;
    int updateInterval;
  }

  private final Map<String, WorkspaceImpl> workspaces = new LinkedHashMap<>();
  private final Function<String, Project> externalProjectResolver;
  private final Map<String, ProjectDescriptor> projectDescriptors = new HashMap<>();
  private final Map<String, Project> projects = new LinkedHashMap<>();
  // all logging goes through here
  private final Scope scope;
  private ResourcesConfiguration configuration;
  private final Map<String, Long> lastProjectUpdates = new HashMap<>();
  private final List<Pair<String, Version>> unresolvedProjects = new ArrayList<>();
  private boolean reviewInventoryReady;
  private volatile BiConsumer<String, List<ResourceSet>> documentDeletionListener;
  private final ResourcesKBox resourcesKbox;

  // TODO fix the API - just pass the service, get options and scope from it like the kbox
  public WorkspaceManager(
      Scope scope,
      ServiceStartupOptions options,
      ResourcesProvider service,
      ResourcesKBox resourcesKbox,
      Function<String, Project> externalProjectResolver) {
    this.service = service;
    this.externalProjectResolver = externalProjectResolver;
    this.scope = scope;
    this.startupOptions = options;
    this.resourcesKbox = resourcesKbox;
    readConfiguration(options);
    if (!loadWorkspace()) reviewInventoryReady = false;
    scheduler.scheduleAtFixedRate(this::checkForProjectUpdates, 1, 1, TimeUnit.MINUTES);
  }

  private void checkForProjectUpdates() {

    synchronized (projectDescriptors) {
      for (var pd : projectDescriptors.values()) {
        // configured interval == 0 disables update
        if (pd.storage instanceof FileProjectStorage fpd
            && !fpd.isLocked()
            && pd.updateInterval > 0) {
          var now = System.currentTimeMillis();
          var timeToUpdate =
              lastProjectUpdates.containsKey(pd.name)
                  ? lastProjectUpdates.get(pd.name) + ((long) pd.updateInterval * 1000 * 60)
                  : now;
          if (timeToUpdate <= now) {
            Thread.ofVirtual().start(() -> checkForProjectUpdates(pd));
            lastProjectUpdates.put(pd.name, now);
          }
        }
      }
    }
  }

  private void checkForProjectUpdates(ProjectDescriptor projectDescriptor) {
    // TODO fetch changes and react as configured; if anything must be reloaded, lock the workspace
    scope.info(
        "TODO - Checking for updates in unlocked project "
            + projectDescriptor.name
            + ", "
            + "scheduled each "
            + projectDescriptor.updateInterval
            + " minutes");
  }

  private void readConfiguration(ServiceStartupOptions options) {

    File config = BaseService.getFileInConfigurationDirectory(options, "resources.yaml");
    if (config.exists() && config.length() > 0 && !options.isClean()) {
      try {
        this.configuration =
            org.integratedmodelling.common.utils.Utils.YAML.load(
                config, ResourcesConfiguration.class);
        reviewInventoryReady = true;
      } catch (Exception e) {
        Logging.INSTANCE.warn("Configuration file is being reset after corruption was detected");
        Utils.Files.deleteQuietly(config);
        this.configuration = new ResourcesConfiguration();
        this.configuration.setServiceId(UUID.randomUUID().toString());
        Utils.YAML.save(this.configuration, config);
      }
    } else {
      // make an empty config
      this.configuration = new ResourcesConfiguration();
      this.configuration.setServicePath("resources");
      //      this.configuration.setLocalResourcePath("local");
      //      this.configuration.setPublicResourcePath("public");
      this.configuration.setServiceId(UUID.randomUUID().toString());
      saveConfiguration();
    }

    // for the local client to know when the service is off
    service.setRuntimeLockfile(this.configuration.getServiceId());

    // clear existing caches (this must be reentrant and be callable again at any new import)
    projectDescriptors.clear();

    // build descriptors for all locally configured projects and workspaces

    for (var workspace : configuration.getWorkspaces().keySet()) {

      // ensure existing
      if (!this.workspaces.containsKey(workspace)) {
        var ws = new WorkspaceImpl();
        ws.setUrn(workspace);
        this.workspaces.put(workspace, ws);
      }

      // TODO must read all worldview providing projects first

      for (var projectName : configuration.getWorkspaces().get(workspace)) {

        var projectConfiguration = configuration.getProjectConfiguration().get(projectName);
        var storage =
            switch (projectConfiguration.getStorageType()) {
              case FILE ->
                  new FileProjectStorage(
                      projectConfiguration.getLocalPath(), projectName, this::handleWatchedChange);
              // TODO others
              default -> {
                scope.error(
                    "Project "
                        + projectName
                        + " cannot be loaded. Configuration is "
                        + "invalid"
                        + ".");
                yield null;
              }
            };

        // TODO put this outside the workspace loop after checking for worldviews and sorting
        if (storage != null) {

          ProjectDescriptor descriptor = new ProjectDescriptor();
          descriptor.storage = storage;
          descriptor.manifest = readManifest(storage);
          descriptor.workspace = workspace;
          descriptor.name = storage.getProjectName();
          descriptor.updateInterval = projectConfiguration.getSyncIntervalMinutes();
          projectDescriptors.put(storage.getProjectName(), descriptor);
        }
      }
    }
  }

  /**
   * Return all ontologies sorted in order of dependency. Automatically adapt the local ones from
   * their syntactic form. Project dependencies will ensure the consistency of the result; if any of
   * the ontologies is part of a missing project, return an empty list.
   *
   * @param worldviewOnly if true, only ontologies that are part of a project tagged as worldview
   *     will be returned
   * @return the fully consistent known worldview or an empty list
   */
  public List<KimOntology> getOntologies(boolean worldviewOnly) {

    if (_ontologyOrder == null) {

      _worldviewOntologies = new ArrayList<>();
      _ontologyOrder = new ArrayList<>();
      _ontologyMap = new HashMap<>();
      rejectedOntologies = new HashMap<>();

      this.languageValidationScope = new WorldviewValidationScope();

      Map<String, String> ontologyProjects = new HashMap<>();
      Map<String, Triple<Ontology, KimOntology, Boolean>> cache = new HashMap<>();
      Map<String, URL> urlCache = new HashMap<>();
      Map<String, Long> lastUpdates = new HashMap<>();
      Map<String, String> ontologySources = new HashMap<>();
      for (var pd : projectDescriptors.values()) {
        var isWorldview = pd.manifest.getDefinedWorldview() != null && !pd.manifest.getDefinedWorldview().isBlank();
        if (pd.externalProject != null) {
          for (var ontology : pd.externalProject.getOntologies()) {
            if (!isWorldview) {
              retainRejectedOntology(validateOntologyProject(invalidOntology(ontology.getUrn(), pd.name,
                  ontology.getSourceCode(), ontology.getLastUpdateTimestamp(), ontology.getNotifications())), null);
              continue;
            }
            if (cache.containsKey(ontology.getUrn())) {
              var previous = cache.get(ontology.getUrn());
              var duplicate = duplicateOntology(ontology.getUrn(), ontologyProjects.get(ontology.getUrn()),
                  ontologySources.get(ontology.getUrn()), lastUpdates.getOrDefault(ontology.getUrn(), 0L),
                  previous.getSecond(), invalidOntology(ontology.getUrn(), pd.name, ontology.getSourceCode(),
                      ontology.getLastUpdateTimestamp(), ontology.getNotifications()));
              cache.put(ontology.getUrn(), Triple.of(null, duplicate, previous.getThird() || isWorldview));
              continue;
            }
            var owned = isWorldview ? ontology : invalidOntology(ontology.getUrn(), pd.name,
                ontology.getSourceCode(), ontology.getLastUpdateTimestamp(), ontology.getNotifications());
            if (!isWorldview) validateOntologyProject(owned);
            cache.put(ontology.getUrn(), Triple.of(null, owned, isWorldview));
            ontologyProjects.put(ontology.getUrn(), pd.name);
            ontologySources.put(ontology.getUrn(), ontology.getSourceCode());
            lastUpdates.put(ontology.getUrn(), ontology.getLastUpdateTimestamp());
            // TODO add metadata to the ontology to signify it's remote, probably a URL
          }
        } else {
          for (var ontologyUrl : pd.storage.listResources(ProjectStorage.ResourceType.ONTOLOGY)) {

            var timestamp =
                ontologyUrl.getFile().isEmpty()
                    ? System.currentTimeMillis()
                    : new File(ontologyUrl.getFile()).lastModified();

            try (var input = ontologyUrl.openStream()) {
              var errors = new ArrayList<Notification>();
              var source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
              var parsed = ontologyParser.parse(new StringReader(source), errors);
              var storageUrn =
                  documentUrn(pd.name, ProjectStorage.ResourceType.ONTOLOGY, ontologyUrl);
              var ontologyUrn = storageUrn;
              try {
                if (parsed != null && parsed.getNamespace() != null) {
                  ontologyUrn = parsed.getNamespace().getName();
                }
              } catch (Throwable ignored) {
                // Use the file-derived URN below.
              }
              if (!isWorldview) {
                // Preserve bound parser diagnostics as well as the policy error (94da884b).
                retainRejectedOntology(validateOntologyProject(
                    invalidOntology(ontologyUrn, pd.name, source, timestamp, errors)), ontologyUrl);
                continue;
              }
              if (cache.containsKey(ontologyUrn)) {
                var previous = cache.get(ontologyUrn);
                var duplicate = duplicateOntology(ontologyUrn, ontologyProjects.get(ontologyUrn),
                    ontologySources.get(ontologyUrn), lastUpdates.getOrDefault(ontologyUrn, timestamp),
                    previous.getSecond(), invalidOntology(ontologyUrn, pd.name, source, timestamp, errors));
                cache.put(ontologyUrn, Triple.of(null, duplicate, previous.getThird() || isWorldview));
                continue; // An ambiguous identity must never select the last file or locator.
              }
              if (!errors.isEmpty()) {
                scope.error(
                    "Ontology resource has errors: " + ontologyUrl,
                    Klab.ErrorCode.RESOURCE_VALIDATION,
                    Klab.ErrorContext.ONTOLOGY);
                var invalid = invalidOntology(ontologyUrn, pd.name, source, timestamp, errors);
                cache.put(ontologyUrn, Triple.of(null, invalid, isWorldview));
              } else {
                cache.put(ontologyUrn, Triple.of(parsed, null, isWorldview));
              }
              urlCache.put(ontologyUrn, ontologyUrl);
              documentURLs.put(ontologyUrn, ontologyUrl);
              lastUpdates.put(ontologyUrn, timestamp);
              ontologyProjects.put(ontologyUrn, pd.name);
              ontologySources.put(ontologyUrn, source);
            } catch (IOException e) {
              // log error and return failure
              scope.error(
                  "Error loading ontology " + ontologyUrl,
                  Klab.ErrorCode.READ_FAILED,
                  Klab.ErrorContext.ONTOLOGY);
              //                            return Collections.emptyList();
            }
          }
        }
      }

      // we have the ontologies and there are no errors this far: now build the order and if
      // something is unresolved, log error and say goodbye
      Graph<String, DefaultEdge> dependencyGraph = new DefaultDirectedGraph<>(DefaultEdge.class);
      Map<String, KimOntology> ontologies = new HashMap<>();
      for (String ontologyId : cache.keySet()) {
        var od = cache.get(ontologyId);
        dependencyGraph.addVertex(ontologyId);
        if (od.getFirst() != null) {
          for (var imported : od.getFirst().getNamespace().getImported()) {
            dependencyGraph.addVertex(imported);
            dependencyGraph.addEdge(imported, ontologyId);
          }
        } else {
          for (var imported : od.getSecond().getImportedOntologies()) {
            dependencyGraph.addVertex(imported);
            dependencyGraph.addEdge(imported, ontologyId);
          }
        }
      }

      CycleDetector<String, DefaultEdge> cycleDetector = new CycleDetector<>(dependencyGraph);
      if (cycleDetector.detectCycles()) {
        scope.error(
            "Circular dependencies in ontology graph: cannot continue",
            Klab.ErrorCode.CIRCULAR_REFERENCES,
            Klab.ErrorContext.ONTOLOGY);
        return Collections.emptyList();
      }

      var declarations = new ConceptIndex();
      TopologicalOrderIterator<String, DefaultEdge> sort =
          new TopologicalOrderIterator<>(dependencyGraph);
      while (sort.hasNext()) {
        var ontologyId = sort.next();
        var od = cache.get(ontologyId);
        if (od == null) {
          scope.error(
              "Ontology "
                  + ontologyId
                  + " cannot be resolved either locally or "
                  + "through"
                  + " the network",
              Klab.ErrorCode.UNRESOLVED_REFERENCE,
              Klab.ErrorContext.ONTOLOGY);
          return Collections.emptyList();
        }
        AtomicBoolean errors = new AtomicBoolean(false);
        List<Notification> notifications = new ArrayList<>();
        var ontology = od.getSecond();
        if (ontology == null) {
          var syntax =
              new OntologySyntaxImpl(od.getFirst(), languageValidationScope) {

                @Override
                protected void logWarning(
                    ParsedObject target,
                    EObject object,
                    EStructuralFeature feature,
                    String message) {
                  notifications.add(
                      makeNotification(
                          target,
                          object,
                          feature,
                          message,
                          org.integratedmodelling.klab.api.services.runtime.Notification.Level
                              .Warning));
                }

                @Override
                protected void logError(
                    ParsedObject target,
                    EObject object,
                    EStructuralFeature feature,
                    String message) {
                  notifications.add(
                      makeNotification(
                          target,
                          object,
                          feature,
                          message,
                          org.integratedmodelling.klab.api.services.runtime.Notification.Level
                              .Error));
                  errors.set(true);
                }
              };
          ontology =
              LanguageAdapter.INSTANCE.adaptOntology(
                  syntax,
                  ontologyProjects.get(syntax.getName()),
                  notifications,
                  lastUpdates.get(syntax.getName()));
          preserveDocumentSource(ontology, od.getFirst());
          validateLoadedDocument(ontology, declarations);
          documentURLs.put(ontology.getUrn(), urlCache.get(ontology.getUrn()));
        }

        ontology = validateOntologyProject(ontology);
        if (errors.get()) {
          scope.error(
              "Logical errors in ontology " + ontologyId + ": cannot continue",
              Klab.ErrorCode.RESOURCE_VALIDATION,
              Klab.ErrorContext.ONTOLOGY);
          //                    return Collections.emptyList();
        }

        if (!ontology.isInactive()) {
          languageValidationScope.addNamespace(ontology);
        }

        this._ontologyOrder.add(ontology);
        this._ontologyMap.put(ontology.getUrn(), ontology);
        if (od.getThird()) {
          this._worldviewOntologies.add(ontology);
        }
      }
    }

    if (worldviewOnly) return _worldviewOntologies;
    var authoring = new ArrayList<KimOntology>(_ontologyOrder);
    if (rejectedOntologies != null) rejectedOntologies.entrySet().stream()
        .sorted(Map.Entry.comparingByKey()).forEach(project -> project.getValue().entrySet().stream()
            .sorted(Map.Entry.comparingByKey()).forEach(group ->
                group.getValue().forEach(rejected -> authoring.add(rejected.document()))));
    return authoring;
  }

  /**
   * Return all the namespaces in order of dependency. Resolution is internal like in {@link
   * #getOntologies(boolean)}.
   *
   * @return
   */
  public List<KimNamespace> getNamespaces() {

    if (_namespaceOrder == null) {
      _namespaceOrder = new ArrayList<>();
      _namespaceMap = new HashMap<>();

      Map<String, String> kimProjects = new HashMap<>();
      Map<String, Pair<Model, KimNamespace>> cache = new HashMap<>();
      Map<String, URL> urlCache = new HashMap<>();
      Map<String, Long> lastUpdates = new HashMap<>();
      for (var pd : projectDescriptors.values()) {
        if (pd.externalProject == null) {
          for (var namespaceUrl :
              pd.storage.listResources(ProjectStorage.ResourceType.MODEL_NAMESPACE)) {
            try (var input = namespaceUrl.openStream()) {
              var errors = new ArrayList<Notification>();
              var timestamp =
                  namespaceUrl.getFile().isEmpty()
                      ? System.currentTimeMillis()
                      : new File(namespaceUrl.getFile()).lastModified();
              var source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
              var parsed = namespaceParser.parse(new StringReader(source), errors);
              var storageUrn =
                  documentUrn(pd.name, ProjectStorage.ResourceType.MODEL_NAMESPACE, namespaceUrl);
              var namespaceUrn = storageUrn;
              try {
                if (parsed != null && parsed.getNamespace() != null) {
                  var name = parsed.getNamespace().getName();
                  if (name != null && !name.isBlank()) namespaceUrn = name;
                }
              } catch (Throwable ignored) {
                // Use the file-derived URN below.
              }
              if (!errors.isEmpty()) {
                scope.error(
                    "Namespace resource has errors: " + namespaceUrl,
                    Klab.ErrorCode.RESOURCE_VALIDATION,
                    Klab.ErrorContext.NAMESPACE);
                cache.put(
                    namespaceUrn,
                    Pair.of(
                        null, invalidNamespace(namespaceUrn, pd.name, source, timestamp, errors)));
              } else {
                cache.put(namespaceUrn, Pair.of(parsed, null));
              }

              urlCache.put(namespaceUrn, namespaceUrl);
              documentURLs.put(namespaceUrn, namespaceUrl);
              kimProjects.put(namespaceUrn, pd.name);
              lastUpdates.put(namespaceUrn, timestamp);
            } catch (IOException e) {
              // log error and return failure
              scope.error(
                  "Error loading namespace " + namespaceUrl,
                  Klab.ErrorCode.READ_FAILED,
                  Klab.ErrorContext.NAMESPACE);
              //                            return Collections.emptyList();
            }
          }
        }
      }

      // we have the ontologies and there are no errors this far: now build the order and if
      // something is unresolved, log error and say goodbye
      Graph<String, DefaultEdge> dependencyGraph = new DefaultDirectedGraph<>(DefaultEdge.class);
      Map<String, KimOntology> ontologies = new HashMap<>();
      for (String namespaceId : cache.keySet()) {
        var od = cache.get(namespaceId);
        dependencyGraph.addVertex(namespaceId);
        if (od.getFirst() != null) {
          for (var imported : od.getFirst().getNamespace().getImported()) {
            dependencyGraph.addVertex(imported.getName());
            dependencyGraph.addEdge(imported.getName(), namespaceId);
          }
        } else {
          for (var imported : od.getSecond().getImports().keySet()) {
            dependencyGraph.addVertex(imported);
            dependencyGraph.addEdge(imported, namespaceId);
          }
        }
      }

      CycleDetector<String, DefaultEdge> cycleDetector = new CycleDetector<>(dependencyGraph);
      if (cycleDetector.detectCycles()) {
        scope.error(
            "Circular dependencies in namespace graph: cannot continue",
            Klab.ErrorCode.CIRCULAR_REFERENCES,
            Klab.ErrorContext.NAMESPACE);
        return Collections.emptyList();
      }

      var declarations = new ConceptIndex();
      TopologicalOrderIterator<String, DefaultEdge> sort =
          new TopologicalOrderIterator<>(dependencyGraph);
      while (sort.hasNext()) {
        var namespaceId = sort.next();
        var od = cache.get(namespaceId);
        if (od == null) {
          scope.error(
              "Namespace "
                  + namespaceId
                  + " cannot be resolved either locally or "
                  + "through"
                  + " the network",
              Klab.ErrorCode.UNRESOLVED_REFERENCE,
              Klab.ErrorContext.ONTOLOGY);
          return Collections.emptyList();
        }
        AtomicBoolean errors = new AtomicBoolean(false);
        List<Notification> notifications = new ArrayList<>();
        var namespace = od.getSecond();
        if (namespace == null) {
          var syntax =
              new NamespaceSyntaxImpl(od.getFirst(), this.languageValidationScope) {

                @Override
                protected void logWarning(
                    ParsedObject target,
                    EObject object,
                    EStructuralFeature feature,
                    String message) {
                  notifications.add(
                      makeNotification(
                          target,
                          object,
                          feature,
                          message,
                          org.integratedmodelling.klab.api.services.runtime.Notification.Level
                              .Warning));
                }

                @Override
                protected void logError(
                    ParsedObject target,
                    EObject object,
                    EStructuralFeature feature,
                    String message) {
                  notifications.add(
                      makeNotification(
                          target,
                          object,
                          feature,
                          message,
                          org.integratedmodelling.klab.api.services.runtime.Notification.Level
                              .Error));
                  errors.set(true);
                }
              };
          namespace =
              LanguageAdapter.INSTANCE.adaptNamespace(
                  syntax,
                  kimProjects.get(syntax.getUrn()),
                  notifications,
                  lastUpdates.get(syntax.getUrn()));
          applyModelVisibility(namespace);
          preserveDocumentSource(namespace, od.getFirst());
          validateLoadedDocument(namespace, declarations);
          documentURLs.put(namespace.getUrn(), urlCache.get(namespace.getUrn()));
        }

        if (errors.get()) {
          scope.error(
              "Logical errors in namespace " + namespaceId + ": cannot continue",
              Klab.ErrorCode.RESOURCE_VALIDATION,
              Klab.ErrorContext.ONTOLOGY);
          //                    return Collections.emptyList();
        }

        this._namespaceOrder.add(namespace);
        this._namespaceMap.put(namespace.getUrn(), namespace);
      }
    }
    return _namespaceOrder;
  }

  public ResourcesConfiguration getConfiguration() {
    return this.configuration;
  }

  /** One short-lived inventory per cleanup. Never use a caller's filtered workspace view. */
  public synchronized Predicate<Flow> missingReviewTargets() {
    if (!reviewInventoryReady) return flow -> false;
    return missingWorkspaceTargets();
  }

  /** Also used for changes made during this session, including to newly created projects. */
  public synchronized Predicate<Flow> missingWorkspaceTargets() {
    if (loading.get()) return flow -> false;
    var known = new HashSet<>(projectDescriptors.keySet());
    configuration.getWorkspaces().values().forEach(known::addAll);
    unresolvedProjects.forEach(project -> known.add(project.getFirst()));
    var local = new HashMap<String, FileProjectStorage>();
    projectDescriptors.forEach((name, descriptor) -> {
      if (descriptor.storage instanceof FileProjectStorage storage) local.put(name, storage);
    });
    var loaded = new HashMap<>(projects);
    var documents = new HashMap<String, Set<WorkspaceReviewTarget>>();
    var checked = new HashMap<WorkspaceReviewTarget, Boolean>();
    return flow -> {
      var target = WorkspaceReviewTarget.of(flow);
      if (target == null) return false;
      if (!known.contains(target.project())) return true;
      if (target.type() == KlabAsset.KnowledgeClass.PROJECT) return false;
      var storage = local.get(target.project());
      var project = loaded.get(target.project());
      if (storage == null || project == null) return false;
      var index = documents.computeIfAbsent(target.project(), name -> {
        var result = new HashSet<WorkspaceReviewTarget>();
        for (var document : project.allDocuments()) {
          var type = KlabAsset.classify(document);
          result.add(new WorkspaceReviewTarget(name, type, document.getUrn(), null));
          if (AuthoringSource.id(document) != null)
            result.add(new WorkspaceReviewTarget(name, type, document.getUrn(), AuthoringSource.id(document)));
        }
        return result;
      });
      if (index.contains(target)) return false;
      return checked.computeIfAbsent(target, key -> {
        // A parse error or an unavailable checkout is not proof of deletion.
        var root = storage.getRootFolder().toPath();
        if (!java.nio.file.Files.isReadable(root.resolve("META-INF/manifest.json"))) return false;
        var path = key.source() == null
            ? ProjectStorage.getRelativeFilePath(key.urn(), key.type().getResourceType()) : key.source();
        var file = root.resolve(path).normalize();
        if (!file.startsWith(root) || !java.nio.file.Files.notExists(file)) return false;
        return !path.endsWith(".kactors")
            || java.nio.file.Files.notExists(root.resolve(path.substring(0, path.length() - 1)));
      });
    };
  }

  public List<KActorsBehavior> getBehaviors() {

    if (_behaviorOrder == null) {
      _behaviorOrder = new ArrayList<>();
      _behaviorMap = new HashMap<>();
      // TODO load them from all projects in dependency order, same as ontologies; fill in the URL
      //  cache and everything
      for (var projectName : projectDescriptors.keySet()) {

        var pd = projectDescriptors.get(projectName);

        if (pd.externalProject == null) {

          for (var behaviorUrl :
              pd.storage.listResources(
                  ProjectStorage.ResourceType.APPLICATION,
                  ProjectStorage.ResourceType.SCRIPT,
                  ProjectStorage.ResourceType.TESTCASE,
                  ProjectStorage.ResourceType.BEHAVIOR)) {

            var timestamp =
                behaviorUrl.getFile().isEmpty()
                    ? System.currentTimeMillis()
                    : new File(behaviorUrl.getFile()).lastModified();

            try (var input = behaviorUrl.openStream()) {

              var errors = new AtomicBoolean(false);
              var notams = new ArrayList<Notification>();
              var parsed = behaviorParser.parse(input, notams);

              if (!notams.isEmpty()) {
                scope.error(
                    "Observation strategy resource has errors: " + behaviorUrl,
                    Klab.ErrorCode.RESOURCE_VALIDATION,
                    Klab.ErrorContext.OBSERVATION_STRATEGY);
                //                                return Collections.emptyList();
              } else {

                List<Notification> notifications = new ArrayList<>();
                var syntax =
                    new BehaviorSyntaxImpl(parsed, this.languageValidationScope) {

                      @Override
                      protected void logWarning(
                          ParsedObject target,
                          EObject object,
                          EStructuralFeature feature,
                          String message) {
                        notifications.add(
                            makeNotification(
                                target,
                                object,
                                feature,
                                message,
                                org.integratedmodelling.klab.api.services.runtime.Notification.Level
                                    .Warning));
                      }

                      @Override
                      protected void logError(
                          ParsedObject target,
                          EObject object,
                          EStructuralFeature feature,
                          String message) {
                        notifications.add(
                            makeNotification(
                                target,
                                object,
                                feature,
                                message,
                                org.integratedmodelling.klab.api.services.runtime.Notification.Level
                                    .Error));
                        errors.set(true);
                      }
                    };

                if (!errors.get()) {
                  var document =
                      LanguageAdapter.INSTANCE.adaptBehavior(
                          syntax, projectName, notifications, timestamp);
                  validateSemanticAsset(document);
                  _behaviorOrder.add(document);
                  _behaviorMap.put(document.getUrn(), document);
                }
              }
            } catch (IOException e) {
              // log error and return failure
              scope.error(
                  "Error loading k.Actors behavior " + behaviorUrl,
                  //                  Klab.ErrorCode.READ_FAILED,
                  Klab.ErrorContext.BEHAVIOR);
            }
          }
        }
      }
    }
    return _behaviorOrder;
  }

  public List<KimObservationStrategyDocument> getStrategyDocuments() {

    if (_observationStrategyDocuments == null) {
      _observationStrategyDocuments = new ArrayList<>();
      _observationStrategyDocumentMap = new HashMap<>();
      var declarations = new ConceptIndex();

      for (var pd : projectDescriptors.values()) {
        if (pd.externalProject == null) {

          for (var strategyUrl : pd.storage.listResources(ProjectStorage.ResourceType.STRATEGY)) {
            try (var input = strategyUrl.openStream()) {

              var errors = new AtomicBoolean(false);
              var notams = new ArrayList<Notification>();
              var source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
              var parsed = strategyParser.parse(new StringReader(source), notams);
              var timestamp =
                  strategyUrl.getFile().isEmpty()
                      ? System.currentTimeMillis()
                      : new File(strategyUrl.getFile()).lastModified();
              var strategyUrn =
                  documentUrn(pd.name, ProjectStorage.ResourceType.STRATEGY, strategyUrl);
              try {
                if (parsed != null && parsed.getName() != null) {
                  strategyUrn = parsed.getName();
                }
              } catch (Throwable ignored) {
                // Use the file-derived URN below.
              }

              if (!notams.isEmpty()) {
                scope.error(
                    "Observation strategy resource has errors: " + strategyUrl,
                    Klab.ErrorCode.RESOURCE_VALIDATION,
                    Klab.ErrorContext.OBSERVATION_STRATEGY);
                var document = invalidStrategies(strategyUrn, pd.name, source, timestamp, notams);
                _observationStrategyDocuments.add(document);
                _observationStrategyDocumentMap.put(document.getUrn(), document);
                documentURLs.put(document.getUrn(), strategyUrl);
              } else {
                List<Notification> notifications = new ArrayList<>();
                var syntax =
                    adaptStrategySyntax(parsed, notifications);

                if (syntax != null && notifications.stream().noneMatch(n -> n.getLevel().severity >= Notification.Level.Error.severity)) {
                  var document =
                      LanguageAdapter.INSTANCE.adaptStrategies(
                          syntax, pd.name, notifications, timestamp);
                  validateLoadedDocument(document, declarations);
                  _observationStrategyDocuments.add(document);
                  _observationStrategyDocumentMap.put(document.getUrn(), document);
                  documentURLs.put(document.getUrn(), strategyUrl);
                } else {
                  var document =
                      invalidStrategies(strategyUrn, pd.name, source, timestamp, notifications);
                  _observationStrategyDocuments.add(document);
                  _observationStrategyDocumentMap.put(document.getUrn(), document);
                  documentURLs.put(document.getUrn(), strategyUrl);
                }
              }
            } catch (IOException e) {
              // log error and return failure
              scope.error(
                  "Error loading ontology " + strategyUrl,
                  Klab.ErrorCode.READ_FAILED,
                  Klab.ErrorContext.ONTOLOGY);
            }
          }
        }
      }
    }
    return _observationStrategyDocuments;
  }

  public List<String> getWorkspaceURNs() {
    return new ArrayList<>(workspaces.keySet());
  }

  /**
   * Create the project implementation with every namespace and manifest filled in. CAUTION this can
   * be a large object. The project must exist in a local workspace; if not, null will be returned
   * without error.
   *
   * @param projectId
   * @return the filled in project or null
   */
  public Project createProjectData(String projectId, String workspaceName) {

    ProjectImpl ret = null;
    var pdesc = projectDescriptors.get(projectId);
    if (pdesc != null && pdesc.storage != null) {

      ret = new ProjectImpl();
      ret.setUrn(projectId);
      // FIXME NPE on startup
//      ret.setServiceId(service.serviceId());

      // TODO improve metadata with service IDs, load time, stats, any info etc.
      // TODO should only add a file:/ URL if the project is local to the requester (check scope)
      ret.getMetadata().put(Metadata.RESOURCES_STORAGE_URL, pdesc.storage.getUrl());
      ret.setManifest(pdesc.manifest);
      ret.setSettings(ProjectSettingsIO.read(pdesc.storage));
      var projectInfo = resourcesKbox.getStatus(projectId, null);
      if (projectInfo != null && projectInfo.getRights() != null) {
        ret.getSettings().setPermissions(projectInfo.getRights().toString());
      }
      ret.getMetadata().putAll(projectMetadata(pdesc));

      for (KimOntology ontology : getOntologies(false)) {
        if (projectId.equals(ontology.getProjectName())) {
          ret.getOntologies().add(ontology);
        }
      }

      for (KimObservationStrategyDocument strategyDocument : getStrategyDocuments()) {
        if (projectId.equals(strategyDocument.getProjectName())) {
          ret.getObservationStrategies().add(strategyDocument);
        }
      }

      for (KimNamespace namespace : getNamespaces()) {
        if (projectId.equals(namespace.getProjectName())) {
          ret.getNamespaces().add(namespace);
        }
      }

      // TODO the rest

      for (KActorsBehavior behavior : getBehaviors()) {
        if (projectId.equals(behavior.getProjectName())) {

          switch (behavior.getBehaviorType()) {
            case KActorsBehavior.Type.SCRIPT:
              ret.getScripts().add(behavior);
              break;
            case KActorsBehavior.Type.APP:
              ret.getApps().add(behavior);
              break;
            case KActorsBehavior.Type.UNITTEST:
              ret.getTestCases().add(behavior);
              break;
            case KActorsBehavior.Type.BEHAVIOR:
            case KActorsBehavior.Type.TASK:
            case KActorsBehavior.Type.USER:
            case KActorsBehavior.Type.COMPONENT:
            case KActorsBehavior.Type.TRAIT:
            case KActorsBehavior.Type.LIBRARY:
              ret.getBehaviors().add(behavior);
              break;
          }
        }
      }

      this.projects.put(ret.getUrn(), ret);
      var project = ret;
      var workspace = getWorkspace(workspaceName);

      if (workspace.getProjects().stream().anyMatch(p -> p.getUrn().equals(project.getUrn()))) {
        workspace.setProjects(
            workspace.getProjects().stream()
                .map(p -> p.getUrn().equals(project.getUrn()) ? project : p)
                .collect(toList()));
      } else {
        workspace.getProjects().add(ret);
      }
    }

    return ret;
  }

  List<ObservationSyntax.StrategyDeclaration> getStrategies() {
    return null;
  }

  /**
   * Import a project from a URL into the given workspace and return the associated storage. Project
   * configuration and storage must not exist already. All project implications
   * in the workspace are resolved downstream.
   *
   * @param projectUrl
   * @param workspaceName
   * @return
   */
  public static String localImportProjectName(String projectUrl) {
    if (projectUrl.startsWith("file:")) {
      var source = Utils.URLs.getFileForURL(projectUrl);
      if (source != null && source.isDirectory()) return source.getName();
    }
    return Utils.URLs.getURLBaseName(projectUrl);
  }

  public ProjectStorage importProject(String projectUrl, String workspaceName) {

    String projectName = Utils.Git.isRemoteGitURL(projectUrl)
        ? Utils.Git.repositoryName(projectUrl) : localImportProjectName(projectUrl);
    var configuration = this.configuration.getProjectConfiguration().get(projectName);
    if (configuration != null) throw new IllegalStateException("Project already exists: " + projectName);

    ProjectStorage ret = null;

    try {

      if (Utils.Git.isRemoteGitURL(projectUrl)) {

        File workspace = BaseService.getConfigurationSubdirectory(startupOptions, "workspaces");
        File projectHome = new File(workspace + File.separator + projectName);

        if (projectHome.exists()) throw new IllegalStateException("Project already exists: " + projectName);

        projectName = Utils.Git.clone(projectUrl, workspace, false, scope);
        if (projectHome.exists()) {
          ret = new FileProjectStorage(projectHome, projectName, this::handleWatchedChange);
        }

      } else if (projectUrl.startsWith("http")) {

        /*
         * TODO
         *
         * Load from another service. These projects may be served as mirrors or just
         * kept to meet dependencies, according to the 'served' bit in the
         * configuration. The source of truth should remain the source code, hosted in a
         * single place (the remote service); mechanisms should be in place to store the
         * original server and check for changes and new versions.
         */

      } else if (projectUrl.startsWith("file:") || new File(projectUrl).isFile()) {

        var file = Utils.URLs.getFileForURL(projectUrl);
        if (file.isDirectory()) {
          ret = new FileProjectStorage(file, projectName, this::handleWatchedChange);
        } else if (Utils.Files.JAVA_ARCHIVE_EXTENSIONS.contains(
            Utils.Files.getFileExtension(file))) {
          projectName = org.integratedmodelling.klab.resources.ProjectArchiveIO.projectName(file.toPath());
          if (this.configuration.getProjectConfiguration().containsKey(projectName))
            throw new IllegalStateException("Project already exists: " + projectName);
          var directory = org.integratedmodelling.klab.resources.ProjectArchiveIO.importProject(
              file.toPath(), BaseService.getConfigurationSubdirectory(startupOptions, "workspaces").toPath());
          projectName = directory.getFileName().toString();
          ret = new FileProjectStorage(directory.toFile(), projectName, this::handleWatchedChange);
        }
      }
    } catch (Throwable t) {
      scope.error(t);
    } finally {
      //            service.setBusy(false);
    }

    /** (Re)Create configuration */
    if (ret != null) {

      configuration = new ResourcesConfiguration.ProjectConfiguration();
      configuration.setSourceUrl(ret instanceof FileProjectStorage fps && !Utils.Git.isRemoteGitURL(projectUrl)
          ? fps.getRootFolder().toURI().toString() : projectUrl);
      configuration.setWorkspaceName(workspaceName);
      configuration.setSyncIntervalMinutes(DEFAULT_GIT_SYNC_INTERVAL_MINUTES);
      configuration.setStorageType(ret.getType());
      /*
       * Default privileges are exclusive to the service, the API can be used to change them
       */
      configuration.setPrivileges(ResourcePrivileges.empty());
      if (ret instanceof FileProjectStorage fps) {
        configuration.setLocalPath(fps.getRootFolder());
      }
      this.configuration.getProjectConfiguration().put(ret.getProjectName(), configuration);
      configuration.setWorldview(readManifest(ret).getDefinedWorldview() != null);

      Set<String> projects = this.configuration.getWorkspaces().get(workspaceName);
      if (projects == null) {
        projects = new LinkedHashSet<>();
        this.configuration.getWorkspaces().put(workspaceName, projects);
      }

      projects.add(ret.getProjectName());

      if (!this.workspaces.containsKey(workspaceName)) {
        var ws = new WorkspaceImpl();
        ws.setUrn(workspaceName);
        this.workspaces.put(workspaceName, ws);
      }

      saveConfiguration();

      /*
      create project descriptor
       */
      ProjectDescriptor descriptor = new ProjectDescriptor();
      descriptor.storage = ret;
      descriptor.manifest = readManifest(ret);
      descriptor.workspace = workspaceName;
      descriptor.name = ret.getProjectName();
      descriptor.updateInterval = configuration.getSyncIntervalMinutes();
      projectDescriptors.put(ret.getProjectName(), descriptor);

      // review all dependencies and rebuild caches
      loadWorkspace();
    }

    return ret;
  }

  public Project loadProject(ProjectStorage storage, String workspaceName) {

    var configuration = this.configuration.getProjectConfiguration().get(storage.getProjectName());
    if (configuration == null) {
      throw new KlabResourceAccessException(
          "project configuration for " + storage.getProjectName() + " is missing");
    }
    return createProjectData(storage.getProjectName(), workspaceName);
  }

  /**
   * Either called automatically by the file watcher in {@link FileProjectStorage} or explicitly
   * invoked in synchronous CRUD operations on projects when the project is locked by the requesting
   * user.
   *
   * @param project
   * @param changes
   */
  public List<ResourceSet> handleFileChange(
      String project, List<Triple<ProjectStorage.ResourceType, CRUDOperation, URL>> changes) {
    return handleFileChange(project, changes, false);
  }

  void handleWatchedChange(
      String project, List<Triple<ProjectStorage.ResourceType, CRUDOperation, URL>> changes) {
    handleFileChange(project, changes, true);
  }

  private List<ResourceSet> handleFileChange(
      String project, List<Triple<ProjectStorage.ResourceType, CRUDOperation, URL>> changes,
      boolean watched) {
    var result = applyFileChanges(project, changes, watched);
    if (documentDeletionListener != null && result.stream().anyMatch(set ->
        org.integratedmodelling.common.utils.Utils.Resources.collectChanges(set).stream()
            .anyMatch(resource -> resource.getOperation() == CRUDOperation.DELETE))) {
      documentDeletionListener.accept(project, result);
    }
    return result;
  }

  public void setDocumentDeletionListener(BiConsumer<String, List<ResourceSet>> listener) {
    documentDeletionListener = listener;
  }

  // loadWorkspace owns this monitor through snapshot synchronization and ingestion.
  // A queued checkout notification can therefore arrive *after* loading is false.
  // Reconcile against the actual source and the document loaded for this project.
  private Triple<ProjectStorage.ResourceType, CRUDOperation, URL> reconcileWorldviewChange(
      String project, Triple<ProjectStorage.ResourceType, CRUDOperation, URL> change, boolean watched) {
    var type = change.getFirst();
    if ((type != ProjectStorage.ResourceType.ONTOLOGY && type != ProjectStorage.ResourceType.STRATEGY)
        || (!watched && change.getSecond() != CRUDOperation.DELETE)
        || change.getThird() == null || !"file".equals(change.getThird().getProtocol())) return change;
    var descriptor = projectDescriptors == null ? null : projectDescriptors.get(project);
    if (descriptor == null || !(descriptor.storage instanceof FileProjectStorage storage)) return change;
    var url = change.getThird();
    var urn = storage.getDocumentUrn(type, url);
    if (urn == null) return change;
    Map<String, ? extends KlabDocument<?>> index = type == ProjectStorage.ResourceType.ONTOLOGY
        ? _ontologyMap : _observationStrategyDocumentMap;
    KlabDocument<?> current = index == null ? null : index.get(urn);
    if (current != null && !project.equals(current.getProjectName())) {
      // Never remove another project's canonical entry for a duplicate name.
      if (change.getSecond() == CRUDOperation.DELETE) return null;
      return change;
    }
    var path = java.nio.file.Path.of(java.net.URI.create(url.toExternalForm()));
    if (java.nio.file.Files.notExists(path)) {
      if (!watched) return change;
      return current == null ? null : Triple.of(type, CRUDOperation.DELETE, url);
    }
    if (!java.nio.file.Files.isRegularFile(path)) return null;
    if (current == null) return Triple.of(type, CRUDOperation.CREATE, url);
    try {
      if (java.nio.file.Files.readString(path).equals(current.getSourceCode())) return null;
    } catch (IOException failure) {
      scope.error(failure);
      return null;
    }
    return Triple.of(type, CRUDOperation.UPDATE, url);
  }

  private synchronized List<ResourceSet> applyFileChanges(
      String project, List<Triple<ProjectStorage.ResourceType, CRUDOperation, URL>> changes,
      boolean watched) {

    if (loading.get()) {
      return Collections.emptyList();
    }
    try {
      return processFileChanges(project, changes, watched);
    } finally {
      loading.set(false);
    }
  }

  private List<ResourceSet> processFileChanges(
      String project, List<Triple<ProjectStorage.ResourceType, CRUDOperation, URL>> changes,
      boolean watched) {
    // File-watcher echoes must not turn a deferred save into automatic validation.
    changes = changes.stream().filter(change -> deferredDocuments == null || deferredDocuments.values().stream()
        .noneMatch(pending -> pending.project().equals(project)
            && pending.url().toExternalForm().equals(change.getThird().toExternalForm()))).toList();
    if (changes.isEmpty()) return List.of();
    var rejectedResults = new ArrayList<ResourceSet>();
    if (!supportsProjectOntologies(project)) {
      var rejectedChanges = changes.stream().filter(change -> change.getFirst() == ProjectStorage.ResourceType.ONTOLOGY).toList();
      if (!rejectedChanges.isEmpty()) rejectedResults.addAll(handleRejectedOntologyChanges(project, rejectedChanges));
      changes = changes.stream().filter(change -> change.getFirst() != ProjectStorage.ResourceType.ONTOLOGY).toList();
      if (changes.isEmpty()) return rejectedResults;
    }

    changes = changes.stream().map(change -> reconcileWorldviewChange(project, change, watched))
        .filter(Objects::nonNull).toList();
    if (changes.isEmpty()) return rejectedResults;

    /*
    populate the resource set changes in order of workspace affected
     */
    Map<String, ResourceSet> result = new LinkedHashMap<>();

    // this may or may not end up in the result set
    var worldviewChange = new ResourceSet();

    worldviewChange.setWorkspace(Worldview.WORLDVIEW_WORKSPACE_IDENTIFIER);
    worldviewChange.getServices().put(service.serviceId(), service.getUrl());
    var projectDescriptor = projectDescriptors.get(project);

    Set<String> affectedOntologies = new HashSet<>();
    Set<String> affectedNamespaces = new HashSet<>();
    Set<String> affectedBehaviors = new HashSet<>();
    Set<String> affectedStrategies = new HashSet<>();
    List<KlabDocument<?>> newAssets = new ArrayList<>();

    boolean mustRecomputeOrder = false;
    boolean settingsChanged = false;
    boolean manifestChanged = false;

    for (var change : changes) {

      if (projectDescriptor != null && (change.getFirst() == ProjectStorage.ResourceType.MANIFEST
          || change.getFirst() == ProjectStorage.ResourceType.PROJECT_SETTINGS)) {
        if (change.getFirst() == ProjectStorage.ResourceType.MANIFEST) {
          refreshManifest(projectDescriptor);
          manifestChanged = true;
        }
        settingsChanged = true;
        var settingsResult = result.computeIfAbsent(projectDescriptor.workspace, key -> new ResourceSet());
        settingsResult.setWorkspace(projectDescriptor.workspace);
        var updatedProject = new ResourceSet.Resource();
        updatedProject.setResourceUrn(project); updatedProject.setServiceId(service.serviceId());
        updatedProject.setKnowledgeClass(KlabAsset.KnowledgeClass.PROJECT);
        updatedProject.setOperation(CRUDOperation.UPDATE);
        settingsResult.getProjects().add(updatedProject);
        continue;
      }

      if (change.getSecond() == CRUDOperation.DELETE) {
        handleRepositoryDelete(project, change, result, worldviewChange);
        mustRecomputeOrder = true;
      } else if (change.getSecond() == CRUDOperation.CREATE) {

        // just a new asset, nothing should be affected, let this through
        KlabDocument<?> newAsset =
            switch (change.getFirst()) {
              case ONTOLOGY -> loadOntology(change.getThird(), project);
              case MODEL_NAMESPACE -> loadNamespace(change.getThird(), project);
              case BEHAVIOR, BEHAVIOR_COMPONENT, APPLICATION, SCRIPT, TESTCASE ->
                  loadBehavior(change.getThird(), project);
              case STRATEGY -> loadStrategy(change.getThird(), project);
              default -> null;
            };

        // TODO Add document to project. FileStorage should have added it to the repository if
        //  there's one
        if (newAsset != null) {
          switch (newAsset) {
            case KimNamespace ns -> replaceAndIndex(ns);
            case KActorsBehavior ns -> replaceAndIndex(ns);
            case KimObservationStrategyDocument strategy -> {
              replaceAndIndex(strategy);
              documentURLs.put(strategy.getUrn(), change.getThird());
            }
            case KimOntology ontology -> {
              replaceAndIndex(ontology);
              documentURLs.put(ontology.getUrn(), change.getThird());
              if (_worldviewOntologies.stream().noneMatch(o -> o.getUrn().equals(ontology.getUrn())))
                _worldviewOntologies.add(ontology);
              if (!ontology.isInactive()) languageValidationScope.addNamespace(ontology);
              mustRecomputeOrder = true;
            }
            default -> {}
          }
          newAssets.add(newAsset);
        }

      } else {

        /*
        figure out which asset is affected and load it
        */
        KlabDocument<?> newAsset =
            switch (change.getFirst()) {
              case ONTOLOGY -> loadOntology(change.getThird(), project);
              case MODEL_NAMESPACE -> loadNamespace(change.getThird(), project);
              case BEHAVIOR, BEHAVIOR_COMPONENT, APPLICATION, SCRIPT, TESTCASE ->
                  loadBehavior(change.getThird(), project);
              case STRATEGY -> loadStrategy(change.getThird(), project);
              default -> null;
            };

        if (newAsset != null) {

          newAssets.add(newAsset);

          KlabDocument<?> oldAsset =
              switch (newAsset) {
                case KimOntology ontology -> getOntology(project, ontology.getUrn());
                case KimNamespace namespace -> getNamespace(namespace.getUrn());
                case KActorsBehavior behavior -> getBehavior(behavior.getUrn());
                case KimObservationStrategyDocument strategy ->
                    getStrategyDocument(strategy.getUrn());
                default -> null;
              };

          if (oldAsset == null) {
            scope.error("Internal: cannot update a non-existing document: " + change.getSecond());
            return Collections.emptyList();
          }

          /*
          if the implicit or explicit import statements have changed, the full order of loading
          must be
          recomputed.
          */
          if (!mustRecomputeOrder) {
            mustRecomputeOrder =
                !newAsset.importedNamespaces(false).equals(oldAsset.importedNamespaces(false));
          }

          /*
          establish what needs to be reloaded and which workspaces are affected: dry run across
          ontologies (if the asset is an ontology), then strategies, namespaces and behaviors. First
          establish the affected ones and compile the result sets per workspace. Then send those and
          start the loading based on the collected metadata in the sets.
          */
          if (change.getFirst() == ProjectStorage.ResourceType.ONTOLOGY) {
            affectedOntologies.add(oldAsset.getUrn());
            for (var ontology : getOntologies(false)) {
              if (!Sets.intersection(affectedOntologies, ontology.importedNamespaces(false))
                  .isEmpty()) {
                affectedOntologies.add(ontology.getUrn());
              }
            }
          }

          if (change.getFirst() == ProjectStorage.ResourceType.ONTOLOGY
              || change.getFirst() == ProjectStorage.ResourceType.MODEL_NAMESPACE) {
            affectedNamespaces.addAll(affectedOntologies);
            affectedNamespaces.add(oldAsset.getUrn());
            for (var namespace : getNamespaces()) {
              if (!Sets.intersection(affectedNamespaces, namespace.importedNamespaces(false))
                  .isEmpty()) {
                affectedNamespaces.add(namespace.getUrn());
              }
            }
            affectedNamespaces.removeAll(affectedOntologies);
          }

          if (change.getFirst() == ProjectStorage.ResourceType.ONTOLOGY
              || change.getFirst() == ProjectStorage.ResourceType.MODEL_NAMESPACE
              || isBehaviorResource(change.getFirst())) {
            // same for strategies and behaviors
            affectedBehaviors.addAll(affectedOntologies);
            affectedBehaviors.add(oldAsset.getUrn());

            for (var behavior : getBehaviors()) {
              if (!Sets.intersection(affectedBehaviors, behavior.importedNamespaces(false))
                  .isEmpty()) {
                affectedBehaviors.add(behavior.getUrn());
              }
            }
            affectedBehaviors.removeAll(affectedOntologies);
          }

          if (change.getFirst() == ProjectStorage.ResourceType.STRATEGY) {
            affectedStrategies.addAll(affectedOntologies);
            affectedStrategies.add(oldAsset.getUrn());
            for (var strategies : getStrategyDocuments()) {
              if (!Sets.intersection(affectedStrategies, strategies.importedNamespaces(false))
                  .isEmpty()) {
                affectedStrategies.add(strategies.getUrn());
              }
            }
            affectedStrategies.removeAll(affectedOntologies);
          }
        } else {
          // TODO report failure
        }
      }
    }

    this.loading.set(true);

    /*
    make the actual change. For each modification: if
    it's the modified object, reset the corresponding concept descriptors in the language
    validator (if an ontology) or the kbox for the namespace. Then reload and substitute in the
    ontology, worldview and namespace arrays for the modified and the affected in the order
    specified by the resourcesets.
     */

    if (mustRecomputeOrder) {
      computeLoadOrder();
    }

    for (var newAsset : newAssets) {

      /*
      compile the ResourceSets based on the (possibly new) order
       */
      if (!affectedOntologies.isEmpty()) {
        for (var ontology : getOntologies(false)) {
          if (affectedOntologies.contains(ontology.getUrn())) {
            var descriptor = addToResultSet(ontology, Workspace.EXTERNAL_WORKSPACE_URN, result);
            if (_worldviewOntologies.stream()
                .anyMatch(ont -> newAsset.getUrn().equals(ont.getUrn()))) {
              worldviewChange.getOntologies().add(descriptor);
            }
          }
        }
      }

      if (!affectedNamespaces.isEmpty()) {
        for (var namespace : getNamespaces()) {
          if (affectedNamespaces.contains(namespace.getUrn())) {
            addToResultSet(namespace, Workspace.EXTERNAL_WORKSPACE_URN, result);
          }
        }
      }

      if (!affectedBehaviors.isEmpty()) {
        for (var behavior : getBehaviors()) {
          if (affectedBehaviors.contains(behavior.getUrn())) {
            addToResultSet(behavior, Workspace.EXTERNAL_WORKSPACE_URN, result);
          }
        }
      }

      if (!affectedStrategies.isEmpty()) {
        for (var strategies : getStrategyDocuments()) {
          if (affectedStrategies.contains(strategies.getUrn())) {
            var descriptor = addToResultSet(strategies, Workspace.EXTERNAL_WORKSPACE_URN, result);
            if (supportsProjectOntologies(strategies.getProjectName())) {
              worldviewChange.getObservationStrategies().add(descriptor);
            }
          }
        }
      }

      /*
      TODO reload all the affected namespaces from their source, including the language validator
        and kbox, using the
       possibly new order. External namespaces that depend on anything that has changed should
       probably cause a warning.
       */
      List<KlabDocument<?>> newDocuments = new ArrayList<>();

      for (KimOntology oldOntology : _ontologyOrder) {
        if (affectedOntologies.contains(oldOntology.getUrn())) {

          this.languageValidationScope.clearNamespace(oldOntology.getUrn());
          var newOntology =
              oldOntology.getUrn().equals(newAsset.getUrn())
                  ? newAsset
                  : loadOntology(
                      documentURLs.get(oldOntology.getUrn()), oldOntology.getProjectName());
          if (!newOntology.isInactive()) this.languageValidationScope.addNamespace((KimOntology) newOntology);
          newDocuments.add(newOntology);
        }
      }
      for (var oldNamespace : _namespaceOrder) {
        if (affectedNamespaces.contains(oldNamespace.getUrn())) {
          newDocuments.add(
              oldNamespace.getUrn().equals(newAsset.getUrn())
                  ? newAsset
                  : loadNamespace(
                      documentURLs.get(oldNamespace.getUrn()), oldNamespace.getProjectName()));
        }
      }
      for (var oldBehavior : _behaviorOrder) {
        if (affectedBehaviors.contains(oldBehavior.getUrn())) {
          newDocuments.add(
              oldBehavior.getUrn().equals(newAsset.getUrn())
                  ? newAsset
                  : loadBehavior(
                      documentURLs.get(oldBehavior.getUrn()), oldBehavior.getProjectName()));
        }
      }
      for (var oldStrategy : _observationStrategyDocuments) {
        if (affectedStrategies.contains(oldStrategy.getUrn())) {
          newDocuments.add(
              oldStrategy.getUrn().equals(newAsset.getUrn())
                  ? newAsset
                  : loadStrategy(
                      documentURLs.get(oldStrategy.getUrn()), oldStrategy.getProjectName()));
        }
      }

      for (var document : newDocuments) {
        switch (document) {
          case KimOntology ontology -> {
            if (_worldviewOntologies.stream().anyMatch(o -> newAsset.getUrn().equals(o.getUrn()))) {
              _worldviewOntologies =
                  _worldviewOntologies.stream()
                      .map(o -> o.getUrn().equals(document.getUrn()) ? ontology : o)
                      .collect(toList());
              if (_worldview != null) _worldview.setOntologies(_worldviewOntologies);
            }
            _ontologyOrder =
                _ontologyOrder.stream()
                    .map(o -> o.getUrn().equals(document.getUrn()) ? ontology : o)
                    .collect(toList());
            replaceAndIndex(ontology);
          }
          case KimNamespace namespace -> {
            _namespaceOrder =
                _namespaceOrder.stream()
                    .map(o -> o.getUrn().equals(document.getUrn()) ? namespace : o)
                    .collect(toList());
            replaceAndIndex(namespace);
          }
          case KActorsBehavior behavior -> {
            _behaviorOrder =
                _behaviorOrder.stream()
                    .map(o -> o.getUrn().equals(document.getUrn()) ? behavior : o)
                    .collect(toList());
            replaceAndIndex(behavior);
          }
          case KimObservationStrategyDocument strategies -> {
            _observationStrategyDocuments =
                _observationStrategyDocuments.stream()
                    .map(o -> o.getUrn().equals(document.getUrn()) ? strategies : o)
                    .collect(toList());
            _observationStrategyDocumentMap.put(strategies.getUrn(), strategies);
            if (_worldview != null) _worldview.setObservationStrategies(_observationStrategyDocuments);
          }
          default -> throw new KlabIllegalStateException("can't deal with " + document);
        }
      }

      if (!newDocuments.contains(newAsset)) {
        var created = addToResultSet(newAsset, Workspace.EXTERNAL_WORKSPACE_URN, result);
        created.setOperation(CRUDOperation.CREATE);
        if (newAsset instanceof KimOntology) worldviewChange.getOntologies().add(created);
        if (newAsset instanceof KimObservationStrategyDocument
            && supportsProjectOntologies(newAsset.getProjectName()))
          worldviewChange.getObservationStrategies().add(created);
      }
    }

    // A structural change can restore a previously missing import or change the root.
    // Rebuild the validated snapshot from canonical documents in dependency order.
    if (changes.stream().anyMatch(change ->
        (watched || change.getSecond() == CRUDOperation.CREATE)
            && (change.getFirst() == ProjectStorage.ResourceType.ONTOLOGY
                || change.getFirst() == ProjectStorage.ResourceType.STRATEGY))) {
      if (mustRecomputeOrder) {
        var names = _worldviewOntologies.stream().map(KimOntology::getUrn).collect(Collectors.toSet());
        _worldviewOntologies = _ontologyOrder.stream()
            .filter(ontology -> names.contains(ontology.getUrn())).collect(toList());
      }
      _worldview = null;
    }
    this.loading.set(false);

    if (manifestChanged) refreshWorldviewMembership();
    else if (settingsChanged) _worldview = null;
    if (projectDescriptor != null && projectDescriptor.workspace != null) {
      createProjectData(project, projectDescriptor.workspace);
    }

    var ret = new ArrayList<ResourceSet>();
    if (!worldviewChange.getOntologies().isEmpty()
        || !worldviewChange.getObservationStrategies().isEmpty()) {
      ret.add(worldviewChange);
    }
    ret.addAll(result.values());
    ret.addAll(rejectedResults);
    // Descriptors were collected in dependency order before reloading. Publish the final
    // validation snapshot, including an empty notification list when errors were corrected.
    for (var resourceSet : ret) {
      for (var resource : org.integratedmodelling.common.utils.Utils.Resources.collectChanges(resourceSet)) {
        if (resource.getOperation() == CRUDOperation.DELETE) {
          continue;
        }
        KlabDocument<?> document = switch (resource.getKnowledgeClass()) {
          case ONTOLOGY -> getOntology(resource.getProjectUrn(), resource.getResourceUrn());
          case NAMESPACE -> getNamespace(resource.getResourceUrn());
          case OBSERVATION_STRATEGY_DOCUMENT -> getStrategyDocument(resource.getResourceUrn());
          case BEHAVIOR, COMPONENT, APPLICATION, SCRIPT, TESTCASE -> getBehavior(resource.getResourceUrn());
          default -> null;
        };
        if (document != null) {
          refreshValidationSnapshot(resource, document);
        }
      }
    }
    if (projectDescriptor != null
        && projectDescriptor.storage instanceof FileProjectStorage fileProjectStorage) {
      addRepositoryState(ret, projectDescriptor, fileProjectStorage.getRepositoryState());
    }

    /*
    Report a ResourceSet per workspace affected. The listening end(s) will have to request the
    contents.
    */
    for (var resourceSet : ret) {
      scope.send(
          Message.MessageClass.ResourceLifecycle,
          Message.MessageType.WorkspaceChanged,
          resourceSet);
    }

    return ret;
  }

  private void replaceAndIndex(KimNamespace namespace) {
    _namespaceMap.put(namespace.getUrn(), namespace);
    if (_namespaceOrder != null
        && _namespaceOrder.stream()
            .noneMatch(existing -> existing.getUrn().equals(namespace.getUrn()))) {
      _namespaceOrder.add(namespace);
    }
  }

  private void replaceAndIndex(KActorsBehavior behavior) {
    // TODO index app and component metadata for queries
    _behaviorMap.put(behavior.getUrn(), behavior);
    if (_behaviorOrder != null
        && _behaviorOrder.stream()
            .noneMatch(existing -> existing.getUrn().equals(behavior.getUrn()))) {
      _behaviorOrder.add(behavior);
    }
  }

  /** File persistence stays project-owned; rejected edits never enter global dependency updates. */
  private List<ResourceSet> handleRejectedOntologyChanges(String project,
      List<Triple<ProjectStorage.ResourceType, CRUDOperation, URL>> changes) {
    getOntologies(false);
    var results = new LinkedHashMap<String, ResourceSet>();
    var affectedUrns = new LinkedHashSet<String>();
    for (var change : changes) {
      var previous = rejectedOntologies.getOrDefault(project, Map.of()).values().stream().flatMap(List::stream)
          .filter(record -> record.source() != null && record.source().toExternalForm().equals(change.getThird().toExternalForm()))
          .findFirst().orElse(null);
      if (previous != null) affectedUrns.add(previous.document().getUrn());
      if (change.getSecond() == CRUDOperation.DELETE) {
        var removed = removeRejectedOntologySource(project, change.getThird());
        if (removed == null) continue;
        var descriptor = addToResultSet(removed.document(), Workspace.EXTERNAL_WORKSPACE_URN, results);
        descriptor.setOperation(CRUDOperation.DELETE);
        refreshValidationSnapshot(descriptor, removed.document());
      } else {
        KimOntology document;
        if (previous == null) document = loadOntology(change.getThird(), project);
        else try (var input = change.getThird().openStream()) {
          document = readOntology(new String(input.readAllBytes(), StandardCharsets.UTF_8),
              new File(change.getThird().getFile()).lastModified(), project, previous.document().getUrn());
        } catch (IOException failure) { throw new KlabIOException(failure); }
        if (document == null) continue;
        retainRejectedOntology(document, change.getThird());
        affectedUrns.add(document.getUrn());
        var descriptor = addToResultSet(document, Workspace.EXTERNAL_WORKSPACE_URN, results);
        descriptor.setOperation(change.getSecond());
        refreshValidationSnapshot(descriptor, document);
      }
    }
    // Duplicate diagnostics may change on the other physical source too. Publish a full fresh
    // snapshot for each affected survivor, addressed by source rather than a shared semantic URN.
    for (var urn : affectedUrns) for (var record : rejectedOntologySources(project, urn)) {
      var document = record.document();
      boolean alreadyPublished = results.values().stream().flatMap(set -> set.getOntologies().stream())
          .anyMatch(resource -> AuthoringSource.matches(resource, document));
      if (!alreadyPublished) {
        var descriptor = addToResultSet(document, Workspace.EXTERNAL_WORKSPACE_URN, results);
        descriptor.setOperation(CRUDOperation.UPDATE);
        refreshValidationSnapshot(descriptor, document);
      }
    }
    var projectDescriptor = projectDescriptors.get(project);
    if (projectDescriptor != null && projectDescriptor.workspace != null) createProjectData(project, projectDescriptor.workspace);
    return new ArrayList<>(results.values());
  }

  private void replaceAndIndex(KimOntology ontology) {
    if (!supportsProjectOntologies(ontology.getProjectName()))
      throw new IllegalStateException("Rejected authoring ontology cannot enter the canonical index");
    // TODO index concept declarations for queries
    _ontologyMap.put(ontology.getUrn(), ontology);
    if (_ontologyOrder != null
        && _ontologyOrder.stream()
            .noneMatch(existing -> existing.getUrn().equals(ontology.getUrn()))) {
      _ontologyOrder.add(ontology);
    }
  }

  private void replaceAndIndex(KimObservationStrategyDocument strategies) {
    // TODO index concept declarations for queries
    _observationStrategyDocumentMap.put(strategies.getUrn(), strategies);
    if (_observationStrategyDocuments != null
        && _observationStrategyDocuments.stream()
            .noneMatch(existing -> existing.getUrn().equals(strategies.getUrn()))) {
      _observationStrategyDocuments.add(strategies);
    }
  }

  private void handleRepositoryDelete(
      String project,
      Triple<ProjectStorage.ResourceType, CRUDOperation, URL> change,
      Map<String, ResourceSet> result,
      ResourceSet worldviewChange) {

    var projectDescriptor = projectDescriptors.get(project);
    String documentUrn = null;
    if (projectDescriptor != null
        && projectDescriptor.storage instanceof FileProjectStorage fileProjectStorage
        && change.getThird() != null) {
      documentUrn = fileProjectStorage.getDocumentUrn(change.getFirst(), change.getThird());
    }

    ResourceSet resourceSet =
        resourceSetForWorkspace(
            projectDescriptor == null
                ? getWorkspaceForProject(project)
                : projectDescriptor.workspace,
            result);

    if (documentUrn == null) {
      resourceSet
          .getNotifications()
          .add(Notification.warning("Deleted repository path could not be mapped to a document"));
      return;
    }
    final String deletedUrn = documentUrn;

    KlabDocument<?> previous =
        switch (change.getFirst()) {
          case ONTOLOGY -> _ontologyMap.remove(deletedUrn);
          case MODEL_NAMESPACE -> _namespaceMap.remove(deletedUrn);
          case BEHAVIOR, BEHAVIOR_COMPONENT, SCRIPT, TESTCASE, APPLICATION ->
              _behaviorMap.remove(deletedUrn);
          case STRATEGY -> _observationStrategyDocumentMap.remove(deletedUrn);
          default -> null;
        };

    _ontologyOrder =
        _ontologyOrder.stream().filter(o -> !o.getUrn().equals(deletedUrn)).collect(toList());
    _namespaceOrder =
        _namespaceOrder.stream().filter(o -> !o.getUrn().equals(deletedUrn)).collect(toList());
    _behaviorOrder =
        _behaviorOrder.stream().filter(o -> !o.getUrn().equals(deletedUrn)).collect(toList());
    _observationStrategyDocuments =
        _observationStrategyDocuments.stream()
            .filter(o -> !o.getUrn().equals(deletedUrn))
            .collect(toList());
    documentURLs.remove(deletedUrn);

    if (change.getFirst() == ProjectStorage.ResourceType.ONTOLOGY) {
      if (previous != null && languageValidationScope != null) languageValidationScope.clearNamespace(deletedUrn);
      boolean worldviewOntology =
          _worldviewOntologies.stream().anyMatch(o -> o.getUrn().equals(deletedUrn));
      _worldviewOntologies =
          _worldviewOntologies.stream()
              .filter(o -> !o.getUrn().equals(deletedUrn))
              .collect(toList());
      if (_worldview != null) {
        _worldview.setOntologies(_worldviewOntologies);
      }
      if (worldviewOntology) {
        addDeletedResource(
            worldviewChange, deletedUrn, project, previous, KlabAsset.KnowledgeClass.ONTOLOGY);
      }
    } else if (change.getFirst() == ProjectStorage.ResourceType.STRATEGY && _worldview != null) {
      _worldview.setObservationStrategies(_observationStrategyDocuments);
    }

    if (previous == null) {
      resourceSet
          .getNotifications()
          .add(Notification.warning("Deleted document " + deletedUrn + " was not loaded"));
    }

    addDeletedResource(
        resourceSet,
        deletedUrn,
        project,
        previous,
        knowledgeClassForResourceType(change.getFirst()));
  }

  private ResourceSet resourceSetForWorkspace(String workspace, Map<String, ResourceSet> result) {
    if (workspace == null) {
      workspace = Workspace.EXTERNAL_WORKSPACE_URN;
    }
    ResourceSet resourceSet = result.get(workspace);
    if (resourceSet == null) {
      resourceSet = new ResourceSet();
      resourceSet.setWorkspace(workspace);
      resourceSet.getServices().put(service.serviceId(), service.getUrl());
      result.put(workspace, resourceSet);
    }
    return resourceSet;
  }

  private void addDeletedResource(
      ResourceSet resourceSet,
      String documentUrn,
      String project,
      KlabDocument<?> previous,
      KlabAsset.KnowledgeClass knowledgeClass) {

    var resource =
        new ResourceSet.Resource(
            CRUDOperation.DELETE,
            service.serviceId(),
            documentUrn,
            project,
            previous == null ? Version.EMPTY_VERSION : previous.getVersion(),
            knowledgeClass,
            previous == null ? System.currentTimeMillis() : previous.getLastUpdateTimestamp(),
            false);
    resource.setLocal(service.isLocal());

    switch (knowledgeClass) {
      case NAMESPACE -> resourceSet.getNamespaces().add(resource);
      case BEHAVIOR, COMPONENT, SCRIPT, TESTCASE, APPLICATION ->
          resourceSet.getBehaviors().add(resource);
      case ONTOLOGY -> resourceSet.getOntologies().add(resource);
      case OBSERVATION_STRATEGY_DOCUMENT -> resourceSet.getObservationStrategies().add(resource);
      default -> resourceSet.getResources().add(resource);
    }
  }

  private KlabAsset.KnowledgeClass knowledgeClassForResourceType(
      ProjectStorage.ResourceType resourceType) {
    return switch (resourceType) {
      case ONTOLOGY -> KlabAsset.KnowledgeClass.ONTOLOGY;
      case MODEL_NAMESPACE -> KlabAsset.KnowledgeClass.NAMESPACE;
      case BEHAVIOR, BEHAVIOR_COMPONENT -> KlabAsset.KnowledgeClass.BEHAVIOR;
      case SCRIPT -> KlabAsset.KnowledgeClass.SCRIPT;
      case TESTCASE -> KlabAsset.KnowledgeClass.TESTCASE;
      case APPLICATION -> KlabAsset.KnowledgeClass.APPLICATION;
      case STRATEGY -> KlabAsset.KnowledgeClass.OBSERVATION_STRATEGY_DOCUMENT;
      default -> KlabAsset.KnowledgeClass.RESOURCE;
    };
  }

  private boolean isBehaviorResource(ProjectStorage.ResourceType resourceType) {
    return resourceType == ProjectStorage.ResourceType.BEHAVIOR
        || resourceType == ProjectStorage.ResourceType.BEHAVIOR_COMPONENT
        || resourceType == ProjectStorage.ResourceType.APPLICATION
        || resourceType == ProjectStorage.ResourceType.SCRIPT
        || resourceType == ProjectStorage.ResourceType.TESTCASE;
  }

  /**
   * Add the document info to the result set that corresponds to the passed workspace in the passed
   * result map, creating whatever is needed. If the external workspace name is given, use that for
   * an external document, otherwise skip it.
   *
   * @param asset
   * @param result
   */
  static void refreshValidationSnapshot(ResourceSet.Resource resource, KlabDocument<?> document) {
    resource.setResourceVersion(document.getVersion());
    for (var key : List.of(AuthoringSource.ID, AuthoringSource.VERSION)) {
      var value = document.getMetadata().get(key);
      if (value != null) resource.getMetadata().put(key, value);
    }
    resource.getNotifications().clear();
    resource.getNotifications().addAll(Notification.distinctOccurrences(document.getNotifications()));
    if (DocumentValidationTrace.enabled())
      DocumentValidationTrace.resources(
          resource,
          document);
  }

  /** Refresh catalog-owned values without replacing project membership or writing configuration. */
  public synchronized void refreshWorkspaceSettings(ResourceInfo info) {
    var workspace = workspaces.get(info.getUrn());
    if (workspace != null) {
      workspace.setMetadata(Metadata.create(info.getMetadata()));
      workspace.setPrivileges(info.getRights());
      workspace.setServiceId(info.getServiceId());
    }
  }

  private ResourceSet.Resource addToResultSet(
      KlabDocument<?> asset, String externalWorkspaceId, Map<String, ResourceSet> result) {

    String workspace = getWorkspaceForProject(asset.getProjectName());
    ResourceSet.Resource resource = null;
    if (workspace == null) workspace = externalWorkspaceId;

    if (workspace != null) {

      ResourceSet resourceSet = result.get(workspace);
      if (resourceSet == null) {
        resourceSet = new ResourceSet();
        resourceSet.setWorkspace(workspace);
        resourceSet.getServices().put(service.serviceId(), service.getUrl());
        result.put(workspace, resourceSet);
      }

      resource = new ResourceSet.Resource();
      resource.setResourceUrn(asset.getUrn());
      for (var key : List.of(AuthoringSource.ID, AuthoringSource.VERSION)) {
        var value = asset.getMetadata().get(key);
        if (value != null) resource.getMetadata().put(key, value);
      }
      resource.setResourceVersion(asset.getVersion());
      resource.setServiceId(service.serviceId());
      resource.setKnowledgeClass(KlabAsset.classify(asset));
      resource.getNotifications().addAll(asset.getNotifications());
      resource.setProjectUrn(asset.getProjectName());
      resource.setLocal(service.isLocal());
      if (resourceSet.getServices().containsKey(service.serviceId())) {
        resourceSet.getServices().put(service.serviceId(), service.getUrl());
      }

      /*
       * Must check because a previous change may already have added this dependency
       */
      var identity = AuthoringSource.id(asset);
      boolean contained = identity == null ? Utils.Resources.contains(resourceSet, resource)
          : resourceSet.getOntologies().stream().anyMatch(existing -> AuthoringSource.matches(existing, asset));
      if (!contained) {
        switch (resource.getKnowledgeClass()) {
          case RESOURCE -> {
            // TODO
          }
          case NAMESPACE -> {
            resourceSet.getNamespaces().add(resource);
          }
          case BEHAVIOR, COMPONENT, SCRIPT, TESTCASE, APPLICATION -> {
            resourceSet.getBehaviors().add(resource);
          }
          case ONTOLOGY -> {
            resourceSet.getOntologies().add(resource);
          }
          case OBSERVATION_STRATEGY_DOCUMENT -> {
            resourceSet.getObservationStrategies().add(resource);
          }
        }
      }

      //            resourceSet.getResources().add(resource);

    }

    return resource;
  }

  /**
   * Recompute from scratch the order of all known ontologies, namespaces, behaviors, strategies and
   * projects
   */
  private void computeLoadOrder() {
    sortDocuments(_ontologyOrder, Klab.ErrorContext.ONTOLOGY);
    sortDocuments(_namespaceOrder, Klab.ErrorContext.NAMESPACE);
    sortDocuments(_behaviorOrder, Klab.ErrorContext.BEHAVIOR);
  }

  private <T extends KlabDocument<?>> void sortDocuments(
      List<T> documents, Klab.ErrorContext errorContext) {

    Graph<String, DefaultEdge> dependencyGraph = new DefaultDirectedGraph<>(DefaultEdge.class);
    Map<String, T> documentMap = new HashMap<>();
    for (var document : documents) {
      documentMap.put(document.getUrn(), document);
      dependencyGraph.addVertex(document.getUrn());
      for (var imported : document.importedNamespaces(true)) {
        dependencyGraph.addVertex(imported);
        dependencyGraph.addEdge(imported, document.getUrn());
      }
    }

    CycleDetector<String, DefaultEdge> cycleDetector = new CycleDetector<>(dependencyGraph);
    if (cycleDetector.detectCycles()) {
      scope.error(
          "Circular dependencies in workspace: cannot continue. Cyclic dependencies "
              + "affect "
              + cycleDetector.findCycles(),
          Klab.ErrorCode.CIRCULAR_REFERENCES,
          errorContext);
      return;
    }

    // finish building the ontologies in the given order using a new language validator
    documents.clear();
    TopologicalOrderIterator<String, DefaultEdge> sort =
        new TopologicalOrderIterator<>(dependencyGraph);
    while (sort.hasNext()) {
      // Imports can be supplied by a different project or genuinely unresolved.
      // Keep the import on its owner for validation, never add a null document.
      var document = documentMap.get(sort.next());
      if (document != null) documents.add(document);
    }
  }

  /**
   * Return the nzme of the local workspace that hosts the passed project, or null.
   *
   * @param projectName
   * @return
   */
  public String getWorkspaceForProject(String projectName) {
    var pd = projectDescriptors.get(projectName);
    return pd == null ? null : pd.workspace;
  }

  public KimOntology getOntology(String urn) {
    var selectedSource = AuthoringSource.decode(urn);
    if (selectedSource != null) {
      if (!Objects.equals(selectedSource.service(), service.serviceId())) return null;
      getOntologies(false);
      var candidates = rejectedOntologies.getOrDefault(selectedSource.project(), Map.of()).values().stream()
          .flatMap(List::stream).filter(record -> Objects.equals(AuthoringSource.id(record.document()), selectedSource.id())).toList();
      if (candidates.size() != 1) return null;
      var document = candidates.getFirst().document();
      if (!Objects.equals(document.getUrn(), selectedSource.urn())) return null;
      return selectedSource.version().isEmpty() || Objects.equals(selectedSource.version(), document.getMetadata().get(AuthoringSource.VERSION))
          ? updateStatus(document) : null;
    }
    if (urn != null && urn.contains("/")) {
      var coordinates = urn.split("/", -1);
      if (coordinates.length < 2 || coordinates.length > 3) return null;
      var project = coordinates[coordinates.length - 2];
      if (coordinates.length == 3 && !Objects.equals(coordinates[0], getWorkspaceForProject(project))) return null;
      return getOntology(project, coordinates[coordinates.length - 1]);
    }
    getOntologies(false);
    var canonical = _ontologyMap.get(urn);
    if (canonical != null) return updateStatus(canonical);
    var candidates = rejectedOntologies == null ? List.<RejectedOntology>of()
        : rejectedOntologies.values().stream().flatMap(project -> project.getOrDefault(urn, List.of()).stream()).toList();
    return candidates.size() == 1 ? updateStatus(candidates.getFirst().document()) : null;
  }

  /** Project-qualified authoring lookup cannot resolve a different project's canonical ontology. */
  public KimOntology getOntology(String project, String urn) {
    getOntologies(false);
    var canonical = _ontologyMap.get(urn);
    if (project == null) return updateStatus(canonical);
    if (canonical != null && Objects.equals(project, canonical.getProjectName())) return updateStatus(canonical);
    var candidates = rejectedOntologySources(project, urn);
    return candidates.size() == 1 ? updateStatus(candidates.getFirst().document()) : null;
  }

  private boolean supportsProjectOntologies(String project) {
    var descriptor = projectDescriptors == null ? null : projectDescriptors.get(project);
    return descriptor == null || descriptor.manifest == null
        || org.integratedmodelling.klab.api.services.reasoner.objects.OntologyProjectPolicy.definesWorldview(descriptor.manifest);
  }

  private String sourceVersion(URL source, String text) {
    try {
      var attributes = java.nio.file.Files.readAttributes(java.nio.file.Path.of(source.toURI()),
          java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
      return org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest.sourceHash(
          text + "\0" + attributes.fileKey() + "\0" + attributes.creationTime() + "\0" + attributes.lastModifiedTime());
    } catch (java.io.IOException | java.net.URISyntaxException failure) { throw new IllegalArgumentException("Cannot verify source version",failure); }
  }

  private RejectedOntology requireRejectedOntologySource(String project, String urn, FileProjectStorage storage) {
    getOntologies(false);
    var selector = AuthoringSource.decode(urn);
    if (selector != null && (!Objects.equals(selector.project(), project) || !Objects.equals(selector.service(), service.serviceId())))
      throw new IllegalArgumentException("FOREIGN_ONTOLOGY_SOURCE: Source belongs to another project");
    var candidates = selector == null ? rejectedOntologySources(project, urn)
        : rejectedOntologies.getOrDefault(project, Map.of()).values().stream().flatMap(List::stream)
            .filter(record -> Objects.equals(AuthoringSource.id(record.document()), selector.id())).toList();
    if (candidates.size() > 1)
      throw new IllegalArgumentException("DUPLICATE_ONTOLOGY_URN: No unique physical source for project '" + project + "' ontology '" + urn + "'");
    if (candidates.isEmpty() || candidates.getFirst().source() == null)
      throw new IllegalArgumentException("MISSING_ONTOLOGY_SOURCE: No project-owned physical source for '" + project + "/" + urn + "'");
    var selected = candidates.getFirst();
    if (selector != null && !Objects.equals(selector.urn(), selected.document().getUrn()))
      throw new IllegalArgumentException("ONTOLOGY_SOURCE_CHANGED: Source declaration changed; reload before editing");
    if (selector != null && (selector.version().isBlank()
        || !Objects.equals(selector.version(), selected.document().getMetadata().get(AuthoringSource.VERSION))))
      throw new IllegalArgumentException("ONTOLOGY_SOURCE_CHANGED: Source version is stale; reload before editing");
    var current = storage.readExistingOntologySource(selected.source());
    if (!Objects.equals(current, selected.document().getSourceCode())
        || !Objects.equals(sourceVersion(selected.source(), current), selected.document().getMetadata().get(AuthoringSource.VERSION)))
      throw new IllegalArgumentException("ONTOLOGY_SOURCE_CHANGED: Physical source changed; reload the project before editing");
    return selected;
  }

  private String editedOntologyUrn(String source, String fallback) {
    if (source == null) throw new IllegalArgumentException("Ontology source is missing");
    try {
      var parsed = ontologyParser.parse(new StringReader(source), new ArrayList<Notification>());
      if (parsed != null && parsed.getNamespace() != null && parsed.getNamespace().getName() != null
          && !parsed.getNamespace().getName().isBlank()) return parsed.getNamespace().getName();
    } catch (RuntimeException ignored) { /* Persist malformed source under its retained identity. */ }
    return fallback;
  }

  private List<ResourceSet> updateRejectedOntologyDocument(String project, String urn, String content, FileProjectStorage storage) {
    try {
      var selected = requireRejectedOntologySource(project, urn, storage);
      var updatedUrn = editedOntologyUrn(content, selected.document().getUrn());
      if (!selected.document().getUrn().equals(updatedUrn) && !rejectedOntologySources(project, updatedUrn).isEmpty())
        throw new IllegalArgumentException("DUPLICATE_ONTOLOGY_URN: Rename would collide with another retained source; no file changed");
      storage.writeExistingOntologySource(selected.source(), content);
      // Source-aware logical renames update one stable physical document without moving its file.
      return handleRejectedOntologyChanges(project,
          List.of(Triple.of(ProjectStorage.ResourceType.ONTOLOGY, CRUDOperation.UPDATE, selected.source())));
    } catch (RuntimeException failure) { return List.of(ResourceSet.empty(Notification.error(failure.getMessage()))); }
  }

  private List<ResourceSet> deleteRejectedOntologyDocument(String project, String urn, FileProjectStorage storage) {
    try {
      var selected = requireRejectedOntologySource(project, urn, storage);
      storage.deleteExistingOntologySource(selected.source());
      return handleRejectedOntologyChanges(project,
          List.of(Triple.of(ProjectStorage.ResourceType.ONTOLOGY, CRUDOperation.DELETE, selected.source())));
    } catch (RuntimeException failure) { return List.of(ResourceSet.empty(Notification.error(failure.getMessage()))); }
  }

  private boolean rejectedOntologyAlreadyExists(String project, String urn) {
    getOntologies(false); return !rejectedOntologySources(project, urn).isEmpty();
  }

  private List<RejectedOntology> rejectedOntologySources(String project, String urn) {
    return rejectedOntologies == null ? List.of()
        : rejectedOntologies.getOrDefault(project, Map.of()).getOrDefault(urn, List.of());
  }

  private void retainRejectedOntology(KimOntology document, URL source) {
    if (source != null) {
      var descriptor = projectDescriptors.get(document.getProjectName());
      if (descriptor != null && descriptor.storage instanceof FileProjectStorage storage) {
        try {
          var root = storage.getRootFolder().toPath().toAbsolutePath().normalize();
          var file = java.nio.file.Path.of(source.toURI()).toAbsolutePath().normalize();
          if (file.startsWith(root.resolve("src"))) {
            document.getMetadata().put(AuthoringSource.ID, root.relativize(file).toString().replace('\\','/'));
            document.getMetadata().put(AuthoringSource.VERSION, sourceVersion(source, document.getSourceCode()));
            // The provider has not assigned its WorkspaceManager while this constructor loads sources.
            ((KlabDocumentImpl<?>) document).setServiceId(configuration.getServiceId());
          }
        } catch (java.net.URISyntaxException failure) { throw new IllegalArgumentException("Invalid physical source",failure); }
      }
    }
    if (rejectedOntologies == null) rejectedOntologies = new HashMap<>();
    var project = rejectedOntologies.computeIfAbsent(document.getProjectName(), ignored -> new LinkedHashMap<>());
    if (source != null) removeRejectedOntologySource(document.getProjectName(), source);
    var group = project.computeIfAbsent(document.getUrn(), ignored -> new ArrayList<>());
    group.add(new RejectedOntology(document, source));
    refreshRejectedDuplicates(group);
  }

  private RejectedOntology removeRejectedOntologySource(String projectName, URL source) {
    if (rejectedOntologies == null || source == null) return null;
    var project = rejectedOntologies.get(projectName);
    if (project == null) return null;
    RejectedOntology removed = null;
    for (var iterator = project.entrySet().iterator(); iterator.hasNext();) {
      var group = iterator.next().getValue();
      for (var entry = group.iterator(); entry.hasNext();) {
        var candidate = entry.next();
        if (candidate.source() != null && candidate.source().toExternalForm().equals(source.toExternalForm())) {
          removed = candidate; entry.remove();
        }
      }
      refreshRejectedDuplicates(group);
      if (group.isEmpty()) iterator.remove();
    }
    return removed;
  }

  private void refreshRejectedDuplicates(List<RejectedOntology> group) {
    for (var rejected : group) {
      var document = rejected.document();
      document.getNotifications().removeIf(n -> n.getMessage() != null && n.getMessage().startsWith("DUPLICATE_ONTOLOGY_URN:"));
      if (group.size() > 1) {
        var duplicate = invalidOntology(document.getUrn(), document.getProjectName(), document.getSourceCode(),
            document.getLastUpdateTimestamp(), List.of(Notification.error("DUPLICATE_ONTOLOGY_URN: More than one source in project '"
                + document.getProjectName() + "' declares ontology '" + document.getUrn() + "'. Give each source a unique URN.")));
        document.getNotifications().addAll(duplicate.getNotifications());
      }
    }
  }

  public KimNamespace getNamespace(String urn) {
    getNamespaces();
    return updateStatus(_namespaceMap.get(urn));
  }

  public KActorsBehavior getBehavior(String urn) {
    getBehaviors();
    return updateStatus(_behaviorMap.get(urn));
  }

  public KimObservationStrategyDocument getStrategyDocument(String urn) {
    getStrategyDocuments();
    return _observationStrategyDocumentMap.get(urn);
  }

  private KimOntology loadOntology(URL url, String project) {
    // Another editor's update must not validate this editor's deferred source as a dependency.
    if (deferredDocuments != null) for (var pending : deferredDocuments.values()) {
      if (pending.url().toExternalForm().equals(url.toExternalForm())
          && pending.baseline() instanceof KimOntology baseline) return baseline;
    }
    try (var input = url.openStream()) {
      return readOntology(
          new String(input.readAllBytes(), StandardCharsets.UTF_8),
          url.getFile().isEmpty()
              ? System.currentTimeMillis()
              : new File(url.getFile()).lastModified(),
          project,
          documentUrn(project, ProjectStorage.ResourceType.ONTOLOGY, url));
    } catch (IOException e) {
      scope.error(e);
      return null;
    }
  }

  private KimNamespace loadNamespace(URL url, String project) {
    // Another editor's update must not validate this editor's deferred source as a dependency.
    if (deferredDocuments != null) for (var pending : deferredDocuments.values()) {
      if (pending.url().toExternalForm().equals(url.toExternalForm())
          && pending.baseline() instanceof KimNamespace baseline) return baseline;
    }
    try (var input = url.openStream()) {
      return readNamespace(
          new String(input.readAllBytes(), StandardCharsets.UTF_8),
          url.getFile().isEmpty()
              ? System.currentTimeMillis()
              : new File(url.getFile()).lastModified(),
          project,
          documentUrn(project, ProjectStorage.ResourceType.MODEL_NAMESPACE, url));
    } catch (IOException e) {
      scope.error(e);
      return null;
    }
  }

  private String documentUrn(
      String project, ProjectStorage.ResourceType resourceType, URL documentUrl) {
    var descriptor = projectDescriptors.get(project);
    return descriptor != null && descriptor.storage instanceof FileProjectStorage storage
        ? storage.getDocumentUrn(resourceType, documentUrl)
        : null;
  }

  /** Preserve hidden tokens too: save acknowledgements and proposal hashes identify exact source. */
  static void preserveDocumentSource(KlabDocument<?> document, EObject parsed) {
    var node = org.eclipse.xtext.nodemodel.util.NodeModelUtils.getNode(parsed);
    if (document instanceof KlabDocumentImpl<?> mutable && node != null) {
      mutable.setSourceCode(node.getRootNode().getText());
    }
  }

  private <T extends KlabDocumentImpl<?>> T invalidDocument(
      T document,
      String urn,
      String projectName,
      String source,
      long timestamp,
      Collection<Notification> notifications) {
    document.setUrn(urn);
    document.setProjectName(projectName);
    document.setSourceCode(source);
    document.setLastUpdateTimestamp(timestamp);
    document.setInactive(true);
    var bound = new ArrayList<Notification>();
    for (var notification : notifications) {
      var context = new org.integratedmodelling.klab.api.services.runtime.impl.NotificationImpl.LexicalContextImpl();
      context.setDocumentUrn(urn);
      context.setProjectUrn(projectName);
      context.setDocumentType(KlabAsset.KnowledgeClass.classify(document.getClass()));
      var original = notification.getLexicalContext();
      if (original != null) {
        context.setOffsetInDocument(original.getOffsetInDocument());
        context.setLength(original.getLength());
      } else {
        context.setOffsetInDocument(0);
        context.setLength(source == null ? 0 : Math.min(1, source.length()));
      }
      var copy = Notification.create(notification.getLevel(), notification.getMessage(), context);
      copy.setStackTrace(notification.getStackTrace());
      bound.add(copy);
    }
    document.setNotifications(bound);
    return document;
  }

  private KimNamespace invalidNamespace(
      String urn,
      String projectName,
      String source,
      long timestamp,
      Collection<Notification> notifications) {
    return invalidDocument(
        new KimNamespaceImpl(), urn, projectName, source, timestamp, notifications);
  }

  private KimOntology invalidOntology(
      String urn,
      String projectName,
      String source,
      long timestamp,
      Collection<Notification> notifications) {
    return invalidDocument(
        new KimOntologyImpl(), urn, projectName, source, timestamp, notifications);
  }

  private KimObservationStrategyDocument invalidStrategies(
      String urn,
      String projectName,
      String source,
      long timestamp,
      Collection<Notification> notifications) {
    return invalidDocument(
        new KimObservationStrategiesImpl(), urn, projectName, source, timestamp, notifications);
  }

  /** Parser diagnostics for a draft, without translating, indexing or storing the document. */
  public List<Notification> checkSourceSyntax(ProjectStorage.ResourceType type, String text) {
    Parser<?> parser = switch (type) {
      case ONTOLOGY -> ontologyParser;
      case MODEL_NAMESPACE -> namespaceParser;
      case STRATEGY -> strategyParser;
      case BEHAVIOR, BEHAVIOR_COMPONENT, APPLICATION, SCRIPT, TESTCASE -> behaviorParser;
      default -> null;
    };
    var diagnostics = new ArrayList<Notification>();
    if (parser != null) parser.parse(new StringReader(text), diagnostics);
    return diagnostics;
  }

  public <T extends KlabAsset> T parseAsset(String input, Class<T> assetClass) {
    if (input == null || input.isBlank()) {
      return null;
    }
    if (KActorsBehavior.class.isAssignableFrom(assetClass)) {
      return assetClass.cast(readBehavior(input, System.currentTimeMillis(), "no.project"));
    } else if (KimObservationStrategyDocument.class.isAssignableFrom(assetClass)) {
      return assetClass.cast(
          readObservationStrategy(input, System.currentTimeMillis(), "no.project", null));
    } else if (KimOntology.class.isAssignableFrom(assetClass)) {
      return assetClass.cast(readOntology(input, System.currentTimeMillis(), "no.project", null));
    } else if (KimNamespace.class.isAssignableFrom(assetClass)) {
      return assetClass.cast(readNamespace(input, System.currentTimeMillis(), "no.project", null));
    }
    throw new KlabIllegalArgumentException(
        "Unsupported standalone document class " + assetClass.getCanonicalName());
  }

  private KActorsBehavior readBehavior(String input, long timestamp, String projectName) {

    if (input == null || input.isBlank()) {
      return null;
    }

    var errors = new AtomicBoolean(false);
    var notams = new ArrayList<Notification>();

    InputStream inputStream = new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8));
    var parsed = behaviorParser.parse(inputStream, notams);
    KActorsBehavior ret = null;

    if (!notams.isEmpty()) {

      // TODO extract lexical context
      Logging.INSTANCE.error(
          "k.Actors submitted code has errors: ",
          Klab.ErrorCode.RESOURCE_VALIDATION,
          Klab.ErrorContext.OBSERVATION_STRATEGY);

      Logging.INSTANCE.notifications(notams.toArray(new Notification[0]));

    } else {

      List<Notification> notifications = new ArrayList<>();
      var syntax =
          new BehaviorSyntaxImpl(parsed, this.languageValidationScope) {

            @Override
            protected void logWarning(
                ParsedObject target, EObject object, EStructuralFeature feature, String message) {
              notifications.add(
                  makeNotification(
                      target,
                      object,
                      feature,
                      message,
                      org.integratedmodelling.klab.api.services.runtime.Notification.Level
                          .Warning));
            }

            @Override
            protected void logError(
                ParsedObject target, EObject object, EStructuralFeature feature, String message) {
              notifications.add(
                  makeNotification(
                      target,
                      object,
                      feature,
                      message,
                      org.integratedmodelling.klab.api.services.runtime.Notification.Level.Error));
              errors.set(true);
            }
          };

      if (!errors.get()) {
        ret = LanguageAdapter.INSTANCE.adaptBehavior(syntax, projectName, notifications, timestamp);
        if (ret instanceof KActorsBehaviorImpl kActorsBehavior) {
          kActorsBehavior.setServiceId(service.serviceId());
        }
        validateSemanticAsset(ret);
      }
    }

    return ret;
  }

  public synchronized KimNamespace validateTwinProjectNamespace(String name, String urn, String source) {
    return readNamespace(source, 0, name, urn);
  }

  private void applyModelVisibility(KimNamespace namespace) {
    var descriptor = projectDescriptors.get(namespace.getProjectName());
    if (namespace instanceof KimNamespaceImpl syntax && descriptor != null && descriptor.manifest != null)
      syntax.applyTwinProject(descriptor.manifest.getDigitalTwin() != null);
  }

  /** A manifest-only edit changes discovery even when every k.IM file is byte-identical. */
  private void refreshManifest(ProjectDescriptor descriptor) {
    var previous = descriptor.manifest;
    descriptor.manifest = readManifest(descriptor.storage);
    boolean wasTwin = previous != null && previous.getDigitalTwin() != null;
    if (wasTwin == (descriptor.manifest.getDigitalTwin() != null) || _namespaceMap == null) return;
    for (var namespace : _namespaceMap.values())
      if (descriptor.name.equals(namespace.getProjectName())) applyModelVisibility(namespace);
    if (_namespaceOrder != null)
      for (var namespace : _namespaceOrder)
        if (descriptor.name.equals(namespace.getProjectName())) applyModelVisibility(namespace);
  }

  private KimNamespace readNamespace(
      String input, long timestamp, String projectName, String fallbackUrn) {

    if (input == null || input.isBlank()) {
      return invalidNamespace(
          fallbackUrn,
          projectName,
          input,
          timestamp,
          List.of(Notification.error("Namespace source is empty")));
    }

    var errors = new AtomicBoolean(false);
    var notams = new ArrayList<Notification>();

    InputStream inputStream = new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8));
    var parsed = namespaceParser.parse(inputStream, notams);
    KimNamespace ret = null;
    var declaredUrn = fallbackUrn;
    try {
      if (parsed != null && parsed.getNamespace() != null) {
        var name = parsed.getNamespace().getName();
        if (name != null && !name.isBlank()) declaredUrn = name;
      }
    } catch (Throwable ignored) {
      // Keep the storage-derived URN when the declaration itself is incomplete.
    }

    if (!notams.isEmpty()) {

      // TODO extract lexical context
      Logging.INSTANCE.error(
          "Namespace submitted code has errors: ",
          Klab.ErrorCode.RESOURCE_VALIDATION,
          Klab.ErrorContext.NAMESPACE);

      Logging.INSTANCE.notifications(notams.toArray(new Notification[0]));

      ret = invalidNamespace(declaredUrn, projectName, input, timestamp, notams);

    } else {

      List<Notification> notifications = new ArrayList<>();
      var syntax =
          new NamespaceSyntaxImpl(parsed, this.languageValidationScope) {

            @Override
            protected void logWarning(
                ParsedObject target, EObject object, EStructuralFeature feature, String message) {
              notifications.add(
                  makeNotification(
                      target,
                      object,
                      feature,
                      message,
                      org.integratedmodelling.klab.api.services.runtime.Notification.Level
                          .Warning));
            }

            @Override
            protected void logError(
                ParsedObject target, EObject object, EStructuralFeature feature, String message) {
              notifications.add(
                  makeNotification(
                      target,
                      object,
                      feature,
                      message,
                      org.integratedmodelling.klab.api.services.runtime.Notification.Level.Error));
              errors.set(true);
            }
          };

      if (!errors.get()) {
        ret =
            LanguageAdapter.INSTANCE.adaptNamespace(syntax, projectName, notifications, timestamp);
        applyModelVisibility(ret);
        preserveDocumentSource(ret, parsed);
        if (ret instanceof KimNamespaceImpl kActorsBehavior) {
          kActorsBehavior.setServiceId(service.serviceId());
        }

        validateSemanticAsset(ret);
      } else {
        ret = invalidNamespace(declaredUrn, projectName, input, timestamp, notifications);
      }
    }

    return ret;
  }

  private KimObservationStrategyDocument readObservationStrategy(
      String input, long timestamp, String projectName, String fallbackUrn) {

    if (input == null || input.isBlank()) {
      return invalidStrategies(
          fallbackUrn,
          projectName,
          input,
          timestamp,
          List.of(Notification.error("Observation strategy source is empty")));
    }

    var errors = new AtomicBoolean(false);
    var notams = new ArrayList<Notification>();

    InputStream inputStream = new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8));
    var parsed = strategyParser.parse(inputStream, notams);
    KimObservationStrategyDocument ret = null;
    var declaredUrn = fallbackUrn;
    try {
      if (parsed != null && parsed.getName() != null) {
        declaredUrn = parsed.getName();
      }
    } catch (Throwable ignored) {
      // Keep the storage-derived URN when the declaration itself is incomplete.
    }

    if (!notams.isEmpty()) {

      // TODO extract lexical context
      Logging.INSTANCE.error(
          "k.Actors submitted code has errors: ",
          Klab.ErrorCode.RESOURCE_VALIDATION,
          Klab.ErrorContext.OBSERVATION_STRATEGY);

      Logging.INSTANCE.notifications(notams.toArray(new Notification[0]));

      ret = invalidStrategies(declaredUrn, projectName, input, timestamp, notams);

    } else {

      List<Notification> notifications = new ArrayList<>();
      var syntax =
          adaptStrategySyntax(parsed, notifications);

      if (syntax != null && notifications.stream().noneMatch(n -> n.getLevel().severity >= Notification.Level.Error.severity)) {
        ret =
            LanguageAdapter.INSTANCE.adaptStrategies(syntax, projectName, notifications, timestamp);
        if (ret instanceof KimObservationStrategiesImpl kActorsBehavior) {
          kActorsBehavior.setServiceId(service.serviceId());
        }

        validateSemanticAsset(ret);
      } else {
        ret = invalidStrategies(declaredUrn, projectName, input, timestamp, notifications);
      }
    }

    return ret;
  }

  private KimOntology readOntology(
      String input, long timestamp, String projectName, String fallbackUrn) {

    if (input == null || input.isBlank()) {
      return invalidOntology(
          fallbackUrn,
          projectName,
          input,
          timestamp,
          List.of(Notification.error("Ontology source is empty")));
    }

    var errors = new AtomicBoolean(false);
    var notams = new ArrayList<Notification>();

    InputStream inputStream = new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8));
    var parsed = ontologyParser.parse(inputStream, notams);
    KimOntology ret = null;
    var declaredUrn = fallbackUrn;
    try {
      if (parsed != null && parsed.getNamespace() != null) {
        declaredUrn = parsed.getNamespace().getName();
      }
    } catch (Throwable ignored) {
      // Keep the storage-derived URN when the declaration itself is incomplete.
    }

    if (!notams.isEmpty()) {

      // TODO extract lexical context
      Logging.INSTANCE.error(
          "k.Actors submitted code has errors: ",
          Klab.ErrorCode.RESOURCE_VALIDATION,
          Klab.ErrorContext.OBSERVATION_STRATEGY);

      Logging.INSTANCE.notifications(notams.toArray(new Notification[0]));

      ret = invalidOntology(declaredUrn, projectName, input, timestamp, notams);

    } else {

      List<Notification> notifications = new ArrayList<>();
      var syntax =
          new OntologySyntaxImpl(parsed, this.languageValidationScope.withoutNamespace(declaredUrn)) {

            @Override
            protected void logWarning(
                ParsedObject target, EObject object, EStructuralFeature feature, String message) {
              notifications.add(
                  makeNotification(
                      target,
                      object,
                      feature,
                      message,
                      org.integratedmodelling.klab.api.services.runtime.Notification.Level
                          .Warning));
            }

            @Override
            protected void logError(
                ParsedObject target, EObject object, EStructuralFeature feature, String message) {
              notifications.add(
                  makeNotification(
                      target,
                      object,
                      feature,
                      message,
                      org.integratedmodelling.klab.api.services.runtime.Notification.Level.Error));
              errors.set(true);
            }
          };

      if (!errors.get()) {
        ret = LanguageAdapter.INSTANCE.adaptOntology(syntax, projectName, notifications, timestamp);
        preserveDocumentSource(ret, parsed);
        if (ret instanceof KimOntologyImpl kActorsBehavior) {
          kActorsBehavior.setServiceId(service.serviceId());
        }

        validateSemanticAsset(ret);
      } else {
        ret = invalidOntology(declaredUrn, projectName, input, timestamp, notifications);
      }
    }

    return validateOntologyProject(ret);
  }

  private KActorsBehavior loadBehavior(URL url, String project) {
    try (var input = url.openStream()) {
      return readBehavior(
          new String(input.readAllBytes(), StandardCharsets.UTF_8),
          url.getFile().isEmpty()
              ? System.currentTimeMillis()
              : new File(url.getFile()).lastModified(),
          project);
    } catch (IOException e) {
      scope.error(e);
      return null;
    }
  }

  private KimObservationStrategyDocument loadStrategy(URL url, String project) {
    try (var input = url.openStream()) {
      return readObservationStrategy(
          new String(input.readAllBytes(), StandardCharsets.UTF_8),
          url.getFile().isEmpty()
              ? System.currentTimeMillis()
              : new File(url.getFile()).lastModified(),
          project,
          documentUrn(project, ProjectStorage.ResourceType.STRATEGY, url));
    } catch (IOException e) {
      scope.error(e);
      return null;
    }
  }

  /**
   * Run the default semantic validator before a locally parsed bean is indexed or returned. K.IM
   * visitors also receive a workspace-backed resolver that only consults indexes already built; it
   * deliberately does not call the public lazy-loading accessors while a workspace is being loaded.
   */
  private <T extends KlabDocument<?>> T validateSemanticAsset(T asset) {
    return validateLoadedDocument(asset, null);
  }

  private <T extends KlabDocument<?>> T validateLoadedDocument(T asset, ConceptIndex declarations) {
    if (asset instanceof KimOntology ontology) validateOntologyProject(ontology);
    if (syntaxOnly != null && syntaxOnly.get()) return asset;
    return validateSemanticAsset(asset, (urn, type, context) ->
        resolveKimReference(urn, type, context, declarations));
  }

  private KimOntology duplicateOntology(String urn, String project, String source, long timestamp,
      KimOntology previous, KimOntology incoming) {
    var duplicate = invalidOntology(urn, project, source, timestamp,
        List.of(Notification.error("DUPLICATE_ONTOLOGY_URN: More than one source declares ontology '"
            + urn + "'. Give each ontology a unique URN before validation.")));
    // Keep source-bound inactive diagnostics (including their original spans and stacks).
    // Rebinding the merged list to the first source would lose the other source's context.
    if (previous != null) duplicate.getNotifications().addAll(previous.getNotifications());
    if (incoming != null) duplicate.getNotifications().addAll(incoming.getNotifications());
    return duplicate;
  }

  private KimOntology validateOntologyProject(KimOntology ontology) {
    if (ontology == null || projectDescriptors == null) return ontology;
    var project = projectDescriptors.get(ontology.getProjectName());
    // Standalone syntax parsing has no authoritative project descriptor.
    if (project == null || project.manifest == null
        || org.integratedmodelling.klab.api.services.reasoner.objects.OntologyProjectPolicy
            .definesWorldview(project.manifest)) return ontology;
    var diagnostic = org.integratedmodelling.klab.api.services.reasoner.objects.OntologyProjectPolicy
        .diagnostic(ontology);
    if (ontology.getNotifications().stream().noneMatch(n -> diagnostic.getMessage().equals(n.getMessage())))
      ontology.getNotifications().add(diagnostic);
    if (ontology instanceof KlabDocumentImpl<?> document) document.setInactive(true);
    return ontology;
  }

  static <T extends KlabDocument<?>> T validateSemanticAsset(
      T asset, KimObservableVisitor.Resolver resolver) {
    if (asset == null || Utils.Notifications.hasErrors(asset.getNotifications())) {
      return asset;
    }
    List<Notification> notifications;
    switch (asset) {
      case KActorsBehavior behavior -> {
        var visitor = new KActorsVisitor();
        visitor.visit(behavior);
        notifications = visitor.getNotifications();
      }
      case KimNamespace namespace -> {
        var visitor = new KimNamespaceVisitor(null, resolver);
        visitor.visit(namespace);
        notifications = visitor.getNotifications();
      }
      case KimOntology ontology -> {
        var visitor = new KimOntologyVisitor(null, resolver);
        visitor.visit(ontology);
        notifications = visitor.getNotifications();
      }
      case KimObservationStrategyDocument strategies -> {
        var visitor = new KimObservationStrategyDocumentVisitor(null, resolver);
        visitor.visit(strategies);
        notifications = visitor.getNotifications();
      }
      default -> {
        return asset;
      }
    }
    asset.getNotifications().addAll(notifications);
    return asset;
  }

  private Object resolveKimReference(
      String urn, KlabAsset.KnowledgeClass knowledgeClass, KimObservableVisitor.Context context,
      ConceptIndex declarations) {
    if (urn == null || urn.isBlank()) {
      return null;
    }
    var document = context == null ? null : context.getDocument();
    return switch (knowledgeClass) {
      case NAMESPACE -> matchingDocument(document, urn, KimNamespace.class, _namespaceMap);
      case ONTOLOGY -> matchingDocument(document, urn, KimOntology.class, _ontologyMap);
      case BEHAVIOR, SCRIPT, TESTCASE, APPLICATION ->
          matchingDocument(document, urn, KActorsBehavior.class, _behaviorMap);
      case OBSERVATION_STRATEGY_DOCUMENT ->
          matchingDocument(
              document, urn, KimObservationStrategyDocument.class, _observationStrategyDocumentMap);
      case MODEL, DEFINITION -> resolveNamespaceStatement(urn, document, knowledgeClass);
      case CONCEPT, CONCEPT_STATEMENT -> resolveConceptStatement(urn, document, declarations);
      default -> null;
    };
  }

  private <T extends KlabDocument<?>> T matchingDocument(
      KlabDocument<?> current, String urn, Class<T> documentClass, Map<String, T> documents) {
    if (documentClass.isInstance(current) && urn.equals(current.getUrn())) {
      return documentClass.cast(current);
    }
    return documents == null ? null : documents.get(urn);
  }

  private KlabStatement resolveNamespaceStatement(
      String urn, KlabDocument<?> current, KlabAsset.KnowledgeClass knowledgeClass) {
    if (current instanceof KimNamespace namespace) {
      var ret = findNamespaceStatement(namespace, urn, knowledgeClass);
      if (ret != null) {
        return ret;
      }
    }
    if (_namespaceMap != null) {
      for (var namespace : _namespaceMap.values()) {
        var ret = findNamespaceStatement(namespace, urn, knowledgeClass);
        if (ret != null) {
          return ret;
        }
      }
    }
    return null;
  }

  private KlabStatement findNamespaceStatement(
      KimNamespace namespace, String urn, KlabAsset.KnowledgeClass knowledgeClass) {
    for (var statement : namespace.getStatements()) {
      if (((knowledgeClass == KlabAsset.KnowledgeClass.MODEL && statement instanceof KimModel)
              || (knowledgeClass == KlabAsset.KnowledgeClass.DEFINITION
                  && statement instanceof KimSymbolDefinition))
          && urn.equals(statement.getUrn())) {
        return statement;
      }
    }
    return null;
  }

  /** Enclosing declarations followed by the requested declaration, preserving implicit inheritance. */
  public List<KimConceptStatement> conceptDeclarationPath(String urn) {
    if (_ontologyMap != null) {
      for (var ontology : _ontologyMap.values()) {
        for (var statement : ontology.getStatements()) {
          var path = new ArrayList<KimConceptStatement>();
          if (conceptDeclarationPath(statement, ontology.getUrn(), urn, path)) return path;
        }
      }
    }
    return List.of();
  }

  private boolean conceptDeclarationPath(KimConceptStatement statement, String namespace,
      String urn, List<KimConceptStatement> path) {
    path.add(statement);
    if (urn.equals(statement.getUrn()) || urn.equals(namespace + ":" + statement.getUrn())) return true;
    for (var child : statement.getChildren()) {
      if (conceptDeclarationPath(child, namespace, urn, path)) return true;
    }
    path.removeLast();
    return false;
  }

  /**
   * One bulk validation pass over stable declaration trees. Keep separate indexes by document
   * identity so the current document still wins and the visible ontology order stays live as
   * dependencies are loaded. Neither misses nor validation results survive the pass.
   */
  static final class ConceptIndex {
    private final Map<KimOntology, Map<String, KimConceptStatement>> byOntology =
        new IdentityHashMap<>();

    KimConceptStatement find(KimOntology ontology, String urn) {
      return byOntology.computeIfAbsent(ontology, ConceptIndex::index).get(urn);
    }

    private static Map<String, KimConceptStatement> index(KimOntology ontology) {
      var names = new HashMap<String, KimConceptStatement>();
      for (var statement : ontology.getStatements()) add(names, ontology.getUrn(), statement);
      return names;
    }

    private static void add(Map<String, KimConceptStatement> names, String namespace,
        KimConceptStatement statement) {
      // Match the depth-first search, including aliases and duplicates in invalid documents.
      names.putIfAbsent(statement.getUrn(), statement);
      names.putIfAbsent(namespace + ":" + statement.getUrn(), statement);
      for (var child : statement.getChildren()) add(names, namespace, child);
    }
  }

  private KimConceptStatement resolveConceptStatement(
      String urn, KlabDocument<?> current, ConceptIndex declarations) {
    if (current instanceof KimOntology ontology) {
      var ret = findConceptStatement(ontology, urn, declarations);
      if (ret != null) {
        return ret;
      }
    }
    if (_ontologyMap != null) {
      for (var ontology : _ontologyMap.values()) {
        var ret = findConceptStatement(ontology, urn, declarations);
        if (ret != null) {
          return ret;
        }
      }
    }
    return null;
  }

  private KimConceptStatement findConceptStatement(
      KimOntology ontology, String urn, ConceptIndex declarations) {
    if (declarations != null) return declarations.find(ontology, urn);
    for (var statement : ontology.getStatements()) {
      var ret = findConceptStatement(statement, ontology.getUrn(), urn);
      if (ret != null) {
        return ret;
      }
    }
    return null;
  }

  private KimConceptStatement findConceptStatement(
      KimConceptStatement statement, String ontologyUrn, String urn) {
    if (urn.equals(statement.getUrn()) || urn.equals(ontologyUrn + ":" + statement.getUrn())) {
      return statement;
    }
    for (var child : statement.getChildren()) {
      var ret = findConceptStatement(child, ontologyUrn, urn);
      if (ret != null) {
        return ret;
      }
    }
    return null;
  }

  /**
   * TODO pass document name, type and project name to complete the LC (not needed at the moment).
   *
   * @param target
   * @param object
   * @param feature
   * @param message
   * @param level
   * @return
   */
  private Notification makeNotification(
      ParsedObject target,
      EObject object,
      EStructuralFeature feature,
      String message,
      Notification.Level level) {
    if (target != null) {
      var context = new NotificationImpl.LexicalContextImpl();
      context.setLength(target.getCodeLength());
      context.setOffsetInDocument(target.getCodeOffset());
      //            context.setUrl(target.uri());
      return Notification.create(message, level, context);
    }
    return Notification.create(message, level);
  }

  public List<Pair<ProjectStorage, Project>> getProjectLoadOrder() {
    return this._projectLoadOrder;
  }

  void synchronizeSnapshotProjects() {
    for (var descriptor : projectDescriptors.values()) {
      if (descriptor.storage instanceof FileProjectStorage storage) {
        descriptor.manifest = readManifest(storage);
        if (descriptor.manifest.isSnapshot() && storage.isTracked()) {
          if (storage.isLocked() || projectLocks.containsKey(descriptor.name)) {
            service.reportProjectSynchronization(Notification.warning(
                "Project " + descriptor.name + ": snapshot synchronization skipped because the project is locked"));
          } else {
            try {
              var result = Utils.Git.withCredentials(service, scope, null,
                  () -> Utils.Git.fetchAndMerge(storage.getRootFolder(), scope));
              for (var notification : result.getNotifications()) {
                if (notification.getLevel().severity >= Notification.Level.Warning.severity) {
                  service.reportProjectSynchronization(Notification.create(
                      "Project " + descriptor.name + ": " + notification.getMessage(), notification.getLevel()));
                }
              }
            } catch (RuntimeException failure) {
              service.reportProjectSynchronization(Notification.error(
                  "Project " + descriptor.name + ": snapshot synchronization failed: " + failure.getMessage()));
            }
            descriptor.manifest = readManifest(storage);
          }
        }
      }
    }
  }

  /**
   * Read, validate, resolve and sorts projects locally (all workspaces) and from the network,
   * returning the load order for all projects, including local and externally resolved ones. Check
   * errors (reported in the configured monitor) and unresolved projects after calling. Does not
   * throw exceptions.
   *
   * <p>While loading the workspaces, (re)build the workspace list so that {@link #getWorkspaces()}
   * can work. The workspaces are also listed in order of first-contact dependency although circular
   * deps between workspaces are permitted.
   *
   * @return the load order or an empty collection in case of circular dependencies or no
   *     configuration. If errors happened they will be notified through the monitor and {@link
   *     #getUnresolvedProjects()} will return the list of projects that have not resolved properly
   *     (including resource not found and version mismatch errors). Only one of the elements in
   *     each returned pair will be non-null.
   */
  public synchronized boolean loadWorkspace() {

    // Suppress file-watcher echoes while synchronizing, before reading dependencies or sources.
    this.loading.set(true);
    synchronizeSnapshotProjects();

    // clear all caches
    this._projectLoadOrder = null;
    this._ontologyOrder = null;
    this._ontologyMap = null;
    this._namespaceMap = null;
    this._namespaceOrder = null;
    this._observationStrategyDocuments = null;
    this._observationStrategies = null;
    this._behaviorMap = null;
    this._behaviorOrder = null;
    this._worldview = null;
    this.worldviewProvider = false;

    for (var workspace : configuration.getWorkspaces().keySet()) {
      for (var projectName : configuration.getWorkspaces().get(workspace)) {
        var descriptor = projectDescriptors.get(projectName);
        if (!this.worldviewProvider && descriptor.manifest.getDefinedWorldview() != null) {
          this.worldviewProvider = true;
          this.adoptedWorldview = descriptor.manifest.getDefinedWorldview();
        }
      }
    }

    //
    //        for (var workspace : configuration.getWorkspaces().keySet()) {
    //            for (var projectName : configuration.getWorkspaces().get(workspace)) {
    //                var projectConfiguration = projectDescriptors.get(projectName);
    //                // TODO put this outside the workspace loop after checking for worldviews and
    //                 sorting
    //                var project = loadProject(projectConfiguration.storage, workspace);
    //                projects.put(projectConfiguration.name, project);
    //            }
    //        }
    /*
    TODO wait until this.loading.get() is false! Could be straight in here or we could just use this
     from an operation queue. API admin ops and retrievals should also ensure that they only return
     when not loading.

     Use this pattern

    if(lock.compareAndSet(false, true)){
    try {
        //do
       } catch(Exception e){
        //error handling
       } finally {
         lock.set(false);
      }
    }
     */

    this.loading.set(true);

    this._projectLoadOrder = new ArrayList<>();
    this.workspaces.clear();
    this.projects.clear();

    Graph<Pair<String, Version>, DefaultEdge> dependencyGraph =
        new DefaultDirectedGraph<>(DefaultEdge.class);

    // first insert worldview -> project dependencies
    Map<Pair<String, Version>, List<Pair<String, Version>>> wdeps = new HashMap<>();
    for (var pd : projectDescriptors.values()) {
      if (pd.manifest.getDefinedWorldview() != null) {
        wdeps.computeIfAbsent(
            Pair.of(pd.manifest.getDefinedWorldview(), pd.manifest.getVersion()),
            s -> new ArrayList<>());
      } else if (pd.manifest.getWorldview() != null) {
        wdeps
            .computeIfAbsent(
                Pair.of(
                    pd.manifest.getWorldview(), getWorldviewVersion(pd.manifest.getWorldview())),
                s -> new ArrayList<>())
            .add(Pair.of(pd.name, pd.manifest.getVersion()));
      }
    }

    for (var wv : wdeps.keySet()) {
      dependencyGraph.addVertex(wv);
      for (var dep : wdeps.get(wv)) {
        dependencyGraph.addVertex(dep);
        dependencyGraph.addEdge(dep, wv);
      }
    }

    // build a version-aware dependency tree
    for (String s : projectDescriptors.keySet()) {
      var snode = Pair.of(s, projectDescriptors.get(s).manifest.getVersion());
      dependencyGraph.addVertex(snode);
      for (var dep : projectDescriptors.get(s).manifest.getPrerequisiteProjects()) {
        var pnode = Pair.of(dep.getFirst(), dep.getSecond());
        dependencyGraph.addVertex(pnode);
        dependencyGraph.addEdge(pnode, snode);
      }
    }

    CycleDetector<Pair<String, Version>, DefaultEdge> cycleDetector =
        new CycleDetector<>(dependencyGraph);
    if (cycleDetector.detectCycles()) {
      scope.error(
          Klab.ErrorCode.CIRCULAR_REFERENCES,
          Klab.ErrorContext.PROJECT,
          "Projects in configuration have cyclic dependencies on each other: "
              + "will not proceed. Review  configuration");
      this.loading.set(false);
      return false;
    } else {

      var sort = new TopologicalOrderIterator<>(dependencyGraph);

      while (sort.hasNext()) {
        var proj = sort.next();
        // verify availability
        if (projectDescriptors.get(proj.getFirst()) != null) {
          // local dependency: check version
          var pd = projectDescriptors.get(proj.getFirst());
          if (pd.manifest.getVersion().compatible(proj.getSecond())) {
            this._projectLoadOrder.add(Pair.of(pd.storage, null));
          } else {
            scope.error(
                Klab.ErrorContext.PROJECT,
                Klab.ErrorCode.MISMATCHED_VERSION,
                "Project "
                    + proj.getFirst()
                    + "@"
                    + proj.getSecond()
                    + " is required by other projects in workspace but incompatible version "
                    + pd.manifest.getVersion()
                    + " is available in local workspace");
            unresolvedProjects.add(proj);
          }
        } else {
          var externalProject = externalProjectResolver.apply(proj.getFirst());
          if (externalProject != null) {
            // check version
            if (externalProject.getManifest().getVersion().compatible(proj.getSecond())) {
              ProjectDescriptor descriptor = new ProjectDescriptor();
              descriptor.externalProject = externalProject;
              descriptor.manifest = externalProject.getManifest();
              descriptor.workspace = null;
              descriptor.name = proj.getFirst();
              projectDescriptors.put(proj.getFirst(), descriptor);
              this._projectLoadOrder.add(Pair.of(null, externalProject));
            } else {
              scope.error(
                  Klab.ErrorContext.PROJECT,
                  Klab.ErrorCode.MISMATCHED_VERSION,
                  "Project "
                      + proj.getFirst()
                      + "@"
                      + proj.getSecond()
                      + " is required by other projects in workspace but incompatible version "
                      + externalProject.getManifest().getVersion()
                      + " is available externally");
              unresolvedProjects.add(proj);
            }
          } else {
            scope.error(
                Klab.ErrorContext.PROJECT,
                Klab.ErrorCode.UNRESOLVED_REFERENCE,
                "Project "
                    + proj.getFirst()
                    + "@"
                    + proj.getSecond()
                    + " is required by other projects in workspace but cannot be resolved from "
                    + "the network");
            unresolvedProjects.add(proj);
          }
        }
      }
    }

    /*
    we have workspaces and project descriptors; load ontologies and namespaces
     */
    for (var ontology : getOntologies(false)) {
      if (supportsProjectOntologies(ontology.getProjectName())) replaceAndIndex(ontology);
    }
    for (var namespace : getNamespaces()) {
      replaceAndIndex(namespace);
    }

    // TODO behaviors

    // build workspace and project descriptors and attribute all namespaces
    for (var proj : this._projectLoadOrder) {
      if (proj.getFirst() != null) {
        var pdesc = projectDescriptors.get(proj.getFirst().getProjectName());
        if (pdesc != null && pdesc.storage != null) {
          WorkspaceImpl ws = null;
          if (pdesc.workspace != null) {
            ws = this.workspaces.get(pdesc.workspace);
            if (ws == null) {
              ws = new WorkspaceImpl();
              ws.setUrn(pdesc.workspace);
              this.workspaces.put(pdesc.workspace, ws);
            }
          }
          var project = createProjectData(pdesc.name, pdesc.workspace);
          this.projects.put(pdesc.name, project);
          if (ws != null) {
            if (ws.getProjects().stream().anyMatch(p -> p.getUrn().equals(project.getUrn()))) {
              var newProjects =
                  ws.getProjects().stream()
                      .map(p -> p.getUrn().equals(project.getUrn()) ? project : p)
                      .toList();
              ws.getProjects().clear();
              ws.getProjects().addAll(newProjects);
            } else {
              ws.getProjects().add(project);
            }
          }
        }
      }
    }

    /*
    Ensure we have all descriptors for workspaces and projects; if we don't, replace them with
    defaults so that admins can modify them. adding a warning notification
     */
    for (var ws : this.workspaces.keySet()) {
      var info = resourcesKbox.getStatus(ws, null);
      boolean wasNull = info == null;
      if (wasNull) {
        info = new ResourceInfo();
        info.setUrn(ws);
        info.setKnowledgeClass(KlabAsset.KnowledgeClass.WORKSPACE);
        // this should be private, but in recovery we don't know the user
        info.setRights(ResourcePrivileges.create("*"));
        info.setType(ResourceInfo.Type.AVAILABLE);
        info.getNotifications()
            .add(
                Notification.warning(
                    "Missing metadata for workspace "
                        + ws
                        + " were reconstructed with public rights"));
        info.getMetadata().put(Metadata.DC_COMMENT, "No information given");
        info.getMetadata().put(Metadata.DC_DATE_CREATED, TimeInstant.create().toRFC3339String());
        info.setOwner(service.serviceScope().getIdentity().toString());
      }
      var workspace = this.workspaces.get(ws);

      for (var project : workspace.getProjects()) {
        var pInfo = resourcesKbox.getStatus(project.getUrn(), null);
        if (pInfo == null) {
          pInfo = new ResourceInfo();
          pInfo.setUrn(project.getUrn());
          pInfo.setOwner(info.getOwner());
          pInfo.setRights(info.getRights());
          pInfo.setServiceId(info.getServiceId());
          pInfo.setKnowledgeClass(KlabAsset.KnowledgeClass.PROJECT);
          pInfo.setType(ResourceInfo.Type.AVAILABLE);
          pInfo
              .getNotifications()
              .add(
                  Notification.warning(
                      "Missing metadata for project "
                          + project.getUrn()
                          + " were reconstructed with public rights"));
          pInfo.getMetadata().put(Metadata.DC_COMMENT, "No information given");
          pInfo.getMetadata().put(Metadata.DC_DATE_CREATED, TimeInstant.create().toRFC3339String());
          Logging.INSTANCE.warn(
              "Recreating lost metadata for project " + project.getUrn() + " with public rights");
          resourcesKbox.putStatus(pInfo);
        }
        if (!info.getChildResourceUrns().contains(project.getUrn())) {
          info.getChildResourceUrns().add(project.getUrn());
        }
      }

      if (wasNull) {
        Logging.INSTANCE.warn(
            "Recreating lost metadata for workspace " + ws + " with public rights");
        resourcesKbox.putStatus(info);
      }
    }

    /** Add any workspace that didn't have projects configured */
    for (var ws : this.configuration.getWorkspaces().keySet()) {
      if (!workspaces.containsKey(ws)) {
        var info = service.getResourcesKbox().getStatus(ws, null);
        if (info != null) {
          WorkspaceImpl wsImpl = new WorkspaceImpl();
          wsImpl.setUrn(ws);
          wsImpl.setPrivileges(info.getRights());
          wsImpl.getMetadata().putAll(info.getMetadata());
          workspaces.put(ws, wsImpl);
        }
      }
    }

    this.loading.set(false);

    return true;
  }

  private Version getWorldviewVersion(String worldview) {
    for (var pd : projectDescriptors.values()) {
      if (worldview.equals(pd.manifest.getDefinedWorldview())) {
        return pd.manifest.getVersion();
      }
    }
    return Version.ANY_VERSION;
  }

  public SemanticSyntax resolveConcept(String conceptDefinition) {
    return this.observableParser.parseConcept(conceptDefinition);
  }

  public ObservableSyntax resolveObservable(String observableDefinition) {
    return this.observableParser.parseObservable(observableDefinition);
  }

  public synchronized boolean removeProject(String projectName) {
    ResourcesConfiguration.ProjectConfiguration configuration =
        this.configuration.getProjectConfiguration().get(projectName);
    var project = this.projectDescriptors.get(projectName);
    if (project == null || project.storage == null || configuration == null || configuration.getLocalPath() == null)
      return false;
    Workspace workspace = getWorkspace(project.workspace);
    Utils.Files.deleteQuietly(configuration.getLocalPath());
    if (!java.nio.file.Files.notExists(configuration.getLocalPath().toPath())) return false;
    projectDescriptors.remove(projectName);
    projects.remove(projectName);
    this.configuration.getProjectConfiguration().remove(projectName);
    if (this.configuration.getWorkspaces().get(project.workspace) != null) {
      this.configuration.getWorkspaces().get(project.workspace).remove(projectName);
    }
    workspace.getProjects().removeIf(member -> projectName.equals(member.getUrn()));
    saveConfiguration();

    // rebuild all
    loadWorkspace();

    return true;
  }

  private Project.Manifest readManifest(ProjectStorage project) {
    return Utils.Json.load(
        project.listResources(ProjectStorage.ResourceType.MANIFEST).getFirst(),
        ProjectImpl.ManifestImpl.class);
  }

  private Map<String, Object> projectMetadata(ProjectDescriptor descriptor) {
    Map<String, Object> metadata = new LinkedHashMap<>();
    if (descriptor.manifest.getMetadata() != null) {
      metadata.putAll(descriptor.manifest.getMetadata());
    }
    if (descriptor.externalProject != null) {
      metadata.putAll(descriptor.externalProject.getMetadata());
    } else if (descriptor.storage != null) {
      metadata.putAll(ProjectSettingsIO.read(descriptor.storage).getMetadata());
    }
    return metadata;
  }

  /** Settings-only replacement through the normal project submission contract. */
  public synchronized boolean updateProjectPermissions(String projectName, String permissions, UserScope userScope) {
    var descriptor = projectDescriptors.get(projectName);
    if (descriptor == null) return false;
    try {
      var settings = ProjectSettingsIO.read(descriptor.storage);
      settings.setPermissions(permissions);
      var result = replaceProjectSettings(descriptor.workspace, projectName, settings, userScope);
      return !Utils.Notifications.hasErrors(result.getNotifications());
    } catch (RuntimeException failure) {
      return false;
    }
  }

  /** Settings-only replacement through the normal project submission contract. */
  public synchronized ResourceSet replaceProjectSettings(
      String workspace, String projectName, ProjectSettings settings, UserScope userScope) {
    activeLease(projectName);
    var descriptor = projectDescriptors.get(projectName);
    if (descriptor == null || !Objects.equals(workspace, descriptor.workspace)
        || !(descriptor.storage instanceof FileProjectStorage storage)
        || userScope == null || userScope.getIdentity() == null
        || userScope.getIdentity().getId() == null || !projectLocks.containsKey(projectName)
        || !Objects.equals(projectLocks.get(projectName), projectLockOwner(userScope))) {
      return ResourceSet.empty(Notification.error("Project settings require a local project locked by the requesting user"));
    }
    if (settings == null) return ResourceSet.empty(Notification.error("Missing project settings"));
    if (!service.canEditProject(projectName, userScope)) {
      return ResourceSet.empty(Notification.error("Project settings require edit access to the project"));
    }
    try {
      var storedSettings = ProjectSettingsIO.read(storage);
      var manifestUrls = storage.listResources(ProjectStorage.ResourceType.MANIFEST);
      var currentManifest = manifestUrls.isEmpty() ? descriptor.manifest : readManifest(storage);
      String currentWorldview = currentManifest == null ? null : currentManifest.getDefinedWorldview();
      if (settings.getCommunityReview() != null && !service.canAdministerProjectSettings(userScope)) {
        return ResourceSet.empty(Notification.error("Only administrators can change community review"));
      }
      if (settings.getDefinedWorldview() != null && !service.canAdministerProjectSettings(userScope)) {
        return ResourceSet.empty(Notification.error("Only administrators can change the defined worldview"));
      }
      String effectiveWorldview = settings.getDefinedWorldview() == null
          ? currentWorldview : settings.getDefinedWorldview().strip();
      String observerKey = Worldview.USER_OBSERVER_SEMANTICS;
      if ((effectiveWorldview == null || effectiveWorldview.isBlank())
          && (!Objects.equals(storedSettings.getMetadata().get(observerKey), settings.getMetadata().get(observerKey))
              || storedSettings.getMetadata().containsKey(observerKey) != settings.getMetadata().containsKey(observerKey))) {
        return ResourceSet.empty(Notification.error("Default observer settings require a project defining a worldview"));
      }
      ProjectSettingsIO.write(storage, settings, () -> updateProjectCatalogSettings(projectName, settings));
      refreshManifest(descriptor);
      if (settings.getDefinedWorldview() != null) {
        refreshWorldviewMembership();
      }
      _worldview = null;
      var updatedProject = createProjectData(projectName, workspace);
      if (updatedProject instanceof ProjectImpl implementation) implementation.setRepositoryState(storage.getRepositoryState());
      ResourceSet result = new ResourceSet();
      result.setWorkspace(workspace);
      var resource = new ResourceSet.Resource();
      resource.setResourceUrn(projectName);
      resource.setServiceId(service.serviceId());
      resource.setKnowledgeClass(KlabAsset.KnowledgeClass.PROJECT);
      resource.setOperation(CRUDOperation.UPDATE);
      resource.setRepositoryState(storage.getRepositoryState());
      result.getProjects().add(resource);
      return result;
    } catch (Exception e) {
      return ResourceSet.empty(Notification.error("Cannot save project settings: " + e.getMessage()));
    }
  }

  private void updateProjectCatalogSettings(String project, ProjectSettings settings) {
    if (settings.getPermissions() == null && settings.getCommunityReview() == null) return;
    synchronized (resourcesKbox) { // Flow catalog updates use the same monitor.
      var info = resourcesKbox.getStatus(project, null);
      var previousRights = info.getRights();
      boolean previousCommunityReview = info.isCommunityReview();
      if (settings.getPermissions() != null) {
        var rights = org.integratedmodelling.klab.api.authentication.ResourcePrivileges.create(settings.getPermissions());
        if (previousRights != null && previousRights.getAllowedServices() != null) {
          rights.setAllowedServices(new HashSet<>(previousRights.getAllowedServices()));
        }
        info.setRights(rights);
      }
      if (settings.getCommunityReview() != null) info.setCommunityReview(settings.getCommunityReview());
      try {
        if (!resourcesKbox.putStatus(info)) throw new IllegalStateException("Project catalog rejected the update");
      } catch (RuntimeException failure) {
        var restore = resourcesKbox.getStatus(project, null);
        if (restore != null) {
          restore.setRights(previousRights);
          restore.setCommunityReview(previousCommunityReview);
          if (!resourcesKbox.putStatus(restore)) {
            throw new IllegalStateException("Catalog update failed and project settings could not be restored", failure);
          }
        }
        throw failure;
      }
    }
  }

  public java.io.InputStream exportProjectArchive(String project) throws java.io.IOException {
    return org.integratedmodelling.klab.resources.ProjectArchiveIO.exportProject(
        materialStorage(project, null, false).getRootFolder().toPath(), project);
  }

  public FileProjectStorage repositoryStorage(String project) {
    return materialStorage(project, null, false);
  }

  /** Trusted archive adapter for a freshly authenticated, authorized caller. The caller must
   * separately authorize review management; this boundary resolves the actual ontology host and
   * holds the same project-manager monitor as material mutation throughout the scoped Git write.
   * Never bind a cached scope here as a background directory substitute. */
  public synchronized void withReviewArchiveProject(
      org.integratedmodelling.klab.resources.ReviewArchiveOutbox.Intent intent, UserScope user,
      org.integratedmodelling.klab.resources.ReviewArchiveOutbox.Operation operation) throws java.io.IOException {
    if (user == null || user.getUser() == null || !user.getUser().isAuthenticated() || user.getUser().isAnonymous())
      throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException("Authentication required");
    var ontology = getOntology(intent.ontologyUrn());
    if (ontology == null || ontology.getProjectName() == null)
      throw new java.io.IOException("Ontology hosting project is unavailable");
    String project = ontology.getProjectName();
    service.requireMaterialWrite(project, org.integratedmodelling.klab.api.services.ResourcesService.SubmissionMode.ADD, user);
    var storage = materialStorage(project, user, true);
    if (storage.isReadOnly() || service.getUrl() == null) throw new java.io.IOException("Writable host and trusted service URL required");
    operation.archive(project, storage.getRootFolder().toPath(), service.getUrl().toString());
  }

  private FileProjectStorage materialStorage(String project, UserScope user, boolean mutation) {
    var descriptor = projectDescriptors.get(project);
    if (descriptor == null || !(descriptor.storage instanceof FileProjectStorage storage))
      throw new IllegalArgumentException("Project material requires service-owned FileProjectStorage");
    if (mutation && projectLocks.containsKey(project)
        && !Objects.equals(projectLocks.get(project), projectLockOwner(user)))
      throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException("Project is locked by another user");
    return storage;
  }

  public synchronized org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial readMaterial(
      org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial material) {
    try {
      var result = org.integratedmodelling.klab.resources.ProjectMaterialIO.retrieve(
          materialStorage(material.getProjectName(), null, false), material);
      if (result != null) result.setServiceId(service.serviceId());
      return result;
    } catch (java.io.IOException e) { throw new org.integratedmodelling.klab.api.exceptions.KlabIOException(e); }
  }

  public synchronized ReviewSubmission.Receipt submitReviewBundle(
      ReviewSubmission.Request request, UserScope user) {
    if (request == null || request.target() == null || request.target().project() == null)
      throw new IllegalArgumentException("A hosting project is required");
    String project = request.target().project();
    boolean comment = "comment".equals(request.kind());
    service.requireProjectOperation(project, CRUDOperation.READ, user);
    if (comment) {
      var target = request.target();
      var host = getProject(project);
      var document = "project".equals(target.kind()) || host == null ? null : host.allDocuments().stream()
          .filter(candidate -> candidate.getUrn().equals(target.urn())).findFirst().orElse(null);
      if ((document == null && !("project".equals(target.kind()) && project.equals(target.urn())))
          || !service.discussionAccess(project, document, user).canComment())
        throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException("Commenting is unavailable for this target");
    } else {
      service.requireMaterialWrite(project, org.integratedmodelling.klab.api.services.ResourcesService.SubmissionMode.ADD, user);
    }
    activeLease(project);
    var storage = materialStorage(project, user, !comment);
    try {
      var bundle = ReviewSubmission.prepare(request, user.getUser().getUsername());
      boolean hasParent = bundle.supersedesRevision() == null;
      for (var input : bundle.inputs()) {
        var bytes = org.integratedmodelling.klab.resources.ProjectMaterialIO.read(storage, input.manifest());
        if (bytes == null || !ReviewSubmission.hash(bytes).equals(input.sha256()))
          throw new IllegalArgumentException("Review input is missing or has changed: " + input.manifest());
        if (!hasParent && input.manifest().startsWith("review/proposals/")) {
          var payloadPath = input.manifest().substring(0, input.manifest().lastIndexOf('/') + 1)
              + "proposal.yaml";
          var payload = org.integratedmodelling.klab.resources.ProjectMaterialIO.read(storage, payloadPath);
          hasParent = ReviewSubmission.matchesPredecessor(bytes, payload, bundle, request.target());
        }
      }
      if (!hasParent) throw new IllegalArgumentException("Missing superseded proposal in review inputs");
      org.integratedmodelling.klab.resources.ProjectMaterialIO.addReviewBundle(
          storage, bundle.directory(), bundle.files());
      return bundle.receipt();
    } catch (java.io.IOException e) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabIOException(e);
    }
  }

  @FunctionalInterface
  public interface ReviewApplication {
    void record(String resultingRevision, String resultingText) throws java.io.IOException;
  }

  /** Called before updating the ontology, inside withOwnedProjectLock. */
  public synchronized ReviewApplication prepareReviewApplication(String project, String ontology,
      String baseRevision, String baseText, List<ReviewSubmission.Input> inputs, UserScope user) throws java.io.IOException {
    return ReviewSubmission.prepareApplication(materialStorage(project, user, true),
        new ReviewSubmission.Target(project, "ontology", ontology), user.getUser().getUsername(), baseRevision, baseText, inputs);
  }

  public record ReviewStaging(boolean comments, boolean material) {}

  public synchronized ReviewStaging projectReviewStaging(String project, UserScope user) {
    activeLease(project);
    var descriptor = projectDescriptors.get(project);
    var owner = projectLocks.get(project);
    boolean writable = descriptor != null && descriptor.storage instanceof FileProjectStorage storage
        && storage.isTracked() && !storage.isReadOnly();
    return new ReviewStaging(writable, writable && (owner == null || owner.equals(projectLockOwner(user))));
  }

  public synchronized ReviewSubmission.Receipt submitReviewEvidence(ReviewSubmission.Evidence request, UserScope user) {
    if (request == null || request.target() == null || request.target().project() == null)
      throw new IllegalArgumentException("A hosting project is required");
    String project = request.target().project();
    service.requireProjectOperation(project, CRUDOperation.READ, user);
    if (!service.canProjectOperation(project, CRUDOperation.UPDATE, user)
        && !service.canProjectOperation(project, CRUDOperation.CREATE, user))
      service.requireProjectOperation(project, CRUDOperation.UPDATE, user);
    activeLease(project);
    var storage = materialStorage(project, user, true);
    try {
      var bundle = ReviewSubmission.prepareEvidence(request, user.getUser().getUsername());
      org.integratedmodelling.klab.resources.ProjectMaterialIO.addReviewBundle(storage, bundle.directory(), bundle.files());
      return new ReviewSubmission.Receipt(bundle.directory() + "/evidence.json",
          ReviewSubmission.hash(bundle.files().get("evidence.json")));
    } catch (java.io.IOException e) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabIOException(e);
    }
  }

  public synchronized List<ResourceSet> writeMaterial(
      org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial material,
      org.integratedmodelling.klab.api.services.ResourcesService.SubmissionMode mode, UserScope user) {
    service.requireMaterialWrite(material.getProjectName(), mode, user);
    var storage = materialStorage(material.getProjectName(), user, true);
    try {
      boolean existed = org.integratedmodelling.klab.resources.ProjectMaterialIO.exists(storage, material.getPath());
      if (material.isDirectory())
        org.integratedmodelling.klab.resources.ProjectMaterialIO.createDirectory(storage, material, mode);
      else
        org.integratedmodelling.klab.resources.ProjectMaterialIO.write(storage, material.getPath(), material.getContent(), mode);
      return materialChange(material, existed ? CRUDOperation.UPDATE : CRUDOperation.CREATE, storage);
    } catch (java.io.IOException e) { throw new org.integratedmodelling.klab.api.exceptions.KlabIOException(e); }
  }

  public synchronized List<ResourceSet> deleteMaterial(
      org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial material, UserScope user) {
    service.requireProjectOperation(material.getProjectName(), CRUDOperation.DELETE, user);
    var storage = materialStorage(material.getProjectName(), user, true);
    try {
      boolean deleted = material.isDirectory()
          ? org.integratedmodelling.klab.resources.ProjectMaterialIO.deleteDirectory(storage, material.getPath())
          : org.integratedmodelling.klab.resources.ProjectMaterialIO.delete(storage, material.getPath());
      if (!deleted) return List.of();
      return materialChange(material, CRUDOperation.DELETE, storage);
    } catch (java.io.IOException e) { throw new org.integratedmodelling.klab.api.exceptions.KlabIOException(e); }
  }

  private List<ResourceSet> materialChange(org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial material,
      CRUDOperation operation, FileProjectStorage storage) {
    var change = new ResourceSet.Resource(operation, service.serviceId(), material.getUrn(),
        material.getProjectName(), Version.EMPTY_VERSION, KlabAsset.KnowledgeClass.ADDITIONAL_MATERIAL,
        System.currentTimeMillis(), false);
    var result = ResourceSet.of(change);
    result.setWorkspace(getWorkspaceForProject(material.getProjectName()));
    addRepositoryState(List.of(result), projectDescriptors.get(material.getProjectName()), storage.getRepositoryState());
    return List.of(result);
  }

  private void refreshWorldviewMembership() {
    _worldview = null;
    _ontologyOrder = null;
    worldviewProvider = false;
    adoptedWorldview = null;
    for (var descriptor : projectDescriptors.values()) {
      String worldview = descriptor.manifest == null ? null : descriptor.manifest.getDefinedWorldview();
      if (worldview != null && !worldview.isBlank()) {
        worldviewProvider = true;
        if (adoptedWorldview == null) adoptedWorldview = worldview;
      }
    }
  }

  public WorkspaceImpl getWorkspace(String workspaceName) {
    var info = resourcesKbox.getStatus(workspaceName, null);
    if (info != null && info.getKnowledgeClass() == KlabAsset.KnowledgeClass.WORKSPACE) {
      refreshWorkspaceSettings(info);
    }
    return updateStatus(this.workspaces.get(workspaceName));
  }

  public Collection<Workspace> getWorkspaces() {
    List<Workspace> ret = new ArrayList<>();
    for (var wsId : configuration.getWorkspaces().keySet()) {
      var workspace = getWorkspace(wsId);
      ret.add(workspace);
    }
    return ret;
  }

  public List<Pair<String, Version>> getUnresolvedProjects() {
    return unresolvedProjects;
  }

  public abstract static class Parser<T extends EObject> {

    @Inject protected IParser parser;

    public Parser() {
      createInjector().injectMembers(this);
    }

    /** Used only after the workspace has registered the shared Observable grammar. */
    private Parser(Supplier<Injector> create, Consumer<Injector> register) {
      var injector = create.get();
      register.accept(injector);
      injector.injectMembers(this);
    }

    protected abstract Injector createInjector();

    public T parse(InputStream input, List<Notification> errors) {
      return parse(new InputStreamReader(input, StandardCharsets.UTF_8), errors);
    }

    /**
     * Parses data provided by an input reader using Xtext and returns the root node of the
     * resulting object tree.
     *
     * @param reader Input reader
     * @return root object node
     * @throws IOException when errors occur during the parsing process
     */
    public T parse(Reader reader, List<Notification> errors) {
      try {
        IParseResult result = parser.parse(reader);
        for (var error : result.getSyntaxErrors()) {
          var context = new org.integratedmodelling.klab.api.services.runtime.impl.NotificationImpl.LexicalContextImpl();
          context.setOffsetInDocument(error.getOffset());
          context.setLength(error.getLength());
          errors.add(
              Notification.create(
                  error.getSyntaxErrorMessage().getMessage(), Notification.Level.Error, context));
        }
        return (T) result.getRootASTElement();
      } catch (Throwable throwable) {
        errors.add(Notification.create(throwable));
      }
      return null;
    }

    public abstract Version getVersion();

    public abstract String getLanguageId();

    public abstract String getLanguageSimpleName();

    public abstract Collection<String> getKeywords();
  }

  /**
   * Retrieve the worldview WE have.
   *
   * @deprecated the normal retrieve resource set + merge workflow should be used on as many
   *     services as available before building the final Worldview object. Dependencies will need to
   *     be negotiated across multiple results when merging.
   * @return
   */
  public synchronized Worldview getWorldview() {

    // Source changes invalidate this snapshot. Do not re-log the same validation failures
    // for every reasoner discovery poll while the user is correcting them.
    if (_worldview != null) return _worldview;
    if (_worldview == null) {

      _worldview = new WorldviewImpl();
      _worldview.getOntologies().addAll(getOntologies(true));
      var projectSources = new java.util.TreeMap<String, String>();
      _worldview.getMetadata().put(Worldview.PROJECT_SOURCES, projectSources);
      // basic validations: non-empty, first must be root, take the worldview name from it
      // go back to the projects and load all observation strategies, adding project metadata
      for (var pd : projectDescriptors.values().stream()
          .sorted(Comparator.comparing(descriptor -> descriptor.name)).toList()) {
        if (pd.manifest.getDefinedWorldview() == null || pd.manifest.getDefinedWorldview().isBlank()) {
          continue;
        }

        projectSources.put(pd.name, service.serviceId());
        DefaultObserver.mergeMetadata(_worldview.getMetadata(), projectMetadata(pd), pd.name,
            message -> _worldview.getNotifications().add(Notification.warning(message)));

        if (pd.externalProject != null) {
          for (var strategy : pd.externalProject.getObservationStrategies()) {
            _worldview.getObservationStrategies().add(strategy);
          }
        } else {
          for (var strategyUrl : pd.storage.listResources(ProjectStorage.ResourceType.STRATEGY)) {
            var notifications = new ArrayList<Notification>();
            var parsed = strategyParser.parseStrategies(strategyUrl, pd.name, notifications);
            if (parsed == null) {
              _worldview.getNotifications().addAll(notifications);
              _worldview.setEmpty(true);
              return _worldview;
            }
            var timestamp =
                strategyUrl.getFile().isEmpty()
                    ? System.currentTimeMillis()
                    : new File(strategyUrl.getFile()).lastModified();
            _worldview
                .getObservationStrategies()
                .add(
                    validateSemanticAsset(
                        LanguageAdapter.INSTANCE.adaptStrategies(
                            parsed, pd.name, notifications, timestamp)));
          }
        }
      }
    }

    /*
    Validate the first ontology as the root ontology and set the worldview name from it
     */
    if (!_worldview.getOntologies().isEmpty()) {

      for (var ontology : _worldview.getOntologies()) {
        if (Utils.Notifications.hasErrors(ontology.getNotifications())) {
          _worldview.setEmpty(true);
          scope.error(
              "Namespace "
                  + ontology.getUrn()
                  + " has fatal errors: worldview "
                  + "is "
                  + "inconsistent");
        }
      }

      KimOntology root = _worldview.getOntologies().get(0);
      if (!(root.getDomain() == KimOntology.rootDomain)) {
        _worldview.setEmpty(true);
        scope.error(
            "The first namespace in the worldview is not the root namespace: worldview "
                + "is inconsistent");
      } else {
        _worldview.setUrn(root.getUrn());
      }
    } else {
      _worldview.setEmpty(true);
    }

    return _worldview;
  }

  private synchronized void saveConfiguration() {
    var config = BaseService.getFileInConfigurationDirectory(startupOptions, "resources.yaml").toPath();
    try {
      var temporary = java.nio.file.Files.createTempFile(config.getParent(), ".resources-", ".yaml");
      try {
        org.integratedmodelling.common.utils.Utils.YAML.save(this.configuration, temporary.toFile());
        java.nio.file.Files.move(temporary, config, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      } finally {
        java.nio.file.Files.deleteIfExists(temporary);
      }
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException("Cannot save Resources project configuration", e);
    }
  }

  /**
   * TODO this one MUST ALSO update the BUILD number in the version, so that whoever uses this can
   * see the changes. and reload. The build number only applies to the document and is not saved
   * with the project.
   *
   * @param projectName
   * @param documentType
   * @param contents
   * @param lockingScope
   * @return
   */
  /** Save source and syntax diagnostics only. All queue operations share the file-change monitor. */
  public synchronized List<ResourceSet> saveDeferred(KlabDocument<?> document, UserScope requester) {
    var project = document.getProjectName();
    activeLease(project);
    var owner = projectLockOwner(requester);
    if (owner == null || !owner.equals(projectLocks.get(project)) || !service.canEditProject(project, requester))
      throw new KlabIllegalArgumentException("Deferred save requires the project's edit lock");
    var descriptor = projectDescriptors.get(project);
    if (descriptor == null || !(descriptor.storage instanceof FileProjectStorage storage))
      throw new KlabIllegalArgumentException("Project is not locally editable");
    var type = ProjectStorage.ResourceType.classify(document);
    if (type != ProjectStorage.ResourceType.ONTOLOGY && type != ProjectStorage.ResourceType.MODEL_NAMESPACE)
      throw new KlabIllegalArgumentException("Only ontologies and namespaces support deferred validation");
    var urn = document.getUrn();
    if (type == ProjectStorage.ResourceType.ONTOLOGY && !supportsProjectOntologies(project))
      return updateDocument(project, AuthoringSource.selector(document), type, document.getSourceCode(), false, requester);
    if (document.getSourceCode() == null || storage.locate(urn, type) == null)
      throw new KlabIllegalArgumentException("Deferred save requires an existing document and source");
    KlabDocument<?> parsed;
    syntaxOnly.set(true);
    try {
      parsed = type == ProjectStorage.ResourceType.ONTOLOGY
          ? readOntology(document.getSourceCode(), System.currentTimeMillis(), project, urn)
          : readNamespace(document.getSourceCode(), System.currentTimeMillis(), project, urn);
    } finally { syntaxOnly.remove(); }
    if (parsed == null || !urn.equals(parsed.getUrn()))
      throw new KlabIllegalArgumentException("Save namespace renames with automatic validation enabled");
    var key = project + ":" + type + ":" + urn;
    var previous = deferredDocuments.get(key);
    var baseline = previous != null ? previous.baseline()
        : type == ProjectStorage.ResourceType.ONTOLOGY ? getOntology(project, urn) : getNamespace(urn);
    var url = storage.update(type, urn, urn, document.getSourceCode(), false);
    deferredDocuments.put(key, new DeferredDocument(owner, project, descriptor.workspace, type, url, baseline, parsed));
    parsed.getMetadata().put(org.integratedmodelling.klab.api.services.ResourcesService.VALIDATION_DEFERRED_METADATA, true);
    if (parsed instanceof KimOntology ontology) {
      _ontologyMap.put(urn, ontology);
      if (_ontologyOrder != null) _ontologyOrder = _ontologyOrder.stream()
          .map(existing -> urn.equals(existing.getUrn()) ? ontology : existing).collect(toList());
    } else {
      var namespace = (KimNamespace) parsed;
      _namespaceMap.put(urn, namespace);
      if (_namespaceOrder != null) _namespaceOrder = _namespaceOrder.stream()
          .map(existing -> urn.equals(existing.getUrn()) ? namespace : existing).collect(toList());
    }
    var result = new LinkedHashMap<String, ResourceSet>();
    addToResultSet(parsed, descriptor.workspace, result).setOperation(CRUDOperation.UPDATE);
    // No worldview event: dependents and the reasoner retain the last validated version.
    return new ArrayList<>(result.values());
  }

  /** Flush only this principal's queued edits, using the latest saved source for each document. */
  public synchronized List<ResourceSet> validateDeferred(String workspace, UserScope requester) {
    var owner = projectLockOwner(requester);
    if (owner == null) throw new KlabIllegalArgumentException("Validation requires an authenticated editor");
    var pending = deferredDocuments.entrySet().stream()
        .filter(e -> e.getValue().workspace().equals(workspace)
            && (e.getValue().owner().equals(owner) || owner.equals(projectLocks.get(e.getValue().project())))).toList();
    var checkedLeases = new HashSet<String>();
    for (var entry : pending) {
      var project = entry.getValue().project();
      if (checkedLeases.add(project)) activeLease(project);
      if (!owner.equals(projectLocks.get(project)) || !service.canEditProject(project, requester))
        throw new KlabIllegalArgumentException("Validation requires edit permission and the project lock");
    }
    var changes = new LinkedHashMap<String, List<Triple<ProjectStorage.ResourceType, CRUDOperation, URL>>>();
    for (var entry : pending) {
      var edit = entry.getValue();
      deferredDocuments.remove(entry.getKey());
      if (edit.baseline() instanceof KimOntology ontology) {
        if (supportsProjectOntologies(edit.project())) _ontologyMap.put(ontology.getUrn(), ontology);
        else retainRejectedOntology(validateOntologyProject(ontology), edit.url());
      }
      else if (edit.baseline() instanceof KimNamespace namespace) _namespaceMap.put(namespace.getUrn(), namespace);
      changes.computeIfAbsent(edit.project(), ignored -> new ArrayList<>())
          .add(Triple.of(edit.type(), CRUDOperation.UPDATE, edit.url()));
    }
    var results = new ArrayList<ResourceSet>();
    try {
      for (var change : changes.entrySet()) results.addAll(handleFileChange(change.getKey(), change.getValue()));
    } catch (RuntimeException failure) {
      loading.set(false);
      pending.forEach(entry -> {
        deferredDocuments.put(entry.getKey(), entry.getValue());
        var saved = entry.getValue().saved();
        if (saved instanceof KimOntology ontology) {
          if (supportsProjectOntologies(entry.getValue().project())) _ontologyMap.put(ontology.getUrn(), ontology);
          else retainRejectedOntology(validateOntologyProject(ontology), entry.getValue().url());
        }
        else if (saved instanceof KimNamespace namespace) _namespaceMap.put(namespace.getUrn(), namespace);
      });
      throw failure;
    }
    return results;
  }

  public synchronized List<ResourceSet> updateDocument(
      String projectName,
      String documentUrn,
      ProjectStorage.ResourceType documentType,
      String contents,
      boolean overwriteExisting,
      Scope lockingScope) {

    activeLease(projectName);
    String lockingAuthorization = projectLockOwner(lockingScope);
    List<ResourceSet> ret = new ArrayList<>();

    if (lockingAuthorization == null
        || !lockingAuthorization.equals(projectLocks.get(projectName))) {
      return List.of(
          ResourceSet.empty(
              Notification.error("Project " + projectName + " is not locked. Update ignored.")));
    }

    var pd = projectDescriptors.get(projectName);
    if (pd == null || !(pd.storage instanceof FileProjectStorage)) {
      return List.of(
          ResourceSet.empty(
              Notification.error(
                  "Project " + projectName + " is not handled by this service. Update ignored.")));
    }

    if (documentType == ProjectStorage.ResourceType.ONTOLOGY && !supportsProjectOntologies(projectName))
      return updateRejectedOntologyDocument(projectName, documentUrn, contents, (FileProjectStorage) pd.storage);
    if (AuthoringSource.decode(documentUrn) != null)
      return List.of(ResourceSet.empty(Notification.error("Authoring source selector is not supported for this document")));
    if (!(documentType == ProjectStorage.ResourceType.ONTOLOGY && !supportsProjectOntologies(projectName))
        && lockingScope instanceof UserScope requester && deferredDocuments != null
        && deferredDocuments.values().stream().anyMatch(edit -> edit.project().equals(projectName)
            && edit.owner().equals(lockingAuthorization))) {
      ret.addAll(validateDeferred(pd.workspace, requester));
    }

    /*
    file storage: modify as specified
     */
    List<Notification> notifications = new ArrayList<>();
    var parsed = documentUrn;
    try {
      var declaredUrn =
          switch (documentType) {
            case ONTOLOGY ->
                ontologyParser
                    .parse(new StringReader(contents), notifications)
                    .getNamespace()
                    .getName();
            case MODEL_NAMESPACE ->
                namespaceParser
                    .parse(new StringReader(contents), notifications)
                    .getNamespace()
                    .getName();
            case BEHAVIOR, BEHAVIOR_COMPONENT, APPLICATION, SCRIPT, TESTCASE -> {
              var behavior = readBehavior(contents, System.currentTimeMillis(), projectName);
              yield behavior == null ? null : behavior.getUrn();
            }
            case STRATEGY ->
                strategyParser
                    .parse(new StringReader(contents), notifications)
                    .getName();
            default -> throw new KlabUnimplementedException("parsing new " + documentType);
          };
      if (declaredUrn != null && !declaredUrn.isBlank()) {
        parsed = declaredUrn;
      }
    } catch (Throwable throwable) {
      // Invalid source is still the source of truth. Keep the current URN so the file remains
      // addressable and editable; the subsequent reload will attach parser diagnostics.
      notifications.add(Notification.error("Cannot parse document declaration", throwable));
    }

    if (pd.storage instanceof FileProjectStorage fileProjectStorage) {

      // do the update in the stored project and screw it
      var previousUrl = fileProjectStorage.locate(documentUrn, documentType);
      var targetExisted =
          !documentUrn.equals(parsed) && fileProjectStorage.locate(parsed, documentType) != null;
      var url =
          fileProjectStorage.update(documentType, documentUrn, parsed, contents, overwriteExisting);

      ret.addAll(
          documentUrn.equals(parsed)
              ? handleFileChange(
                  projectName, List.of(Triple.of(documentType, CRUDOperation.UPDATE, url)))
              : handleFileChange(
                  projectName,
                  List.of(
                      Triple.of(documentType, CRUDOperation.DELETE, previousUrl),
                      Triple.of(
                          documentType,
                          targetExisted ? CRUDOperation.UPDATE : CRUDOperation.CREATE,
                          url))));
    }

    return ret;
  }

  public synchronized List<ResourceSet> deleteDocument(
      String projectName,
      ProjectStorage.ResourceType resourceType,
      String documentUrn,
      Scope lockingScope) {

    activeLease(projectName);
    List<ResourceSet> ret = new ArrayList<>();
    String lockingAuthorization = projectLockOwner(lockingScope);

    if (lockingAuthorization == null
        || !lockingAuthorization.equals(projectLocks.get(projectName))) {
      return List.of(
          ResourceSet.empty(
              Notification.error("Project " + projectName + " is not locked. Update ignored.")));
    }

    var pd = projectDescriptors.get(projectName);
    if (pd == null || !(pd.storage instanceof FileProjectStorage fileProjectStorage)) {
      return List.of(
          ResourceSet.empty(
              Notification.error(
                  "Project " + projectName + " is not handled by this service. Update ignored.")));
    }

    if (resourceType == ProjectStorage.ResourceType.ONTOLOGY && !supportsProjectOntologies(projectName))
      return deleteRejectedOntologyDocument(projectName, documentUrn, fileProjectStorage);

    if (AuthoringSource.decode(documentUrn) != null)
      return List.of(ResourceSet.empty(Notification.error("Authoring source selector is not supported for this document")));
    var dependents = dependents(documentUrn);
    if (!dependents.isEmpty()) {
      return List.of(
          ResourceSet.empty(
              Notification.error(
                  "Document "
                      + documentUrn
                      + " cannot be deleted as it is referenced by "
                      + String.join(", ", dependents))));
    }

    try {
      var document = fileProjectStorage.locate(documentUrn, resourceType);
      if (document != null) {
        this.loading.set(true);
        fileProjectStorage.deleteDocument(documentUrn, resourceType);
        var result = new ResourceSet();
        result.setWorkspace(getWorkspaceForProject(projectName));
        result.getServices().put(service.serviceId(), service.getUrl());

        switch (resourceType) {
          case MODEL_NAMESPACE -> {
            var previous = _namespaceMap.remove(documentUrn);
            if (previous != null) {
              _namespaceOrder =
                  _namespaceOrder.stream()
                      .filter(urn -> !urn.equals(documentUrn))
                      .collect(Collectors.toList());
              service.modelKbox().clearNamespace(documentUrn, service.serviceScope());
              result
                  .getNamespaces()
                  .add(
                      new ResourceSet.Resource(
                          CRUDOperation.DELETE,
                          service.serviceId(),
                          documentUrn,
                          projectName,
                          previous.getVersion(),
                          KlabAsset.KnowledgeClass.NAMESPACE,
                          document.getFile().isEmpty()
                              ? 0
                              : new File(document.getFile()).lastModified(),
                          false));
              result
                  .getNotifications()
                  .add(Notification.info("Namespace " + documentUrn + " was removed from the working tree"));
            } else {
              result
                  .getNotifications()
                  .add(Notification.error("Namespace " + documentUrn + " not found"));
            }
          }
          case ONTOLOGY -> {
            var previous = _ontologyMap.remove(documentUrn);
            _ontologyOrder =
                _ontologyOrder.stream()
                    .filter(o -> !o.getUrn().equals(documentUrn))
                    .collect(Collectors.toList());
            _worldviewOntologies = _worldviewOntologies.stream()
                .filter(o -> !o.getUrn().equals(documentUrn))
                .collect(Collectors.toList());
            if (previous != null) {
              // this may or may not end up in the result set
              var worldviewChange = new ResourceSet();
              worldviewChange.setWorkspace(Worldview.WORLDVIEW_WORKSPACE_IDENTIFIER);
              worldviewChange.getServices().put(service.serviceId(), service.getUrl());
              worldviewChange
                  .getOntologies()
                  .add(
                      new ResourceSet.Resource(
                          CRUDOperation.DELETE,
                          service.serviceId(),
                          documentUrn,
                          projectName,
                          previous.getVersion(),
                          KlabAsset.KnowledgeClass.ONTOLOGY,
                          previous.getLastUpdateTimestamp(),
                          false));
              if (isWorldviewProvider()) {
                ret.add(worldviewChange);
              }
              result
                  .getOntologies()
                  .add(
                      new ResourceSet.Resource(
                          CRUDOperation.DELETE,
                          service.serviceId(),
                          documentUrn,
                          projectName,
                          previous.getVersion(),
                          KlabAsset.KnowledgeClass.ONTOLOGY,
                          previous.getLastUpdateTimestamp(),
                          false));
              result
                  .getNotifications()
                  .add(Notification.info("Ontology " + documentUrn + " was removed from the working tree"));

            } else {
              result
                  .getNotifications()
                  .add(Notification.error("Ontology " + documentUrn + " not found"));
            }
          }
          case BEHAVIOR, BEHAVIOR_COMPONENT, APPLICATION, SCRIPT, TESTCASE -> {
            var previous = _behaviorMap.remove(documentUrn);
            _behaviorOrder =
                _behaviorOrder.stream()
                    .filter(o -> !o.getUrn().equals(documentUrn))
                    .collect(Collectors.toList());
            if (previous != null) {
              result
                  .getBehaviors()
                  .add(
                      new ResourceSet.Resource(
                          CRUDOperation.DELETE,
                          service.serviceId(),
                          documentUrn,
                          projectName,
                          previous.getVersion(),
                          KlabAsset.classify(previous),
                          previous.getLastUpdateTimestamp(),
                          false));
              result
                  .getNotifications()
                  .add(Notification.info("Behavior " + documentUrn + " was removed from the working tree"));

            } else {
              result
                  .getNotifications()
                  .add(Notification.error("Behavior " + documentUrn + " not found"));
            }
          }
          case STRATEGY -> {
            var previous = _observationStrategyDocumentMap.remove(documentUrn);
            _observationStrategyDocuments =
                _observationStrategyDocuments.stream()
                    .filter(o -> !o.getUrn().equals(documentUrn))
                    .collect(Collectors.toList());
            if (_worldview != null) {
              _worldview.setObservationStrategies(_observationStrategyDocuments);
            }
            if (previous != null) {
              result
                  .getObservationStrategies()
                  .add(
                      new ResourceSet.Resource(
                          CRUDOperation.DELETE,
                          service.serviceId(),
                          documentUrn,
                          projectName,
                          previous.getVersion(),
                          KlabAsset.KnowledgeClass.OBSERVATION_STRATEGY_DOCUMENT,
                          previous.getLastUpdateTimestamp(),
                          false));
              result
                  .getNotifications()
                  .add(
                      Notification.info(
                          "Observation strategy " + documentUrn + " was removed from the working tree"));

            } else {
              result
                  .getNotifications()
                  .add(Notification.error("Strategy " + documentUrn + " not found"));
            }
          }
        }
        ret.add(result);
      } else {
        return List.of(ResourceSet.empty(Notification.error(
            "Document " + documentUrn + " was not found", UIView.Interactivity.DISPLAY)));
      }
    } catch (Exception e) {
      return List.of(ResourceSet.empty(Notification.error(e.getMessage(), e, UIView.Interactivity.DISPLAY)));
    } finally {
      this.loading.set(false);
    }

    if (!ret.isEmpty()) {
      addRepositoryState(ret, pd, fileProjectStorage.getRepositoryState());
      if (pd.workspace != null) {
        createProjectData(projectName, pd.workspace);
      }
    }

    return ret;
  }

  public List<ResourceSet> createEmptyDocument(
      String projectName,
      ProjectStorage.ResourceType documentType,
      String documentUrn,
      Scope lockingScope) {

    List<ResourceSet> ret = new ArrayList<>();
    String lockingAuthorization = projectLockOwner(lockingScope);

    if (lockingAuthorization == null
        || !lockingAuthorization.equals(projectLocks.get(projectName))) {
      return List.of(
          ResourceSet.empty(
              Notification.error("Project " + projectName + " is not locked. Update ignored.")));
    }

    var pd = projectDescriptors.get(projectName);
    if (pd == null || !(pd.storage instanceof FileProjectStorage fileProjectStorage)) {
      return List.of(
          ResourceSet.empty(
              Notification.error(
                  "Project " + projectName + " is not handled by this service. Update ignored.")));
    }

    try {
      if (documentType == ProjectStorage.ResourceType.ONTOLOGY && !supportsProjectOntologies(projectName)
          && rejectedOntologyAlreadyExists(projectName, documentUrn))
        return List.of(ResourceSet.empty(Notification.error("DUPLICATE_ONTOLOGY_URN: Existing retained source; no new file was created")));
      var document =
          fileProjectStorage.create(
              documentUrn,
              documentType,
              Templates.getTemplateContent(documentType, documentUrn),
              lockingScope);
      if (document != null) {
        return handleFileChange(
            projectName, List.of(Triple.of(documentType, CRUDOperation.CREATE, document)));
      }
    } catch (Exception e) {
      return List.of(ResourceSet.empty(Notification.error(e.getMessage(), e)));
    }

    return ret;
  }

  public LanguageDescriptor getLanguageDescriptor() {
    var ret = new LanguageDescriptor();
    ret.getLanguages()
        .put(KlabLanguage.KIM, getLanguageInfo(KlabLanguage.KIM.languageName(), namespaceParser));
    ret.getLanguages()
        .put(
            KlabLanguage.OBSERVATION,
            getLanguageInfo(KlabLanguage.OBSERVATION.languageName(), strategyParser));
    ret.getLanguages()
        .put(
            KlabLanguage.K_ACTORS,
            getLanguageInfo(KlabLanguage.K_ACTORS.languageName(), behaviorParser));
    ret.getLanguages()
        .put(
            KlabLanguage.WORLDVIEW,
            getLanguageInfo(KlabLanguage.WORLDVIEW.languageName(), ontologyParser));
    return ret;
  }

  private LanguageDescriptor.LanguageInfo getLanguageInfo(String id, Parser<?> parser) {
    var ret = new LanguageDescriptor.LanguageInfo();
    ret.setId(parser.getLanguageId());
    ret.getKeywords().addAll(parser.getKeywords());
    ret.setName(parser.getLanguageSimpleName());
    ret.setName(id);
    ret.setVersion(parser.getVersion());
    return ret;
  }
}
