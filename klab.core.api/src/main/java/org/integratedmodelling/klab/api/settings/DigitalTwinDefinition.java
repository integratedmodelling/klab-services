package org.integratedmodelling.klab.api.settings;

import java.io.Serializable;
import java.util.List;
import java.util.TreeSet;
import org.integratedmodelling.klab.api.scope.Persistence;

/** Project-authored deployment settings. Runtime identity and access policy are assigned at deployment. */
public record DigitalTwinDefinition(
    String name, String description, String behaviorUrn, Persistence persistence,
    Integer idleTimeoutMinutes, Template template) implements Serializable {

  public DigitalTwinDefinition {
    name = optionalText(name);
    description = optionalText(description);
    behaviorUrn = optionalText(behaviorUrn);
    if (behaviorUrn != null && behaviorUrn.codePoints().anyMatch(Character::isWhitespace)) {
      throw new IllegalArgumentException("Enter a behavior URN without spaces.");
    }
    if (template != null) {
      if (persistence != null || idleTimeoutMinutes != null) {
        throw new IllegalArgumentException("Set template instance persistence in the template definition.");
      }
    } else {
      if (persistence == null) persistence = Persistence.EXPLICIT_ACTION;
      if (persistence == Persistence.IDLE_TIMEOUT || persistence == Persistence.REINITIALIZED_ON_TIMEOUT) {
        requireTimeout(idleTimeoutMinutes);
      } else if (idleTimeoutMinutes != null) {
        throw new IllegalArgumentException("An idle timeout requires a timeout persistence policy.");
      }
    }
  }

  public record Template(
      Integer idleTimeoutMinutes, List<String> persistentUsers, List<String> persistentGroups)
      implements Serializable {
    public Template {
      requireTimeout(idleTimeoutMinutes);
      persistentUsers = principals(persistentUsers);
      persistentGroups = principals(persistentGroups);
    }
  }

  private static void requireTimeout(Integer minutes) {
    if (minutes == null || minutes <= 0) {
      throw new IllegalArgumentException("Enter a positive idle timeout in whole minutes.");
    }
  }

  private static String optionalText(String text) {
    return text == null || text.isBlank() ? null : text.strip();
  }

  private static List<String> principals(List<String> values) {
    if (values == null) return List.of();
    var names = new TreeSet<String>();
    for (var value : values) {
      var name = optionalText(value);
      if (name == null || name.indexOf(',') >= 0 || name.indexOf('*') >= 0
          || name.startsWith("!") || name.codePoints().anyMatch(Character::isISOControl)) {
        throw new IllegalArgumentException("Enter explicit user or group names for permanent twins.");
      }
      names.add(name);
    }
    return List.copyOf(names);
  }
}
