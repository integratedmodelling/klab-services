# k.LAB command line

The k.LAB Modeler installer ships the console launcher as **klab**. Run it with no arguments to open the shell. Pass a command and its arguments to run once and exit. On systems where the installer keeps the launcher in the application directory, use its full path or add that directory to your shell's PATH.

| Command | Action |
| --- | --- |
| `klab help` | Show commands. Use `klab help run` or `klab run --help` for command options. |
| `klab services status` | Check the four standard local service endpoints. |
| `klab services start --timeout 120` | Start the installed local distribution and wait for operational endpoints. |
| `klab services stop --timeout 60` | Request local service shutdown, including services started by an earlier CLI process. |
| `klab auth login` | Authenticate with the active k.LAB certificate. |
| `klab auth install "C:\Downloads\klab.cert"` | Install and authenticate with the supplied certificate. |
| `klab auth list` | List identities in the certificate catalog. |
| `klab auth use USERNAME` | Select an installed certificate for subsequent invocations. |
| `klab run --file "my script.kactors"` | Run a local k.Actors script and print its console output. |
| `klab test --urn my.project.tests` | Run a k.Actors test case synchronized with the local Resources service. |
| `klab test -v --urn my.project.tests` | Show the outcome of every assertion under its test action. |
| `klab test --urn my.project.tests --output "test report.json"` | Run the tests and save the final JSON report. |

Both `run` and `test` use local Resources and Runtime services. They reuse a running stack and start the installed distribution if any primary local service needs to come up. `--startup-timeout` controls the wait for services and `--timeout` controls the wait for execution. The startup wait defaults to 120 seconds. Scripts and tests have no execution timeout unless you supply one. A source containing a path separator or ending in `.kactors` is treated as a file unless `--urn` is given. Use `--file` to select a file explicitly.

The CLI shows each action name alongside its test title. Use `--verbose` or `-v` to print each assertion and its outcome when the action finishes. By default, the CLI shows only the first failed assertion or an exception summary.

```text
RUN  stream_relationships (Directed stream relationship invariants)
  PASS  inspector.viable(region)
  PASS  inspector.present(connections)
  PASS  inspector.relationshipscheck(network, connections, {{earth:StreamConnection}})
PASS  stream_relationships (Directed stream relationship invariants)  0m 12.200s
```

Individual and total durations use minutes and seconds with three decimal places. The final summary includes test and assertion counts. ANSI colors follow terminal support and the `NO_COLOR` setting.

Use `--output PATH` or `-o PATH` to save the Runtime's final test report as UTF-8 JSON alongside the usual console output. The report includes suite totals and individual test and assertion results, including failures. Relative paths are resolved from the current working directory. The parent directory must exist, and an existing report file is overwritten. A write error exits with status **1**. If the run ends before the CLI receives a final report, no file is written.

A script or test prints a short startup notice to standard error when it needs to start local services.

A successful command exits with status **0**, an execution or service failure with **1**, and invalid command syntax or arguments with **2**. A failed or incomplete test report is an execution failure. Local service processes launched by the CLI continue across terminal invocations and write logs beside their PID files in the configured run directory. `services stop` follows the engine setting for shutting down auxiliary services.

The shell authenticates with the installed certificate when it starts. One-shot commands that need an engine do the same. Put `--skip-auth` before any command to start anonymously for that invocation, for example `klab --skip-auth services status`. `auth login` explicitly requests certificate authentication, including in an anonymous shell.

## Interactive shell

Tab completes command names and options. The shell saves command history in the k.LAB data directory. Ctrl+C cancels the current input line. Ctrl+D or `exit` leaves the shell.

- `state set NAME VALUE`, `state set --prompt NAME`, `state get NAME`, `state list` and `state unset NAME` manage values for the current shell.
- `scope create NAME` and `scope connect URL` select a digital twin for subsequent commands. `scope show`, `scope list`, `scope focus OBSERVATION_ID`, `scope up` and `scope reset` inspect or change the selection. `scope send TYPE TEXT` sends a custom message to the selected scope's live agent.
- `reason info`, `reason parents`, `reason children`, `reason resolving`, `reason distance` and `reason base` are shared with the IDE Notebook. The terminal prints Markdown documentation as text and renders hierarchies as ASCII outlines.

## Service dashboards

Use `reasoner`, `resources`, `runtime`, or `resolver` to open that service's dashboard in your default browser. A bare command chooses an available local service, or the only available remote when there is no local service. If several remote services are available, the CLI lists their advertised names.

```sh
klab runtime
klab runtime list
klab runtime -id "Research Runtime"
klab runtime list -id "Research Runtime"
```

