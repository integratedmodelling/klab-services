package org.integratedmodelling.klab.services.runtime.digitaltwin;

import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.provenance.Provenance;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.services.runtime.neo4j.ProjectionGraph;

/** Committed composition view. The host owns authorized scientific publication and durable replay. */
public final class ProjectedDigitalTwin extends RuntimeAsset.ContextAsset implements DigitalTwin {
  private final Configuration configuration;
  private final ProjectionGraph graph;
  private ResolutionCycles evidenceCycles;
  public ProjectedDigitalTwin(Configuration configuration, ProjectionGraph graph) {
    this.configuration = configuration;
    this.graph = graph;
  }
  @Override public Configuration getOptions() { return configuration; }
  @Override public boolean isClient() { return false; }
  @Override public KnowledgeGraph getKnowledgeGraph() { return graph; }
  @Override public Transaction transaction(Activity activity,ContextScope scope,Object... assets) { throw ProjectionGraph.readOnly(); }
  @Override public StorageManager getStorageManager() { throw ProjectionGraph.readOnly(); }
  @Override public Scheduler getScheduler() { throw ProjectionGraph.readOnly(); }
  @Override public Provenance getProvenanceGraph(ContextScope scope) { throw ProjectionGraph.readOnly(); }
  @Override public Dataflow getDataflowGraph(ContextScope scope) { throw ProjectionGraph.readOnly(); }
  /** Header-only readers incur no semantic-cycle setup. */
  public synchronized ResolutionCycles evidenceCycles(org.integratedmodelling.klab.api.services.RuntimeService runtime) {
    if (evidenceCycles == null) evidenceCycles = new ResolutionCycles(runtime,configuration.getId());
    return evidenceCycles;
  }
  /** Closing a session or releasing a peer detaches it. The explicit request deletion owns teardown. */
  @Override public synchronized void dispose() {
    if (evidenceCycles != null) evidenceCycles.close();
  }
}
