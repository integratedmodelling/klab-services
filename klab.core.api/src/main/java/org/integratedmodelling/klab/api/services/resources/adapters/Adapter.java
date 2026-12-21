package org.integratedmodelling.klab.api.services.resources.adapters;

import java.util.List;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;

/**
 * The descriptor for a resource adapter, built from the annotation in a class annotated with {@link
 * ResourceAdapter} and part of a resource service's capabilities.
 *
 * @author Ferd
 */
public interface Adapter {

  /** Optional for shared providers with direct entry points such as mapping and feature reads.
   * The registry supplies a live accessor once, before publication. Read one immutable snapshot
   * per operation. Do not retain caller credentials or copy settings into resource descriptors. */
  interface SettingsAware {
    void bindSettings(java.util.function.Supplier<java.util.Map<String, Object>> settings);
  }

  /** A parameter for the adapter. Resource parameters are validated against these on import. */
  interface Parameter {

    /**
     * Parameter name, a simple identifier
     *
     * @return
     */
    String getName();

    /**
     * Parameter type. Must be a POD or ENUM
     *
     * @return
     */
    Artifact.Type getType();

    /**
     * If parameter type is ENUM, the list of admitted values
     *
     * @return
     */
    List<String> getEnumValues();

    /**
     * Description
     *
     * @return
     */
    String getDescription();

    /**
     * Determines whether the parameter is optional. An optional parameter indicates that the
     * adapter or configuration can function correctly even if the parameter is not provided.
     *
     * @return true if the parameter is optional, false otherwise
     */
    boolean isOptional();
  }

  String getName();

  /**
   * If true, the runtime will attempt to load the adapter so that its functions can be executed
   * locally, saving data transfer. If false, the adapter must be used exclusively through the
   * hosting service's API.
   *
   * @return
   */
  boolean isEmbeddable();

  /**
   * Return the adapter's type for the specified URN. Some adapters return different types according
   * to the URN; in others, the type is preset and the URN is ignored.
   *
   * @return
   */
  Artifact.Type resourceType(Urn urn);

  /** Whether invocation parameters can change a configured resource's output type. */
  default boolean hasInvocationType() {
    return false;
  }

  /**
   * A descriptor-only projection for a validated invocation. No rows, credentials, rights or
   * mutable execution state. An adapter returning this from @Type opts into profile selection.
   */
  record Binding(String profile, Artifact.Type type, Geometry geometry, String unit,
                 List<Resource.Attribute> attributes, List<Resource.Attribute> outputs) {
    public static final String PROFILE = "im:resourceProfile";
    public static final String TYPE = "im:resourceProfileType";
    public static final String UNIT = "im:resourceProfileUnit";
    public static final String OUTPUT = "im:resourceProfileOutput";
    public static final String COVERAGE = "im:resourceProfileCoverage";

    public Binding {
      if (profile == null || profile.isBlank() || type == null || type == Artifact.Type.VOID || geometry == null)
        throw new IllegalArgumentException("Incomplete resource profile");
      attributes = List.copyOf(attributes);
      outputs = List.copyOf(outputs);
    }

    /** Only apply to an editable draft or a detached catalog read. Never change identity or access. */
    public void applyTo(org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl resource) {
      resource.setType(type);
      resource.setGeometry(geometry);
      resource.setAttributes(new java.util.ArrayList<>(attributes));
      resource.setOutputs(new java.util.ArrayList<>(outputs));
      describe(resource.getMetadata());
    }

    public void describe(java.util.Map<String, Object> metadata) {
      metadata.put(PROFILE, profile);
      metadata.put(TYPE, type.name());
      metadata.put(COVERAGE, geometry.encode());
      metadata.remove(UNIT);
      metadata.remove(OUTPUT);
      if (unit != null) metadata.put(UNIT, unit);
      if (outputs.size() == 1) metadata.put(OUTPUT, outputs.getFirst().getName());
    }

    /** Check the selected contract against an actual model port, including on replay. */
    public static void requireCompatible(java.util.Map<String, Object> metadata, Observable observable) {
      if (metadata == null || !metadata.containsKey(PROFILE) || observable == null) return;
      var type = observable.getArtifactType();
      if (type != null && !type.name().equals(metadata.get(TYPE)))
        throw new IllegalArgumentException("Resource profile " + metadata.get(PROFILE)
            + " produces " + metadata.get(TYPE) + " but the model requires " + type);
      var unit = metadata.get(UNIT);
      if (unit != null && !unit.equals(java.util.Objects.toString(observable.getUnit(), "1")))
        throw new IllegalArgumentException("Resource profile requires unit " + unit);
    }
  }

  default boolean hasProfiles() {
    return false;
  }

  /** Optional editor support, never called during resolution or ordinary catalog reads. */
  default org.integratedmodelling.klab.api.services.resources.TableDraft.Reader tableReader() {
    return null;
  }

  /** Optional bounded mapping reader, independent of observational encoding. */
  default org.integratedmodelling.klab.api.services.resources.MappingProjection.Reader mappingReader() {
    return null;
  }

  /** Optional non-instantiating object reader for use by the owning service. */
  default org.integratedmodelling.klab.api.services.resources.FeatureProjection.Reader featureReader() {
    return null;
  }