Pass `-id` (or `--id`) to select a service by its exact advertised name. Service subcommands accept the same selector. If the launcher has no desktop browser, it prints the dashboard URL.

## Software distributions

Run `klab stack list` to see build tags in the form `VERSION/RELEASE/BUILD`. The list shows installed, published, and source builds, and marks the selected local build. Use `--local` or `--remote` to filter the list. Use a tag from that list in the commands below.

| Command | Action |
| --- | --- |
| `klab stack use TAG` | Select a locally available build for future service starts, including starts triggered by scripts and tests. |
| `klab stack update` | Install and select the latest published build on the selected release channel. |
| `klab stack verify TAG` | Check the local build's files against its manifest. |
| `klab stack verify --remote TAG` | Stream the published build's files and verify their sizes and hashes without installing them. |
| `klab stack sync TAG` | Install or repair the published distribution containing the tag. `synchronize` is an alias for `sync`. |
| `klab stack delete TAG` | Remove the specified binary build from the local cache. If it is still published, it can be downloaded again. |

Synchronization applies the configured retention policy for older installed builds. Stop local stack services before updating, changing the selection, synchronizing, or deleting. Source builds are managed in the source checkout. Published builds are removed through the publisher's release tools.

An update saves the new selection before removing old builds. It retains the number of previous binary builds configured in the engine's distribution settings. The command reports when the selected build has no newer published update. If Modeler's language server is still running, close Modeler before updating. Check the **Local processes** line in `?` for processes that can block updates.

## Status and diagnostics

Enter `?` in the shell or run `klab "?"` to see your identity, registered sessions and digital twins, selected focus and observer, and cached health for local and remote services. Terminal output highlights health and severity when ANSI colors are available. Set `NO_COLOR` for plain text.

The status also shows the selected local stack build or the running build when the CLI can identify it. A missing stack is shown in red. A newer published build on the same release channel is shown in yellow. The shell repeats these notices before its first prompt and after a successful certificate change.

CLI diagnostics, including library logs during authentication, are appended to `logs/cli.log` in the k.LAB data directory. Command results, script output and command errors remain visible.

| Command | Action |
| --- | --- |
| `klab log` | Show the last 50 client log lines. |
| `klab log --level WARN --lines 20 --follow` | Show recent client warnings or errors and follow new lines. |
| `klab log --local runtime --level ERROR` | Show recent Runtime errors through the service log API. |
| `klab log --remote SERVICE_NAME --follow` | Follow a discovered remote service's redacted log records. |

Use a service type or an advertised name shown by `?`. A name disambiguates multiple remote services of the same type. Service logs require an account authorized for the target's administrative log API. Press Ctrl+C to stop following.

## Defining commands

The shared registry is `org.integratedmodelling.common.commandline.KlabCommandLine`. Define common groups there and host-specific groups on its subclasses, or register them with the host's instance. Keep handlers independent of the renderer so each host can display the same result.

```java
cli.command("example", "Example commands", "Commands for the example")
    .subCommand("repeat", "Repeat text", "Repeat TEXT a given number of times")
    .option("count", "n", "Number of repetitions", "Count", Integer.class, 1)
    .handler(line -> line.getAs(String.class).repeat((Integer) line.getOptions().get("count")))
    .parent()
    .build();
```

Value options are converted to their declared type and supplied defaults are available to the handler. Both the long and short keys work in `getOptions()`. An unset flag has no entry. The parser supports single and double quotes, empty quoted arguments and `--` before positional values beginning with a hyphen. Shell arguments passed through `executeArguments(...)` retain their existing boundaries and quoting.

Use `getScope()` to request the current scope lazily. Use `getState()` for values shared by handlers in the current CLI instance. Hosts can supply input with `setInput(...)`. Check `isInteractive()` before offering optional prompts. `ask(...)` requires a host with input available. `submit(text)` returns the handled result or error, and `execute(text)` also exposes the parsed command and its error state. Return a `FormattedString`, `MarkdownDocument`, collection or tree for the terminal and Notebook to render in their own formats.

## Verification

A Windows smoke check ran `services start` against four operational loopback HTTP fixtures. Each invocation reused the endpoints. Deferring distribution discovery until it was needed and removing duplicate initial polling reduced status requests from 12 to 8 per invocation. After one warm-up, the median of three fresh Java processes fell from 2.486 s (2.434–2.562 s) to 0.904 s (0.899–1.099 s).

The focused actor tests exercise one file parse or URN retrieval, one deferred Runtime creation request, and one start per invocation. A real HTTP request for an unsynchronized URN reached the local Resources fixture once and returned an execution failure.
