package org.integratedmodelling.klab.services.runtime;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.data.TemporalWriteSet;
import org.integratedmodelling.klab.runtime.storage.StorageImpl;
import org.integratedmodelling.klab.runtime.storage.StorageManagerImpl;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.runtime.language.ScanResources;
import org.integratedmodelling.klab.api.data.mediation.classification.LookupTable;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.knowledge.observation.scale.space.Space;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.runtime.language.ScannerAdapters;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

public abstract class AbstractExecutor implements CompiledDataflow.ContextualExecutor {

  protected final ContextScope scope;
  protected final CompiledDataflow.CallDescriptors callInfo;
  protected final Observation observation;
  ResourceExecution resourceExecution;
  protected Throwable cause;
  protected final ShardExecution shardExecution;
  protected Map<String, Observation> dependencies = new HashMap<>();
  private Map<String,org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection> memberQualityInputs=Map.of();
  final void bindMemberQualityInputs(Map<String,org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection> inputs) {
    memberQualityInputs=Map.copyOf(inputs);
  }
  protected final Map<String,org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection> memberQualityInputs() {
    return memberQualityInputs;
  }

  public AbstractExecutor(
      CompiledDataflow.CallDescriptors callInfo,
      Observation observation,
      ContextScope scope,
      Map<String, Observation> dependencies,
      ShardExecution shardExecution) {
    this.callInfo = callInfo;
    this.observation = observation;
    this.scope = scope;
    this.dependencies = dependencies;
    this.shardExecution = Objects.requireNonNull(shardExecution, "Runtime shard execution controller");
  }

  /** Only a contextualizer with the exact installed pilot kernel can request remote execution. */
  protected List<String> gridMeanInputs() { return List.of(); }

