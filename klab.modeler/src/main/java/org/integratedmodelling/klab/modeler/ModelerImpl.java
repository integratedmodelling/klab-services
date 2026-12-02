package org.integratedmodelling.klab.modeler;

import fi.iki.elonen.SimpleWebServer;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.common.services.client.engine.TableModel;
import org.integratedmodelling.common.services.client.engine.TableObservation;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.common.view.AbstractUIController;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.configuration.Configuration;
import org.integratedmodelling.klab.api.configuration.PropertyHolder;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.RepositoryState;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.engine.Engine;
import org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException;
import org.integratedmodelling.klab.api.exceptions.KlabIOException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectStorage;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.knowledge.organization.impl.WorkspaceImpl;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsBehaviorImpl;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservationStrategiesImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KlabDocumentImpl;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.view.UIController;
import org.integratedmodelling.klab.api.view.UIReactor;
import org.integratedmodelling.klab.api.view.UIView;
import org.integratedmodelling.klab.api.view.modeler.Modeler;
import org.integratedmodelling.klab.api.view.modeler.navigation.NavigableAsset;
import org.integratedmodelling.klab.api.view.modeler.navigation.NavigableContainer;
import org.integratedmodelling.klab.api.view.modeler.navigation.NavigableDocument;
import org.integratedmodelling.klab.modeler.configuration.EngineConfiguration;
import org.integratedmodelling.klab.modeler.model.NavigableKlabStatement;
import org.integratedmodelling.klab.modeler.panels.controllers.DocumentEditorControllerImpl;
import org.integratedmodelling.klab.modeler.views.controllers.*;

/**
 * A {@link UIController} specialized to provide and orchestrate the views and panels that compose
 * the k.Modeler application. Uses an {@link EngineImpl} which will connect to local services if
 * available. Also handles one or more users and keeps a catalog of sessions and contexts, tagging
 * the "current" one in focus in the UI.
 *
 * <p>Call {@link #boot()} in a separate thread when the view is initialized and let the UI events
 * do the rest.
 */
public class ModelerImpl extends AbstractUIController implements Modeler, PropertyHolder {

  private final Map<String, ContextScope> contexts = new LinkedHashMap<>();
  private final java.util.concurrent.atomic.AtomicBoolean replacingCertificate = new java.util.concurrent.atomic.AtomicBoolean();
  private SimpleWebServer httpServer = null;
  private File tempDirectory;
  private int serverPort;
  EngineConfiguration workbench;
  File workbenchDefinition;

  public ModelerImpl() {
    super();
    // read the workbench config
    this.workbenchDefinition =
        Configuration.INSTANCE.getFileWithTemplate(
            "modeler/workbench.yaml", Utils.YAML.asString(new EngineConfiguration()));
    this.workbench = Utils.YAML.load(workbenchDefinition, EngineConfiguration.class);
  }

  public ModelerImpl(UIView uiView) {
    super(uiView);
  }

  private void dispatchServerMessage(
      KlabService.ServiceCapabilities capabilities, Message message) {
    // TODO do things
    System.out.println(
        "SERVER MESSAGE FROM "
            + capabilities.getType()
            + " "
            + capabilities.getServiceId()
            + ": "
            + message);
  }

  @Override
  public List<String> getCertificateUsers() {
    return engine() == null ? List.of() : engine().getCertificateUsers();
  }

  @Override
  public String importCertificate(File file) {
    if (engine() == null) authenticate();
    return engine().importCertificate(file);
  }

  @Override
  public UserScope switchCertificateUser(String username) {
    return changeAuthenticatedUser(engine -> engine.switchCertificateUser(username));
  }

  @Override
  public UserScope installCertificate(File file) {
    return changeAuthenticatedUser(engine -> engine.installCertificate(file));
  }

  private UserScope changeAuthenticatedUser(Function<Engine, UserScope> action) {
    if (!replacingCertificate.compareAndSet(false, true)) {
      throw new IllegalStateException("Certificate authentication is already in progress");
    }
    try {
      if (engine() == null) authenticate();
      var engine = engine();
      var previousOwner = engine.getOwner();
      try {
        return action.apply(engine);
      } finally {
        // A failed activation may have restored the previous identity into a new scope.
        var owner = engine.getOwner();
        if (owner != previousOwner) contexts.clear();
        listenToUser(owner);
      }
    } finally {
      replacingCertificate.set(false);
    }
  }

