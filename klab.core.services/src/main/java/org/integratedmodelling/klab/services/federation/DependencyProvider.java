package org.integratedmodelling.klab.services.federation;

import java.util.function.Consumer;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.DependencyRead;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.DependencyReply;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Kind;

/** A provider releases just the named asset after checking its current native read policy again. */
public interface DependencyProvider {
  record Read(DependencyReply publication, Consumer<UserScope> confirm) {}
  Kind dependencyKind();
  Read readDependency(DependencyRead request, UserScope subject);
}
