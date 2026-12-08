package org.integratedmodelling.klab.api.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.utils.Utils;

/** Object passed to the command handler. */
public class CommandLine {

  private Parameters<String> options = Parameters.create();
  private List<String> parameters = new ArrayList<>();
  private String commandLine;
  private Scope scope;
  private Supplier<Scope> scopeSupplier;
  private String errorMessage;
  private boolean error;
  private Command command;
  private Object result;
  private Map<String, Object> state = Map.of();
  private Function<String, String> input;

  public static CommandLine error(String commandLine, String message) {
    var result = new CommandLine();
    result.errorMessage = message;
    result.error = true;
    result.commandLine = commandLine;
    return result;
  }

  public Parameters<String> getOptions() {
    return options;
  }

  public void setOptions(Parameters<String> options) {
    this.options = options;
  }

  public List<String> getParameters() {
    return parameters;
  }

  public void setParameters(List<String> parameters) {
    this.parameters = parameters;
  }

  public String getCommandLine() {
    return commandLine;
  }

  public void setCommandLine(String commandLine) {
    this.commandLine = commandLine;
  }

  public Scope getScope() {
    if (scopeSupplier != null) {
      var supplier = scopeSupplier;
      scopeSupplier = null;
      scope = supplier.get();
    }
    return scope;
  }

  public void setScopeSupplier(Supplier<Scope> scopeSupplier) {
    this.scopeSupplier = scopeSupplier;
  }

  public void setScope(Scope scope) {
    this.scopeSupplier = null;
    this.scope = scope;
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  public void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
  }

  public boolean isError() {
    return error;
  }

  public void setError(boolean error) {
    this.error = error;
  }

  public Command getCommand() {
    return command;
  }

  public Object getResult() {
    return result;
  }

  /**
   * Return the value of the nth parameter turned into the given class with any admitted conversion.
   *
   * @param n
   * @param tClass
   * @return
   * @param <T>
   */
  public <T> T getAs(int n, Class<T> tClass) {
    var param = n >= 0 && parameters.size() > n ? parameters.get(n) : null;
    return param == null ? null : convert(param, tClass);
  }

  public <T> T getAs(Class<T> tClass) {
    if (!parameters.isEmpty()) {
      return convert(Utils.Strings.join(parameters, " "), tClass);
    }
    return null;
  }

  private <T> T convert(String string, Class<T> tClass) {

    if (Utils.Data.isPODClass(tClass)) {
      return Utils.Data.asType(string, tClass);
    }
    var scope = getScope();
    if (Concept.class.isAssignableFrom(tClass) && scope != null) {
      return (T) scope.getService(Reasoner.class).resolveConcept(string);
    } else if (Observable.class.isAssignableFrom(tClass) && scope != null) {
      return (T) scope.getService(Reasoner.class).resolveObservable(string);
    } else if (KimConcept.class.isAssignableFrom(tClass) && scope != null) {
      return (T) scope.getService(ResourcesService.class).declareConcept(string);
    } else if (KimObservable.class.isAssignableFrom(tClass) && scope != null) {
      return (T) scope.getService(ResourcesService.class).declareObservable(string);
    }

    this.errorMessage = "Cannot convert '" + string + "' to " + tClass.getSimpleName();
    this.error = true;

    return null;
  }

  void setEnvironment(Map<String, Object> state, Function<String, String> input) {
    this.state = state;
    this.input = input;
  }

  /** Mutable session state shared by commands on the same CLI. */
  public Map<String, Object> getState() {
    return state;
  }

  public boolean isInteractive() {
    return input != null;
  }

  /** Ask the host for input. Batch and notebook hosts without an input callback fail immediately. */
  public String ask(String prompt) {
    if (input == null) {
      throw new IllegalStateException("Interactive input is unavailable");
    }
    return input.apply(prompt);
  }

  public void setCommand(Command command) {
    this.command = command;
  }

  public void setResult(Object ret) {
    this.result = ret;
  }
}