  @Override
  public Engine createEngine() {
    return new EngineImpl(
        this::updateEngineStatus,
        (service, status) -> dispatch(this, UIEvent.ServiceStatus, service, status));
  }

  private void updateEngineStatus(Engine.Status status) {
    // TODO on local engines active and no federation, setup local federation so that user can get
    //  messages
    var federation = Klab.INSTANCE.getFederationData(user().getUser());
    if (federation == null || federation.getId().equals(Federation.LOCAL_FEDERATION_ID)) {
      if (status.getCondition() == Engine.Status.EngineCondition.ACTIVE_LOCAL_AND_REMOTE
          || status.getCondition() == Engine.Status.EngineCondition.ACTIVE_LOCAL_ONLY) {
        var localRuntime =
            user().getServices(RuntimeService.class).stream()
                .filter(KlabService::isLocal)
                .findAny()
                .orElse(null);

        federation = Klab.INSTANCE.setupLocalFederation(user().getUser(), localRuntime);
        if (federation != null && localRuntime != null) {
          // inform the runtime that the local federation is available
          localRuntime.settings().set(Setting.USE_LOCAL_FEDERATION, Map.of());
        }
      }
    }
    dispatch(this, UIEvent.EngineStatusChanged, status);
  }

  @Override
  protected void createView() {

    /*
    pre-built view controllers. View implementations will self-register upon creation.
     */
    registerViewController(new ServicesViewControllerImpl(this));
    //    registerViewController(new DistributionViewImplController(this));
    registerViewController(new ResourcesNavigatorControllerImpl(this));
    registerViewController(new ContextInspectorControllerImpl(this));
    registerViewController(new AuthenticationViewControllerImpl(this));
    registerViewController(new RuntimeControllerImpl(this));
    registerViewController(new KnowledgeInspectorControllerImpl(this));
    // TODO etc.

    /*
    panel classes
     */
    registerPanelControllerClass(DocumentEditorControllerImpl.class);
  }

  @Override
  public void switchWorkbenchService(
      UIReactor requestingReactor, KlabService.ServiceCapabilities service) {
    // TODO
    super.switchWorkbenchService(requestingReactor, service);
  }

  @Override
  public void switchWorkbench(UIReactor requestingReactor, NavigableContainer container) {
    if (getUI() != null) {
      // we assume that the workspace is mainly intended to show documents and focus on assets.
      // Switching the focal container changes all that, so we first clean everything.
      getUI().cleanWorkspace();
    }
    super.switchWorkbench(requestingReactor, container);
  }

  @Override
  public void configureWorkbench(
      UIReactor requestingReactor, NavigableDocument document, boolean shown) {
    // TODO
    super.configureWorkbench(requestingReactor, document, shown);
  }

