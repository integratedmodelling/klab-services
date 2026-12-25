package org.integratedmodelling.klab.runtime.language;

import java.util.Objects;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;
import org.integratedmodelling.klab.api.services.Reasoner;

/** Resolve the native domain and the measured input independently of the outer grid. */
public record MemberPresence(Observable members, Observable quality) {

  public static MemberPresence declare(Observable output, Reasoner reasoner) {
    ValueOperatorGuard.requireExecutable(output);
    var expression = output.getValueExpression();
    var selector = expression.selection();
    var input = ObservableImpl.valueInput(output);
    if (selector == null || input.getObserverSemantics() != null || !input.is(SemanticType.PRESENCE))
      throw new KlabValidationException("Expected spatial presence of a native member domain");
    var subject = reasoner.describedType(input);
    if (subject == null || subject.isAbstract() || !(subject.is(SemanticType.SUBJECT) || subject.is(SemanticType.AGENT)))
      throw new KlabValidationException("Expected a concrete subject or agent for " + selector.owner());
    var members = reasoner.resolveObservable(subject.collective().getUrn());
    var declared = reasoner.resolveObservable(selector.operand().source());
    if (members == null || members.isAbstract() || !members.getSemantics().isCollective()
        || !expression.matchesOperand(selector, declared) || !declared.is(SemanticType.QUALITY)
        || declared.isAbstract() || declared.getArtifactType() != Artifact.Type.NUMBER
        || declared.getObserverSemantics() != null)
      throw new KlabValidationException("Expected a concrete numeric quality at " + selector.operandOwner());
    var raw = ObservableImpl.valueInput(declared);
    var literal = expression.memberTest().operand();
    if (raw.getCurrency() == null && literal.currency() != null) {
      // Request the actual year and denomination. Never ascribe the literal's currency
      // to values read from an unmediated or differently denominated member.
      var measured = reasoner.resolveObservable(raw.getUrn() + " in " + literal.currency());
      if (measured == null || measured.getCurrency() == null
          || !Objects.equals(raw.getSemantics().getUrn(), measured.getSemantics().getUrn()))
        throw new KlabValidationException("Unavailable member currency " + literal.currency());
      return new MemberPresence(members, measured);
    }
    return new MemberPresence(members, raw);
  }
}
