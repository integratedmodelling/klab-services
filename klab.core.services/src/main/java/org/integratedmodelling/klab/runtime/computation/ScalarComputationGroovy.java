package org.integratedmodelling.klab.runtime.computation;

import gg.jte.ContentType;
import gg.jte.TemplateEngine;
import gg.jte.TemplateOutput;
import gg.jte.output.StringOutput;
import gg.jte.resolve.ResourceCodeResolver;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Expression;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ExpressionCode;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.kim.KimClassification;
import org.integratedmodelling.klab.api.lang.kim.KimLookupTable;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.ScalarComputation;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.runtime.storage.StorageReads;
import org.integratedmodelling.klab.runtime.storage.ValueMediation;

/**
 * Scalar computation implementation using Groovy-based expressions and turning the sequence into a
 * compiled Java class for execution. Each computation receives all the scanners pertaining to a
 * single shard.
 */
public class ScalarComputationGroovy implements ScalarComputation {

  /*
  TODO use createPrecompiled
   */
  static TemplateEngine templateEngine =
      TemplateEngine.create(new ResourceCodeResolver("code/templates"), ContentType.Plain);
  static KlabGroovyShell groovyShell = new KlabGroovyShell();

  static class BuilderImpl implements Builder {

    private final List<Step> steps = new ArrayList<>();
    private long semanticRevision;
    private boolean unsupportedSemanticStep;
    private final ContextScope scope;
    private final Actuator actuator;
    private final Observation target;
    private final Map<String, Observation> observations;
    private static GroovyProcessor groovyProcessor = new GroovyProcessor();

    // list of th
    //
    // ese to describe the sequence of steps
    class Step {
      String target = Dataflow.SELF_ID;
      Expression.Descriptor expressionDescriptor;
      CompiledValueMapping valueMapping;
      Object constantLiteral;
      Integration integration;
    }

    record Integration(double seconds, boolean newTarget, StorageScan.Conversion nativeToModel) {}

    @Override
    public boolean addIntegration(ExpressionCode rate, double elapsedSeconds, boolean newTarget) {
      if (!steps.isEmpty() || !Double.isFinite(elapsedSeconds) || elapsedSeconds <= 0)
        throw new IllegalArgumentException("Integration requires one positive, finite time step");
      semanticRevision++;
      unsupportedSemanticStep = true;
      var step = new Step();
      var owner = StorageReads.source(target, scope);
      var conversion = owner == target ? null : ValueMediation.compile(
          StorageScan.semantics(owner.getObservable()), StorageScan.semantics(target.getObservable()),
          StorageReads.rate(target));
      if (conversion != null && !conversion.kind().equals("UNIT"))
        throw new IllegalArgumentException("Integration requires a common unit or ordinary unit conversion");
      step.integration = new Integration(elapsedSeconds, newTarget, conversion);
      return addExpression(step, rate);
    }

    private boolean addExpression(Step step, ExpressionCode expression) {
      step.expressionDescriptor = groovyProcessor.analyzeNamed(expression, scope, target, observations);
      if (Utils.Notifications.hasErrors(step.expressionDescriptor.getNotifications())) {
        target.getNotifications().addAll(step.expressionDescriptor.getNotifications());
        return false;
      }
      steps.add(step);
      return true;
    }

    public BuilderImpl(
        Observation target,
        ContextScope scope,
        Actuator actuator,
        Map<String, Observation> observations) {
      this.scope = scope;
      this.actuator = actuator;
      this.target = target;
      this.observations = observations;
    }