  @Override
  public CompletableFuture<Observation> observe(
      ContextScope currentContext, Object asset, boolean adding) {

    List<Object> resolvables = new ArrayList<>();
    List<ResolutionConstraint> constraints = new ArrayList<>();
    if (engine() != null && Boolean.TRUE.equals(
        engine().getSettings().get(Setting.DO_NOT_CREATE_A_DEFAULT_OBSERVER, Boolean.class))) {
      constraints.add(ResolutionConstraint.of(
          ResolutionConstraint.Type.DoNotCreateDefaultObserver, true));
    }

    /** Assets are observed by URN unless they're models or observation definitions */
    if (asset instanceof NavigableKlabStatement<?> navigableAsset) {
      asset = navigableAsset.getDelegate();
    }

    if (asset instanceof Urn urn) asset = urn.getUrn();
    if (asset instanceof String name && Urn.classify(name) == Urn.Type.KIM_OBJECT) {
      if (currentContext == null) return CompletableFuture.failedFuture(new IllegalStateException("Select a digital twin first"));
      try {
        var resources = currentContext.getService(ResourcesService.class);
        var definition = resources.retrieve(name, KimSymbolDefinition.class, currentContext);
        asset = definition == null ? resources.retrieve(name, KimModel.class, currentContext) : definition;
      } catch (RuntimeException failure) {
        return CompletableFuture.failedFuture(failure);
      }
    }

    if (asset instanceof KimSymbolDefinition definition && "grid".equals(definition.getDefineClass())) {
      if (currentContext == null) return CompletableFuture.failedFuture(new IllegalStateException("Create a digital twin before installing its grid"));
      try {
        var alignment = currentContext.getService(RuntimeService.class).configureGrid(definition.getUrn(), currentContext);
        var result=Observation.empty(Notification.info("Grid installed: "+alignment.definitionUrn()));
        for (String warning : alignment.warnings()) result.getNotifications().add(Notification.warning(warning));
        return CompletableFuture.completedFuture(result);
      } catch (RuntimeException ex) {
        return CompletableFuture.failedFuture(ex);
      }
    }

    Observation.NaiveBuilder builder = null;

    if (asset instanceof org.integratedmodelling.klab.api.knowledge.Observable observable) {
      try {
        builder = ObservableSubmission.builder(observable, currentContext);
      } catch (RuntimeException ex) {
        return CompletableFuture.failedFuture(ex);
      }
    }

    if (asset instanceof KlabStatement statement) {

      KimModel table = null;
      if (asset instanceof KimSymbolDefinition symbol && "table".equals(symbol.getDefineClass())) {
        table = new TableModel(symbol).model();
      } else if (asset instanceof KimModel m && TableObservation.isTable(m)) {
        table = m;
      }
      if (asset instanceof KimModel || asset instanceof KimSymbolDefinition) {
        constraints.add(
            ResolutionConstraint.of(
                ResolutionConstraint.Type.ResolutionNamespace, statement.getNamespace()));
        constraints.add(
            ResolutionConstraint.of(
                ResolutionConstraint.Type.ResolutionProject, statement.getProjectName()));
        if (table == null) builder = new Observation.NaiveBuilder(statement, currentContext);
      }
      if (table != null) {
        constraints.add(TableObservation.constraint(table));
        builder = TableObservation.builder(table, currentContext);
      } else if (statement instanceof KimModel model) {
        resolvables.add(model.getObservables().getFirst());
        constraints.add(
            ResolutionConstraint.of(ResolutionConstraint.Type.UsingModel, model.getUrn()));
        builder = new Observation.NaiveBuilder(model, currentContext);
      } else if (statement instanceof KimSymbolDefinition definition) {
        if ("observation".equals(definition.getDefineClass())
            || "query".equals(definition.getDefineClass())) {
          resolvables.add(statement);
          builder = new Observation.NaiveBuilder(definition, currentContext);
        } else if ("observer".equals(definition.getDefineClass())) {
          resolvables.add(statement);
          //          isObserver = true;
          constraints.add(ResolutionConstraint.of(ResolutionConstraint.Type.UseAsObserver));
        }
      } else if (statement instanceof KimConceptStatement conceptStatement) {
        // TODO check observable vs. context (qualities w/ their context etc.)
        resolvables.add(conceptStatement);
        builder = new Observation.NaiveBuilder(conceptStatement, currentContext);
      } else if (statement instanceof KimObservable conceptStatement) {
        // TODO check observable vs. context (qualities w/ their context etc.)
        resolvables.add(conceptStatement);
        builder = new Observation.NaiveBuilder(conceptStatement, currentContext);
      }
    }

    /*
    TODO add scenario constraints - scenario controller (TBI) should keep them between contexts
     */

    if (builder == null) {
      currentContext.warn("No resolvable assets: observation not started");
      return CompletableFuture.completedFuture(Observation.empty());
    }

    var observation = builder.make();

    currentContext.send(
        Message.MessageClass.DigitalTwin,
        Message.MessageType.ObservationSubmissionStarted,
        observation);
    dispatch(
        this,
        UIEvent.ObservationSubmissionStarted,
        currentContext,
        currentContext.getService(RuntimeService.class),
        observation);

    var submissionContext =
        currentContext.withResolutionConstraints(constraints.toArray(ResolutionConstraint[]::new));

    var submission =
        submissionContext
            .getService(RuntimeService.class)
            .submit(observation, submissionContext);
    submission.whenComplete(
        (obs, failure) -> {
          if (failure != null) {
            // Linked digital twins and the local UI must both leave their computing state.
            currentContext.send(
                Message.MessageClass.DigitalTwin,
                Message.MessageType.ObservationSubmissionAborted,
                observation);
            dispatch(
                this,
                UIEvent.ObservationSubmissionAborted,
                currentContext,
                currentContext.getService(RuntimeService.class),
                observation);
            if (!isCancellation(failure)) {
              currentContext.error(
                  "Resolution of observation "
                      + observation
                      + " was aborted due to errors: "
                      + Utils.Exceptions.stackTrace(failure));
            }
            return;
          }

          // Notifications remain client-local. The runtime publishes the successful commit event
          // so that all clients see one authoritative graph update.
          obs.getNotifications().forEach(currentContext::send);
          dispatch(
              this,
              UIEvent.ObservationSubmissionFinished,
              currentContext,
              currentContext.getService(RuntimeService.class),
              obs);
          if (obs.isEmpty()) {
            if (observation.getId() == Observation.QUERY_ID) {
              currentContext.info("Query returned no observations");
            } else {
              currentContext.error("Observation " + observation + " was not resolved due to errors");
            }
          } else {
            currentContext.info(observation.getId() == Observation.QUERY_ID
                ? "Query completed successfully" : "Observation of " + obs + " resolved successfully");
          }
        });
    return submission;
  }

