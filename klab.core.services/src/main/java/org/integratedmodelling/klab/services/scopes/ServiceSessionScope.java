package org.integratedmodelling.klab.services.scopes;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.objects.UserScopeNotification;
import org.integratedmodelling.klab.services.base.BaseService;

/**
 * The service-side {@link SessionScope}. One of these will be created by {@link ServiceUserScope}
 * at each new session, script, application or test case run. Relies on external instrumentation
 * after creation. The derived scopes will use the same services, except for the (fixed) * runtime
 * that hosts them. Other possible runtimes remain available to context and session scopes * using
 * <code>super.getServices()</code>.
 *
 * <p>Instrumented by {@link KlabService#declareSessionScope(SessionScope, UserScope,
 * KActorsBehavior)}, {@link KlabService#declareContextScope(ContextScope, SessionScope, UserScope)}
 * .
 *
 * <p>Maintained by the {@link ScopeManager}
 */
public class ServiceSessionScope extends ServiceUserScope implements SessionScope {

  private String name;
  private boolean operative = true;

  /** Build a caller-owned peer without modifying the registered session or copying its owner. */
  public ServiceSessionScope forRequest(ServiceUserScope requester) {
    var ret = new ServiceSessionScope(requester);
    ret.setId(getId());
    ret.setName(getName());
    ret.setHostServiceId(getHostServiceId());
    ret.useRequestAuthority(requester);
    ret.operative = operative;
    ret.data.putAll(data);
    ret.copyMessagingSetup(this);
    return ret;
  }

  public void setName(String name) {
    this.name = name;
  }

  public ServiceSessionScope(ServiceUserScope parent) {
    super(parent);
    this.data = Parameters.create();
    this.data.putAll(parent.data);
  }

  @Override
  public ContextScope connect(URL digitalTwinURL) {
    throw new KlabIllegalStateException("connect() can not be called on a session scope");
  }

  @Override
  public String getDispatchId() {
    return getId();
  }

  @Override
  ServiceSessionScope copy() {
    return new ServiceSessionScope(this);
  }

  @Override
  protected void copyInfo(ServiceUserScope other) {
    super.copyInfo(other);
    this.data.putAll(other.data);
  }

  /**
   * The service-exclusive context creation should not come from a client but directly from a
   * session - normally handled by an agent. No queues or messaging system are established as we
   * don't expect to have a client to communicate with. The REST API retraces these steps with
   * communication handling, but does not use this function.
   *
   * @param configuration the configuration options for the digital twin. Only federated users can
   *     submit a pre-chosen ID or a URL with one.
   * @return
   */
  @Override
  public ContextScope createContext(DigitalTwin.Configuration configuration) {

    var userScope = getParentScope(Type.USER, ServiceUserScope.class);
    var identity = (UserIdentity) userScope.getIdentity();
    var validatedConfiguration = configuration.validate(this);

    var ret = new ServiceContextScope(this, validatedConfiguration, identity);
    var runtimeService = getService(RuntimeService.class);

    ret.setHostServiceId(runtimeService.serviceId());
    ret.setId(validatedConfiguration.getId());

    var declaredConfiguration = runtimeService.declareContextScope(ret, this, userScope);
    if (declaredConfiguration == null || declaredConfiguration.isEmpty()) {
      var detail =
          declaredConfiguration == null
              ? "No response"
              : declaredConfiguration.getNotifications().stream()
                  .map(Notification::getMessage)
                  .collect(java.util.stream.Collectors.joining("; "));
      throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
          "Digital twin creation failed: " + detail);
    }

    if (declaredConfiguration.getId() == null || declaredConfiguration.getId().isBlank()) {
      throw new KlabInternalErrorException(
          "Runtime returned a context configuration without an ID");
    }

    if (declaredConfiguration != validatedConfiguration) {
      validatedConfiguration.defineFromExisting(declaredConfiguration);
    }
    ret.setId(declaredConfiguration.getId());

    // A remote runtime registered its own scope instance. Register and instrument this service's
    // peer as well so that subsequent local and incoming operations see the same logical context.
    if (!runtimeService.serviceId().equals(service.serviceId())) {
      service.declareContextScope(ret, this, userScope);
    }

    return ret;
  }

  @Override
  public String getName() {
    return this.name;
  }

  @Override
  public void close() {
    close(context -> {
      var configuration = context.getConfiguration();
      return !(configuration instanceof ConfigurationImpl implementation
          && implementation.getPersistence() == Persistence.EXPLICIT_ACTION
          && implementation.deploymentSource() != null
          && implementation.deploymentSource().templateId() != null);
    });
  }

  /** End an agent-owned session. Only ONE_OFF twins have the lifetime of their creator. */
  public void closeAfterAgentTermination() {
    close(context -> context.getConfiguration().getPersistence() == Persistence.ONE_OFF);
  }

  private void close(Predicate<ContextScope> disposeChild) {
    BaseService host = null;
    try {
      var runtime =
          service instanceof RuntimeService r
                  && java.util.Objects.equals(r.serviceId(), getHostServiceId())
              ? r
              : getService(RuntimeService.class);
      if (!(runtime instanceof BaseService base)) {
        throw new KlabInternalErrorException(
            "Unexpected runtime service implementation for service-side session scope");
      }
      host = base;
      // This is resource teardown after authorization, not a caller-filtered catalog query.
      var prefix = getId() + ".";
      for (var context : host.getScopeManager().getScopes(Type.CONTEXT, ContextScope.class)) {
        if (context.getId().startsWith(prefix)
            && context.getId().indexOf('.', prefix.length()) < 0
            && disposeChild.test(context)) {
          context.close();
        }
      }
    } finally {
      if (host != null) host.getScopeManager().releaseScope(getId());
      closeMessaging();
    }
  }

  public boolean isOperative() {
    return operative;
  }

  public void setOperative(boolean operative) {
    this.operative = operative;
  }

  public boolean initializeAgents(String scopeId) {
    // setting the ID here is dirty as technically this is still being set and will be set again
    // later,
    // but
    // no big deal for now. Alternative is a complicated restructuring of messages to take multiple
    // payloads.
    //        setId(scopeId);
    //        setStatus(Status.WAITING);
    //        if (parentScope.getAgent() != null) {
    //            Ref sessionAgent = parentScope.ask(Ref.class,
    // Message.MessageClass.ActorCommunication,
    //                    Message.MessageType.CreateSession, this);
    //            if (sessionAgent != null && !sessionAgent.isEmpty()) {
    //                setStatus(Status.STARTED);
    //                setAgent(sessionAgent);
    //                return true;
    //            }
    //            setStatus(Status.ABORTED);
    //            return false;
    //        }
    return true;
  }

  @Override
  public List<ContextScope> getActiveContexts() {

    List<ContextScope> ret = new ArrayList<>();

    var runtime = getService(RuntimeService.class);

    if (runtime instanceof BaseService baseService) {

      for (var ss : runtime.getContextInfo(this)) {
        //        if (ss.getConfiguration().getId().equals(this.getId())) {
        //          for (var ctx : ss.getContexts()) {
        var ctxScope =
            baseService
                .getScopeManager()
                .getScope(ss.getConfiguration().getId(), ContextScope.class);
        if (ctxScope != null) {
          ret.add(ctxScope);
        }
        //          }
        //        }
      }

    } else {
      throw new KlabInternalErrorException(
          "Unexpected runtime service implementation for " + "service-side session scope");
    }

    return ret;
  }
}