    @Override
    public boolean add(ServiceCall contextualizable) {
      semanticRevision++;

      if (RuntimeService.CoreFunctor.EXPRESSION_RESOLVER
          .getServiceCallName()
          .equals(contextualizable.getUrn())) {
        // compile expression and check fit. May be vectorial (compile outside the loop) or scalar
        Step step = new Step();
        var expressionCode =
            contextualizable.getParameters().get("expression", ExpressionCode.class);
        if (contextualizable.getParameters().contains("target")) {
          step.target = contextualizable.getParameters().get("target", String.class);
        }

        return addExpression(step, expressionCode);

      } else if (RuntimeService.CoreFunctor.LUT_RESOLVER
          .getServiceCallName()
          .equals(contextualizable.getUrn())) {
        unsupportedSemanticStep = true; // Value mappings need their own finite execution footprint.
        if (contextualizable.getParameters().containsKey("mappingUrn"))
          org.integratedmodelling.klab.runtime.language.MappingActions.verify(contextualizable,scope);
        var step = new Step();
        var classification =
            contextualizable.getParameters().get("classification", KimClassification.class);
        var lookup = contextualizable.getParameters().get("lookupTable", KimLookupTable.class);
        var codelist =
            contextualizable.getParameters().get(
                "codelist", org.integratedmodelling.klab.api.knowledge.Codelist.class);
        Concept restriction = null;
        if (contextualizable.getParameters().containsKey(CompiledValueMapping.REQUESTED_CATEGORY)) {
          var expected = contextualizable.getParameters().get(
              CompiledValueMapping.REQUESTED_CATEGORY, String.class);
          restriction = scope.getService(Reasoner.class).describedType(target.getObservable().getSemantics());
          if (restriction == null || !restriction.is(SemanticType.AUTHORITY_IDENTITY)
              || restriction.is(SemanticType.NOTHING) || !restriction.getUrn().equals(expected))
            throw new IllegalArgumentException("Classification request changed during resolution");
        }
        if (classification != null) {
          step.valueMapping = CompiledValueMapping.compile(
              classification, scope, CompiledValueMapping.configuredCacheSize(), restriction);
        } else if (lookup != null) {
          step.valueMapping = CompiledValueMapping.compile(
              lookup, scope, CompiledValueMapping.configuredCacheSize(), restriction);
        } else if (codelist != null) {
          String name = contextualizable.getParameters().get("mappingInput",String.class);
          step.valueMapping = CompiledValueMapping.compile(codelist,
              contextualizable.getParameters().get("accordingTo", String.class),
              name == null ? Dataflow.SELF_ID : name, scope, restriction);
          if (name != null) {
            var palette = contextualizable.getParameters().get("mappingPalette",String.class);
            var key = org.integratedmodelling.klab.api.services.resources.MappingProjection.PALETTE;
            if (palette == null) target.getMetadata().remove(key);
            else target.getMetadata().put(key,palette);
          }
        } else if (contextualizable.getParameters().contains("accordingTo")) {
          throw new IllegalArgumentException(
              "according to must be expanded by the Resolver before Runtime compilation");
        } else {
          throw new IllegalArgumentException("LUT resolver call has no value mapping");
        }
        steps.add(step);
      } else if (RuntimeService.CoreFunctor.CONSTANT_RESOLVER
          .getServiceCallName()
          .equals(contextualizable.getUrn())) {
        var value = contextualizable.getParameters().get("value");
        if (!(value instanceof Number || value instanceof Boolean)) {
          target
              .getNotifications()
              .add(Notification.error("Scalar constants require a numeric or boolean value"));
          return false;
        }
        var step = new Step();
        String code = value instanceof Long ? value + "L" : value.toString();
        step.expressionDescriptor =
            groovyProcessor.analyzeNamed(
                ExpressionCode.of(code, "groovy"), scope, target, observations);
        steps.add(step);
      } else {
        unsupportedSemanticStep = true;
        // non-scalar contextualizer
      }

      return true;
    }

