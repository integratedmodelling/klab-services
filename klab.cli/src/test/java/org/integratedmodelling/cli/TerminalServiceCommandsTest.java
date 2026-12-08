package org.integratedmodelling.cli;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.integratedmodelling.common.commandline.KlabCommandLine;
import org.integratedmodelling.common.services.client.ResourcesClient;
import org.integratedmodelling.common.services.client.RuntimeClient;
import org.integratedmodelling.klab.api.services.KlabService;
import org.junit.jupiter.api.Test;

class TerminalServiceCommandsTest {
  private final List<RuntimeClient> runtimes = new ArrayList<>();
  private final List<URI> opened = new ArrayList<>();
  private final KlabCommandLine cli = new KlabCommandLine();

  TerminalServiceCommandsTest() {
    new TerminalServiceCommands(() -> runtimes, uri -> {
      opened.add(uri);
      return true;
    }).register(cli);
  }

  @Test
  void prefersAvailableLocalServiceAndUsesTheDashboardRoot() throws Exception {
    var remote = runtime("Remote Runtime", "https://provider.example/deploy/runtime", false, true);
    var local = runtime("Lab Runtime", "http://127.0.0.1:8094/runtime", true, true);
    assertFalse(cli.execute("runtime").isError());
    assertEquals(List.of(URI.create("http://127.0.0.1:8094/runtime/")), opened);
    verify(local).refreshStatus();
    verifyNoInteractionsWithStatus(remote);
  }

  @Test
  void opensTheSingleAvailableRemoteWhenLocalIsOffline() throws Exception {
    runtime("Lab Runtime", "http://127.0.0.1:8094/runtime", true, false);
    runtime("Remote Runtime", "https://provider.example/runtime/", false, true);
    assertFalse(cli.execute("runtime").isError());
    assertEquals(List.of(URI.create("https://provider.example/runtime/")), opened);
  }

  @Test
  void multipleRemotesAreListedByNameAndCanBeSelectedByInheritedOption() throws Exception {
    runtime("Analysis Runtime", "https://analysis.example/runtime", false, true);
    runtime("Shared Runtime", "https://shared.example/runtime", false, true);
    var choice = cli.execute("runtime");
    assertTrue(choice.isError());
    assertTrue(choice.getErrorMessage().contains("Analysis Runtime"));
    assertTrue(choice.getErrorMessage().contains("Shared Runtime"));
    assertTrue(opened.isEmpty());

    assertFalse(cli.executeArguments("runtime", "-id", "Shared Runtime").isError());
    assertEquals(List.of(URI.create("https://shared.example/runtime/")), opened);
    var listing = cli.execute("runtime -id \"Analysis Runtime\" list");
    assertFalse(listing.isError(), listing.getErrorMessage());
    assertEquals("Analysis Runtime (remote, analysis.example/runtime)", listing.getResult());
    assertEquals(listing.getResult(),
        cli.executeArguments("runtime", "list", "-id", "Analysis Runtime").getResult());
    assertEquals(listing.getResult(),
        cli.executeArguments("runtime", "--id=Analysis Runtime", "list").getResult());
  }

  @Test
  void registersTheSameListAndServiceOptionForEachCategory() {
    for (var group : List.of("reasoner", "resources", "runtime", "resolver")) {
      assertEquals("No available " + group + " services", cli.submit(group + " list"));
      assertTrue(cli.submit("help " + group + " list").toString().contains("-id"));
    }
  }

  @Test
  void filtersOutOtherServiceCategories() {
    var resources = mock(ResourcesClient.class);
    var commands = new TerminalServiceCommands(() -> List.of(resources), uri -> fail("No matching runtime"));
    commands.register(cli);
    assertEquals("No available runtime services", cli.submit("runtime list"));
    verify(resources, never()).refreshStatus();
    verify(resources, never()).serviceName();
  }

  private RuntimeClient runtime(String name, String url, boolean local, boolean available)
      throws Exception {
    var client = mock(RuntimeClient.class);
    var status = mock(KlabService.ServiceStatus.class);
    when(client.getUrl()).thenReturn(URI.create(url).toURL());
    when(client.isLocal()).thenReturn(local);
    when(client.refreshStatus()).thenReturn(status);
    when(client.serviceName()).thenReturn(name);
    when(status.isAvailable()).thenReturn(available);
    runtimes.add(client);
    return client;
  }

  private void verifyNoInteractionsWithStatus(RuntimeClient client) {
    verify(client, never()).refreshStatus();
    verify(client, never()).serviceName();
  }
}
