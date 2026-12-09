package org.integratedmodelling.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.integratedmodelling.common.commandline.KlabCommandLine;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.cli.Command;
import org.integratedmodelling.klab.api.cli.CommandLine;
import org.integratedmodelling.klab.api.configuration.Configuration;
import org.integratedmodelling.klab.api.data.Version;
import org.jline.reader.Candidate;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.UserInterruptException;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.AttributedString;
import picocli.AutoComplete;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;

/** Terminal host for the same command registry used by the IDE Notebook. */
public final class KlabCLI extends KlabCommandLine implements AutoCloseable {

  private final TerminalSession session;
  private boolean exiting;

  private KlabCLI(TerminalSession session) {
    super(session::scope);
    this.session = session;
    session.register(this);
    command("exit", "Leave the shell", "Leave the k.LAB shell").handler(line -> {
      TerminalSession.arguments(line, 0, "exit");
      exiting = true;
      return null;
    }).build();
    command("version", "Show the version", "Show the installed k.LAB version")
        .handler(line -> Version.CURRENT).build();
  }

  public static void main(String[] args) {
    var out = new PrintWriter(System.out, true);
    var err = new PrintWriter(System.err, true);
    boolean color = System.getenv("NO_COLOR") == null && System.console() != null
        && !"dumb".equals(System.getenv("TERM"));
    try {
      var file = logFile();
      Files.createDirectories(file.getParent());
      var diagnostics = new PrintStream(
          Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND),
          true, StandardCharsets.UTF_8);
      // Keep JLine on the native terminal and command writers on the original streams.
      // Keep diagnostics redirected through JVM shutdown, including library shutdown hooks.
      System.setOut(diagnostics);
      System.setErr(diagnostics);
      // The bundled SLF4J provider already emits these messages.
      Logging.INSTANCE.setInfoWriter(null);
      Logging.INSTANCE.setWarningWriter(null);
      Logging.INSTANCE.setErrorWriter(null);
      Logging.INSTANCE.setDebugWriter(null);
    } catch (IOException | RuntimeException failure) {
      err.println("Cannot open the CLI diagnostic log: " + failure.getMessage());
      System.exit(1);
    }
    System.exit(run(args, out, err, color));
  }

  static Path logFile() {
    return Configuration.INSTANCE.getDataPath().toPath().resolve("logs").resolve("cli.log");
  }

  static int run(String[] args, PrintWriter out, PrintWriter err) {
    return run(args, out, err, false);
  }

  private static int run(String[] args, PrintWriter out, PrintWriter err, boolean color) {
    boolean skipAuthentication = args.length > 0 && "--skip-auth".equals(args[0]);
    if (skipAuthentication) args = Arrays.copyOfRange(args, 1, args.length);
    try (var cli = new KlabCLI(new TerminalSession(out, err, skipAuthentication, color))) {
      if (args.length == 0) {
        return cli.interactive();
      }
      if (args.length == 1 && List.of("-V", "--version").contains(args[0])) {
        return cli.print(cli.executeArguments("version"));
      }
      if (args.length == 1 && List.of("-h", "--help").contains(args[0])) {
        out.println("Usage: klab [--skip-auth] [command [arguments]]");
        out.println("  --skip-auth  Start with an anonymous identity");
        return cli.print(cli.executeArguments("help"));
      }
      if (args.length >= 2 && "project".equals(args[0]) && "create".equals(args[1])) {
        var input = new java.io.BufferedReader(
            new java.io.InputStreamReader(System.in, StandardCharsets.UTF_8));
        cli.setInput(prompt -> {
          out.print(prompt);
          out.flush();
          try { return input.readLine(); }
          catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
        });
      }
      return cli.print(cli.executeArguments(args));
    } catch (Exception failure) {
      err.println(failure.getMessage());
      return 1;
    }
  }

  private int interactive() throws Exception {
    var data = Configuration.INSTANCE.getDataPath().toPath();
    Files.createDirectories(data);
    try (var terminal = TerminalBuilder.builder()
        .systemOutput(TerminalBuilder.SystemOutput.ForcedSysOut).build()) {
      session.attachTerminal(terminal);
      session.startInteractive();
      var completion = CommandSpec.create().name("klab");
      getCommands().forEach(command -> completion.addSubcommand(command.getName(), completionSpec(command)));
      var parser = new DefaultParser();
      // Command text is parsed by the shared CLI. JLine uses this parser only to locate completion.
      parser.setEscapeChars(null);
      var reader = LineReaderBuilder.builder()
          .terminal(terminal)
          .parser(parser)
          .completer((ignored, line, candidates) -> {
            var matches = new ArrayList<CharSequence>();
            AutoComplete.complete(completion, line.words().toArray(String[]::new),
                line.wordIndex(), 0, line.cursor(), matches);
            matches.forEach(match -> candidates.add(new Candidate(match.toString())));
          })
          .variable(LineReader.HISTORY_FILE, data.resolve("kcli.history"))
          .option(LineReader.Option.DISABLE_EVENT_EXPANSION, true)
          .build();
      setInput(prompt -> {
        try {
          return reader.readLine(prompt);
        } catch (UserInterruptException | EndOfFileException cancelled) {
          throw new IllegalStateException("Input cancelled");
        }
      });
      try {
        while (!exiting) {
          try {
            var line = reader.readLine(session.prompt());
            if (!line.isBlank()) print(execute(line));
          } catch (UserInterruptException cancelled) {
            // Cancel the input line and return to the prompt.
          } catch (EndOfFileException finished) {
            break;
          }
        }
      } finally {
        reader.getHistory().save();
      }
    }
    return 0;
  }

  private static CommandSpec completionSpec(Command command) {
    var spec = CommandSpec.create().name(command.getName());
    command.getSubcommands().forEach(sub -> spec.addSubcommand(sub.getName(), completionSpec(sub)));
    for (var option : command.getEffectiveOptions()) {
      var names = option.getShortName() == null
          ? new String[] {"--" + option.getName()}
          : new String[] {"--" + option.getName(), "-" + option.getShortName()};
      spec.addOption(OptionSpec.builder(names).arity(option.hasValue() ? "1" : "0").build());
    }
    return spec;
  }

  private int print(CommandLine execution) {
    if (execution.isError()) {
      session.err().println(execution.getErrorMessage());
      return execution.getResult() instanceof org.integratedmodelling.klab.api.exceptions.KlabCommandLineError
          ? 2 : 1;
    }
    if (execution.getResult() instanceof AttributedString styled) {
      session.print(styled);
    } else if (execution.getResult() != null) {
      session.out().println(TerminalRendering.render(execution.getResult()).stripTrailing());
    }
    return 0;
  }

  @Override
  public void close() {
    session.close();
  }
}