    @Override
    public ScalarComputation build() {

      var codeInfo = new TemplateCodeInfo();
      codeInfo.setTemplateName("ScalarBufferFiller.jte");
      codeInfo.setClassName("ScalarComputation_" + Utils.Names.shortUUID());

      // constructor arguments
      List<Object> args = new ArrayList<>();
      args.add(scope);
      args.add(target);

      record VarInfo(String name, String type, int index, Observation observation) {}

      // ordering in this one is important
      Map<String, VarInfo> scalarBuffers = new LinkedHashMap<>();
      var codeStatements = new ArrayList<String>();
      Set<String> wiredObservations = new HashSet<>();
      Set<String> observationWrappers = new HashSet<>();
      Set<String> predefinedVariables = new HashSet<>();
      int mappingIndex = 0;
      codeInfo.getLoopVariableAssignments().add("def self = null");

      for (var step : steps) {
        boolean priorResult = !codeStatements.isEmpty();
        if (step.expressionDescriptor
            instanceof GroovyProcessor.GroovyDescriptor groovyDescriptor) {

          /*
           * Template fields are variables containing constant concepts and other fields that need
           * initialization.
           */
          for (var field : groovyDescriptor.getTemplateFields()) {
            codeInfo.getFieldDeclarations().add(field);
          }

          if (step.expressionDescriptor != null) {
            if (step.integration != null) {
              if (!step.integration.newTarget()) {
                scalarBuffers.put(Dataflow.SELF_ID,
                    new VarInfo(Dataflow.SELF_ID, getTypeDeclaration(target), 1, target));
              }
              var loop = codeInfo.getLoopVariableAssignments();
              loop.add("def __priorIntegral = " + (step.integration.newTarget() ? "0" : "priorSelfBuffer.get()"));
              var conversion = step.integration.nativeToModel();
              loop.add(conversion == null ? "self = __priorIntegral"
                  : "self = __priorIntegral * " + conversion.factor() + "d + (" + conversion.offset() + "d)");
              // The offset applies to the exposed stock. Only the scale applies to a change in stock.
              double multiplier = step.integration.seconds() / (conversion == null ? 1 : conversion.factor());
              var type = resolveShardingStrategy(target).getDataType();
              codeStatements.add("__result = " + ScalarComputationGroovy.class.getName()
                  + ".accumulate(__priorIntegral, ({ ->\n" + groovyDescriptor.getProcessedCode()
                  + "\n})(), " + multiplier + "d, Storage.Type." + type.name() + ")");
            } else {
              codeStatements.add("__result = " + groovyDescriptor.getProcessedCode());
            }
            codeStatements.add("self = __result");

            for (var identifier : step.expressionDescriptor.getIdentifiers().keySet()) {
              var desc = step.expressionDescriptor.getIdentifiers().get(identifier);
              var observation = desc.observation();
              if (observation == null) {
                addPredefinedVariable(
                    identifier, predefinedVariables, codeInfo.getBodyInitializationStatements());
                continue;
              }
              boolean self = Dataflow.SELF_ID.equals(identifier);

              /*
               * Initialize the observation fields and the constructor arguments, passing every
               * observation needed besides self.
               */
              if (!self && wiredObservations.add(identifier)) {
                args.add(observation);
                codeInfo.getConstructorArguments().add("Observation " + identifier);
                codeInfo.getFieldDeclarations().add("Observation __" + identifier);
                codeInfo
                    .getConstructorInitializationStatements()
                    .add("this.__" + identifier + " = " + identifier);
              }

              if (step.integration != null && observation == target && desc.scalarReferenceCount() > 0) {
                if (!self) codeInfo.getLoopVariableAssignments().add("def " + identifier + " = self");
              } else if (desc.scalarReferenceCount() > 0 && (!self || !priorResult) && !scalarBuffers.containsKey(identifier)) {
                var typeDeclaration = getTypeDeclaration(observation);
                scalarBuffers.put(
                    identifier,
                    new VarInfo(
                        identifier, typeDeclaration, scalarBuffers.size() + 1, observation));
                codeInfo
                    .getLoopVariableAssignments()
                    .add(
                        (self ? "self" : "def " + identifier)
                            + " = "
                            + (self ? "priorSelf" : identifier)
                            + (self ? "IsOutput ? priorSelfBuffer.peek() : priorSelfBuffer.get()" : "Buffer.get()"));
              }

              /*
               * TODO add any other reserved identifiers and bridges to scale, scope and scheduler if
               *  referenced.
               */

              /*
               * Create observation wrappers inline before the main loop
               */
              if (desc.nonScalarReferenceCount() > 0 && observationWrappers.add(identifier)) {
                codeInfo
                    .getBodyInitializationStatements()
                    .add(
                        "def "
                            + identifier
                            + "Obs = new ObservationWrapper("
                            + (self ? "__self" : "__" + identifier)
                            + ", event)");
              }
            }
          }
        } else if (step.valueMapping != null) {
          String field = "__mapping" + mappingIndex++;
          args.add(step.valueMapping);
          // KlabGroovyShell maps non-API constructor values to Object.class. Keep the generated
          // signature aligned while retaining the immutable compiled mapping as the field value.
          codeInfo.getConstructorArguments().add("Object " + field);
          codeInfo.getFieldDeclarations().add("Object " + field);
          codeInfo
              .getConstructorInitializationStatements()
              .add("this." + field + " = " + field);

          var inputVariables = new ArrayList<String>();
          for (var inputName : step.valueMapping.inputNames()) {
            boolean self = Dataflow.SELF_ID.equals(inputName);
            var input = self ? target : observations.get(inputName);
            if (input == null) {
              throw new IllegalArgumentException(
                  "Unknown value-mapping input " + inputName + " in " + observations.keySet());
            }
            inputVariables.add(inputName);
            if ((!self || !priorResult) && !scalarBuffers.containsKey(inputName)) {
              scalarBuffers.put(
                  inputName,
                  new VarInfo(inputName, getTypeDeclaration(input), scalarBuffers.size() + 1, input));
              codeInfo
                  .getLoopVariableAssignments()
                  .add(
                      (self ? "self" : "def " + inputName)
                          + " = "
                          + (self ? "priorSelf" : inputName)
                          + (self ? "IsOutput ? priorSelfBuffer.peek() : priorSelfBuffer.get()" : "Buffer.get()"));
            }
          }
          codeStatements.add(
              "__result = "
                  + field
                  + ".lookup(new Object[]{"
                  + String.join(", ", inputVariables)
                  + "}, scope)");
          codeStatements.add("self = __result");
        }
      }

      // buffer creation
      var targetType = resolveShardingStrategy(target).getDataType();
      codeInfo
          .getBodyInitializationStatements()
          .add(
              "def selfBuffer = ("
                  + getScannerType(targetType)
                  + ") scanners.get(\"self\")\n");

      var result = "({ -> def __result = null; " + String.join("; ", codeStatements)
          + "; return __result })()";
      // Disambiguate KeyScanner.add(null) from Groovy's Iterator extension overloads.
      codeInfo.getMainCodeBlocks().add(targetType == Storage.Type.KEYED
          ? "(org.integratedmodelling.klab.api.knowledge.Concept) (" + result + ")" : result);
      // A resource can supply numeric self to a keyed output. The input scanner owns
      // its type, while in-place scalar assignments still peek at the output.
      if (scalarBuffers.containsKey(Dataflow.SELF_ID))
        codeInfo
            .getBodyInitializationStatements()
            .add("def priorSelfBuffer = scanners.get(\"__prior_self\") ?: selfBuffer\n"
                + "def priorSelfIsOutput = priorSelfBuffer.is(selfBuffer)");

      for (String var : scalarBuffers.keySet()) {
        var info = scalarBuffers.get(var);
        if (Dataflow.SELF_ID.equals(info.name)) {
          continue;
        }
        codeInfo
            .getBodyInitializationStatements()
            .add(
                "def "
                    + info.name
                    + "Buffer = ("
                    + getScannerType(resolveShardingStrategy(info.observation).getDataType())
                    + ") scanners.get(\""
                    + info.name
                    + "\")\n");
      }

      TemplateOutput output = new StringOutput();
      templateEngine.render(codeInfo.getTemplateName(), codeInfo, output);
      ExpressionBase compiled;
      try {
        compiled = groovyShell.compile(output.toString(), ExpressionBase.class, args.toArray());
      } catch (Throwable t) {
        target
            .getNotifications()
            .add(Notification.error("Groovy compilation failed: " + t.getMessage(), t));
        return null; // or a no-op ScalarComputation
      }
      return new ScalarComputationGroovy(
          compiled, scope, output.toString(), Set.copyOf(scalarBuffers.keySet()), this,
          semanticRevision, semanticSteps());
    }