  private static boolean isCancellation(Throwable failure) {
    while (failure != null) {
      if (failure instanceof java.util.concurrent.CancellationException) {
        return true;
      }
      failure = failure.getCause();
    }
    return false;
  }

  //  @Override
  public ContextScope openNewContext(
      DigitalTwin.Configuration configuration, boolean dispatchEvent) {
    var runtimeService = user().getService(RuntimeService.class);
    if (runtimeService == null) {
      user()
          .error("Cannot create a context without a runtime service", UIView.Interactivity.DISPLAY);
      return null;
    }
    return openNewContext(configuration, runtimeService, dispatchEvent);
  }

  /** Create on the selected runtime and enter the same modeler lifecycle as default contexts. */
  public ContextScope openNewContext(
      DigitalTwin.Configuration configuration, RuntimeService runtimeService, boolean dispatchEvent) {
    var ret = user().getUserSession(runtimeService).createContext(configuration);
    if (ret != null) {
      contexts.put(ret.getId(), ret);
      if (dispatchEvent) {
        dispatch(this.getController(), UIEvent.ContextCreated, ret, runtimeService);
      }
    }
    return ret;
  }

  @Override
  public ContextScope createDefaultContext() {
    return createDefaultContext(null);
  }

  @Override
  public ContextScope createDefaultContext(String gridUrn) {
    ContextScope currentContext = null;

    if (currentUser() == null) {
      throw new KlabAuthorizationException("Cannot make observations with an invalid user");
    }

    var name =
        // TODO revise, but it's more fun than DT1, DT2 etc
        Utils.Strings.capitalize(
            Utils.Words.makeUpName(
                "elephant",
                "intelligence",
                "code",
                "planet",
                "environment",
                "cacophony",
                "paradox",
                "conundrum",
                "troglodyte",
                "anaconda",
                "octothorpe",
                "chicken",
                "blasphemy",
                "enema",
                "pain",
                "gibbon",
                "slumgullion",
                "knowledge",
                "wisdom",
                "avocado",
                "suffering",
                "sausage",
                "cucumber"));

    var configuration = defaultDigitalTwinConfiguration(name);

    if (configuration != null) {
      if (gridUrn!=null) configuration=DigitalTwin.Configuration.builder(configuration).grid(gridUrn).build();
      currentContext = openNewContext(configuration, false);
    }

    return currentContext;
  }

  private DigitalTwin.Configuration defaultDigitalTwinConfiguration(String name) {
    var runtime = user().findService(RuntimeService.class, KlabService::isLocal).orElse(null);

    if (runtime == null) {
      user()
          .error(
              "A default digital twin can only be created in a locally running runtime service.",
              UIView.Interactivity.DISPLAY);
      return null;
    }

    return DigitalTwin.Configuration.builder()
        .name(name)
        .serverUrl(runtime.getUrl())
        .serviceId(runtime.serviceId())
        .accessRights(ResourcePrivileges.create(user()))
        .persistence(Persistence.IDLE_TIMEOUT)
        .build();
  }

