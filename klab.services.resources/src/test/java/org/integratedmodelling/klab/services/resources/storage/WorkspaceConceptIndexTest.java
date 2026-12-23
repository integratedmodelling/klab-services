package org.integratedmodelling.klab.services.resources.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl;
import org.junit.jupiter.api.Test;

class WorkspaceConceptIndexTest {
  private static KimConceptStatementImpl declaration(String urn) {
    var statement = new KimConceptStatementImpl();
    statement.setUrn(urn);
    return statement;
  }

  private static KimOntologyImpl ontology(KimConceptStatement... statements) {
    var ontology = new KimOntologyImpl();
    ontology.setUrn("test");
    ontology.getStatements().addAll(List.of(statements));
    return ontology;
  }

  @Test
  void preservesFirstDepthFirstMatchForBareQualifiedAndDuplicateNames() {
    var parent = declaration("Parent");
    var child = declaration("Child");
    var nested = declaration("test:Alias");
    parent.getChildren().add(child);
    child.getChildren().add(nested);
    var ontology = ontology(parent, declaration("Child"), declaration("test:Child"), declaration("Alias"));
    var index = new WorkspaceManager.ConceptIndex();
    assertSame(parent, index.find(ontology, "Parent"));
    assertSame(child, index.find(ontology, "Child"));
    assertSame(child, index.find(ontology, "test:Child"));
    assertSame(nested, index.find(ontology, "test:Alias"));
    assertNull(index.find(ontology, "other:Child"));
  }

  @Test
  void sameUrnReplacementAndNewPassCannotReusePreviousHitsOrMisses() {
    var index = new WorkspaceManager.ConceptIndex();
    var first = ontology(declaration("First"));
    var second = ontology(declaration("Second"));
    assertNotNull(index.find(first, "test:First"));
    assertNull(index.find(first, "test:Second"));
    assertSame(second.getStatements().getFirst(), index.find(second, "test:Second"));
    assertNull(index.find(second, "test:First"));

    first.getStatements().clear();
    first.getStatements().add(declaration("Second"));
    var reload = new WorkspaceManager.ConceptIndex();
    assertNull(reload.find(first, "test:First"));
    assertSame(first.getStatements().getFirst(), reload.find(first, "test:Second"));
  }

  @Test
  void repeatedReferencesTraverseTheDeclarationTreeOncePerPass() {
    var parent = new KimConceptStatementImpl() {
      int visits;
      @Override public List<KimConceptStatement> getChildren() {
        visits++;
        return super.getChildren();
      }
    };
    parent.setUrn("Parent");
    var child = declaration("Child");
    parent.getChildren().add(child);
    var ontology = ontology(parent);
    var index = new WorkspaceManager.ConceptIndex();
    parent.visits = 0;
    for (int i = 0; i < 100; i++) {
      assertSame(child, index.find(ontology, "test:Child"));
      assertNull(index.find(ontology, "other:Child"));
    }
    assertEquals(1, parent.visits);
  }
}