    private List<SemanticStep> semanticSteps() {
      if (unsupportedSemanticStep || steps.isEmpty() || groovyProcessor.getClass()!=GroovyProcessor.class
          || groovyShell.getClass()!=KlabGroovyShell.class) return null;
      var captured=new ArrayList<SemanticStep>();
      for(var step:steps) {
        if(step.valueMapping!=null || !(step.expressionDescriptor instanceof GroovyProcessor.GroovyDescriptor descriptor)
            || descriptor.getClass()!=GroovyProcessor.GroovyDescriptor.class || !descriptor.getTemplateFields().isEmpty())return null;
        var bindings=new LinkedHashMap<String,Observation>();
        var rawBindings=new LinkedHashMap<String,Observation>();
        var inputs=new ArrayList<Observation>();
        var seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Observation,Boolean>());
        for(var entry:descriptor.getIdentifiers().entrySet()) {
          var binding=entry.getValue();var observation=binding.observation();
          if(observation==null)continue;
          bindings.put(entry.getKey(),observation);
          rawBindings.put(entry.getKey(),observation);
          if(binding.nonScalarReferenceCount()>0)bindings.put(entry.getKey()+"Obs",observation);
          if(seen.add(observation))inputs.add(observation);
        }
        captured.add(new SemanticStep(descriptor.getProcessedCode(),Map.copyOf(bindings),Map.copyOf(rawBindings),List.copyOf(inputs)));
      }
      return List.copyOf(captured);
    }