  @Override
  public boolean execute(
      Scheduler.Event event,
      ServiceContextScope contextScope,
      RuntimeService.ContextualizationScope contextualizationScope) {

    var usage = contextualizationScope instanceof ContextualizationScopeImpl local ? local.usage : null;
    var quality = observation.getObservable().is(SemanticType.QUALITY);
    var temporal = event != null && event.getType() != Scheduler.Event.Type.INITIALIZATION;
    var temporalOutputs = temporal ? temporalOutputPorts() : List.<String>of();
    var temporalBindings = temporal && (!temporalOutputs.isEmpty() || temporalReadsOnly());
    if (temporal && quality && temporalOutputs.isEmpty()) {
      // Scalar operations use TemporalScalarExecution. Other output paths must join the write-set
      // protocol explicitly instead of mutating legacy buffers or treating missing deltas as no-op.
      throw new UnsupportedOperationException("This contextualizer has no transactional temporal output protocol");
    }

    cause = null;
    List<Callable<Object>> tasks = new ArrayList<>();
    var threadNotifications = Collections.synchronizedList(new ArrayList<Notification>());
    var metrics = new ShardExecution.Metrics();

    try (var resources = new ScanResources()) {
      if (contextScope.isInterrupted() || Thread.currentThread().isInterrupted()) {
        throw new java.util.concurrent.CancellationException("Contextualization cancelled before binding");
      }
      if (temporalBindings) {
        var references = contextualizationScope instanceof ContextualizationScopeImpl local
            ? local.temporalReferences(dependencies) : dependencies;
        for (var scannerMap : temporalScanners(
            event, contextScope, resources, temporalOutputs, references, usage)) {
          tasks.add(() -> shardExecution.execute(contextScope::isInterrupted,
              () -> {
                boolean ok = run(event, scannerMap, contextScope, contextualizationScope);
                if (ok && usage != null && !temporalOutputs.isEmpty())
                  usage.accepted(scannerMap.get(temporalOutputs.getFirst()));
                return ok;
              }, metrics));
        }
      } else if (quality) {

        /*
         * Created by the main execution sequence before calling execute()
         */
        var storageManager = contextScope.getDigitalTwin().getStorageManager();
        var storage = storageManager.getStorage(observation);

        /*
         * Guaranteed to be there by the dataflow compilation process.
         */
        var shardingStrategy = observation.getContextualizationData().getNativeShardingStrategy();

        var partitions = storage.writeLayout(event);
        var secondary = contextualizationScope instanceof ContextualizationScopeImpl local
            ? local.initializationOutputs() : Map.<String, Observation>of();
        if (usage != null) {
          var outputs = new ArrayList<Observation>(secondary.values());
          outputs.add(observation);
          usage.partitions(partitions,outputs);
        }
        Map<String, Storage> outputStores = secondary.isEmpty()
            ? Map.of(Dataflow.SELF_ID, storage) : new LinkedHashMap<>();
        if (!secondary.isEmpty()) outputStores.put(Dataflow.SELF_ID, storage);
        for (var entry : secondary.entrySet()) {
          var store = storageManager.getStorage(entry.getValue());
          if (store == null || !partitions.equals(store.writeLayout(event)))
            throw new IllegalStateException("Initialization output has incompatible partitions: "
                + entry.getKey());
          outputStores.put(entry.getKey(), store);
        }
        Map<String, List<Storage.Scanner>> scanners = new HashMap<>();
        var plans = new LinkedHashMap<String, StorageScan.Plan<? extends Storage.Scanner>>();
        var stores = new HashMap<String, Storage>();
        // Complete metadata validation for every input before acquiring writable output cursors.
        for (var entry : dependencies.entrySet()) {
          var name = entry.getKey();
          var input = entry.getValue();
          if (name.equals(Dataflow.SELF_ID) || !input.getObservable().is(SemanticType.QUALITY)) continue;
          try {
            var source = StorageReads.source(input, contextScope);
            var store = storageManager.getStorage(source);
            var layout = new Data.ShardingStrategy(shardingStrategy.getCurve(), partitions.size(), 0, 0, null);
            var plan = store.plan(StorageReads.request(input, event, layout, partitions, inputScannerClass(name), StorageReads.spatialSupport(observation)));
            if (!plan.description().partitions().equals(partitions))
              throw new IllegalStateException("Planner changed the explicit output partition identities or locations");
            plans.put(name, plan);
            stores.put(name, store);
          } catch (RuntimeException e) {
            throw new IllegalStateException("Cannot bind input " + name + " from " + input.getUrn()
                + " to output " + observation.getUrn() + " with " + shardingStrategy + ": " + e.getMessage(), e);
          }
        }
        if (secondary.isEmpty() && event.getType() == Scheduler.Event.Type.INITIALIZATION
            && storage instanceof StorageImpl output
            && storageManager instanceof StorageManagerImpl manager
            && manager.sparkPilotEnabled()) {
          var ports = gridMeanInputs();
          if (ports.size() == 2 && plans.keySet().equals(Set.copyOf(ports))
              && manager.executeGridMean(output, event, contextScope, partitions,
                  ports.stream().map(plans::get).map(StorageScan.Plan::description).toList(),
                  ports.stream().map(stores::get).toList(),
                  job -> shardExecution.execute(contextScope::isInterrupted, job, metrics))) {
            plans.forEach((name, plan) -> StorageReads.record(contextScope, observation.getId() + ":" + name, plan.description()));
            return true;
          }
        }
        for (var entry : plans.entrySet()) {
          var session = resources.add(stores.get(entry.getKey()).open(entry.getValue()));
          scanners.put(entry.getKey(), new ArrayList<>(session.scanners()));
        }
        validateInputBindings(scanners);
        plans.forEach((name, plan) -> StorageReads.record(contextScope, observation.getId() + ":" + name, plan.description()));
        var localWriters = new LinkedHashMap<String, List<java.util.function.Supplier<Storage.Scanner>>>();
        int nScanners = partitions.size();
        for (var entry : outputStores.entrySet()) {
          var target = Dataflow.SELF_ID.equals(entry.getKey()) ? observation : secondary.get(entry.getKey());
          var strategy = target.getContextualizationData().getNativeShardingStrategy();
          if (entry.getValue() instanceof org.integratedmodelling.klab.runtime.storage.StorageImpl local) {
            localWriters.put(entry.getKey(), local.partitionWriters(event, strategy, partitions));
            continue;
          }
          var outputs = entry.getValue().scan(event, strategy, strategy.getScannerClass(), false);
          if (outputs.size() != nScanners) throw new IllegalStateException("Output shard count changed: " + entry.getKey());
          for (int i = 0; i < nScanners; i++) {
            var output = outputs.get(i);
            var expected = partitions.get(i);
            if (output.size() != expected.size()
                || !StorageScan.parseGeometry(output.shard().getGeometry().encode()).encode().equals(expected.geometry()))
              throw new IllegalStateException("Native write partition changed after planning: " + expected.id());
          }
          scanners.put(entry.getKey(), new ArrayList<>(outputs));
        }

        List<Map<String, Storage.Scanner>> allScanners = new ArrayList<>();
        for (int n = 0; n < nScanners; n++) {
          var map = new HashMap<String, Storage.Scanner>();
          for (var scanner : scanners.keySet()) {
            map.put(scanner, scanners.get(scanner).get(n));
          }
          allScanners.add(map);
        }

        for (int i = 0; i < allScanners.size(); i++) {
          final int partition = i;
          var scannerMap = allScanners.get(i);
          tasks.add(
              () -> {
                try {
                  var ok = shardExecution.execute(contextScope::isInterrupted, () -> {
                    localWriters.forEach((name, factories) -> scannerMap.put(name, factories.get(partition).get()));
                    List<Runnable> checks = List.of();
                    if (!secondary.isEmpty()) {
                      checks = outputStores.entrySet().stream().map(entry ->
                          ((org.integratedmodelling.klab.runtime.storage.StorageImpl) entry.getValue())
                              .requireCompleteInitialization(scannerMap.get(entry.getKey()))).toList();
                    }
                    var computed = run(event, scannerMap, contextScope, contextualizationScope);
                    if (computed) {
                      if (contextScope.isInterrupted() || Thread.currentThread().isInterrupted())
                        throw new java.util.concurrent.CancellationException("Shard cancelled before finalization");
                      checks.forEach(Runnable::run);
                      if (usage != null) usage.accepted(scannerMap.get(Dataflow.SELF_ID));
                      outputStores.forEach((name, store) -> store.finalizeRun(scannerMap.get(name)));
                    }
                    return computed;
                  }, metrics);
                  if (!ok) {
                    threadNotifications.add(
                        Notification.error("Contextualization of " + observation + " failed"));
                  }
                  return ok;
                } catch (Throwable t) {
                  threadNotifications.add(
                      Notification.error("Error running dataflow task: " + t.getMessage(), t));
                  synchronized (AbstractExecutor.this) {
                    if (cause == null) cause = t;
                  }
                  return false;
                }
              });
        }

      } else if (event != null && event.getType() != Scheduler.Event.Type.INITIALIZATION
          && observation.getObservable().is(SemanticType.EVENT)) {
        var writes = contextScope.getCurrentTransaction().getTemporalWrites();
        if (writes == null) throw new IllegalStateException("Events require transactional storage");
        var scanners = new LinkedHashMap<String, List<Storage.Scanner>>();
        var requests = new LinkedHashMap<String, StorageScan.Request<Storage.Scanner>>();
        var eventSpace = StorageReads.spatialSupport(observation);
        for (var entry : dependencies.entrySet()) {
          var input = entry.getValue();
          if (entry.getKey().equals(Dataflow.SELF_ID) || !input.getObservable().is(SemanticType.QUALITY)) continue;
          var layout = eventSpace == null
              ? contextScope.getDigitalTwin().getStorageManager().createStorage(StorageReads.source(input, contextScope)).getNativeShardingStrategy()
              : new Data.ShardingStrategy(Data.FillCurve.D1_LINEAR, 1, 0, 0, null);
          requests.put(entry.getKey(), StorageReads.request(input, event, layout,
              eventSpace == null ? writes.writeLayout(StorageReads.source(input, contextScope)) : List.of(),
              Storage.Scanner.class, eventSpace));
        }
        // Open every causal snapshot before granting any writable binding.
        for (var entry : requests.entrySet()) {
          var input = dependencies.get(entry.getKey());
          var source = StorageReads.source(input, contextScope);
          var session = resources.add(writes.read(source, entry.getValue(), org.integratedmodelling.klab.api.data.TemporalWriteSet.Access.PRIOR));
          StorageReads.record(contextScope, observation.getId() + ":" + entry.getKey(), session.description());
          scanners.put(entry.getKey(), new ArrayList<>(session.scanners()));
        }
        validateInputBindings(scanners);
        if (event.getBoundary() != Scheduler.Event.Boundary.NONE) {
          var reasoner = contextScope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
          for (var entry : requests.entrySet()) {
            var input = dependencies.get(entry.getKey());
            if (reasoner.affectedBy(input.getObservable(), observation.getObservable())) {
              var session = resources.add(writes.write(StorageReads.source(input, contextScope), entry.getValue()));
              scanners.put(entry.getKey(), new ArrayList<>(session.scanners()));
            }
          }
        }
        int count = scanners.isEmpty() ? 1 : scanners.values().iterator().next().size();
        if (scanners.values().stream().anyMatch(list -> list.size() != count))
          throw new IllegalStateException("Event bindings have incompatible partitions");
        for (int p = 0; p < count; p++) {
          var bindings = new LinkedHashMap<String, Storage.Scanner>();
          for (var entry : scanners.entrySet()) bindings.put(entry.getKey(), entry.getValue().get(p));
          tasks.add(() -> run(event, bindings, contextScope, contextualizationScope));
        }
      } else {
        // non-quality
        tasks.add(
            () -> {
              try {
                return run(event, Map.of(), contextScope, contextualizationScope);
              } catch (Throwable t) {
                threadNotifications.add(
                    Notification.error("Error running dataflow task: " + t.getMessage(), t));
                cause = t;
                return false;
              }
            });
      }

      try (var executorService = Executors.newVirtualThreadPerTaskExecutor()) {
        var results = executorService.invokeAll(tasks);
        var ret =
            results.stream()
                .allMatch(
                    f -> f.state() == Future.State.SUCCESS && Boolean.TRUE.equals(f.resultNow()));

        if (!ret) {

          List<Throwable> exceptions = new ArrayList<>();
          for (var future : results) {
            if (future.state() == Future.State.FAILED) {
              exceptions.add(future.exceptionNow());
            }
          }
          if (!exceptions.isEmpty()) {
            cause = exceptions.getFirst();
          } else if (cause == null) {
            cause =
                new KlabIllegalStateException(
                    "Execution failed: one or more executors returned false");
          }
        }

        if (!ret) {
          // A failed transaction may never persist its activity. Publish the actual cause now.
          contextScope.error(cause);
          if (threadNotifications.isEmpty()) {
            threadNotifications.add(Notification.error(
                "Contextualization of " + observation.getObservable().getUrn()
                    + " failed: " + cause.getMessage(), cause));
          }
        }
        observation.getNotifications().addAll(threadNotifications);

        return ret;
      } catch (Throwable t) {
        if (t instanceof InterruptedException) Thread.currentThread().interrupt();
        cause = t;
        contextScope.error(t);
        observation.getNotifications().add(Notification.error(t.getMessage(), t));
        return false;
      }
    } catch (RuntimeException e) {
      cause = e;
      contextScope.error(e);
      observation.getNotifications().add(Notification.error(e.getMessage(), e));
      return false;
    } finally {
      if (quality || temporalBindings) metrics.record(contextScope);
    }

  }