  @Override
  public void importProject(
      ResourcesService resources,
      String workspaceName,
      String projectUrl,
      boolean overwriteExisting) {

    Thread.ofVirtual()
        .start(
            () -> {
              // TODO use import schema, then resolve project to obtain the ResourceSet
              throw new KlabUnimplementedException("import project");
              //                var ret = admin.importProject(workspaceName, projectUrl,
              // overwriteExisting, currentUser());
              //                if (ret != null) {
              //                    handleResultSets(ret);
              //                }
            });
  }

  @Override
  public void deleteProject(ResourcesService resources, String projectUrl) {

    Thread.ofVirtual()
        .start(
            () -> {
              handleResultSets(
                  resources.delete(
                      projectUrl, KlabAsset.KnowledgeClass.PROJECT, currentUser()));
            });
  }

  @Override
  public boolean updateDocument(
      ResourcesService service,
      String projectName,
      String documentUrn,
      ProjectStorage.ResourceType documentType,
      String updatedContent) {

    Thread.ofVirtual()
        .start(
            () -> {
              try {
                var knowledgeClass = documentKnowledgeClass(documentType);
                KlabAsset document =
                    service.parseAsset(
                        DocumentTemplates.sourceUrl(documentType, documentUrn, updatedContent),
                        knowledgeClass.getAssetClass(),
                        currentUser());
                if (document == null) {
                  document = emptyDocument(documentType);
                }
                var editableDocument =
                    documentUpdatePayload(document, projectName, documentUrn, updatedContent);
                if (editableDocument != null) {
                  handleResultSets(
                      service.submit(
                          editableDocument, ResourcesService.SubmissionMode.UPDATE, currentUser()));
                } else {
                  handleResultSets(
                      List.of(
                          ResourceSet.empty(
                              Notification.error(
                                  "Cannot update document "
                                      + documentUrn
                                      + ": the edited source could not be parsed as a mutable "
                                      + documentType
                                      + " document"))));
                }
              } catch (Throwable throwable) {
                handleResultSets(
                    List.of(
                        ResourceSet.empty(
                            Notification.error(
                                "Cannot update document " + documentUrn, throwable))));
              }
            });
    return true;
  }

  static KlabAsset documentUpdatePayload(
      KlabAsset retrieved, String projectName, String documentUrn, String updatedContent) {
    if (retrieved instanceof KActorsBehavior behavior) {
      var update = new KActorsBehaviorImpl();
      update.setUrn(documentUrn);
      update.setBehaviorType(behavior.getBehaviorType());
      update.setProjectName(projectName);
      update.setSourceCode(updatedContent);
      return update;
    }
    if (retrieved instanceof KlabDocumentImpl<?> editableDocument) {
      if (editableDocument.getUrn() == null || editableDocument.getUrn().isBlank()) {
        editableDocument.setUrn(documentUrn);
      }
      editableDocument.setProjectName(projectName);
      editableDocument.setSourceCode(updatedContent);
      return editableDocument;
    }
    return null;
  }

  private static KlabAsset emptyDocument(ProjectStorage.ResourceType documentType) {
    return switch (documentType) {
      case ONTOLOGY -> new KimOntologyImpl();
      case MODEL_NAMESPACE -> new KimNamespaceImpl();
      case STRATEGY -> new KimObservationStrategiesImpl();
      case BEHAVIOR, BEHAVIOR_COMPONENT, APPLICATION, SCRIPT, TESTCASE -> {
        var behavior = new KActorsBehaviorImpl();
        behavior.setBehaviorType(
            switch (documentType) {
              case APPLICATION -> KActorsBehavior.Type.APP;
              case SCRIPT -> KActorsBehavior.Type.SCRIPT;
              case TESTCASE -> KActorsBehavior.Type.UNITTEST;
              default -> KActorsBehavior.Type.BEHAVIOR;
            });
        yield behavior;
      }
      default -> throw new KlabUnimplementedException("No editable document for " + documentType);
    };
  }

  @Override
  public void deleteAsset(ResourcesService resources, NavigableAsset asset) {

    if (asset instanceof KlabDocument<?> document) {
      Thread.ofVirtual()
          .start(
              () -> {
                try {
                  var ret = resources.delete(
                        document.getProjectName() + "/" + document.getUrn(),
                        KlabAsset.classify(document), currentUser());
                  handleResultSets(ret);
                } catch (Exception e) {
                  handleResultSets(List.of(ResourceSet.empty(
                      Notification.error(e, org.integratedmodelling.klab.api.view.UIView.Interactivity.DISPLAY))));
                }
              });
    }
  }

