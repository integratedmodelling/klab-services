package org.integratedmodelling.klab.services.runtime.neo4j;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Transaction;

/** Durable identities belong to the twin or its observations. Incarnation URNs are process-local. */
public final class ObservationBindingStore {
  /** In-memory key for the root. A ContextBehavior is identified solely by the twin ID in storage. */
  public static final long CONTEXT = 0;
  public enum State { PENDING, RUNNING, SUSPENDED, WAITING_AUTHORITY, COMPLETED, PAUSED, RETIRED }

  public record Binding(long id, String urn, String kind, String sourceRevision, String authority,
      State state, long generation, String checkpoint, String reason, List<String> handlers,
      Map<String,List<String>> contacts) {
    public Binding(long id,String urn,String kind,String sourceRevision,String authority,State state,
        long generation,String checkpoint,String reason,List<String> handlers) {
      this(id,urn,kind,sourceRevision,authority,state,generation,checkpoint,reason,handlers,Map.of());
    }
    public Binding(long id, String urn, String kind, String sourceRevision, String authority,
        State state, long generation, String checkpoint, String reason) {
      this(id, urn, kind, sourceRevision, authority, state, generation, checkpoint, reason, List.of());
    }
    public static Binding initial(long id, String urn, String kind, String revision, String authority) {
      return new Binding(id, urn, kind, revision, authority, State.PENDING, 0, null, null);
    }
  }

  private final Driver driver;
  private final String context;

  public ObservationBindingStore(Driver driver, String context) {
    this.driver = driver;
    this.context = context;
  }

  public static void insert(Transaction tx, String context, long id, String urn, String kind,
      String revision, String authority) {
    tx.run("""
        MATCH (o:Observation {id:$id, ownerContextId:$context})
        CREATE (b:ObservationBehavior {ownerContextId:$context,
          observationId:$id, urn:$urn, kind:$kind, sourceRevision:$revision, authority:$authority,
          state:'PENDING', generation:0})
        RETURN b.observationId AS id
        """, Map.of("context", context, "id", id, "urn", urn, "kind", kind,
            "revision", revision, "authority", authority)).single();
  }

  public static void insertContext(Transaction tx, String context, Binding binding) {
    tx.run("""
        MATCH (c:Context {id:$context})
        SET c.behaviorUrn=$urn
        CREATE (c)-[:HAS_BEHAVIOR]->(:ContextBehavior {ownerContextId:$context,
          urn:$urn, kind:$kind, sourceRevision:$revision, authority:$authority, state:'PENDING', generation:0})
        RETURN c.id
        """, Map.of("context", context, "urn", binding.urn(), "kind", binding.kind(),
            "revision", binding.sourceRevision(), "authority", binding.authority())).single();
  }

  public ContextEventJournal events() { return new ContextEventJournal(driver, context); }

  public List<Binding> recoverable(boolean includeContext) {
    String observations = """
        MATCH (b:ObservationBehavior {ownerContextId:$context})
        WHERE b.state IN ['PENDING','RUNNING','SUSPENDED','WAITING_AUTHORITY']
        RETURN properties(b) AS binding ORDER BY b.observationId
        """;
    String query = includeContext ? observations + """
        UNION ALL
        MATCH (b:ContextBehavior {ownerContextId:$context})
        WHERE b.state IN ['PENDING','RUNNING','SUSPENDED','WAITING_AUTHORITY']
        RETURN properties(b) AS binding
        """ : observations;
    try (var session = driver.session()) {
      return session.executeRead(tx -> tx.run(query, Map.of("context", context)).list(row -> {
            var b = row.get("binding");
            return new Binding(b.get("observationId").asLong(CONTEXT), b.get("urn").asString(),
                b.get("kind").asString(), b.get("sourceRevision").asString(), b.get("authority").asString(),
                State.valueOf(b.get("state").asString()), b.get("generation").asLong(),
                b.get("checkpoint").asString(null), b.get("reason").asString(null),
                b.get("declaredHandlers").asList(org.neo4j.driver.Value::asString, List.of()),
                ContextEventJournal.contacts(b.get("contactPolicy").asString(null)));
          }));
    }
  }

  /** Acquire the node write lock before evaluating the generation. A stale delivery loses the claim. */
  public Binding transition(Binding from, State state, String checkpoint, String reason) {
    return transition(from, state, checkpoint, reason, from.handlers());
  }

  /** Admit newly recognized canonical declarations at the authorized generation change. */
  public Binding transition(Binding from, State state, String checkpoint, String reason, List<String> handlers) {
    var added = handlers.equals(from.handlers()) ? List.<String>of()
        : handlers.stream().filter(key -> !from.handlers().contains(key)).toList();
    var declared = added.isEmpty() ? from.handlers() : java.util.stream.Stream.concat(from.handlers().stream(), added.stream()).sorted().toList();
    var values = new HashMap<String, Object>();
    values.put("context", context);
    values.put("id", from.id());
    values.put("generation", from.generation());
    values.put("state", state.name());
    values.put("checkpoint", checkpoint);
    values.put("reason", reason);
    try (var session = driver.session()) {
      String match = from.id() == CONTEXT ? "MATCH (b:ContextBehavior {ownerContextId:$context})"
          : "MATCH (b:ObservationBehavior {ownerContextId:$context, observationId:$id})";
      boolean refresh = !from.handlers().isEmpty() && (state == State.COMPLETED || state == State.PAUSED || state == State.RETIRED);
      boolean changed = session.executeWrite(tx -> {
        if (refresh || !added.isEmpty()) tx.run("MATCH(c:Context{id:$context}) SET c.id=c.id", values).consume();
        boolean updated = !tx.run(match + """

          SET b.generation = b.generation + 0
          WITH b WHERE b.generation = $generation
          SET b.generation = b.generation + 1, b.state=$state, b.checkpoint=$checkpoint, b.reason=$reason
          RETURN b.generation
          """, values).list().isEmpty();
        if (updated && !added.isEmpty()) {
          values.put("added", added);
          tx.run(match + """
               SET b.declaredHandlers=coalesce(b.declaredHandlers,[])+$added,
                   b.activeHandlers=coalesce(b.activeHandlers,[])+$added
               """, values).consume();
        }
        if (updated && (refresh || !added.isEmpty())) ContextEventJournal.refreshTypes(tx, context);
        return updated;
      });
      return changed ? new Binding(from.id(), from.urn(), from.kind(), from.sourceRevision(),
          from.authority(), state, from.generation()+1, checkpoint, reason, declared, from.contacts()) : null;
    }
  }

}
