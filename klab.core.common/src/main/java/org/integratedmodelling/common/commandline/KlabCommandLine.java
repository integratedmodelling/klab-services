package org.integratedmodelling.common.commandline;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.apache.commons.cli.DefaultParser;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import org.integratedmodelling.klab.api.cli.CLI;
import org.integratedmodelling.klab.api.cli.Command;
import org.integratedmodelling.klab.api.cli.CommandLine;
import org.integratedmodelling.klab.api.cli.Option;
import org.integratedmodelling.klab.api.scope.Scope;

public class KlabCommandLine extends CLI {

  private final Supplier<Scope> scopeSupplier;

  public KlabCommandLine() {
    this(null);
  }

  public KlabCommandLine(Supplier<Scope> scopeSupplier) {
    super();
    this.scopeSupplier = scopeSupplier;

    command("help", "Help", "Show help for all commands or a specified one")
        .handler(this::help)
        .build();

    command("reason", "Reasoner commands", "Reasoner commands")
        .subCommand("info", "Observable documentation", "Document a concept or observable URN")
        .option("syntax", "s", "Document the syntactic form from Resources", "Syntactic form")
        .handler(ReasonCommands::info)
        .parent()
        .subCommand("parents", "Parent hierarchy", "List parents of a concept")
        .handler(ReasonCommands::parents)
        .parent()
        .subCommand("children", "Child hierarchy", "List children of a concept")
        .handler(ReasonCommands::children)
        .parent()
        .subCommand(
            "resolving", "Resolution closure", "List all known concepts that resolve the input")
        .handler(ReasonCommands::resolving)
        .parent()
        .subCommand(
            "distance",
            "Semantic distance",
            "Compute the semantic distance between two concepts (add a third for context if needed)")
        .handler(ReasonCommands::distance)
        .parent()
        .subCommand(
                "base",
                "Base observable",
                "Compute the base observable of a concept")
        .handler(ReasonCommands::base)
        .parent()
        .build();
  }

  /** Parse a Notebook or terminal command, preserving quoted and empty arguments. */
  @Override
  public CommandLine parse(String commandLine) {
    try {
      return parseArguments(commandLine, tokenize(commandLine));
    } catch (IllegalArgumentException failure) {
      return CommandLine.error(commandLine, failure.getMessage());
    }
  }

  /** Execute arguments already split by the invoking shell. */
  public CommandLine executeArguments(String... arguments) {
    var source = String.join(" ", arguments);
    return executeParsed(parseArguments(source, arguments), source);
  }

  private CommandLine parseArguments(String source, String[] args) {
    if (args.length == 0) {
      return CommandLine.error(source, "Enter a command");
    }
    var root = findCommand(new String[] {args[0]});
    if (root == null) {
      return CommandLine.error(source, "Unknown command: " + args[0]);
    }

    var invocation = invocation(root, args);
    var command = invocation.command();
    var arguments = invocation.arguments();
    if (arguments.size() == 1 && List.of("--help", "-h").contains(arguments.getFirst())) {
      return commandHelp(source, command);
    }

    var ret = new CommandLine();
    ret.setCommandLine(source);
    ret.setCommand(command);
    ret.setScopeSupplier(scopeSupplier);
    try {
      var options = command.getEffectiveOptions();
      var parsed = DefaultParser.builder().setAllowPartialMatching(false)
          .setStripLeadingAndTrailingQuotes(false).build()
          .parse(computeOptions(options), arguments.toArray(String[]::new));
      for (var option : options) {
        var value = parsed.hasOption(option.getName())
            ? (option.hasValue()
                ? convert(parsed.getOptionValue(option.getName()), option)
                : Boolean.TRUE)
            : option.getDefaultValue();
        if (value != null) {
          ret.getOptions().put(option.getName(), value);
          if (option.getShortName() != null) {
            ret.getOptions().put(option.getShortName(), value);
          }
        }
      }
      for (var arg : parsed.getArgs()) {
        ret.getParameters().add(arg);
      }
      if (command.getHandler() == null) {
        if (!ret.getParameters().isEmpty()) {
          return CommandLine.error(source, "Unknown subcommand: " + ret.getParameters().getFirst());
        }
        // A command group with no handler displays its own help.
        return commandHelp(source, command);
      }
      return ret;
    } catch (ParseException | IllegalArgumentException failure) {
      return CommandLine.error(source, failure.getMessage());
    }
  }

