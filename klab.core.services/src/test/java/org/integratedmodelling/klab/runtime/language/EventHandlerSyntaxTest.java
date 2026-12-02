package org.integratedmodelling.klab.runtime.language;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.digitaltwin.ContextEvent;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kactors.KActorsVisitor;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.languages.BehaviorSyntaxImpl;
import org.integratedmodelling.languages.KActorsStandaloneSetup;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.kActors.Behavior;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;
import org.junit.jupiter.api.Test;

class EventHandlerSyntaxTest {
  @Test
  void allPhasesSurviveSourceAndTransport() {
    var parser =
        new KActorsStandaloneSetup()
            .createInjectorAndDoEMFRegistration()
            .getInstance(IParser.class);
    var types =
        new BasicObservableValidationScope() {
          @Override
          public ConceptDescriptor getConceptDescriptor(String urn) {
            return new ConceptDescriptor(
                "earth", "Storm", SemanticSyntax.Type.EVENT, "Storm", "", false, false);
          }
        };
    for (var phase : ContextEvent.Phase.values()) {
      long offset =
          phase == ContextEvent.Phase.BEFORE_START || phase == ContextEvent.Phase.AFTER_END
              ? 3600000
              : 0;
      String args =
          phase == ContextEvent.Phase.REGISTERED
              ? ""
              : ", phase = " + phase + (offset == 0 ? "" : ", offset = 1.hour");
      var parsed =
          parser.parse(
              new StringReader(
                  "behavior test.actor version 1.0\n@handle({{ earth:Storm }}"
                      + args
                      + ")\naction react(event, phase):\n  return phase\n"));
      assertFalse(parsed.hasSyntaxErrors());
      var syntax =
          new BehaviorSyntaxImpl((Behavior) parsed.getRootASTElement(), types) {
            protected void logWarning(ParsedObject p, EObject o, EStructuralFeature f, String m) {}

            protected void logError(ParsedObject p, EObject o, EStructuralFeature f, String m) {
              fail(m);
            }
          };
      var source =
          LanguageAdapter.INSTANCE.adaptBehavior(
              syntax, "project", new ArrayList<Notification>(), 1);
      var transported = Utils.Json.parseObject(Utils.Json.asString(source), KActorsBehavior.class);
      for (var b : List.of(source, transported)) {
        var annotation = b.getStatements().getFirst().getAnnotations().getFirst();
        assertEquals(
            new ContextEvent.Selector("earth:Storm", phase, offset).key(),
            KActorsVisitor.handledMessageClass(annotation));
      }
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> new ContextEvent.Selector("earth:Storm", ContextEvent.Phase.BEFORE_START, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ContextEvent.Selector("earth:Storm", ContextEvent.Phase.START, 10));
  }
}
