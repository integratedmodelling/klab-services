package org.integratedmodelling.klab.api.cli;

import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.function.Function;
import org.integratedmodelling.klab.api.exceptions.KlabCommandLineError;
import org.integratedmodelling.klab.api.utils.Utils;

public abstract class CLI {

  List<Command> commands = new ArrayList<>();
  Map<String, Command> commandMap = new LinkedHashMap<>();
  private final Map<String, Object> state = new java.util.concurrent.ConcurrentHashMap<>();
  private Function<String, String> input;

  /** Session-local values shared by handlers on this CLI instance. */
  public Map<String, Object> getState() {
    return state;
  }

  /** Install a prompt callback, or pass null to disable interactive input. */
  public void setInput(Function<String, String> input) {
    this.input = input;
  }

  private Function<Object, Object> resultHandler = Function.identity();

  public static void main(String[] args) {}

  public List<Command> getCommands() {
    return Collections.unmodifiableList(commands);
  }

  public void run() {}

  /**
   * Creates a new command builder. After finishing the command, call {@link
   * Command.Builder#build()} to register it with the CLI.
   *
   * @param name
   * @param shortDescription
   * @param longDescription
   * @return
   */
  public Command.Builder command(String name, String shortDescription, String longDescription) {
    var ret = new Command.Builder();
    ret.name(name);
    ret.cli = this;
    ret.shortDescription(shortDescription);
    ret.description(longDescription);
    return ret;
  }

  /**
   * The result handler will be used to reprocess the result of any command sent through #execute or
   * #submit. The default is the identity function.
   *
   * @param resultHandler
   */
  public void setResultHandler(Function<Object, Object> resultHandler) {
    this.resultHandler = resultHandler;
  }

  public abstract CommandLine parse(String commandLine);

  /**
   * Submit a command line to the CLI and return the result of the command handler. In case of
   * errors, the result will be a {@link Throwable}. The specific case of a command not recognized
   * will result in a {@link KlabCommandLineError} being returned. No exceptions will ever be
   * thrown.
   *
   * <p>The result will be filtered through the installed result handler before being returned. The
   * default result handler simply returns the result.
   *
   * <p>This blocks until the command is executed. Wrap it in a {@link java.util.concurrent.Future}
   * or thread to process asynchronously.
   *
   * @param commandLine
   * @return
   */
  public Object submit(String commandLine) {
    var execution = execute(commandLine);
    return execution.getResult();
  }

  /**
   * Submit a command line to the CLI and return the result wrapped in a {@link CommandLine} object
   * containing all the parsed info. The command result will be available through {@link
   * CommandLine#getResult()}. Check {@link #submit(String)} for the logic in case of errors and the
   * use of a custom result handler.
   *
   * <p>This blocks until the command is executed. Wrap it in a {@link java.util.concurrent.Future}
   * or thread to process asynchronously.
   *
   * @param commandLine
   * @return
   */
  public CommandLine execute(String commandLine) {
    try {
      return executeParsed(parse(commandLine), commandLine);
    } catch (RuntimeException failure) {
      return failed(CommandLine.error(commandLine, failure.getMessage()), failure);
    }
  }

  protected CommandLine executeParsed(CommandLine line, String source) {
    if (line == null) {
      line = CommandLine.error(source, "Command line parsing failed");
    }
    if (line.isError()) {
      return failed(line, new KlabCommandLineError(line.getErrorMessage(), source));
    }
    line.setEnvironment(state, input);
    try {
      var handler = line.getCommand() == null ? null : line.getCommand().getHandler();
      var result = handler == null ? null : handler.apply(line);
      if (line.isError()) {
        return failed(line, new KlabCommandLineError(line.getErrorMessage(), source));
      }
      if (result instanceof Throwable failure) {
        return failed(line, failure);
      }
      line.setResult(resultHandler.apply(result));
      return line;
    } catch (Exception failure) {
      return failed(line, failure);
    }
  }

  private CommandLine failed(CommandLine line, Throwable failure) {
    line.setError(true);
    line.setErrorMessage(Objects.toString(failure.getMessage(), failure.getClass().getSimpleName()));
    try {
      line.setResult(resultHandler.apply(failure));
    } catch (RuntimeException renderingFailure) {
      line.setResult(failure);
    }
    return line;
  }

  public void registerCommand(Command command) {
    var previous = commandMap.get(command.getPath());
    if (command.parent == null) {
      if (previous == null) {
        commands.add(command);
      } else {
        commands.set(commands.indexOf(previous), command);
        commandMap.keySet().removeIf(path -> path.startsWith(command.getPath() + "."));
      }
    }
    commandMap.put(command.getPath(), command);
    command.subcommands.forEach(this::registerCommand);
  }

  protected Command findCommand(String[] args) {
    if (args.length > 0) {
      var command = commandMap.get(args[0]);
      int next = 1;
      var current = command;
      while (current != null && args.length > next) {
        var nextLevel = command.getPath() + "." + args[next];
        current = commandMap.get(nextLevel);
        if (current == null) {
          break;
        }
        command = current;
        next++;
      }
      return command;
    }
    return null;
  }

  public FormattedString help(CommandLine commandLine) {

    var ret = new FormattedString();
    var cmdLength =
        commandMap.values().stream().mapToInt(c -> c.getName().length()).max().orElse(0) + 3;

    ret.addLine("Commands: \n");

    if (!commandLine.getParameters().isEmpty()) {
      var path = commandLine.getParameters().toArray(String[]::new);
      var command = findCommand(path);
      if (command == null || command.depth() != path.length) {
        throw new KlabCommandLineError("Unknown command: " + String.join(" ", path),
            commandLine.getCommandLine());
      }
      documentCommand(command, ret, 2, cmdLength);
    } else {
      for (var command : commands) {
        documentCommand(command, ret, 2, cmdLength);
      }
    }

    return ret;
  }

  private void documentCommand(Command command, FormattedString output, int level, int cmdLength) {
    var spacer = " ".repeat(level);
    output.add(
        spacer + Utils.Strings.fillUpLeftAligned(command.getName(), " ", cmdLength),
        new Color(153, 0, 0), // dark red. Use Theme.KEYWORD when theme is internalized
        FormattedString.Style.BOLD);
    output.add(Objects.toString(command.getLongDescription(), ""), FormattedString.Style.ITALIC);
    output.addLine();
    for (var option : command.getEffectiveOptions()) {
      var shortName = option.getShortName();
      output.addLine(spacer + "  " + (shortName == null ? "" : "-" + shortName + ", ")
          + "--" + option.getName() + (option.hasValue() ? " <value>" : "") + "  "
          + option.getLongDescription()
          + (option.getDefaultValue() == null ? "" : " (default " + option.getDefaultValue() + ")"));
    }
    for (var subcommand : command.getSubcommands()) {
      documentCommand(subcommand, output, level + 2, cmdLength);
    }
  }
}
