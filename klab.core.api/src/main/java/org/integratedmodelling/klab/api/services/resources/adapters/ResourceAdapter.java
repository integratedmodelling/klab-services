package org.integratedmodelling.klab.api.services.resources.adapters;

import java.lang.annotation.*;

import java.util.Map;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.Notification;

/**
 * In k.LAB 12.0+, resource adapters can be implemented in a single class using annotations only for
 * the functionalities supported. The class does not need to implement any specific interface. A
 * class extending {@link Adapter} will be created upon the analysis of the code and will become the
 * adapter implementation in the {@link org.integratedmodelling.klab.api.services.ResourcesService}
 * that loads it successfully.
 *
 * @author Ferd
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ResourceAdapter {

  /**
   * Name of the resource adapter. Lowercase and [a-z] characters only, can be a dot-separated path.
   * It will be validated, is assumed to be unique in the k.LAB ecosystem, and dot-separated paths
   * must resolve to implementations under the same namespace. Two resource adapters may report the
   * same name if and only if one is universal and the other is not.
   *
   * @return
   */
  String name();

  /**
   * Description may accept Markdown syntax.
   *
   * @return
   */
  String description() default "";

  /**
   * Adapter parameters. All must be declared in order to be accepted; passing invalid parameters is
   * cause of automatic rejection.
   *
   * @return
   */
  Parameter[] parameters() default {};

  /**
   * A thread-safe adapter will be instantiated once and reused to serve all requests, including
   * concurrent ones. Thread-safe adapters can keep state and caches. A non-thread-safe adapter will
   * be instantiated at each request and will need to use the Component object to store data across
   * requests.
   *
   * @return
   */
  boolean threadSafe() default true;

  /** Include inherited public instance methods in lifecycle discovery. Static helpers such as
   * format-specific importers must still be declared on the concrete adapter. */
  boolean inheritMethods() default false;

  /**
   * The geometry that this adapter can handle. The input and output will be adapted to the geometry
   * declared. Default is the universal geometry, meaning that the adapter can handle any geometry
   * and the encoder should bind it as a parameter.
   *
   * @return
   */
  String geometry() default "1";

  /**
   * If true, this serves universal URNs with the reserved <code>klab:adapter:....:....</code>
   * pattern and carrying no configuration or data content besides the URN itself. It is legal to
   * have two adapter implementations to support both universal and non-universal use of the same
   * adapter.
   *
   * @return
   */
  boolean universal() default false;

  /**
   * Type of the resources using this adapter. Leaving the VOID default here will require a method
   * annotated with @Type to be present which will return the type of each resource.
   *
   * @return
   */
  Artifact.Type type() default Artifact.Type.VOID;

  /**
   * If this is true, the adapter can be embedded in a runtime for local use. If false, the adapter
   * must be used exclusively through the providing {@link
   * org.integratedmodelling.klab.api.services.ResourcesService} API. Normally this will be false
   * for adapters that rely on server-side generated state to provide contextualized data.
   *
   * @return
   */
  boolean embeddable() default false;

  /**
   * Mandatory version
   *
   * @return
   */
  String version();

  /**
   * If the adapter needs to work according to a specific fill curve, report it here. This may cause
   * the buffers created at the runtime side to inherit the fill curve, or remapping may take place
   * when the data are received.
   *
   * <p>If the fill curve is unspecified, a @FillCurve-tagged method may be present in the adapter
   * class that returns a {@link Data.FillCurve} to establish it based on resource configuration or
   * URN (TBD).
   *
   * @return
   */
  Data.FillCurve fillCurve() default Data.FillCurve.UNSPECIFIED;

  /**
   * Report the number of splits that the adapter allows. The adapter will always serve an entire
   * request, but if this parameter is higher than 1, multiple requests may be made with split
   * geometries, using the fill curve specified. If the data can be arbitrarily split, set this to
   * UNLIMITED_SPLITS.
   *
   * <p>If splits matter and cannot be known in advance, provide an adapter method that returns them
   * using the @Splits annotation. (TBD)
   *
   * @return
   */
  int splits() default 1;

  /**
   * If splits > 1, the adapter may suggest a geometry size that it can handle in one request. The
   * runtime may or may not honor it.
   *
   * <p>If the size matters and cannot be known in advance, provide an adapter method that returns
   * it using the @SplitSize annotation. (TBD)
   *
   * @return
   */
  long minSizeForSplitting() default 0;

  /**
   * Maximum states per shard, or zero if unspecified. Must be nonnegative and at least the declared
   * minimum when positive. Planned reads enforce this cap; Java consumer requirements are not yet
   * enforced end to end by runtime attribution. See docs/STORAGE.md.
   */
  long maxSize() default 0;

  /**
   * Declares host-local settings on an adapter provider class. On a {@link Map} or {@link
   * Parameters} method parameter, requests the current read-only settings snapshot. A host save
   * applies to subsequent calls and is retained when the adapter is loaded again.
   */
  @Documented
  @Target({ElementType.TYPE, ElementType.PARAMETER})
  @Retention(RetentionPolicy.RUNTIME)
  @interface Settings {
    Setting[] value() default {};
  }

  /**
   * A host-local setting declared on an adapter provider class. The value is the default.
   * Supported types are {@link Artifact.Type#TEXT}, {@link Artifact.Type#BOOLEAN}, and
   * {@link Artifact.Type#NUMBER} (bound as {@link java.math.BigDecimal}).
   */
  @Documented
  @Repeatable(ResourceAdapter.Settings.class)
  @Retention(RetentionPolicy.RUNTIME)
  @interface Setting {
    String name() default "";

    String description() default "";

    String value();

    Artifact.Type type();
  }

  /**
   * The annotation enables specialized validations for all phases of the resource lifecycle. A
   * non-universal adapter must provide at least a validator for LocalImport.
   *
   * <p>The annotated method should be allowed to be void (any exceptions thrown is intercepted as
   * an error); boolean // (valid/not); notification (error, info, warning); or Resource, which at
   * this point will substitute the passed one, and any notifications in it are used, with error
   * notifications causing to abort the operation being validated.
   *
   * @author Ferd
   */
  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.METHOD, ElementType.TYPE})
  @interface Validator {

    enum LifecyclePhase {

      /** The adapter wants to validate URNs before they are used. */
      UrnSyntax,

      /**
       * The valid resource is exposed to the adapter before each contextualization. This may be a
       * long operation, such as filling a cache, and is executed during contextualization. If the
       * annotated method returns a boolean or a {@link Notification}, it will be used as the
       * validation result; if a notification and a scope is provided, the notification will also be
       * sent through the scope.
       */
      PreContextualization,

      /**
       * The resource is being imported for the first time. A local name, resource builder, resource
       * parameters and any resource contents (as a file or directory) will be matched to the
       * parameters of the validator method, which must return the configured builder.
       */
      LocalImport,
      /**
       * The local resource has been requested for staging and must comply with any metadata
       * conventions indicated.
       */
      LocalStaging,
      /**
       * The locally staged resource is being published and must pass this validation for that to be
       * successful. The method also takes the URN proposed and should return a collection of {@link
       * Notification} objects which will be included with the resource package sent to the host;
       * any error notifications will prevent publication.
       */
      PrePublication,
      /** This validator will be called at the host side when publication is called. */
      PostPublication,
      /**
       * Called before the resource is sent for review, to ensure all the necessary fields that have
       * passed previous validations are consistent with the process.
       */
      PreReview,
      /**
       * If a review process has modified the resource, this validator will be called to ensure
       * consistency before the review status (which is passed to the method as an integer) is
       * changed.
       */
      PostReview
    }

    /**
     * Resource lifecycle phase to which this validation applies.
     *
     * @return
     */
    LifecyclePhase[] phase();

    /**
     * Metadata conventions to validate against, if any. These should point to a resource URN that
     * contains the metadata conventions.
     *
     * @return
     */
    String metadataConventions() default "";
  }

  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.TYPE, ElementType.METHOD})
  @interface Publisher {}

  /**
   * Tags the encoding method(s) applied with a {@link Resource} in a {@link
   * org.integratedmodelling.klab.api.geometry.Geometry}, potentially with a {@link ContextScope}
   * for context. The method can use a {@link org.integratedmodelling.klab.api.knowledge.Urn} for
   * service resources or when URN parameters are needed) to access the URN and its parameters; for
   * service URNs it may be enough to pass the URN without the Resource itself. The parameters must
   * include a {@link Resource.Builder} unless the result is expected to be empty.
   *
   * @author Ferd
   */
  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.METHOD, ElementType.TYPE})
  @interface Encoder {}

  /**
   * Tags a method that must take a {@link Resource} among its inputs and produce a {@link Resource}
   * as output. The output must only contain the public information in the resource, excluding any
   * reserved info and credentials, and is applied to the resource history as well. Adapters without
   * a sanitizer method will send the entire resource content to clients when requested.
   *
   * @author Ferd
   */
  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.METHOD})
  @interface Sanitizer {}

  /**
   * Tags a contextualizer function that will take a {@link Resource} and a {@link ContextScope} or
   * a {@link org.integratedmodelling.klab.api.geometry.Geometry} and return a contextualized
   * resource ready for use in that context. If there is no need for contextualization, there should
   * be no contextualizer method. If the contextualization does not need scope information, it
   * should only take a Geometry as argument; it may also take only the relevant dimension of the
   * geometry, such as {@link
   * org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time} or {@link
   * org.integratedmodelling.klab.api.knowledge.observation.scale.space.Space}.
   *
   * @author Ferd
   */
  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.METHOD, ElementType.TYPE})
  @interface Contextualizer {
    /** Refine temporal support during resolution, before committing to this producer. */
    boolean availability() default true;
  }

  /**
   * Batch ingestion.
   *
   * <p>Tags one or more adapter methods that will ingest a URL or a (zipped) folder along with a
   * submitting scope and possible metadata, and produce a list of resources. The method can also
   * expose a <code>BiFunction<Resource, SessionScope></code> to use as a callback when each
   * resource is created, so that the scope can be notified and users kept informed as things
   * proceed. This method should always be called asynchronously. The normal way of operation is to
   * open a specific {@link org.integratedmodelling.klab.api.scope.SessionScope} on a runtime at
   * client side for each call, then use its advertised peer in the ResourcesService to notify
   * progress, completion, or failure.
   */
  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  @interface BatchIngestor {}

  /**
   * Tags a merging function that will take a {@link Resource} or a {@link
   * org.integratedmodelling.klab.api.knowledge.Urn}, the coordinates of an {@link
   * org.integratedmodelling.klab.api.knowledge.observation.Observation} and a {@link ContextScope}
   * and attempt to merge the contents of the observation with the resource, that must exist. The
   * adapter may provide a merger to support incremental building of resources from contextualized
   * observations. The merger should be able to generate the first version of the resource if it
   * does not exist yet and the permissions are aligned.
   *
   * @author Ferd
   */
  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.TYPE)
  @interface Merger {}

  /**
   * Tags a method that, if present, will establish the online status of the adapter at
   * initialization. The method should return a boolean; alternatively, it can be void and throw an
   * exception if initialization fails. Because this is called at initialization, there won't be a
   * resource or a context when called; normally this should only take the hosting service as a
   * parameter. The presence of a initializer with parameters that cannot be attributed also makes
   * the adapter inactive, so setting, e.g., a ResourcesService as a parameter guarantees that the
   * adapter won't work in any other service.
   */
  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.METHOD})
  @interface Initializer {}

  /**
   * Tags a method that will inspect the resource at server side upon publication and make any
   * modification required to better serve it, including potentially changing the adapter if needed.
   * The method should take and return a {@link Resource} which will have been validated for
   * publication already. Implementations should be prepared to switch adapters after calling the
   * resource.
   *
   * @author Ferd
   */
  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.METHOD, ElementType.TYPE})
  @interface Inspector {}

  /**
   * Annotates a method returning {@link Artifact.Type} and taking a {@link Resource} as argument.
   * With perInvocation enabled it may return {@link Adapter.Binding} to project the complete
   * selected schema, unit and coverage on a detached descriptor.
   * Only used if the type is not specified in the {@link ResourceAdapter} arguments.
   *
   * @author Ferd
   */
  @Documented
  @Retention(RetentionPolicy.RUNTIME)
  @Target({ElementType.METHOD, ElementType.TYPE})
  @interface Type {
    /**
     * Recompute the output type for a configured resource with invocation parameters. The method
     * must be deterministic and side-effect free, using only the descriptor and invocation URN.
     * Leave disabled for import-time attribution that needs to open a source or contact a service.
     */
    boolean perInvocation() default false;
  }
}