  protected List<String> temporalOutputPorts() { return List.of(); }

  protected boolean needsTemporalInputScanner(String name) { return true; }

  protected boolean temporalReadsOnly() { return false; }

  private List<Map<String, Storage.Scanner>> temporalScanners(
      Scheduler.Event event, ServiceContextScope scope, ScanResources resources,
      List<String> outputNames, Map<String, Observation> references, UsageCollector.Invocation usage) {
    var writes = scope.getCurrentTransaction().getTemporalWrites();
    if (writes == null)
      throw new IllegalStateException("Java contextualization requires a temporal write set");
    var targets = new LinkedHashMap<String, Observation>();
    var targetIds = new HashSet<Long>();
    for (var name : outputNames) {
      var target = Dataflow.SELF_ID.equals(name) ? observation : references.get(name);
      if (target == null || target.getId() == Observation.QUERY_ID
          || !target.getObservable().is(SemanticType.QUALITY) || !targetIds.add(target.getId()))
        throw new IllegalStateException("Invalid or duplicate temporal output '" + name + "'");
      targets.put(name, target);
    }
    var anchor = targets.isEmpty()
        ? references.entrySet().stream()
            .filter(entry -> needsTemporalInputScanner(entry.getKey())
                && entry.getValue().getObservable().is(SemanticType.QUALITY))
            .min(Map.Entry.comparingByKey())
            .map(entry -> StorageReads.source(entry.getValue(), scope))
            .orElse(null)
        : targets.firstEntry().getValue();
    if (anchor == null) return List.of(Map.of());
    var strategy = anchor.getContextualizationData().getNativeShardingStrategy();
    var occurrence = observation.getObservable();
    var eventSupport = !targets.isEmpty() && event.getBoundary() != Scheduler.Event.Boundary.NONE
        && event.getEvent() != null
        ? StorageReads.spatialSupport(event.getEvent()) : null;
    var anchorLayout = new Data.ShardingStrategy(strategy.getCurve(), 1, 0, 0, null);
    StorageScan.Session<? extends Storage.Scanner> eventOutput = null;
    if (eventSupport != null) {
      eventOutput = resources.add(writes.write(anchor,
          StorageReads.request(anchor, event, anchorLayout, List.of(), Storage.Scanner.class, eventSupport)));
    }
    var partitions = eventOutput == null
        ? writes.writeLayout(anchor) : eventOutput.description().partitions();
    if (usage != null && !targets.isEmpty()) usage.partitions(partitions,targets.values());
    if (eventOutput == null) {
      for (var target : targets.sequencedValues().stream().skip(1).toList()) {
        var other = target.getContextualizationData().getNativeShardingStrategy();
        if (strategy.getCurve() != other.getCurve() || !partitions.equals(writes.writeLayout(target)))
          throw new IllegalStateException("Named temporal outputs require the same traversal");
      }
    }

    var layout = new Data.ShardingStrategy(strategy.getCurve(), partitions.size(), 0, 0, null);
    var scanners = new LinkedHashMap<String, List<Storage.Scanner>>();
    var causal = occurrence.is(SemanticType.PROCESS) || occurrence.is(SemanticType.EVENT);
    for (var entry : references.entrySet()) {
      var name = entry.getKey();
      var input = entry.getValue();
      if (name.equals(Dataflow.SELF_ID) || targets.containsKey(name)
          || !needsTemporalInputScanner(name)
          || !input.getObservable().is(SemanticType.QUALITY)) continue;
      var source = StorageReads.source(input, scope);
      var request = StorageReads.request(input, event, layout, partitions,
          inputScannerClass(name), eventSupport == null ? StorageReads.spatialSupport(anchor) : eventSupport);
      var access = causal || targetIds.contains(source.getId())
          ? TemporalWriteSet.Access.PRIOR : TemporalWriteSet.Access.CURRENT;
      var session = resources.add(writes.read(source, request, access));
      if (!partitions.equals(session.description().partitions()))
        throw new IllegalStateException("Temporal planner changed the output partitions");
      StorageReads.record(scope, observation.getId() + ":" + name, session.description());
      scanners.put(name, new ArrayList<>(session.scanners()));
    }
    validateInputBindings(scanners);
    for (var entry : targets.entrySet()) {
      var target = entry.getValue();
      var targetStrategy = target.getContextualizationData().getNativeShardingStrategy();
      List<? extends Storage.Scanner> output;
      if (eventOutput == null) {
        output = writes.scan(target, targetStrategy, targetStrategy.getScannerClass(),
            TemporalWriteSet.Access.WRITE);
      } else if (target == anchor) {
        output = eventOutput.scanners();
      } else {
        var session = resources.add(writes.write(target,
            StorageReads.request(target, event, layout, partitions, Storage.Scanner.class, eventSupport)));
        if (!partitions.equals(session.description().partitions()))
          throw new IllegalStateException("Event outputs have incompatible partitions");
        output = session.scanners();
      }
      if (output.size() != partitions.size())
        throw new IllegalStateException("Temporal output layout changed");
      scanners.put(entry.getKey(), new ArrayList<>(output));
    }
    var tasks = new ArrayList<Map<String, Storage.Scanner>>(partitions.size());
    for (int partition = 0; partition < partitions.size(); partition++) {
      var task = new LinkedHashMap<String, Storage.Scanner>();
      for (var entry : scanners.entrySet()) task.put(entry.getKey(), entry.getValue().get(partition));
      tasks.add(task);
    }
    return tasks;
  }

