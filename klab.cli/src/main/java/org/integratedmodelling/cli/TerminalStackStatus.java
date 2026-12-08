package org.integratedmodelling.cli;

import static org.jline.utils.AttributedStyle.*;

import java.util.Comparator;
import java.util.Objects;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.engine.distribution.Stack;
import org.jline.utils.AttributedString;

record TerminalStackStatus(AttributedString line, boolean notice) {

  static TerminalStackStatus inspect(Stack stack, Stack.Tag selected, Stack.Tag running) {
    var current = running == null ? selected : running;
    if (current == null || !current.availableLocally()) {
      var text = stack.tags().stream().anyMatch(Stack.Tag::availableLocally)
          ? "No local k.LAB stack selected. Use stack list and stack use TAG."
          : "No local k.LAB stack installed. Use stack list --remote and stack sync TAG.";
      return new TerminalStackStatus(new AttributedString(text, DEFAULT.foreground(RED)), true);
    }

    var label = TerminalServiceDirectory.safe(TerminalStackCommands.name(current))
        + (running == null ? " (selected)" : " (running)");
    if (Version.HEAD.equals(current.version())) {
      return new TerminalStackStatus(new AttributedString(label), false);
    }

    var buildOrder = Comparator.comparing(Stack.Tag::version)
        .thenComparing(Stack.Tag::build, Comparator.nullsFirst(Comparator.naturalOrder()));
    var newer = stack.tags().stream()
        .filter(tag -> !Version.HEAD.equals(tag.version()))
        .filter(tag -> !tag.orphan() && Objects.equals(tag.release(), current.release()))
        .filter(tag -> buildOrder.compare(tag, current) > 0)
        .max(buildOrder);
    if (newer.isPresent()) {
      var update = TerminalServiceDirectory.safe(TerminalStackCommands.name(newer.get()));
      return new TerminalStackStatus(
          new AttributedString(label + "  Update available: " + update, DEFAULT.foreground(YELLOW)),
          true);
    }
    return new TerminalStackStatus(new AttributedString(label), false);
  }

  static TerminalStackStatus unavailable() {
    return new TerminalStackStatus(
        new AttributedString("Local k.LAB stack status unavailable", DEFAULT.foreground(YELLOW)), false);
  }
}
