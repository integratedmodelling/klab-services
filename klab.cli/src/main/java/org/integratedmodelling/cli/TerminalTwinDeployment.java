package org.integratedmodelling.cli;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.integratedmodelling.common.services.client.RuntimeClient;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment;

final class TerminalTwinDeployment {
  private TerminalTwinDeployment() {}

  static TwinDeployment.SourceKind sourceKind(String source) {
    if (source.matches("(?i)^(https?|git|ssh)://.+")) return TwinDeployment.SourceKind.GIT;
    if (source.startsWith("project:")) return TwinDeployment.SourceKind.PROJECT;
    if (source.matches("[A-Za-z0-9][A-Za-z0-9_.-]*") && !Files.isDirectory(Path.of(source)))
      return TwinDeployment.SourceKind.PROJECT;
    return TwinDeployment.SourceKind.FOLDER;
  }

  static String deploy(RuntimeClient runtime, UserScope user, String folder, String extent, boolean printOnly,
                       TerminalServiceCommands.Browser browser, Function<String, String> prompt) {
    return deploy(runtime, user, folder, extent, printOnly, browser, prompt, null);
  }

  static String deploy(RuntimeClient runtime, UserScope user, String source, String extent, boolean printOnly,
                       TerminalServiceCommands.Browser browser, Function<String, String> prompt,
                       String credential) {
    return deploy(runtime, user, source, extent, printOnly, browser, prompt, credential, null);
  }

  static String deploy(RuntimeClient runtime, UserScope user, String source, String extent, boolean printOnly,
                       TerminalServiceCommands.Browser browser, Function<String, String> prompt,
                       String credential, List<String> dependencies) {
    try {
      var kind = sourceKind(source);
      TwinDeployment.Preview preview;
      if (kind == TwinDeployment.SourceKind.FOLDER) {
        var folder = Path.of(source).toRealPath();
        if (!Files.isDirectory(folder)) throw new IllegalArgumentException("Select a local project folder.");
        preview = dependencies == null ? runtime.prepareDeployment(folder.toString(), user)
            : runtime.prepareDeployment(new TwinDeployment.Prepare(folder.toString(), kind, null, dependencies), user);
      } else {
        preview = runtime.prepareDeployment(new TwinDeployment.Prepare(source, kind, credential, dependencies), user);
      }
      if (preview == null) throw new IllegalStateException("The Runtime could not prepare deployment.");
      if (!preview.initialization().diagnostics().isEmpty()) throw new IllegalArgumentException(
          preview.initialization().diagnostics().stream()
              .map(issue -> issue.message() + " (source offset " + issue.offset() + ")")
              .collect(Collectors.joining("\n")));
      if (preview.template() && !preview.hierarchical() && extent != null)
        throw new IllegalArgumentException("Choose the extent when launching the template.");
      if (preview.extentAtDeployment() && extent == null) {
        var picker = URI.create(runtime.getUrl() + "/deployment-extent");
        if (!printOnly) open(browser, picker);
        if (prompt != null && !printOnly)
          extent = prompt.apply("Paste the coordinates from " + picker + " > ");
        if (extent == null || extent.isBlank()) throw new IllegalArgumentException(
            "Choose an extent at " + picker + " and supply --extent west,south,east,north in WGS84.");
      }
      double[] bounds = null;
      if (extent != null) {
        bounds = Arrays.stream(extent.split(",", -1)).mapToDouble(Double::parseDouble).toArray();
        TwinDeployment.Source.extent(bounds);
      }
      var status = runtime.confirmDeployment(
          new TwinDeployment.Confirm(preview.id(), UUID.randomUUID().toString(), bounds), user);
      if (status == null) throw new IllegalStateException("The Runtime did not confirm deployment.");
      var id = status.id();
      for (int attempt = 0; status.state() == TwinDeployment.State.INITIALIZING && attempt < 1200; attempt++) {
        Thread.sleep(500);
        status = runtime.deploymentStatus(id, user);
        if (status == null) throw new IllegalStateException("Deployment status is unavailable for " + id);
      }
      if (status.state() == TwinDeployment.State.INITIALIZING)
        throw new IllegalStateException("Deployment is still initializing. Status ID: " + id);
      if (status.state() == TwinDeployment.State.FAILED)
        throw new IllegalStateException("Deployment failed at " + status.error());
      if (!printOnly) open(browser, URI.create(status.url() + (preview.template() ? "?manage=1" : "")));
      return status.url();
    } catch (IOException failure) {
      throw new IllegalArgumentException("Cannot read the local project folder.", failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for deployment.", interrupted);
    }
  }

  private static void open(TerminalServiceCommands.Browser browser, URI uri) {
    try {
      browser.browse(uri);
    } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
      // The URL remains usable when no browser can be opened from this shell.
    }
  }
}