  /** Reflection executors override this per binding; generic inputs retain their own native type. */
  protected Class<? extends Storage.Scanner> inputScannerClass(String name) { return Storage.Scanner.class; }

  /** Validate reflection-only requirements before writable outputs are opened. */
  protected void validateInputBindings(Map<String, List<Storage.Scanner>> scanners) {}

  /**
   * Implement for the actual contextualization.
   *
   * @param event
   * @param scanners the scanners for the output (keyed by Dataflow.SELF_ID) and any quality
   *     dependencies, mapped to the same shard geometry and keyed by their local name.
   * @param scope
   * @return
   */
  protected abstract boolean run(
      Scheduler.Event event,
      Map<String, Storage.Scanner> scanners,
      ContextScope scope,
      RuntimeService.ContextualizationScope contextualizationScope);

  @Override
  public Throwable getCause() {
    return cause;
  }

  /**
   * Specialized argument matcher for method using or inferring all possible arguments, aware of the
   * input/output structure of the contextualizer and capable of matching observations, scanners and
   * storage to the context by name and type.
   *
   * @param method
   * @param resource
   * @param geometry
   * @param builder
   * @param observation
   * @param observable
   * @param urn
   * @param urnParameters
   * @param serviceCall // * @param storage
   * @param expression
   * @param lookupTable
   * @param schedulerEvent
   * @param scope
   * @return
   */
  public List<Object> matchArguments(
      Method method,
      Parameter[] parameters,
      Resource resource,
      Geometry geometry,
      Data.Builder builder,
      Map<String, Storage.Scanner> scanners,
      Observation observation,
      Observable observable,
      Urn urn,
      Parameters<String> urnParameters,
      ServiceCall serviceCall,
      Expression expression,
      LookupTable lookupTable,
      Data inputData,
      Scheduler.Event schedulerEvent,
      Scope scope,
      Map<String, Observation> references) {
    List<Object> runArguments = new ArrayList<>();
    Scale scale = geometry instanceof Scale scale1 ? scale1 : null;
    var settings = typedSettings();

    for (var argument : parameters) {
      if (settings.containsKey(argument)) {
        runArguments.add(settings.get(argument));
      } else if(argument.getType()==org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection.class) {
        var input=argument.getAnnotation(org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction.Input.class);
        if(input==null || input.name().isBlank() || !(scope instanceof ContextScope contextScope))
          throw new IllegalStateException("Collection inputs require an exact declared @Input name and context");
        var view=memberQualityInputs.get(input.name());
        MemberQualityResolution.requireForConsumption(view,contextScope);runArguments.add(view);
      } else if (ContextScope.class.isAssignableFrom(argument.getType())) {
        // TODO consider wrapping into read-only delegating wrappers
        runArguments.add(scope);
      } else if (Scope.class.isAssignableFrom(argument.getType())) {
        runArguments.add(scope);
      } else if (Data.Builder.class.isAssignableFrom(argument.getType())) {
        runArguments.add(builder);
      } else if (Data.class.isAssignableFrom(argument.getType())) {
        runArguments.add(inputData);
      } else if (ServiceCall.class.isAssignableFrom(argument.getType())) {
        runArguments.add(serviceCall);
      } else if (Parameters.class.isAssignableFrom(argument.getType())) {
        runArguments.add(urnParameters);
      } else if (StorageScan.View.class.isAssignableFrom(argument.getType())
          || Storage.Shard.class.isAssignableFrom(argument.getType())
          || Storage.Scanner.class.isAssignableFrom(argument.getType())
          || Observation.class.isAssignableFrom(argument.getType())) {
        runArguments.add(
            bindObservationParameter(argument, observation, scanners, references));
      } else if (Scale.class.isAssignableFrom(argument.getType())) {
        if (scale == null && geometry != null) {
          scale = GeometryRepository.INSTANCE.scale(geometry);
        }
        runArguments.add(scale);
      } else if (Geometry.class.isAssignableFrom(argument.getType())) {
        runArguments.add(geometry);
      } else if (Observable.class.isAssignableFrom(argument.getType())) {
        runArguments.add(observable);
      } else if (Space.class.isAssignableFrom(argument.getType())) {
        if (scale == null && geometry != null) {
          scale = GeometryRepository.INSTANCE.scale(geometry);
        }
        runArguments.add(scale == null ? null : scale.getSpace());
      } else if (org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant.class.isAssignableFrom(argument.getType())) {
        runArguments.add(schedulerEvent == null ? null : schedulerEvent.getInstant());
      } else if (Time.class.isAssignableFrom(argument.getType())) {
        if (schedulerEvent != null) {
          runArguments.add(schedulerEvent.getTime());
        } else if (scale == null && geometry != null) {
          scale = GeometryRepository.INSTANCE.scale(geometry);
          runArguments.add(scale == null ? null : scale.getTime());
        } else {
          runArguments.add(null);
        }
      } else if (Scheduler.Event.class.isAssignableFrom(argument.getType())) {
        runArguments.add(schedulerEvent);
      } else if (Resource.class.isAssignableFrom(argument.getType()) && resource != null) {
        runArguments.add(resource);
      } else if (Expression.class.isAssignableFrom(argument.getType()) && expression != null) {
        runArguments.add(expression);
      } else if (Urn.class.isAssignableFrom(argument.getType()) && urn != null) {
        runArguments.add(urn);
      } else if (LookupTable.class.isAssignableFrom(argument.getType()) && lookupTable != null) {
        runArguments.add(lookupTable);
      } else {
        scope.error(
            "Cannot map argument "
                + argument.getName()
                + " of type "
                + argument.getType().getCanonicalName()
                + " to known objects in call to "
                + method.getName());
        runArguments.add(null);
      }
    }
    return runArguments;
  }

