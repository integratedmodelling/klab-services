package org.integratedmodelling.klab.services.reasoner.internal;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.lang.kim.KlabDocument;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.impl.NotificationImpl;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest;

/** Immutable diagnostics survive disposal of a rejected candidate without retaining its actor. */
public record CandidateDiagnostic(Notification.Level level, String message, String document,
    String project, KnowledgeClass documentType, KnowledgeClass type, int offset, int length) {
  static List<CandidateDiagnostic> authorityBinding(Worldview source, String name, String message) {
    for (var binding : source.getAuthorityBindings()) {
      int offset = binding.sourceOffset();
      int length = binding.sourceLength();
      if (!name.equals(binding.localId()) || offset < 0 || length <= 0) continue;
      for (var ontology : source.getOntologies()) {
        if (!binding.sourceOntology().equals(ontology.getUrn())) continue;
        var text = ontology.getSourceCode();
        if (text == null || offset >= text.length() || (binding.sourceHash() != null
            && !binding.sourceHash().equals(SemanticValidationRequest.sourceHash(text)))) continue;
        length = Math.min(length, text.length() - offset);
        // The serialized binding locates the declaring concept. Narrow it to the requirement
        // when it is present in plain source, ignoring examples in comments and strings.
        var requirement = Pattern.compile("(?s)/\\*.*?\\*/|//[^\\r\\n]*|\"(?:\\\\.|[^\"\\\\])*\"|"
            + "'(?:\\\\.|[^'\\\\])*'|(\\brequires\\s+authority\\s+" + Pattern.quote(name) + "(?![\\w.]))")
            .matcher(text).region(offset, offset + length);
        while (requirement.find()) {
          if (requirement.start(1) < 0) continue;
          offset = requirement.start(1);
          length = requirement.end(1) - offset;
          break;
        }
        return List.of(new CandidateDiagnostic(Notification.Level.Error, message, ontology.getUrn(),
            ontology.getProjectName(), KnowledgeClass.ONTOLOGY, KnowledgeClass.CONCEPT_STATEMENT, offset, length));
      }
    }
    return List.of();
  }

  public static List<CandidateDiagnostic> capture(Collection<Notification> notifications) {
    return notifications.stream().map(notification -> {
      var context = notification.getLexicalContext();
      return new CandidateDiagnostic(notification.getLevel(), notification.getMessage(),
          context == null ? null : context.getDocumentUrn(),
          context == null ? null : context.getProjectUrn(),
          context == null ? null : context.getDocumentType(),
          context == null ? null : context.getType(),
          context == null ? -1 : context.getOffsetInDocument(),
          context == null ? 0 : context.getLength());
    }).distinct().toList();
  }

  public boolean belongsTo(KlabDocument<?> source) {
    return document != null && Objects.equals(document, source.getUrn())
        && Objects.equals(project, source.getProjectName())
        && documentType == KnowledgeClass.classify(source.getClass());
  }

  public Notification notification() {
    if (document == null) return Notification.create(level, message);
    var context = new NotificationImpl.LexicalContextImpl();
    context.setDocumentUrn(document);
    context.setProjectUrn(project);
    context.setDocumentType(documentType);
    context.setType(type);
    context.setOffsetInDocument(offset);
    context.setLength(length);
    return Notification.create(level, message, context);
  }
}