    private void addPredefinedVariable(
        String identifier, Set<String> added, List<String> initializers) {
      if (!added.add(identifier)) {
        return;
      }
      switch (identifier) {
        case "observer" -> initializers.add("def observer = scope.getObserver()");
        case "context" -> initializers.add("def context = scope.getContextObservation()");
        case "source" -> initializers.add("def source = scope.getSourceObservation()");
        case "target" -> initializers.add("def target = scope.getTargetObservation()");
        case "time" -> initializers.add("def time = event.getTime()");
        case "scale" ->
            initializers.add(
                "def scale = org.integratedmodelling.common.knowledge.GeometryRepository.INSTANCE.scale(scanners.get('self').shard().getGeometry())");
        case "space" ->
            initializers.add(
                "def space = org.integratedmodelling.common.knowledge.GeometryRepository.INSTANCE.scale(scanners.get('self').shard().getGeometry()).getSpace()");
        default -> {
          // scope and event are already run() arguments.
        }
      }
    }

    private String getScannerType(Storage.Type type) {
      return switch (type) {
        case DOUBLE -> "Storage.DoubleScanner";
        case FLOAT -> "Storage.FloatScanner";
        case INTEGER -> "Storage.IntScanner";
        case LONG -> "Storage.LongScanner";
        case KEYED -> "Storage.KeyScanner";
        case BOOLEAN -> "Storage.BooleanScanner";
      };
    }

    private String getTypeDeclaration(Observation observation) {

      var shardingStrategy = resolveShardingStrategy(observation);

      return switch (shardingStrategy.getDataType()) {
        case DOUBLE -> "double";
        case FLOAT -> "float";
        case INTEGER -> "int";
        case LONG -> "long";
        case KEYED -> "Concept";
        case BOOLEAN -> "boolean";
      };
    }

