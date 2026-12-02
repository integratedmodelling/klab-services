package org.integratedmodelling.klab.api.knowledge;

import java.util.Collection;
import org.integratedmodelling.klab.api.collections.Identifier;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.AnnotationCollector;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;

/** The behavior requested by a k.IM declaration. Resource resolution belongs to Runtime. */
public final class ObservationBehavior {
  public static final String NAME = "bind";
  public static final String COMPUTATION_KEY = "klab.instantiation.behavior.";

  private ObservationBehavior() {}

  public static Annotation annotation(Collection<Annotation> annotations) {
    Annotation selected = null;
    if (annotations != null)
      for (var annotation : annotations)
        if (NAME.equals(annotation.getName())
            && (!AnnotationCollector.overrides(selected) || AnnotationCollector.overrides(annotation)))
          selected = annotation;
    return selected;
  }

  public static String urn(Annotation annotation) {
    if (annotation == null) return null;
    String urn = null;
    for (var entry : annotation.entrySet()) {
      var key = entry.getKey();
      if (key.startsWith("#") || key.equals("override")) continue;
      if (urn != null || !(key.equals("behavior") || key.equals("value") || key.equals("_p1")))
        throw new IllegalArgumentException("@bind requires exactly one behavior URN");
      var value = entry.getValue();
      urn = value instanceof Identifier id ? id.getValue() : value instanceof String s ? s : null;
      if (urn == null || urn.isBlank() || !urn.equals(urn.strip()))
        throw new IllegalArgumentException("Invalid behavior URN in @bind");
    }
    if (urn == null) throw new IllegalArgumentException("Missing behavior URN in @bind");
    return urn;
  }

  public static Annotation definition(Observation observation) {
    if (observation == null) return null;
    var annotation = annotation(observation.getAnnotations());
    if (annotation != null && observation instanceof ObservationImpl impl
        && impl.getAnnotationPriorities().getOrDefault(NAME, ObservationImpl.DEFINITION_ANNOTATIONS)
            < ObservationImpl.DEFINITION_ANNOTATIONS) return null;
    return annotation;
  }

  public static void requireCompatible(KActorsBehavior behavior, Observation observation) {
    if (behavior.getBehaviorType() == KActorsBehavior.Type.TASK) return;
    if (behavior.getBehaviorType() != KActorsBehavior.Type.BEHAVIOR)
      throw new IllegalArgumentException("@bind requires a behavior or task, found " + behavior.getBehaviorType());
    if (observation == null || observation.getObservable() == null || observation.getObservable().getSemantics() == null
        || !observation.getObservable().is(SemanticType.AGENT)
        || observation.getObservable().getSemantics().isCollective())
      throw new IllegalArgumentException("Only a task may monitor a passive observation. "
          + "A behavior requires an individual agent: " + behavior.getUrn());
  }
}
