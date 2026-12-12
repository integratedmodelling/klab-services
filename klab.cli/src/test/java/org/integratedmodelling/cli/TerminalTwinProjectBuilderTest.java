package org.integratedmodelling.cli;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TerminalTwinProjectBuilderTest {
  @Test void previewsSourceAndCreatesOnlyAfterExplicitConfirmation() {
    var resources = mock(ResourcesService.class);
    var user = mock(UserScope.class);
    when(resources.previewTwinProject(any(), same(user))).thenReturn(new TwinProjectBuilder.Preview(
        "revision", "water.basin", Map.of("src/water.basin.kim", "namespace water.basin;"), List.of(), List.of()));
    when(resources.createTwinProject(any(), same(user))).thenReturn(
        new TwinProjectBuilder.Created("digital-twins", "example.water.basin", "water.basin"));
    var input = new ArrayDeque<>(List.of("", "example.water.basin", "", "", "", "",
        "", "1000", "10,20", "water:Lake", "", "", "yes"));
    var output = new ArrayList<String>();
    var result = TerminalTwinProjectBuilder.create(resources, user, prompt -> input.removeFirst(), output::add);
    assertTrue(result.contains("Created example.water.basin in workspace digital-twins"));
    assertTrue(output.getFirst().contains("namespace water.basin;"));
    var create = ArgumentCaptor.forClass(TwinProjectBuilder.Create.class);
    var ordered = inOrder(resources);
    ordered.verify(resources).previewTwinProject(any(), same(user));
    ordered.verify(resources).createTwinProject(create.capture(), same(user));
    assertEquals("revision", create.getValue().revision());
    assertEquals(Persistence.EXPLICIT_ACTION, create.getValue().project().definition().persistence());
    assertEquals(List.of("water:Lake"), create.getValue().project().observations());
    assertEquals(new TwinProjectBuilder.Grid(10, 20, 1000), create.getValue().project().grid());
  }

  @Test void decliningTemplatePreviewLeavesResourcesUntouched() {
    checkTemplatePreview("template");
    checkTemplatePreview("hierarchical");
  }

  private void checkTemplatePreview(String mode) {
    var resources = mock(ResourcesService.class);
    var user = mock(UserScope.class);
    when(resources.previewTwinProject(any(), same(user))).thenReturn(new TwinProjectBuilder.Preview(
        "revision", "water.basin", Map.of(), List.of(), List.of()));
    var answers = new ArrayDeque<>(List.of("", "example.water.basin", "", "", mode, "90",
        "alice", "reviewers", "", "", "", "", "no"));
    assertEquals("Project creation cancelled.",
        TerminalTwinProjectBuilder.create(resources, user, prompt -> answers.removeFirst(), ignored -> {}));
    var input = ArgumentCaptor.forClass(TwinProjectBuilder.Request.class);
    verify(resources).previewTwinProject(input.capture(), same(user));
    var template = input.getValue().definition().template();
    assertEquals(mode.equals("hierarchical"), template.hierarchical());
    assertEquals(90, template.idleTimeoutMinutes());
    assertEquals(List.of("alice"), template.persistentUsers());
    assertEquals(List.of("reviewers"), template.persistentGroups());
    verify(resources, never()).createTwinProject(any(), any());
  }
}