  private record Invocation(Command command, List<String> arguments) {}

  private Invocation invocation(Command command, String[] args) {
    var optionsBeforeSubcommand = new ArrayList<String>();
    int index = 1;
    while (index < args.length && !command.getSubcommands().isEmpty()) {
      var token = args[index];
      var child = command.getSubcommands().stream()
          .filter(subcommand -> subcommand.getName().equals(token)).findFirst();
      if (child.isPresent()) {
        command = child.get();
        index++;
        continue;
      }

      // An inherited option may appear before the subcommand it will be passed to.
      int equals = token.indexOf('=');
      var name = equals < 0 ? token : token.substring(0, equals);
      var option = command.getEffectiveOptions().stream()
          .filter(Option::isInherited)
          .filter(candidate -> name.equals("--" + candidate.getName())
              || candidate.getShortName() != null && name.equals("-" + candidate.getShortName()))
          .findFirst();
      if (option.isEmpty()) break;
      optionsBeforeSubcommand.add(token);
      index++;
      if (option.get().hasValue() && equals < 0 && index < args.length) {
        optionsBeforeSubcommand.add(args[index++]);
      }
    }
    optionsBeforeSubcommand.addAll(Arrays.asList(args).subList(index, args.length));
    return new Invocation(command, optionsBeforeSubcommand);
  }

  private CommandLine commandHelp(String source, Command command) {
    var path = command.getPath().split("\\.");
    var help = new String[path.length + 1];
    help[0] = "help";
    System.arraycopy(path, 0, help, 1, path.length);
    return parseArguments(source, help);
  }

  private Object convert(String value, Option option) {
    try {
      var type = option.getValueClass();
      var converted = org.integratedmodelling.klab.api.utils.Utils.Data.asType(value, type);
      return Objects.requireNonNull(converted);
    } catch (RuntimeException failure) {
      throw new IllegalArgumentException(
          "Invalid value for --" + option.getName() + ": expected " + option.getValueClass().getSimpleName());
    }
  }

  private Options computeOptions(List<Option> definitions) {
    var options = new Options();
    for (var option : definitions) {
      options.addOption(org.apache.commons.cli.Option.builder(option.getShortName())
          .longOpt(option.getName()).desc(option.getLongDescription()).hasArg(option.hasValue()).build());
    }
    return options;
  }

  private static String[] tokenize(String source) {
    List<String> tokens = new ArrayList<>();
    var token = new StringBuilder();
    char quote = 0;
    boolean started = false;
    for (int i = 0; i < source.length(); i++) {
      char c = source.charAt(i);
      if (c == '\\' && quote != '\'' && i + 1 < source.length()) {
        char next = source.charAt(i + 1);
        if (next == '"' || (quote == 0 && (next == '\'' || Character.isWhitespace(next)))) {
          token.append(next);
          i++;
          started = true;
          continue;
        }
      }
      if (quote == 0 && Character.isWhitespace(c)) {
        if (started) tokens.add(token.toString());
        token.setLength(0);
        started = false;
      } else if (c == quote) {
        quote = 0;
      } else {
        if (quote == 0 && (c == '\'' || c == '"')) {
          quote = c;
        } else {
          token.append(c);
        }
        started = true;
      }
    }
    if (quote != 0) throw new IllegalArgumentException("Unclosed quotation mark");
    if (started) tokens.add(token.toString());
    return tokens.toArray(String[]::new);
  }
}