  private Object bindObservationParameter(
      Parameter argument, Observation observation, Map<String, Storage.Scanner> scanners,
      Map<String, Observation> references) {
    var input = inputPort(argument);
    if (input != null) {
      return adaptObservationArgument(argument, references.get(input), scanners.get(input));
    }
    var output = outputPort(argument);
    if (output != null) {
      return references.containsKey(output)
          ? adaptObservationArgument(argument, references.get(output), scanners.get(output))
          : adaptObservationArgument(argument, observation, scanners.get(Dataflow.SELF_ID));
    }
    return null;
  }

  protected Map<Parameter, Object> typedSettings() { return Map.of(); }

  protected String inputPort(Parameter parameter) { return null; }

  protected String outputPort(Parameter parameter) { return null; }

  /**
   * Once established that the argument should be bound to an observation or its helper objects,
   * return the adapted argument that the function argument wants.
   *
   * @param argument
   * @param observation
   * @param scanner
   * @return
   */
  static Object adaptObservationArgument(
      Parameter argument, Observation observation, Storage.Scanner scanner) {

    if (Observation.class.isAssignableFrom(argument.getType())) {
      return observation;
    } else if (Storage.Scanner.class.isAssignableFrom(argument.getType())) {
      if (scanner == null) {
        return null;
      }
      return ScannerAdapters.adaptType(
          scanner, argument.getType().asSubclass(Storage.Scanner.class));
    } else if (StorageScan.View.class.isAssignableFrom(argument.getType())) {
      if (scanner == null) return null;
      try { return scanner.view(); }
      catch (UnsupportedOperationException nativeOutput) {
        var shard = scanner.shard();
        return new StorageScan.View(new StorageScan.Partition("task-" + shard.getShardIndex(),
            shard.getGeometry().encode(), scanner.size()), shard.getShardingStrategy().getCurve(),
            shard.getNativeType(), StorageScan.semantics(observation.getObservable()),
            StorageScan.Slice.of(Scheduler.Event.initialization()), List.of(), StorageScan.HistogramPolicy.UNAVAILABLE);
      }
    } else if (Storage.Shard.class.isAssignableFrom(argument.getType())) {
      if (scanner == null) return null;
      var shard = scanner.shard();
      StorageScan.View view = null;
      try { view = scanner.view(); } catch (UnsupportedOperationException legacy) { /* native output */ }
      if (view != null && (!view.partition().geometry().equals(StorageScan.parseGeometry(shard.getGeometry().encode()).encode())
          || view.curve() != shard.getShardingStrategy().getCurve() || view.valueType() != shard.getNativeType()))
        throw new IllegalArgumentException("Mediated input requires StorageScan.View instead of a physical Shard parameter");
      return shard;
    }

    return null;
  }

}
