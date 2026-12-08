package org.integratedmodelling.cli;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.integratedmodelling.common.commandline.KlabCommandLine;
import org.integratedmodelling.common.distribution.DistributionImpl;
import org.integratedmodelling.common.distribution.DistributionTagCodec;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.klab.api.cli.CommandLine;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.engine.distribution.Stack;

final class TerminalStackCommands {
  private static final Comparator<Stack.Tag> BUILD_ORDER = Comparator.comparing(Stack.Tag::version)
      .thenComparing(Stack.Tag::build, Comparator.nullsFirst(Comparator.naturalOrder()));
  private final Supplier<Settings> settings;
  private final BiConsumer<Settings, Runnable> changeStack;
  private final BooleanSupplier developer;
  private final Consumer<String> progress;

  TerminalStackCommands(
      Supplier<Settings> settings, BiConsumer<Settings, Runnable> changeStack,
      BooleanSupplier developer, Consumer<String> progress) {
    this.settings = settings;
    this.changeStack = changeStack;
    this.developer = developer;
    this.progress = progress;
  }

  void register(KlabCommandLine cli) {
    cli.command("stack", "Manage distributions", "Inspect and manage installed and published k.LAB builds")
        .handler(this::list)
        .subCommand("list", "List distribution tags", "List installed, source and published distribution tags")
        .option("local", null, "Show only locally available builds", "Local builds")
        .option("remote", null, "Show only builds in the published catalog", "Published builds")
        .handler(this::list).parent()
        .subCommand("use", "Select an installed build", "Use VERSION/RELEASE/BUILD for subsequent local service starts")
        .handler(this::use).parent()
        .subCommand("update", "Update the selected distribution", "Install and select the newest published build on the current release")
        .handler(this::update).parent()
        .subCommand("verify", "Verify a build", "Check VERSION/RELEASE/BUILD against its file manifest")
        .option("remote", null, "Read the published files without installing them", "Verify published files")
        .handler(this::verify).parent()
        .subCommand("sync", "Synchronize a distribution", "Install or repair the published distribution containing VERSION/RELEASE/BUILD")
        .handler(this::synchronize).parent()
        .subCommand("synchronize", "Synchronize a distribution", "Alias for stack sync")
        .handler(this::synchronize).parent()
        .subCommand("delete", "Delete an installed build", "Remove VERSION/RELEASE/BUILD from the local cache")
        .option("remote", null, "Select the publisher's repository (read-only)", "Published build")
        .handler(this::delete).parent()
        .build();
  }

  private Object list(CommandLine line) {
    TerminalSession.arguments(line, 0, "stack list [--local | --remote]");
    boolean local = line.getOptions().containsKey("local");
    boolean remote = line.getOptions().containsKey("remote");
    if (local && remote) {
      throw TerminalSession.usage(line, "Choose either --local or --remote");
    }

    var currentSettings = settings.get();
    var stack = Stack.of("klab", currentSettings);
    var selected = selectedTag(stack, currentSettings);
    var entries = stack.tags().stream()
        .filter(tag -> !local || tag.availableLocally())
        .filter(tag -> !remote || published(tag))
        .map(tag -> name(tag) + "  " + location(tag)
            + (tag.availableLocally() && tag.equals(selected) ? " (selected)" : ""))
        .toList();
    return entries.isEmpty() ? List.of("No matching distribution tags") : entries;
  }

  private Stack.Tag selectedTag(Stack stack, Settings currentSettings) {
    return stack.resolve(EngineImpl.selectDistributionTag(stack, currentSettings,
        currentSettings.get(Setting.CURRENT_DISTRIBUTION_TAG, String.class),
        () -> !Objects.equals(stack.resolve(Stack.Tag.LATEST_STABLE), stack.resolve(Stack.Tag.LATEST_DEVELOP))
            && stack.tags().stream().anyMatch(Stack.Tag::availableLocally) && developer.getAsBoolean()));
  }

  private Object update(CommandLine line) {
    TerminalSession.arguments(line, 0, "stack update");
    changeStack.accept(settings.get(), () -> {
      var currentSettings = settings.get();
      var stack = Stack.of("klab", currentSettings);
      var current = selectedTag(stack, currentSettings);
      if (current != null && Version.HEAD.equals(current.version())) {
        progress.accept("Update the selected source build from its source checkout.");
        return;
      }

      var latest = latestPublished(stack, current);
      if (latest == null) {
        throw new IllegalStateException(current == null ? "No published k.LAB build is available"
            : "No published k.LAB build is available for release " + current.release());
      }
      if (current != null && current.availableLocally() && !isNewer(latest, current)) {
        progress.accept("No newer published build for " + name(current));
        return;
      }
      if (!stack.update(latest, DistributionImpl.synchronizer(progress))) {
        throw new IllegalStateException("Could not update the stack to " + name(latest));
      }
      progress.accept("Updated and selected " + name(latest));
    });
    return null;
  }

