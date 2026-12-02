package org.integratedmodelling.klab.services.scopes;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.EnumMap;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.services.base.BaseService;
import org.junit.jupiter.api.Test;

class ServiceSessionScopeTest {
  @Test
  void automaticallyEndingAgentDisposesOnlyOneOffChildren() {
    assertSessionCleanup(true);
  }

  @Test
  void explicitSessionCloseDisposesEveryDirectChild() {
    assertSessionCleanup(false);
  }

  private void assertSessionCleanup(boolean agentTerminated) {
    var host = mock(BaseService.class, withSettings().extraInterfaces(RuntimeService.class));
    var manager = mock(ScopeManager.class);
    when(host.serviceId()).thenReturn("runtime");
    when(host.getScopeManager()).thenReturn(manager);
    var session = new ServiceSessionScope(new ServiceUserScope(mock(UserIdentity.class), host));
    session.setId("agent-session");

    var twins = new EnumMap<Persistence, ContextScope>(Persistence.class);
    for (var persistence : Persistence.values()) {
      var scope = mock(ContextScope.class);
      when(scope.getId()).thenReturn("agent-session." + persistence.name());
      when(scope.getConfiguration())
          .thenReturn(DigitalTwin.Configuration.builder().persistence(persistence).build());
      twins.put(persistence, scope);
    }
    var foreign = mock(ContextScope.class);
    when(foreign.getId()).thenReturn("another-session.twin");
    var registered = new ArrayList<>(twins.values());
    registered.add(foreign);
    when(manager.getScopes(Scope.Type.CONTEXT, ContextScope.class)).thenReturn(registered);

    if (agentTerminated) session.closeAfterAgentTermination();
    else session.close();

    twins.forEach(
        (policy, twin) ->
            verify(twin, times(!agentTerminated || policy == Persistence.ONE_OFF ? 1 : 0)).close());
    verify(foreign, never()).close();
    verify(manager).releaseScope("agent-session");
  }
}
