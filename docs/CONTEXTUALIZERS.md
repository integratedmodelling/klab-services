# Writing Java contextualizers for add-on components

A contextualizer is a Java function that runs when a k.IM model is executed. The model
declares what it observes and which dependencies it needs. The function consumes the
resolved inputs and produces the result through the API appropriate to the observation
activity. Use scanners for quality values, a runtime-supplied builder for new individuals,
and a returned concept for classification.

## Declare and call a function

Declare a public `@Library` in the add-on's plug-in package. Put `@KlabFunction` on a
public library method or on a [class that keeps state across invocations](#keep-state-across-invocations).
The library name and function name form the k.IM call name, such as
`example.terrain.offset`. Use a stable name for each signature. Keep every declaration
safe for concurrent use.

Set the description, artifact `type`, and any geometry constraint on the function.
`geometry = "*"` leaves the geometry unconstrained by the function declaration. Choose
the Java signature for the activity selected by the model and the resulting dataflow.
The `observation` field in `@KlabFunction` does not by itself select a Runtime executor.
`@Contextualizer` supplies scheduling metadata for occurrences. Put it on the Java entry
point or its declaring contextualizer class.

Compile the add-on with JDK 21 and `-parameters` (Maven compiler
`<parameters>true</parameters>`). Package it as the classified `component.kar` artifact.
Install it through the service's component import and make it available to the Runtime that
will execute the model. [Maven packaging](MAVEN.md) · [Component discovery and hosting](COMPONENTS.md)

This function adds a configured offset to every value in an aligned input partition.

```java
package org.example.klab.terrain;

import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;

@Library(name = "example.terrain", description = "Terrain calculations")
public class TerrainLibrary {

  @KlabFunction(
      name = "offset",
      description = "Add a configured offset to an elevation input.",
      type = Artifact.Type.NUMBER)
  public static void offset(
      @KlabFunction.Input(name = "elevation", type = Artifact.Type.NUMBER)
          Storage.DoubleScanner input,
      @KlabFunction.Output(name = "self", type = Artifact.Type.NUMBER)
          Storage.DoubleScanner self,
      @KlabFunction.Argument(name = "amount", type = Artifact.Type.NUMBER,
          description = "Offset in the same units as the input and output.")
          double offset) {
    if (!Double.isFinite(offset)) {
      throw new IllegalArgumentException("amount must be a finite number");
    }
    while (self.hasNext()) {
      self.add(input.get() + offset);
    }
  }
}
```

In a namespace where the two observables are defined, call it as follows. `elevation` is
the model's dependency alias and `amount` is a setting on this particular call.

```kim
model example:AdjustedElevation in m
  observing example:Elevation in m named elevation
  using example.terrain.offset(amount = 2);
```

## Keep state across invocations

For a contextualizer with its own state, put `@KlabFunction` on a public concrete class.
The class can also carry `@Library`, or it can be a public static class inside a library.
The library supplies the namespace and the function annotation supplies the name and
prototype. Give the class a public instance method named `execute` with no public overloads. Declare
ports, typed settings, and injected arguments on `execute` just as you would on an
annotated method. Put an optional `@Contextualizer` schedule on the class or on
`execute`. The method schedule takes precedence when both are present.

To expose several functions from one library, you can still put `@KlabFunction` on
individual public static or instance methods. Give each function a distinct name.

| Declaration | Receiver lifetime |
| --- | --- |
| Class or instance method with the default `reentrant = false` | The registry constructs one receiver per registered function and reuses it across calls. |
| Class or instance method with `reentrant = true` | Functions on the same loaded Java class with this setting share one receiver. |
| Static method | The registry calls the method directly. Any mutable static fields are shared by callers of the loaded class. |

The registry constructs instance receivers at registration. A public no-argument
constructor is portable across component hosts. When a main service is present, the
registry tries a constructor accepting its exact Java class, then one accepting
`KlabService`, before falling back to the no-argument constructor. Put invocation-specific
logic in the method, where Runtime supplies the actual scope, model inputs, geometry, and
event.

The same receiver may run for several shards or requests at once. `reentrant` controls
receiver sharing. The `parallel` annotation flag currently has no effect on Runtime's
shard concurrency. Keep invocation state in local variables. Use thread-safe caches and
retain only immutable keys and results. A cache key can be just a function setting when
that setting fully determines the result. For observation-dependent entries, include the
actual input identity and revision, support, and any semantic or authorization context
the answer depends on.

Instance caches are process-local. Restart or a component reload with a fresh class
loader starts with a new receiver. Failed invocations can leave cache entries behind.
Use these fields for recomputable data and let Runtime own output commit and rollback.
Keep observation handles, scopes, scanners, and builders inside the invocation. The
library registration contract supplies no per-invocation reset or component-unload close
callback for the receiver. [Component updates](COMPONENTS.md#update-modes)

This class contextualizer memoizes a lookup table for an 8-bit intensity correction.
The table depends only on `gamma`. The cache holds up to 16 tables, and each shard does
one lookup before traversing its cells.

```java
package org.example.klab.imagery;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;

@Library(name = "example.imagery", description = "Image intensity corrections")
@KlabFunction(name = "gamma", description = "Correct 8-bit intensities",
    type = Artifact.Type.NUMBER)
public final class GammaCorrection {
  private final Map<Double, double[]> curves = Collections.synchronizedMap(
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Double, double[]> eldest) {
          return size() > 16;
        }
      });

  public void execute(
      @KlabFunction.Input(name = "intensity") Storage.DoubleScanner input,
      @KlabFunction.Output(name = "self") Storage.DoubleScanner output,
      @KlabFunction.Argument(name = "gamma", type = Artifact.Type.NUMBER,
          description = "Positive gamma exponent") double gamma) {
    if (!Double.isFinite(gamma) || gamma <= 0) {
      throw new IllegalArgumentException("gamma must be positive and finite");
    }
    var curve = curves.computeIfAbsent(gamma, GammaCorrection::createCurve);
    while (output.hasNext()) {
      double value = input.get();
      int level = (int) value;
      output.add(value == level && level >= 0 && level < curve.length
          ? curve[level] : Double.NaN);
    }
  }

  private static double[] createCurve(double gamma) {
    var curve = new double[256];
    for (int level = 0; level < curve.length; level++) {
      curve[level] = Math.pow(level / 255.0, gamma);
    }
    return curve;
  }
}
```

Bind the model dependency as `named intensity` and call
`using example.imagery.gamma(gamma = 2.2)`.

## Match Java parameters to the model

| What the function needs | Declaration and matching |
| --- | --- |
| One call setting such as `amount` | Put `@KlabFunction.Argument` on the Java parameter. Its explicit name is the k.IM setting key. Choose the Java type that should receive the value. |
| The full call or a group of settings | Describe settings in `@KlabFunction(parameters = ...)` and read them by key from `ServiceCall.getParameters()`. Ordinary methods can also accept `Parameters<String>` for the same map. |
| Resolved model dependency | Put `@KlabFunction.Input` on an `Observation`, scanner, or scan-view parameter. Match the annotation name to the model's `named` clause. Omit the annotation name to use the reflected Java name. |
| Primary output | Use `@KlabFunction.Output(name = "self")`. Choose `Observation` for the handle or a typed scanner to write quality values. |
| Collection of per-member quality results | Use `@KlabFunction.Input(name = "gradients") MemberQualityCollection gradients` with the exact model port alias. This path requires the explicit annotation name. [Member quality collections](MEMBER_QUALITY_COLLECTIONS.md) |
| Execution context | Ordinary methods can request `ContextScope` or `Scope`, `Observable`, `Geometry` or `Scale`, `Space`, `Scheduler.Event`, `TimeInstant`, or `Time` by type. Request `ContextScope` when you need its digital twin or context observation. |
| New individuals | Declare a `Data.Builder` parameter in an instantiator or connector. Runtime supplies it by type. |

The order of Java parameters can follow your implementation. Annotate each typed setting
explicitly. Required typed settings fail before invocation if missing or incompatible. Use
a reference type for an optional typed setting and handle its null value in Java. Runtime
accepts assignable values, Java numeric widening, and integral conversions when the value
fits the destination integer type. Strings are not converted to numbers, and floating-point
values are not narrowed. Keep setting names distinct from model port names. If a function
accepts positional settings, read them from `call.getParameters().getUnnamedArguments()`
and document their order.

The explicit port annotation name controls both registration and binding. A function can
also declare its ports in the function-level `inputs()` and `outputs()` arrays. In that style,
the reflected Java parameter names match the declared ports. Use one declaration per port
unless repeating it to attach an explicit Java alias.

An ordinary input can still fall back to the sole non-`self` dependency, and a single legacy
output can fall back to `self`. Prefer explicit model aliases and `self` for new functions.
An omitted optional input resolves to null. In newly compiled plans, an explicit required
input without an exact binding or a sole fallback fails before invocation. Model optionality
governs dependency resolution. Put `optional` after the dependency's observable, as in
`observing example:Elevation optional in m named elevation`. Marking a Java port optional
allows a null binding in the method. Express semantics and units in the model.

The injected `Observable` describes the current target. `Geometry` describes the execution
support, which can be one output shard or an execution window. `Scheduler.Event` describes
the dispatch and `TimeInstant` gives its logical instant when available. Space and time
arguments can be absent when the execution has no corresponding extent. An unknown
ordinary parameter type can produce a diagnostic and a null argument. Resource-specific
objects and input `Data` depend on the executor. An ordinary k.IM service call does not
turn a setting into an injected `Resource`, `Expression`, or `LookupTable`.

## Write quality values through scanners

Use `DoubleScanner` or `FloatScanner` for floating-point values, `BooleanScanner` for
presence, and `KeyScanner<T>` with the output dictionary's value type for categorical
qualities. Runtime can mediate float and double storage for compatible scanner declarations.
For keyed data, use values accepted by the bound dictionary. When the computation needs
observation identity or metadata, request an `Observation` port. For traversal metadata,
prefer `StorageScan.View` over a physical `Storage.Shard`, since a planned input can span
several shards and use a different traversal or value type.

Runtime aligns the ordinary read-only quality inputs to the writable output partitions
before invoking the function. One call handles one output partition. Iterate with
`hasNext()`, since `size()` can include uncovered grid cells. The typed `get()` advances a
read cursor, `peek()` inspects the next value, and `add(value)` writes and advances an output
cursor. Establish a missing-value policy for your calculation and use the validity facilities
of the scanner where available. Do not retain scanners, scopes, or builders for later work.
Shards may run concurrently, even when the model often produces just one. Function-level
`split` and `fillCurve` are prototype metadata today. Use the scanner's actual traversal
and geometry in the implementation.

Return `void` on success, or use `boolean` when the function has an explicit success result.
`false` and thrown exceptions fail ordinary execution. A returned number, boolean value,
or concept does not write a quality cell. For a boolean quality, write the value through
`BooleanScanner.add(...)`. Runtime finalizes successful output scanners and controls
persistence. [Storage and scanner binding](STORAGE.md#scanning-and-contextualizer-binding) ·
[Covered-cell traversal](GRID_COVERAGE.md) · [Shard execution](SHARD_EXECUTION.md)

### Initialize several qualities together

Declare the primary quality first in a saved model. Give each additional quality a
`named` alias and use the same name on its Java output parameter. Use one local Java
contextualizer for the batch.

```kim
model example:AdjustedElevation in m,
      example:ElevationOffset in m named adjustment
  observing example:Elevation in m named elevation
  using example.terrain.adjust(amount = 2);
```

For that model, the method declares `@Input(name = "elevation")` and two writable
scanners marked `@Output(name = "self")` and `@Output(name = "adjustment")` from
`KlabFunction`. An invocation receives aligned partitions for the two new observations.
Write every covered cell in both scanners in traversal order. Runtime commits the values and
graph links together. A failed shard or commit discards the batch, including files prepared
for that transaction.

Observe the primary quality to produce the batch. The secondary quality is then available
under the same bearer. This initialization requires fresh outputs and common support. A
request for the secondary quality before the batch exists can use a separately admitted
producer. Secondary outputs with their own declared observers require a separate model.

## Emit individual observations through a builder

An instantiator receives the collective target and emits zero or more individuals.
Use `Observable.builder(scope)` to derive the singular semantics once, then emit each
individual with its concrete support and stable identity. For example, the following method
emits one individual over the supplied support. Register it in a library and use it in a
`model each ... using ...` declaration.

```java
@KlabFunction(
    name = "single",
    description = "Instantiate one individual with the supplied identity.",
    type = Artifact.Type.OBJECT,
    parameters = @KlabFunction.Argument(
        name = "identity",
        type = Artifact.Type.TEXT,
        description = "Stable namespaced identity of the individual."))
public static void single(
    Data.Builder builder, Observable observable, Geometry geometry,
    ContextScope scope, ServiceCall call) {
  if (!(call.getParameters().get("identity") instanceof String identity)
      || identity.isBlank() || !identity.contains(":")) {
    throw new IllegalArgumentException("identity must be namespaced");
  }
  if (geometry == null || geometry.isUniversal() || geometry.isEmpty()) {
    throw new IllegalArgumentException("The individual needs concrete support");
  }
  Observable individual = observable.builder(scope).collective(false).buildObservable();
  builder.object("member", individual, geometry, Urn.of(identity))
      .metadata("example:method", "single");
  builder.activityMetadata("example:method", "single");
}
```

This method also uses `Data`, `Observable`, `Geometry`, `ContextScope`, `ServiceCall`, and `Urn` from
the k.LAB API. Call it with a named setting, for example
`using example.terrain.single(identity = "example:plot-42")`. Derive identities from stable
source keys in real instantiators so repeat
execution identifies the same individuals. Supply one unique identity per individual within
the twin. The child builder returned by `object(...)` lets you attach metadata to that child.
Use `activityMetadata(key, value)` on either builder for metadata about the whole
contextualization. Runtime stores the values under `klab.contextualizer.metadata` on the
committed Activity. Use namespaced keys and transportable metadata values. When several
stages or shards report the same key, their values must agree.
Runtime collects the outputs, resolves each individual's acknowledgement, and owns completion
and commit. Returning successfully without emitting a child is valid empty discovery.

For a substantial whose predicates come from source fields, pass the matching predicate
URNs as the fifth argument to `object`. A resource adapter can read the URNs from its request
parameters. A contextualizer can read them from its declared `ServiceCall` arguments.
For example, an adapter invoked with `#land=earth:Terrestrial&patient=agency:Patient`
can take `landAttributeUrn` and `patientRoleUrn` from its `land` and `patient` parameters.
Here the row's two fields select them independently.

```java
var predicates = new ArrayList<String>();
if (row.isTerrestrial()) predicates.add(landAttributeUrn);
if (row.isPatient()) predicates.add(patientRoleUrn);
builder.object(row.name(), individual, row.geometry(), Urn.of(row.identity()), predicates)
    .metadata("sourceRow", row.number());
```

Each call snapshots its own set. A row matching neither rule can use an empty collection or
the four-argument overload. Use ordinary child metadata for the fields you also want to
retain on the observation. The Runtime validates and applies the predicates from local
builders and remote resource responses. The worked example configures both URNs in k.IM.
[Fixture declaration](../tools/validation/instantiated-predicates/source_objects.kim) ·
[Resolution of source-qualified individuals](INSTANTIATION_RESOLUTION.md#source-qualified-substantials)

For source-reported Events, `builder.reportedEvent(name, observable, geometry, identity, predicates)`
accepts the time interval supplied by the source, including historical occurrences.
For relationships, use `builder.relationship(name, observable, geometry, identity, source, target, predicates)`
to retain the participants and attach traits or roles to the relationship itself.

For a connector, declare `source` and `target` as named `Observation` inputs. The standard
relationship strategy supplies resolved endpoint collections. Enumerate their eligible members
with `scope.getService(RuntimeService.class).getMembers(collection, scope)` and choose the
pairs in your function. Pass the actual
singular endpoint handles to
`builder.relationship(name, individualObservable, geometry, identity, sourceMember, targetMember)`.
Endpoints must be distinct, can be provisional within the transaction, and may be supplied in
either order for a bond. Reuse a relationship identity only for the same pair.
[Instantiation and acknowledgement](INSTANTIATION_RESOLUTION.md) · [Connections](CONNECTION.md)

In an eligible modeled cessation, `builder.cease(target)` reports intent using the exact,
committed singular Subject or Agent supplied to the function. Runtime validates and stages
the change. Report warnings or errors through `builder.notification(...)` when emitting
observations. Error notifications fail the invocation. Leave persistence and graph effects to
Runtime. `Data.Builder.state(...)`, nested child emission, and calling `identity(...)` on an
already registered child do not provide a general way to publish additional outputs. Put each
substantial's identity in the `object(...)` or `relationship(...)` call.

## Select a signature for the activity

| Activity | Implemented authoring contract |
| --- | --- |
| `MEASURE`, `QUANTIFICATION`, `VALUATION`, `CATEGORIZATION`, `VERIFICATION` | Write the existing quality through the primary output scanner. The observable and its model establish unit, currency, or category semantics. This is the ordinary initialization path. |
| `TRANSFORMATION` | Use the bounded predicate transformation route. The first Java stage reads the named base and writes `self`. In a sequence, each stage declares `self` as its output and may read the previous stage's value with `self.peek()` before advancing with `add(...)`. Extra inputs must be bound model dependencies or the named base. [Transformation strategy](OBSERVATION.md#predicate-transformation) |
| `INSTANTIATION`, `CONNECTION` | Emit individuals with the runtime `Data.Builder`. Collective event instantiators run at scheduled interval starts and emit events with bounded, positive-duration support. |
| `CLASSIFICATION` | Use a local method returning `Concept`. Require exactly one `Observable` and one `Scope` or `ContextScope`. Optionally accept one each of `Observation`, `ServiceCall`, `Geometry`, and `Scheduler.Event`. The observable is the directive and the observation and scope identify the current member. Return a concrete, satisfiable predicate compatible with the request. Null is allowed only for an optional original model dependency. Runtime validates and stages the attribution. |
| `CHARACTERIZATION` | Use the same type-based argument set as classification and return `void` or primitive `boolean`. The member already exists and Runtime owns the attribution and lifecycle. Use the model's declared dependencies for further observations. [Classification and characterization](CLASSIFICATION.md) |
| `ACKNOWLEDGEMENT` | Explain an existing individual in its own scope with model dependencies and ordinary local computation where needed. Use the named `self` observation handle or the individual execution scope. An individual event contextualizer can inspect `Scheduler.Event.getBoundary()` to distinguish START from END. |
| `SIMULATION` | A scheduled Java method can receive the event, time, and execution context. Use named outputs for scanner effects in the admitted process plan. Runtime opens those outputs in the transition's write set, including for a modeled `creates` output. [Occurrence scheduling and writes](OCCURRENCE.md) |
| `DETECTION` | Declare how the configuration emerges in the worldview. The consequence engine matches the checked ingredient observations and owns placement and publication. Use a local Java function in a model of the detected configuration to explain it. Bind the configuration through `@Output(name = "self") Observation` and other modeled inputs through named ports. [Configuration lifecycle](CONSEQUENCE_ENGINE.md#configuration-lifecycle) |
| `VOID` | No observation activity to implement. |

Classification and characterization choose arguments by Java type, including the optional
member handle. Use a typed setting annotation or `ServiceCall` in either signature. Both use local
methods and reject unsupported or duplicate context argument types at compilation.

For a process, a named output must be a modeled affected or created quality. Multiple outputs
in one invocation must share the same traversal. Use a separate input alias for a prior-state
read independent of the output cursor.

For an individual event, declare a named quality in the model and bind its scanner by that
same name. A named output selects a transactional writable view for a modeled effect.
Ordinary input ports receive prior-state reads. The spatial traversal is scoped to the event.
Use `Scheduler.Event` for phase-dependent behavior.

## Verify the add-on in a model

Check the packaged class with `javap -v` for `MethodParameters` and confirm that the installed
component advertises the full function name. Save a model using that name and submit an
observation with the intended scope. Check the committed values or individuals as well as
invocation success. For a scanner function, exercise a multi-shard output and any supported
float/double representation changes. For a producer, exercise empty output, stable identities,
and failure before completion. For temporal work, check the relevant boundaries and retry.

If a port is null, start with the k.IM alias, Java parameter name, annotation name, and
actual resolved dataflow binding. If the input is present but the scanner fails to open, check
the native and requested value types, geometry, and mediation diagnostics. If the function is
missing, inspect the installed component version and library name before debugging reflection.
Source validation, executable admission, and a successful invocation are distinct checks.
[Model admission](ADMISSION.md) · [Testing](TESTING.md)

The offline regression workload ran a Java contextualizer over four native shards and checked
all 20 stored cells. Compared with `587b72331`, each trial retained four calls to the component,
reduced descriptor port reads from 30 to 2, and reduced registry implementation lookups from
14 to 5. After one warm-up, the median of three fresh-context trials was 14.98 ms on the
baseline and 10.45 ms on the candidate. The fixture used local storage and substituted service
and graph infrastructure. After adding atomic secondary outputs, the same single-output
fixture retained all three work counts and had a 10.06 ms warm median over three trials
(9.52–12.94 ms). [Regression profiling](RESOLUTION_PROFILING.md#checking-changes-for-regressions)

Separate save and restart fixtures reopen a k.IM source file, reload Java port declarations
from an installed component archive and saved catalog, and read both outputs from reopened
native shard storage. The initialization fixture injects a failed graph commit and verifies that
neither output is published and both prepared data files are discarded. It then retries the
saved plan and checks all three cells in each output. The fixture substitutes graph and
semantic services.
