package org.integratedmodelling.klab.services.scopes;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.junit.jupiter.api.Test;

class InitializingTwinScopeTest {

  @Test
  void onlyTheOwnerWithDeploymentAccessCanReachAnInitializingTwin() {
    var manager = new ScopeManager(mock(RuntimeService.class));
    var twin = mock(ServiceContextScope.class, RETURNS_DEEP_STUBS);
    when(twin.getId()).thenReturn("session.twin");
    when(twin.getConfiguration().getOwner()).thenReturn("owner");
    when(twin.getDeploymentAccess()).thenReturn("deployment-access");
    var owner = mock(UserScope.class, RETURNS_DEEP_STUBS);
    when(owner.getUser().getUsername()).thenReturn("owner");
    var other = mock(UserScope.class, RETURNS_DEEP_STUBS);
    when(other.getUser().getUsername()).thenReturn("other");

    manager.registerInitializingTwin(twin);
    assertNull(manager.getScope("session.twin", ServiceContextScope.class));
    assertNull(manager.initializingTwin("session.twin", owner, null));
    assertNull(manager.initializingTwin("session.twin", owner, "different"));
    assertNull(manager.initializingTwin("session.twin", other, "deployment-access"));
    assertSame(twin, manager.initializingTwin("session.twin", owner, "deployment-access"));

    manager.releaseInitializingTwin("session.twin");
    assertNull(manager.initializingTwin("session.twin", owner, "deployment-access"));
  }
}