  @Override
  public void manageProject(
      ResourcesService resources,
      String projectId,
      RepositoryState.Operation operation,
      String... arguments) {

    Thread.ofVirtual()
        .start(
            () -> {
              try {
                var ret = resources.manageRepository(projectId, operation, currentUser(), null, arguments);
                handleResultSets(ret);
              } catch (Exception e) {
                handleResultSets(List.of(ResourceSet.empty(
                    Notification.error(e, org.integratedmodelling.klab.api.view.UIView.Interactivity.DISPLAY))));
              }
            });
  }

  @Override
  public boolean handleResultSets(List<ResourceSet> ret) {
    var result = true;
    if (ret != null && !ret.isEmpty()) {
      for (var change : ret) {
        if (change.isEmpty() || Utils.Notifications.hasErrors(change.getNotifications())) {
          result = false;
        }
        dispatch(
            this,
            UIEvent.WorkspaceModified,
            getUI() == null ? change : getUI().processAlerts(change));
      }
    }
    return result;
  }

  @Override
  public void editProperties(ResourcesService service, String projectId) {}

  @Override
  public boolean createDocument(
      ResourcesService service,
      String projectName,
      String newDocumentUrn,
      ProjectStorage.ResourceType documentType) {

    if (service == null
        || projectName == null
        || projectName.isBlank()
        || newDocumentUrn == null
        || newDocumentUrn.isBlank()
        || documentType == null) {
      return false;
    }

    Thread.ofVirtual()
        .start(
            () -> {
              try {
                var assetClass = documentKnowledgeClass(documentType).getAssetClass();
                var source = DocumentTemplates.render(documentType, newDocumentUrn);
                var parsed =
                    service.parseAsset(
                        DocumentTemplates.renderUrl(documentType, newDocumentUrn),
                        assetClass,
                        currentUser());
                if (!(parsed instanceof KlabDocumentImpl<?> document)) {
                  handleResultSets(
                      List.of(
                          ResourceSet.empty(
                              Notification.error(
                                  "The resources service could not parse a mutable "
                                      + documentType
                                      + " document for "
                                      + newDocumentUrn))));
                  return;
                }
                document.setProjectName(projectName);
                // Parsers normally preserve the source. Setting it explicitly makes the submit
                // contract independent of individual language-adapter implementations.
                document.setSourceCode(source);
                handleResultSets(
                    service.submit(document, ResourcesService.SubmissionMode.ADD, currentUser()));
              } catch (Throwable throwable) {
                handleResultSets(
                    List.of(
                        ResourceSet.empty(
                            Notification.error(
                                "Cannot create document " + newDocumentUrn, throwable))));
              }
            });
    return true;
  }

  @Override
  public UserScope user() {
    return ((EngineImpl) engine()).getUser();
  }

  //  public Future<Boolean> startLocalServices() {
  //    return CompletableFuture.completedFuture(false);
  //  }

  public CompletableFuture<Boolean> shutdownLocalServices() {

    List<BaseServiceClient> services = new ArrayList<>();
    for (var serviceType : List.of(KlabService.Type.RESOURCES)) {
      for (var service : engine().getOwner().getServices(serviceType.classify())) {
        if (service instanceof BaseServiceClient serviceClient && serviceClient.isLocal()) {
          services.add(serviceClient);
        }
      }
    }

    return CompletableFuture.supplyAsync(
        () -> {
          // 10 sec timeout
          final long timeout = 10000L;
          var ns = services.size();
          if (ns > 0) {

            Logging.INSTANCE.warn("Waiting for " + services.size() + " local services to exit");

            long time = System.currentTimeMillis();
            while (true) {

              int n = 0;
              for (var client : services) {
                if (!client.isAlive()) {
                  n++;
                }
              }

              if (n == services.size()) {
                Logging.INSTANCE.warn("All local services have shut down");
                return true;
              }

              if ((System.currentTimeMillis() - time) > timeout) {
                Logging.INSTANCE.error("Timeout reached: shutdown unsuccessful, continuing");
                break;
              }

              try {
                Thread.sleep(300);
              } catch (InterruptedException e) {
                Logging.INSTANCE.error("Thread exception: shutdown unsuccessful, continuing");
                break;
              }
            }
          }

          return false;
        });
  }

