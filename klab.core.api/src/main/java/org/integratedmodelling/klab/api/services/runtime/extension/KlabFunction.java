package org.integratedmodelling.klab.api.services.runtime.extension;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Contextualization;

/**
 * Declares a k.LAB service accessible through a k.IM service call. The {@link Library} annotation
 * supplies the component discovery point and namespace.
 *
 * <p>Annotate a public library method, or annotate a public concrete class with one public
 * instance method named {@code execute}. A class declaration can be the library itself or a public
 * static class nested in the library. Put function metadata on the class and parameter
 * annotations on {@code execute}. The registry constructs the receiver at registration, reuses it
 * across calls, and creates a new receiver when the component is reloaded with a new class loader.
 *
 * <p>The functions can be used in k.IM, k.Actors and the observation language. This cannot be used
 * to create implementations for k.Actors <em>actions</em>, which must be tagged with {@link Verb}
 * instead.
 *
 * <p>TODO missing fields (to substitute some booleans): ComputationContextType (sic) i.e. processes
 * Observation, Value, Resource, Concept ProcessingType (Producer, Filter, Consumer) i.e. what it
 * takes and produces and how Use in addition to Geometry and Artifact Type
 *
 * @author Ferd
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface KlabFunction {

  /**
   * Arguments are used in the declaration to describe function parameters to be passed to
   * prototypes.
   *
   * @author Ferd
   */
  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.PARAMETER)
  @interface Argument {

    String name();

    Artifact.Type[] type();

    /**
     * Where appropriate. Either a unit or a currency.
     *
     * @return
     */
    String unit() default "";

    /**
     * Mandatory description for the documentation.
     *
     * @return
     */
    String description();

    boolean optional() default false;

    boolean isFinal() default false;

    /**
     * If true, must be a POD literal and nothing else is accepted.
     *
     * @return
     */
    boolean constant() default false;

    /**
     * If true, must be the local name of another observation stated as a dependency in the
     * containing model, and nothing else is accepted.
     *
     * @return
     */
    boolean artifact() default false;
  }

  /**
   * Tag an {@link org.integratedmodelling.klab.api.knowledge.observation.Observation}, {@link
   * org.integratedmodelling.klab.api.data.Storage} or a subclass of {@link Storage.Shard} to define
   * a dependency by name and type. The name will become a requirement from the dependencies in the
   * model and the type will be validated. This can also be declared in the main prototype.
   */
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.PARAMETER})
  @interface Input {

    String name() default "";

    Artifact.Type[] type() default {};

    String observable() default "";

    /**
     * Where appropriate. Either a unit or a currency.
     *
     * @return
     */
    String unit() default "";

    /**
     * Mandatory description for the documentation.
     *
     * @return
     */
    String description() default "";

    boolean optional() default false;
  }

  /**
   * Tag an {@link org.integratedmodelling.klab.api.knowledge.observation.Observation}, {@link
   * org.integratedmodelling.klab.api.data.Storage} or a subclass of {@link Storage.Shard} to define
   * an additional output by name and type. The name will become a requirement from the dependencies
   * in the model and the type will be validated. This can also be declared in the main prototype.
   */
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.PARAMETER})
  @interface Output {

    String name() default "";

    Artifact.Type[] type() default {};

    String observable() default "";

    /**
     * Where appropriate. Either a unit or a currency.
     *
     * @return
     */
    String unit() default "";

    /**
     * Mandatory description for the documentation.
     *
     * @return
     */
    String description() default "";

    boolean optional() default false;
  }

  /**
   * Single, lowercase name. Will be compoundend with the enclosing library's namespace to build a
   * path that must be unique.
   *
   * @return
   */
  String name();

  /**
   * Descriptions are mandatory. Documentation is created from the annotation. Simple Markdown is
   * supported here.
   *
   * @return
   */
  String description();

  /**
   * The geometry can be used to specify extent constraints rather than specific, resolved
   * geometries. This said, it can also specify a specific coverage. Only the string-encoded form
   * can be used here. The default geometry is scalar and the return types and arguments will be
   * validated against it.
   *
   * @return
   */
  String geometry() default "*";

  /**
   * For a class contextualizer or an instance method in a contextualizer library, {@code true}
   * shares the receiver with other functions of the same loaded class that also declare
   * {@code reentrant = true}. The default creates a receiver per registered function descriptor.
   * Both forms reuse the receiver across invocations and can run concurrently.
   *
   * @return
   */
  boolean reentrant() default false;

  /**
   * Filters other observations. This should evolve into a method type that explicitly defines what
   * this does along with the geometry.
   *
   * @deprecated use a mandatory type
   * @return
   */
  boolean filter() default false;

  /**
   * Reserved parallelization hint. Runtime does not currently consult it when scheduling Java
   * contextualizer shards.
   *
   * @return
   */
  boolean parallel() default false;

  String dataflowLabel() default "";

  Input[] inputs() default {};

  Output[] outputs() default {};

  Argument[] parameters() default {};

  /**
   * Provides the observation type for this function. Represents the type of description to be
   * associated with the observation activity. One of type or observation should be specified;
   * sometimes both can provide more detail. Parameter inference depends on what is declared here.
   *
   * @return the type of observation represented as a {@code DescriptionType}.
   */
  Contextualization observation() default Contextualization.VOID;

  /**
   * Type of artifact produced by this function. If not specified, #observation() should be.
   * Specifying only this enables application to multiple observables.
   *
   * @return the type of artifact produced by this function.
   */
  Artifact.Type type() default Artifact.Type.VOID;

  String unit() default "";

  /**
   * Number of allowed splits for buffers in the contextualization strategy. Only relevant for
   * quality contextualizers. Default is up to the implementation. Pass 1 if parallelization is not
   * wanted. This declaration is copied to the service prototype. Its intended precedence over
   * model/observable sharding hints is not yet enforced by runtime strategy harmonization;
   * see docs/STORAGE.md for the current annotation and attribution contract.
   *
   * <p>TODO annotating a function that takes a single Buffer should automatically force this to 1.
   *
   * @return
   */
  int split() default -1;

  /**
   * Filling-curve requirement recorded in the service prototype. This does not currently guarantee
   * runtime remapping or override the observation's attributed native strategy.
   *
   * @return
   */
  Data.FillCurve fillCurve() default Data.FillCurve.UNSPECIFIED;

  /**
   * If splits > 1, the function may suggest a geometry size that it can handle in one request. The
   * runtime may or may not honor it.
   *
   * <p>If the size matters and cannot be known in advance, provide an adapter method that returns
   * it using the @SplitSize annotation. (TBD)
   *
   * @return
   */
  long minSizeForSplitting() default 0;

  /**
   * Maximum states per shard, or zero if unspecified. Must be nonnegative and at least the
   * declared minimum when positive. Planned reads enforce this cap; Java consumer requirements
   * are not yet enforced end to end by runtime attribution. See docs/STORAGE.md.
   */
  long maxSize() default 0;
}
