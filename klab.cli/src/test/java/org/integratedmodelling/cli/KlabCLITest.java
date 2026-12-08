package org.integratedmodelling.cli;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.commandline.KlabCommandLine;
import org.integratedmodelling.common.services.client.engine.EngineImpl;
import org.integratedmodelling.common.services.client.engine.ServiceMonitor;
import org.integratedmodelling.klab.api.cli.FormattedString;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.exceptions.KlabCommandLineError;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.impl.ServiceStatusImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KlabCLITest {

  @Test
  void preservesArgumentsAndProvidesOptionAliasesAndDefaults() {
    var cli = new KlabCommandLine();
    cli.command("show", "Show", "Show values")
        .option("count", "c", "Number of values", "Count", Integer.class, 2)
        .option("verbose", null, "Show details", "Verbose")
        .handler(line -> List.of(line.getOptions().get("count"), line.getOptions().get("c"),
            line.getOptions().containsKey("verbose"), List.copyOf(line.getParameters())))
        .build();
    assertEquals(List.of(2, 2, false, List.of("C:\\Program Files\\sample.kactors", "")),
        cli.submit(" show \"C:\\Program Files\\sample.kactors\" '' "));
    assertEquals(List.of(4, 4, true, List.of("a b", "-file", "\"quoted\"")),
        cli.executeArguments("show", "--count=4", "--verbose", "--", "a b", "-file", "\"quoted\"")
            .getResult());
    assertInstanceOf(KlabCommandLineError.class, cli.submit("show --count=zero"));
    assertInstanceOf(KlabCommandLineError.class, cli.submit("show --ver"));
    assertInstanceOf(KlabCommandLineError.class, cli.submit("show \"unterminated"));
  }

  @Test
  void exposesScopedStateAndInputAndKeepsHelpLocal() {
    var scopeLookups = new AtomicInteger();
    var cli = new KlabCommandLine(() -> {
      scopeLookups.incrementAndGet();
      return null;
    });
    cli.command("store", "Store", "Store a value")
        .handler(line -> line.getState().put("value", line.ask("Value?"))).build();
    cli.command("read", "Read", "Read a value")
        .handler(line -> line.getState().get("value")).build();
    assertInstanceOf(IllegalStateException.class, cli.submit("store"));
    cli.setInput(prompt -> "input");
    cli.submit("store");
    assertEquals("input", cli.submit("read"));
    var help = assertInstanceOf(FormattedString.class, cli.submit("help reason info"));
    assertTrue(help.toString().contains("--syntax"));
    assertEquals(0, scopeLookups.get());
  }

  @Test
  void replacementRemovesOldChildrenAndBothExecutionMethodsReportFailures() {
    var cli = new KlabCommandLine();
    cli.command("group", "Group", "Group")
        .subCommand("old", "Old", "Old command").handler(line -> "old").parent().build();
    cli.command("group", "Replacement", "Replacement")
        .subCommand("new", "New", "New command").handler(line -> {
          line.setError(true);
          line.setErrorMessage("explicit failure");
          return "ignored";
        }).parent().build();
    assertInstanceOf(KlabCommandLineError.class, cli.submit("group old"));
    assertEquals("explicit failure", cli.execute("group new").getErrorMessage());
    assertInstanceOf(KlabCommandLineError.class, cli.submit("group new"));
    assertEquals(1, cli.getCommands().stream().filter(c -> c.getName().equals("group")).count());
  }

  @Test
  void stackHelpAndInvalidOperationsDoNotLoadTheDistributionCatalog() {
    var stdout = new StringWriter();
    var stderr = new StringWriter();
    var out = new PrintWriter(stdout, true);
    var err = new PrintWriter(stderr, true);
    assertEquals(0, KlabCLI.run(new String[] {"stack", "--help"}, out, err));
    assertTrue(stdout.toString().contains("stack sync"));
    assertTrue(stdout.toString().contains("Use VERSION/RELEASE/BUILD for subsequent local service starts"));
    assertEquals(2, KlabCLI.run(new String[] {"stack", "list", "--local", "--remote"}, out, err));
    assertEquals(2, KlabCLI.run(new String[] {"stack", "delete", "latest"}, out, err));
    assertEquals(1, KlabCLI.run(
        new String[] {"stack", "delete", "--remote", "1.0.0/master/202608051200"}, out, err));
    assertTrue(stderr.toString().contains("published distribution catalog is read-only"));
  }

  @Test
  void announcesAutomaticStartupOnceAndKeepsReadyRunsQuiet(@TempDir Path temp) {
    var ready = new AtomicBoolean(false);
    var monitor = mock(ServiceMonitor.class);
    var settings = mock(Settings.class);
    var out = new PrintWriter(new StringWriter(), true);
    var diagnostics = new StringWriter();
    var err = new PrintWriter(diagnostics, true);
    when(settings.get(Setting.RUN_DIRECTORY, File.class)).thenReturn(temp.toFile());
    when(monitor.localStatuses()).thenAnswer(call -> {
      var status = new ServiceStatusImpl();
      status.setOperational(ready.get());
      return Map.of(KlabService.Type.RUNTIME, status);
    });
    when(monitor.localService(KlabService.Type.RESOURCES, ResourcesService.class))
        .thenReturn(mock(ResourcesService.class));
    when(monitor.localService(KlabService.Type.RUNTIME, RuntimeService.class))
        .thenReturn(mock(RuntimeService.class));
    try (var engines = mockConstruction(EngineImpl.class, (engine, context) -> {
      when(engine.getUser()).thenReturn(mock(UserScope.class));
      when(engine.getSettings()).thenReturn(settings);
      when(engine.getServiceMonitor()).thenReturn(monitor);
      when(engine.startLocalServices(true)).thenAnswer(call -> {
        assertTrue(diagnostics.toString().contains("Starting local k.LAB services..."));
        ready.set(true);
        return Map.of();
      });
    })) {
      // The stub Resources service has no behaviors, so execution fails after startup.
      assertEquals(1, KlabCLI.run(new String[] {"run", "--urn", "example.script"}, out, err));
      verify(engines.constructed().getFirst()).startLocalServices(true);
      assertEquals(1, diagnostics.toString().lines()
          .filter(line -> line.equals("Starting local k.LAB services...")).count());
      verify(monitor, times(3)).localStatuses();

      diagnostics.getBuffer().setLength(0);
      clearInvocations(monitor);
      assertEquals(1, KlabCLI.run(new String[] {"test", "--urn", "example.tests"}, out, err));
      verify(engines.constructed().getLast(), never()).startLocalServices(true);
      verify(monitor).localStatuses();
      assertFalse(diagnostics.toString().contains("Starting local k.LAB services"));
    }
  }

  @Test
  void scriptsAndTestsAdvertiseAnOptInExecutionTimeout() {
    for (var command : List.of("run", "test")) {
      var stdout = new StringWriter();
      var stderr = new StringWriter();
      var out = new PrintWriter(stdout, true);
      var err = new PrintWriter(stderr, true);
      assertEquals(0, KlabCLI.run(new String[] {command, "--help"}, out, err));
      assertTrue(stdout.toString().contains("unlimited if omitted"));
      assertTrue(stdout.toString().contains("(default 120)"));
      assertEquals(2, KlabCLI.run(new String[] {command, "--timeout", "0", "example"}, out, err));
      assertTrue(stderr.toString().contains("--timeout must be positive"));
    }
  }

  @Test
  void batchHelpAndUsageFailuresDoNotOpenATerminalOrStartServices() {
    var stdout = new StringWriter();
    var stderr = new StringWriter();
    var out = new PrintWriter(stdout, true);
    var err = new PrintWriter(stderr, true);
    assertEquals(0, KlabCLI.run(new String[] {"run", "--help"}, out, err));
    assertTrue(stdout.toString().contains("--startup-timeout"));
    assertEquals(0, KlabCLI.run(new String[] {"--skip-auth", "--help"}, out, err));
    assertTrue(stdout.toString().contains("Start with an anonymous identity"));
    assertFalse(stdout.toString().contains("k.LAB>"));
    assertEquals(2, KlabCLI.run(new String[] {"test", "--file", "--urn", "example"}, out, err));
    assertTrue(stderr.toString().contains("Choose either --file or --urn"));
  }
}