  /** Bind the configured schema and invocation without opening the source. */
  default Binding bind(Resource resource, Scope scope) {
    throw new UnsupportedOperationException("This adapter does not publish resource profiles");
  }

  /** Determine output type when a configured resource and the caller's scope are available. */
  default Artifact.Type resourceType(Resource resource, Scope scope) {
    return resourceType(Urn.of(resource.getUrn()));
  }

  /**
   * Parameters as declared in the annotation.
   *
   * @return
   */
  List<Parameter> getParameters();

  /**
   * The URN of the component that provides the adapter. Should never be null, even for preloaded,
   * hard-coded adapters.
   *
   * @return
   */
  String getComponentUrn();

  /**
   * The version of the component that provides the adapter. Never null; if hard-coded, must be
   * {@link Version#CURRENT_VERSION}.
   *
   * @return
   */
  Version getComponentVersion();

  /**
   * True if the adapter has a callback to handle a URL or a file folder/zip that contains multiple
   * resource data and produces multiple resources from them.
   *
   * @return
   */
  boolean isBatchable();

  /**
   * Version. Cannot be null. Multiple versions of the same adapter may coexist in a service.
   *
   * @return
   */
  Version getVersion();

  /**
   * Return the serializable descriptor for the adapter.
   *
   * @return
   */
  AdapterDescriptor getAdapterInfo();

  /**
   * If true, the adapter provides a resource contextualizer method that must be called through
   * {@link #contextualize(Resource, Geometry, Scope, Object...)} (Resource, ContextScope,
   * Object...)} before the resource is used, normally once per process stage in occurrents..
   *
   * @return
   */
  boolean hasContextualizer();

  /**
   * If true, the adapter provides an inspector method that will be automatically called before
   * publication. The inspector may change the adapter type to another if persisting inline storage
   * to e.g. a service or database can provide performance gains. The result of inspecting the
   * resource should become the public version for the URN.
   *
   * @return
   */
  boolean hasInspector();

  /**
   * If true, the adapter provides a specific validator used upon initial submission and any
   * resource update.
   *
   * @param phase the phase of resource lifecycle subjected to validation
   * @return true if a validator is available for that phase
   */
  boolean hasValidator(ResourceAdapter.Validator.LifecyclePhase phase);

  /**
   * If true, the adapter provides a sanitizer which may extract and externalize credentials or
   * other sensitive info to remove them from the serialized resource body.
   *
   * @return
   */
  boolean hasSanitizer();

  /**
   * If true, the adapter provides a specific publisher method that may interface with external
   * repositories or modify the resource after inspection.
   *
   * @return
   */
  boolean hasPublisher();

  List<Extensions.FunctionDescriptor> getBatchAdapters();

  /**
   * Return the encoder descriptor. If the adapter is operational, the component registry must have
   * the Java implementation ready.
   *
   * @return
   */
  Extensions.FunctionDescriptor getEncoder();

  /**
   * Return the encoder descriptor. If the adapter is operational, the component registry must have
   * the Java implementation ready.
   *
   * @return
   */
  Extensions.FunctionDescriptor getInspector();

  /**
   * Return the encoder descriptor. If the adapter is operational, the component registry must have
   * the Java implementation ready.
   *
   * @return
   */
  Extensions.FunctionDescriptor getContextualizer();

  /**
   * Return the encoder descriptor. If the adapter is operational, the component registry must have
   * the Java implementation ready.
   *
   * @return
   */
  Extensions.FunctionDescriptor getPublisher();

  /**
   * Return the encoder descriptor. If the adapter is operational, the component registry must have
   * the Java implementation ready.
   *
   * @return
   */
  Extensions.FunctionDescriptor getSanitizer();

  /**
   * Return the encoder descriptor. If the adapter is operational, the component registry must have
   * the Java implementation ready.
   *
   * @param phase the phase of resource lifecycle subjected to validation
   * @return
   */
  Extensions.FunctionDescriptor getValidator(ResourceAdapter.Validator.LifecyclePhase phase);

  /**
   * Use the underlying implementation to contextualize the passed resource and obtain a copy
   * contextualized to the passed scope. If {@link #hasContextualizer()} returns false, there is no
   * need to call this and the method will simply return the input resource.
   *
   * @param resource
   * @param geometry
   * @param scope
   * @param contextParameters
   * @return
   */
  Resource contextualize(
      Resource resource, Geometry geometry, Scope scope, Object... contextParameters);

  /**
   * Extract the data. Resource must have been contextualized if {@link #hasContextualizer()}
   * returns true.
   *
   * <p>Takes a maximal list of parameters that will be matched to the possible arguments of the
   * encoder method.
   *
   * @return
   */
  boolean encode(
      Resource resource,
      Geometry geometry,
      Scheduler.Event event,
      Data.Builder builder,
      Storage.Scanner scanner,
      Observation observation,
      Observable observable,
      Urn urn,
      Parameters<String> urnParameters,
      Scope scope);

  /**
   * Retrieve any validator specified for the passed lifecycle phase and return the result of the
   * call (return value if boolean or true if no exception has been thrown), if any, or true if
   * there is no validator.
   *
   * @param resource
   * @param scope
   * @param phase
   * @return true if validation has succeeded or was not required.
   */
  boolean validate(Resource resource, Scope scope, ResourceAdapter.Validator.LifecyclePhase phase);
}
