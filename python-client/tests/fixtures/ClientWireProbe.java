import java.util.Set;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.services.resolver.objects.ResolutionRequest;

/** Runs with the operator-selected k.LAB distribution on the classpath. */
class ClientWireProbe {
  public static void main(String[] args) throws Exception {
    var mapper = JacksonConfiguration.newObjectMapper();
    if (args[0].equals("observable")) {
      var concept = new ConceptImpl();
      concept.setUrn("probe:Length");
      concept.setType(Set.of(SemanticType.QUALITY, SemanticType.LENGTH));
      concept.setContextualization(Contextualization.MEASURE);
      var observable = new ObservableImpl();
      observable.setSemantics(concept);
      observable.setUrn(concept.getUrn());
      observable.setDescriptionType(Contextualization.MEASURE);
      mapper.writerFor(Observable.class).writeValue(System.out, observable);
    } else {
      var request = mapper.readValue(System.in, ResolutionRequest.class);
      var observable = request.getObservation().getObservable();
      if (!"probe:Length".equals(observable.getSemantics().getUrn())
          || observable.getContextualization() != Contextualization.MEASURE
          || !"wire-probe".equals(request.getAgentName())
          || request.getResolutionConstraints().size() != 1) {
        throw new AssertionError("ResolutionRequest lost semantic identity, activity, agent or constraint");
      }
    }
  }
}