    private Data.ShardingStrategy resolveShardingStrategy(Observation observation) {
      if (observation.getContextualizationData() != null
          && observation.getContextualizationData().getNativeShardingStrategy() != null) {
        return observation.getContextualizationData().getNativeShardingStrategy();
      }
      return scope.getService(RuntimeService.class).getDefaultShardingStrategy(observation, scope);
    }
  }

  /** Called by the generated scalar loop. Integer storage must represent the accumulated value exactly. */
  public static Number accumulate(Number previous, Object rate, double seconds, Storage.Type type) {
    if (rate != null && !(rate instanceof Number))
      throw new IllegalArgumentException("An integration rate must be numeric");
    double change = rate == null ? Double.NaN : ((Number) rate).doubleValue();
    return switch (type) {
      case DOUBLE -> previous.doubleValue() + change * seconds;
      case FLOAT -> (float) (previous.doubleValue() + change * seconds);
      case LONG, INTEGER -> {
        long missing = type == Storage.Type.LONG ? Long.MIN_VALUE : Integer.MIN_VALUE;
        long result = missing;
        if (previous.longValue() != missing && !Double.isNaN(change)) {
          var increment = new java.math.BigDecimal(rate.toString())
              .multiply(java.math.BigDecimal.valueOf(seconds));
          result = java.math.BigDecimal.valueOf(previous.longValue()).add(increment).longValueExact();
          if (result == missing) throw new ArithmeticException("Integral equals the missing-value sentinel");
        }
        if (type == Storage.Type.INTEGER) yield Math.toIntExact(result);
        yield result;
      }
      default -> throw new IllegalArgumentException("Integration requires numeric storage");
    };
  }

  private ExpressionBase script;
  private ContextScope scope;
  private String sourceCode;
  private final Set<String> inputNames;
  private final BuilderImpl semanticOwner;
  private final long semanticRevision;
  private final List<SemanticStep> semanticSteps;
  private record SemanticStep(String processedCode,Map<String,Observation> bindings,Map<String,Observation> rawBindings,List<Observation> inputs) {}

  @Override
  public Set<String> inputNames() {
    return inputNames;
  }

  private ScalarComputationGroovy(
      ExpressionBase groovyScript, ContextScope scope, String sourceCode, Set<String> inputNames,
      BuilderImpl semanticOwner,long semanticRevision,List<SemanticStep> semanticSteps) {
    this.script = groovyScript;
    this.scope = scope;
    this.sourceCode = sourceCode;
    this.inputNames = inputNames;
    this.semanticOwner=semanticOwner;this.semanticRevision=semanticRevision;this.semanticSteps=semanticSteps;
  }

  /** Diagnostic facts deliberately exclude messages, source code and argument values. */
  static List<Map<String,Object>> safeFailureFacts(Throwable failure) {
    var rows=new ArrayList<Map<String,Object>>();
    var seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable,Boolean>());
    for(var cause=failure;cause!=null&&rows.size()<8&&seen.add(cause);cause=cause.getCause()) {
      var row=new LinkedHashMap<String,Object>();row.put("type",cause.getClass().getName());
      row.put("frames",java.util.Arrays.stream(cause.getStackTrace()).limit(16).map(Object::toString).toList());
      if(cause instanceof groovy.lang.MissingMethodException missing) {
        var name=missing.getMethod();if(name!=null&&name.matches("[A-Za-z_$][A-Za-z0-9_$]{0,63}"))row.put("method",name);
        row.put("receiverType",missing.getType()==null?null:missing.getType().getName());
        row.put("arity",missing.getArguments()==null?0:missing.getArguments().length);
      }
      rows.add(row);
    }
    return rows;
  }
  /** Generated scalar catch boundary; never a receipt or an execution capability. */
  public static void diagnoseFailure(Throwable failure,Observation target,Scheduler.Event event,ContextScope scope) {
    if(!Boolean.getBoolean("klab.diagnostics.configurationRecompute"))return;
    try {
      var data=new LinkedHashMap<String,Object>();data.put("stage","scalar-engine-catch");
      data.put("target",target==null?null:target.getId());data.put("parent",target==null?null:target.getParentId());
      data.put("context",scope.getId());data.put("event",event==null?null:event.getType());
      data.put("thread",Thread.currentThread().threadId());data.put("nanoTime",System.nanoTime());
      var tx=scope.getCurrentTransaction();data.put("transaction",tx==null?null:System.identityHashCode(tx));
      var root=tx;while(root!=null&&root.getParent()!=null)root=root.getParent();
      data.put("rootTransaction",root==null?null:System.identityHashCode(root));
      data.put("transactionFailed",tx==null?null:tx.isFailed());data.put("causes",safeFailureFacts(failure));
      org.integratedmodelling.common.logging.Logging.INSTANCE.info("SCALAR_ENGINE_FAILURE_DIAGNOSTIC "+
          org.integratedmodelling.klab.utilities.Utils.Json.asString(data));
    }catch(RuntimeException ignored){/* Cannot replace the original failure. */}
  }

  @Override
  public boolean execute(
      Map<String, Storage.Scanner> scanners, Scheduler.Event event, ContextScope scope) {
    try {
      return script.run(scanners, event, scope);
    } catch (Throwable t) {
      diagnoseFailure(t,null,event,scope);
      // TODO this must reach the client
      scope.error(t, sourceCode);
    }
    return false;
  }

  /** Actual compiled engine ownership and a bounded processed-code footprint. Caller supplies
   * the Runtime receiver gate (standard DTO or its own immutable read proxy), not a serialized
   * completeness flag. Returned inputs are the actual compiler bindings, identity-deduplicated. */
  public static java.util.Optional<List<Observation>> semanticInputs(Builder builder,ScalarComputation mapper,
      java.util.function.Predicate<Observation> trustedObservation) {
    if(builder==null||mapper==null||trustedObservation==null||builder.getClass()!=BuilderImpl.class
        ||mapper.getClass()!=ScalarComputationGroovy.class)return java.util.Optional.empty();
    var owner=(BuilderImpl)builder;var actual=(ScalarComputationGroovy)mapper;
    if(actual.semanticOwner!=owner||actual.semanticRevision!=owner.semanticRevision||actual.semanticSteps==null)
      return java.util.Optional.empty();
    var result=new ArrayList<Observation>();
    var seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Observation,Boolean>());
    for(var step:actual.semanticSteps) {
      if(!ClosedScalarArithmetic.accepts(step.processedCode(),step.bindings(),trustedObservation))return java.util.Optional.empty();
      for(var observation:step.inputs())if(seen.add(observation))result.add(observation);
    }
    return java.util.Optional.of(List.copyOf(result));
  }

  /** Verify names as well as identity: finding the old observation under another alias does
   * not establish that the scanner used for this expression is still the compiled input. */
  public static java.util.Optional<List<Observation>> semanticInputs(Builder builder,ScalarComputation mapper,
      java.util.function.Predicate<Observation> trustedObservation,Map<String,Observation> actualBindings,
      Observation actualTarget) {
    var captured=semanticInputs(builder,mapper,trustedObservation);
    if(captured.isEmpty()||actualBindings==null)return java.util.Optional.empty();
    var actual=(ScalarComputationGroovy)mapper;
    for(var step:actual.semanticSteps)for(var entry:step.rawBindings().entrySet()) {
      var binding=Dataflow.SELF_ID.equals(entry.getKey())?actualTarget:actualBindings.get(entry.getKey());
      if(entry.getValue()!=binding)return java.util.Optional.empty();
    }
    return captured;
  }

  public static java.util.Optional<List<Observation>> semanticInputs(Builder builder,ScalarComputation mapper) {
    return semanticInputs(builder,mapper,o->{
      if(o==null||o.getClass()!=org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl.class)return false;
      var observable=o.getObservable();
      return observable!=null&&observable.getClass()==org.integratedmodelling.common.knowledge.ObservableImpl.class
          && observable.getSemantics()!=null&&observable.getSemantics().getClass()==org.integratedmodelling.common.knowledge.ConceptImpl.class;
    });
  }

  public static Builder builder(
      Observation target,
      ContextScope scope,
      Actuator actuator,
      Map<String, Observation> observations) {
    return new BuilderImpl(target, scope, actuator, observations);
  }
}