  @Override
  public boolean shutdown(boolean shutdownLocalServices) {

    if (httpServer != null) {
      httpServer.stop();
    }

    if (shutdownLocalServices) {
      try {
        return shutdownLocalServices().thenApply(b -> engine().shutdown()).get();
      } catch (Exception e) {
        Logging.INSTANCE.error("Shutdown procedure terminated with errors", e);
        return false;
      }
    }

    return engine().shutdown();
  }

  @Override
  protected Scope scope() {
    return user();
  }

  @Override
  public String configurationPath() {
    return "modeler";
  }

  public UserScope currentUser() {
    return engine() == null || engine().getUsers().isEmpty()
        ? null
        : engine().getUsers().getFirst();
  }

  @Override
  public UIController getController() {
    return this;
  }

  @Override
  public URL publishLocally(File inputFile, String workspace, File... additionalFiles) {
    if (this.httpServer == null) {
      try {
        this.tempDirectory = Files.createTempDirectory("klab-local").toFile();
        if (workspace != null) {
          new File(tempDirectory, workspace).mkdirs();
        }
        this.serverPort = Utils.URLs.findAvailablePort();
        this.httpServer = new SimpleWebServer("localhost", serverPort, tempDirectory, false);
        Utils.Files.touch(new File(tempDirectory + File.separator + "favicon.ico")); // JFC
        Logging.INSTANCE.info("Starting local web server on port " + serverPort);
        this.httpServer.start();
      } catch (IOException e) {
        throw new RuntimeException("Could not initialize local web server", e);
      }
    }

    List<File> files = new ArrayList<>();
    files.add(inputFile);
    if (additionalFiles != null) {
      files.addAll(Arrays.asList(additionalFiles));
    }

    try {
      for (var file : files) {
        Files.copy(
            file.toPath(),
            new File(
                    tempDirectory,
                    workspace == null ? inputFile.getName() : workspace + "/" + file.getName())
                .toPath());
      }
      return new URL(
          "http://localhost:"
              + serverPort
              + "/"
              + (workspace == null ? "" : workspace + "/")
              + inputFile.getName());
    } catch (IOException e) {
      throw new KlabIOException("Error publishing file " + inputFile);
    }
  }

  @Override
  public boolean createProject(ResourcesService service, String projectName, String workspaceName) {
    if (service != null
        && projectName != null
        && !projectName.isBlank()
        && workspaceName != null
        && !workspaceName.isBlank()) {
      var project = new ProjectImpl();
      project.setUrn(workspaceName + "/" + projectName);
      return handleResultSets(
          service.submit(project, ResourcesService.SubmissionMode.ADD, user()));
    }
    return false;
  }

  @Override
  public boolean createWorkspace(
      ResourcesService service, String workspaceName, String description) {
    if (service == null || workspaceName == null || workspaceName.isBlank()) {
      return false;
    }
    var workspace = new WorkspaceImpl();
    workspace.setUrn(workspaceName);
    if (description != null && !description.isBlank()) {
      workspace.setMetadata(Metadata.create(Metadata.DC_COMMENT, description));
    }
    return handleResultSets(
        service.submit(workspace, ResourcesService.SubmissionMode.ADD, user()));
  }

  private static KlabAsset.KnowledgeClass documentKnowledgeClass(
      ProjectStorage.ResourceType resourceType) {
    return switch (resourceType) {
      case ONTOLOGY -> KlabAsset.KnowledgeClass.ONTOLOGY;
      case MODEL_NAMESPACE -> KlabAsset.KnowledgeClass.NAMESPACE;
      case STRATEGY -> KlabAsset.KnowledgeClass.OBSERVATION_STRATEGY_DOCUMENT;
      case BEHAVIOR, BEHAVIOR_COMPONENT, APPLICATION, SCRIPT, TESTCASE ->
          KlabAsset.KnowledgeClass.BEHAVIOR;
      default ->
          throw new KlabUnimplementedException(
              "TO BE IMPLEMENTED: generic document mapping for " + resourceType);
    };
  }
}