  static Stack.Tag latestPublished(Stack stack, Stack.Tag current) {
    return stack.tags().stream()
        .filter(TerminalStackCommands::published)
        .filter(tag -> current == null || Objects.equals(tag.release(), current.release()))
        .max(BUILD_ORDER).orElse(null);
  }

  static boolean isNewer(Stack.Tag candidate, Stack.Tag current) {
    return candidate != null && BUILD_ORDER.compare(candidate, current) > 0;
  }

  private Object use(CommandLine line) {
    String selection = selection(line, "stack use VERSION/RELEASE/BUILD");
    changeStack.accept(settings.get(), () -> {
      var currentSettings = settings.get();
      var tag = find(Stack.of("klab", currentSettings), selection);
      if (!tag.availableLocally()) {
        throw new IllegalStateException(selection + " is not installed. Use stack sync first");
      }
      try {
        currentSettings.set(Setting.CURRENT_DISTRIBUTION_TAG, DistributionTagCodec.encode(tag)).get();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted while saving the selected build", interrupted);
      } catch (ExecutionException failed) {
        throw new IllegalStateException("Could not save the selected build", failed.getCause());
      }
    });
    return "Selected " + selection + " for local services";
  }

  private Object verify(CommandLine line) {
    String selection = selection(line, "stack verify [--remote] VERSION/RELEASE/BUILD");
    var stack = Stack.of("klab", settings.get());
    var tag = find(stack, selection);
    boolean remote = line.getOptions().containsKey("remote");
    if (remote && !published(tag)) {
      throw new IllegalStateException(selection + " is not in the published catalog");
    }
    if (!remote && !tag.availableLocally()) {
      throw new IllegalStateException(selection + " is not installed. Use stack sync or stack verify --remote");
    }
    if (!(remote ? stack.verifyRemote(tag) : stack.verify(tag))) {
      throw new IllegalStateException("Integrity verification failed for " + selection);
    }
    return "Verified " + selection + (remote ? " in the published catalog" : " locally");
  }

  private Object synchronize(CommandLine line) {
    String selection = selection(line, "stack sync VERSION/RELEASE/BUILD");
    var currentSettings = settings.get();
    changeStack.accept(currentSettings, () -> {
      var stack = Stack.of("klab", currentSettings);
      var tag = find(stack, selection);
      if (!published(tag)) {
        throw new IllegalStateException(selection + " is not in the published catalog");
      }
      if (!stack.synchronize(tag, DistributionImpl.synchronizer(progress))) {
        throw new IllegalStateException("Could not synchronize the distribution for " + selection);
      }
    });
    return "Synchronized the distribution for " + selection;
  }

  private Object delete(CommandLine line) {
    String selection = selection(line, "stack delete VERSION/RELEASE/BUILD");
    if (line.getOptions().containsKey("remote")) {
      throw new UnsupportedOperationException("The published distribution catalog is read-only. "
          + "Use the publisher's release tools to remove a published build");
    }
    var currentSettings = settings.get();
    changeStack.accept(currentSettings, () -> {
      var stack = Stack.of("klab", currentSettings);
      var tag = find(stack, selection);
      if (Version.HEAD.equals(tag.version()) || !tag.availableLocally()) {
        throw new IllegalStateException(selection + " is not an installed binary build");
      }
      if (!stack.delete(tag)) {
        throw new IllegalStateException("Could not delete the local build " + selection);
      }
    });
    return "Deleted the local build " + selection;
  }

  private static String selection(CommandLine line, String usage) {
    TerminalSession.arguments(line, 1, usage);
    var selection = line.getParameters().getFirst();
    if (!selection.matches("[^/]+/[^/]+/[^/]+")) {
      throw TerminalSession.usage(line, "Use a VERSION/RELEASE/BUILD tag from stack list");
    }
    return selection;
  }

  private static Stack.Tag find(Stack stack, String selection) {
    return stack.tags().stream().filter(tag -> name(tag).equals(selection)).findFirst()
        .orElseThrow(() -> new IllegalStateException(
            "Unknown distribution tag " + selection + ". See stack list"));
  }

  static String name(Stack.Tag tag) {
    return tag.version() + "/" + tag.release() + "/" + tag.build();
  }

  private static boolean published(Stack.Tag tag) {
    return !tag.orphan() && !Version.HEAD.equals(tag.version());
  }

  private static String location(Stack.Tag tag) {
    if (Version.HEAD.equals(tag.version())) {
      return "source";
    }
    if (tag.orphan()) {
      return "local only";
    }
    return tag.availableLocally() ? "local and remote" : "remote";
  }
}
