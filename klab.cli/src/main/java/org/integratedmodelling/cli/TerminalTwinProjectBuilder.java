package org.integratedmodelling.cli;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.TwinProjectBuilder;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition;

final class TerminalTwinProjectBuilder {
  private TerminalTwinProjectBuilder() {}

  static String create(ResourcesService resources, UserScope user, Function<String, String> input,
                       Consumer<String> output) {
    var workspace = orDefault(ask(input, "Workspace [digital-twins]: "), "digital-twins");
    var project = ask(input, "Project name (for example example.water.basin): ");
    var name = orDefault(ask(input, "Display name [" + project + "]: "), project);
    var description = ask(input, "Description [none]: ");
    var mode = orDefault(ask(input, "Deployment mode (direct, template or hierarchical) [direct]: "), "direct");
    DigitalTwinDefinition.Template template = null;
    Persistence persistence = null;
    Integer timeout = null;
    switch (mode.toLowerCase(Locale.ROOT)) {
      case "template", "hierarchical" -> template = new DigitalTwinDefinition.Template(
          integer(orDefault(ask(input, "Instance idle timeout in minutes [60]: "), "60"), "idle timeout"),
          principals(ask(input, "Users who can keep their instances (comma-separated) [none]: ")),
          principals(ask(input, "Groups who can keep their instances (comma-separated) [none]: ")),
          mode.equalsIgnoreCase("hierarchical"));
      case "direct" -> {
        var choice = orDefault(ask(input, "Persistence (durable, idle, session, shutdown, reset) [durable]: "), "durable");
        persistence = switch (choice.toLowerCase(Locale.ROOT)) {
          case "durable" -> Persistence.EXPLICIT_ACTION;
          case "idle" -> Persistence.IDLE_TIMEOUT;
          case "session" -> Persistence.ONE_OFF;
          case "shutdown" -> Persistence.SERVICE_SHUTDOWN;
          case "reset" -> Persistence.REINITIALIZED_ON_TIMEOUT;
          default -> throw new IllegalArgumentException("Choose durable, idle, session, shutdown or reset.");
        };
        if (persistence == Persistence.IDLE_TIMEOUT || persistence == Persistence.REINITIALIZED_ON_TIMEOUT)
          timeout = integer(orDefault(ask(input, "Idle timeout in minutes [60]: "), "60"), "idle timeout");
      }
      default -> throw new IllegalArgumentException("Choose direct, template or hierarchical.");
    }

    if (template != null && template.hierarchical())
      output.accept("Visitors can read current and future observations, values and events from the live parent. Sandbox changes stay private.");
    TwinProjectBuilder.Observer observer = null;
    var observerSemantics = ask(input, "Observer observable (singular agent) [Runtime default]: ");
    if (!observerSemantics.isEmpty()) {
      var bounds = coordinates(ask(input, "Observer extent west,south,east,north (WGS84): "), 4);
      var start = ask(input, "First year [no fixed time extent]: ");
      var end = start.isEmpty() ? null : integer(ask(input, "Exclusive end year: "), "year");
      var step = end == null ? null : optional(ask(input, "Time step (for example 1 day) [none]: "));
      observer = new TwinProjectBuilder.Observer(observerSemantics, bounds,
          start.isEmpty() ? null : integer(start, "year"), end, step);
    }
    TwinProjectBuilder.Grid grid = null;
    var span = ask(input, "Grid cell span in metres [no grid]: ");
    if (!span.isEmpty()) {
      var anchor = coordinates(orDefault(ask(input, "Grid anchor longitude,latitude (WGS84) [0,0]: "), "0,0"), 2);
      grid = new TwinProjectBuilder.Grid(anchor.get(0), anchor.get(1), Double.parseDouble(span));
    }
    var observations = new ArrayList<String>();
    while (true) {
      String expression = ask(input, "Initial observable " + (observations.size() + 1) + " [done]: ");
      if (expression.isEmpty()) break;
      observations.add(expression);
    }
    var behavior = ask(input, "Behavior URN [standard explorer]: ");
    var definition = new DigitalTwinDefinition(name, description, behavior, persistence, timeout, template);
    var request = new TwinProjectBuilder.Request(workspace, project, definition, grid, observer, observations);
    var preview = resources.previewTwinProject(request, user);
    if (preview == null) throw new IllegalStateException("Resources did not return a project preview.");
    preview.files().forEach((path, content) -> output.accept(path + System.lineSeparator() + content));
    preview.warnings().forEach(warning -> output.accept("Warning: " + warning));
    if (!preview.errors().isEmpty()) throw new IllegalArgumentException(String.join(System.lineSeparator(), preview.errors()));
    if (!"yes".equalsIgnoreCase(ask(input, "Create this project in Resources? Type yes to continue: ")))
      return "Project creation cancelled.";
    var result = resources.createTwinProject(new TwinProjectBuilder.Create(request, preview.revision()), user);
    if (result == null) throw new IllegalStateException("Resources did not confirm project creation.");
    return "Created " + result.project() + " in workspace " + result.workspace()
        + System.lineSeparator() + "Root namespace " + result.namespace();
  }

  private static String ask(Function<String, String> input, String prompt) {
    var answer = input.apply(prompt);
    if (answer == null) throw new IllegalStateException("Input ended before the project was created.");
    return answer.strip();
  }

  private static String orDefault(String answer, String fallback) {
    return answer.isEmpty() ? fallback : answer;
  }

  private static String optional(String answer) {
    return answer.isEmpty() ? null : answer;
  }

  private static Integer integer(String answer, String label) {
    try { return Integer.valueOf(answer); }
    catch (NumberFormatException invalid) { throw new IllegalArgumentException("Enter a whole number for the " + label + "."); }
  }

  private static List<String> principals(String answer) {
    return answer.isEmpty() ? List.of() : Arrays.stream(answer.split(",", -1)).map(String::strip).toList();
  }

  private static List<Double> coordinates(String answer, int size) {
    var values = Arrays.stream(answer.split(",", -1)).map(String::strip).map(Double::valueOf).toList();
    if (values.size() != size || values.stream().anyMatch(value -> !Double.isFinite(value)))
      throw new IllegalArgumentException("Enter " + size + " comma-separated coordinates.");
    return values;
  }
}
