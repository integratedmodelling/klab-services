package org.integratedmodelling.klab.runtime.kactors;

import java.util.Map;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.scope.ContextScope;

/** Runtime-owned communication capability of one admitted binding. */
public interface TwinCommunication {
  Map<String, Object> agents(ContextScope focus, Metadata options);

  Peer agent(ContextScope focus, Object reference);

  void subscribe(Object handler, Metadata options, boolean enabled);

  boolean accepts(String permit, String sender, String type);

  boolean acceptsDirect(String sender);

  void grantContact(String principal, Object classes);

  void monitor(Object binding, Object selector, Metadata options);

  /** A contact resolves the destination anew at send time. It exposes no control actions. */
  interface Peer {
    String destination(org.integratedmodelling.klab.api.actors.RuntimeAgent.CustomMessage message);
  }
}
