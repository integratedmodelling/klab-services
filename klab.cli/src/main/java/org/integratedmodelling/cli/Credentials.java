package org.integratedmodelling.cli;

import org.integratedmodelling.common.authentication.Authentication;
import org.integratedmodelling.klab.api.authentication.ExternalAuthenticationCredentials;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.services.ResourcesService;
import picocli.CommandLine;
import picocli.CommandLine.Command;

import java.util.TreeMap;

@Command(
    name = "credentials",
    mixinStandardHelpOptions = true,
    version = Version.CURRENT,
    description = {
      "Commands to find, access and manipulate resources.",
      "Use 'credentials describe' to describe the known authentication schemata and their parameters"
    },
    subcommands = {
      Credentials.List.class,
      Credentials.Set.class,
      Credentials.Describe.class,
      Credentials.Delete.class
    })
public class Credentials {

  @Command(
      name = "list",
      mixinStandardHelpOptions = true,
      version = Version.CURRENT,
      description = {"List installed credentials.", ""},
      subcommands = {})
  public static class List implements Runnable {

    @CommandLine.Spec CommandLine.Model.CommandSpec commandSpec;

    @CommandLine.Option(
        names = {"-r", "--resources"},
        defaultValue = "false",
        description = {"Handle credentials in the resources service"},
        required = false)
    private boolean resources = false;

    // TODO other services

    @Override
    public void run() {

      if (resources) {
        var rs = KlabCLI.INSTANCE.engine().getOwner().getService(ResourcesService.class);
        if (rs != null) {
          for (var info : rs.getCredentialInfo(KlabCLI.INSTANCE.user())) {
            commandSpec.commandLine().getOut().println(info);
          }
        }
      } else {
        for (var info : Authentication.INSTANCE.getCredentialInfo(KlabCLI.INSTANCE.user())) {
          commandSpec.commandLine().getOut().println(info);
        }
      }
    }
  }

  @Command(
      name = "describe",
      mixinStandardHelpOptions = true,
      version = Version.CURRENT,
      description = {"Describe the supported authentication schemata.", ""},
      subcommands = {})
  public static class Describe implements Runnable {

    @CommandLine.Spec CommandLine.Model.CommandSpec commandSpec;

    @Override
    public void run() {

      var out = commandSpec.commandLine().getOut();
      out.println("Use credentials set --name <name> --host <endpoint-URL> with one of the following:");
      new TreeMap<>(ExternalAuthenticationCredentials.parameterKeys).forEach((scheme, fields) -> {
        out.print("  --scheme " + scheme);
        for (String field : fields) out.print(" <" + field + ">");
        out.println();
      });
    }
  }

  @Command(
      name = "remove",
      mixinStandardHelpOptions = true,
      version = Version.CURRENT,
      description = {"Delete a credential set by ID", ""},
      subcommands = {})
  public static class Delete implements Runnable {

    @CommandLine.Spec CommandLine.Model.CommandSpec commandSpec;

    @CommandLine.Option(names = "--id", required = true, description = "Credential set ID")
    private String id;

    @CommandLine.Option(
        names = {"-r", "--resources"},
        description = "Use the resources service")
    private boolean resources;

    @Override
    public void run() {
      boolean removed;
      if (resources) {
        var service = KlabCLI.INSTANCE.engine().getOwner().getService(ResourcesService.class);
        removed = service != null && service.removeCredentials(id, KlabCLI.INSTANCE.user());
      } else removed = Authentication.INSTANCE.removeCredentials(id, KlabCLI.INSTANCE.user());
      commandSpec
          .commandLine()
          .getOut()
          .println(removed ? "Credential set deleted" : "Credential set not found");
    }
  }

  @Command(
      name = "set",
      mixinStandardHelpOptions = true,
      version = Version.CURRENT,
      description = {"Add a new set of credentials for a host and protocol.", ""},
      subcommands = {})
  public static class Set implements Runnable {
    @CommandLine.Option(names = "--name", required = true, description = "Credential set name")
    private String name;

    @CommandLine.Option(names = "--id", description = "Existing set ID to update; omit to create")
    private String id;

    @CommandLine.Option(
        names = {"-s", "--scheme"},
        defaultValue = "basic",
        description = {"Authentication scheme (default basic). See 'credentials describe' for fields."},
        required = false)
    private String scheme;

    @CommandLine.Option(
        names = {"-h", "--host"},
        description = {"The host URL that the credentials refer to"},
        required = true)
    private String host;

    @CommandLine.Option(
        names = {"-r", "--resources"},
        defaultValue = "false",
        description = {"Handle credentials in the resources service"},
        required = false)
    private boolean resources = false;

    // TODO other services

    @CommandLine.Spec CommandLine.Model.CommandSpec commandSpec;

    /** */
    @CommandLine.Parameters(
        description = {
          "Credential values in the order shown by 'credentials describe'."
        })
    private java.util.List<String> arguments;

    @Override
    public void run() {

      String[] params = ExternalAuthenticationCredentials.parameterKeys.get(scheme);
      if (params == null) {
        throw new KlabIllegalArgumentException("unrecognized authorization scheme");
      }
      if (arguments == null || arguments.size() != params.length) {
        throw new KlabValidationException(
            "expecting " + params.length + " arguments for scheme " + scheme);
      }

      // TODO provision for interactive input of key params if no args are given

      ExternalAuthenticationCredentials credentials = new ExternalAuthenticationCredentials();

      credentials.setScheme(scheme);
      credentials.setName(name);
      credentials.setId(id);
      credentials.setPrivileges(
          Authentication.INSTANCE.getDefaultPrivileges(KlabCLI.INSTANCE.user()));

      for (String arg : arguments) {
        credentials.getCredentials().add(arg);
      }

      if (resources) {
        var rs = KlabCLI.INSTANCE.engine().getOwner().getService(ResourcesService.class);
        if (rs != null) {
          if (rs.addCredentials(host, credentials, KlabCLI.INSTANCE.user()) == null) {
            commandSpec.commandLine().getErr().println("Failed to add external credentials");
          }
        }
      } else {
        if (Authentication.INSTANCE.addExternalCredentials(
                host, credentials, KlabCLI.INSTANCE.user())
            == null) {
          commandSpec.commandLine().getErr().println("Failed to add external credentials");
        }
      }
    }
  }
}
