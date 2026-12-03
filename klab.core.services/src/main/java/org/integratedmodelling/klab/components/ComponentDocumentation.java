package org.integratedmodelling.klab.components;

import static org.integratedmodelling.klab.api.documentation.FixtureDocumentation.*;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.documentation.FixtureDocumentation;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.api.services.runtime.extension.Verb;

/** Project registered extension descriptors as editor documentation without invoking fixtures. */
final class ComponentDocumentation {
  private static final Comparator<DomainObject> ORDER = Comparator.comparing(DomainObject::type)
      .thenComparing(DomainObject::urn)
      .thenComparing(entry -> Objects.toString(entry.get(COMPONENT_VERSION), ""))
      .thenComparing(entry -> Objects.toString(entry.get(SYNTAX), ""));

  private final Set<Kind> kinds;
  private final Set<String> targets;
  private final Set<String> universalTargets;
  private final String serviceId;
  private final Function<Extensions.FunctionDescriptor, Method> verbMethods;

  ComponentDocumentation(Set<Kind> kinds, Set<String> targets, String serviceId,
      Function<Extensions.FunctionDescriptor, Method> verbMethods) {
    this.kinds = kinds;
    this.targets = targets;
    this.universalTargets = targets.stream().map(FixtureDocumentation::universalAdapter)
        .filter(Objects::nonNull).collect(Collectors.toSet());
    this.serviceId = serviceId;
    this.verbMethods = verbMethods;
  }

  DomainObject harvest(Iterable<Extensions.ComponentDescriptor> components, UserScope scope) {
    var result = catalog();
    for (var component : components) {
      var rights = component.usageRights();
      if (rights != null && !(scope == null ? rights.isPublic() : rights.checkAuthorization(scope))) {
        continue;
      }
      var entries = new ArrayList<DomainObject>();
      addComponent(entries, component);
      for (var entry : entries) {
        entry.put(COMPONENT, component.id());
        entry.put(COMPONENT_VERSION, component.version().toString());
      }
      result.getChildren().addAll(entries);
    }
    result.getChildren().sort(ORDER);
    return result;
  }

  private void addComponent(List<DomainObject> entries, Extensions.ComponentDescriptor component) {
    var version = component.version().toString();
    if (selected(Kind.COMPONENT, component.id(), version)) {
      entries.add(entry(Kind.COMPONENT, component.id(), version, component.description(), ""));
    }
    var imports = new LinkedHashSet<Extensions.FunctionDescriptor>();
    var exports = new LinkedHashSet<Extensions.FunctionDescriptor>();
    for (var library : component.libraries()) {
      if (selected(Kind.LIBRARY, library.name(), version)) {
        entries.add(entry(Kind.LIBRARY, library.name(), version, library.description(), ""));
      }
      library.importers().forEach(binding -> imports.add(binding.getSecond()));
      library.exporters().forEach(binding -> exports.add(binding.getSecond()));
    }
    if (kinds.contains(Kind.FUNCTION)) {
      component.services().values().forEach(functions -> functions.forEach(function -> {
        if (!imports.contains(function) && !exports.contains(function)) {
          addFunction(entries, Kind.FUNCTION, function, version);
        }
      }));
    }
    if (kinds.contains(Kind.ANNOTATION)) {
      component.annotations().values().forEach(functions ->
          functions.forEach(function -> addFunction(entries, Kind.ANNOTATION, function, version)));
    }
    if (kinds.contains(Kind.IMPORTER)) {
      imports.forEach(function -> addFunction(entries, Kind.IMPORTER, function, version));
    }
    if (kinds.contains(Kind.EXPORTER)) {
      exports.forEach(function -> addFunction(entries, Kind.EXPORTER, function, version));
    }
    if (kinds.contains(Kind.AGENT) || kinds.contains(Kind.VERB) || kinds.contains(Kind.AGENT_ADAPTER)) {
      component.actors().values().forEach(actors ->
          actors.forEach(actor -> addActor(entries, actor, version)));
    }
    for (var adapter : component.adapters()) {
      var kind = adapter.isUniversal() ? Kind.UNIVERSAL_ADAPTER : Kind.ADAPTER;
      if (selected(kind, adapter.getName(), adapter.getVersion().toString())
          || (kind == Kind.UNIVERSAL_ADAPTER && kinds.contains(kind)
              && universalTargets.contains(adapter.getName()))) {
        entries.add(adapter(kind, adapter));
      }
    }
    for (var authority : component.authorities()) {
      var authorityVersion = authority.version().toString();
      if (selected(Kind.AUTHORITY, authority.urn(), authorityVersion)) {
        var documentation = new StringBuilder();
        if (!authority.subAuthorities().isEmpty()) {
          documentation.append("Sub-authorities: ").append(String.join(", ", authority.subAuthorities())).append("\n\n");
        }
        if (!authority.codelists().isEmpty()) {
          documentation.append("Codelists: ").append(String.join(", ", authority.codelists()));
        }
        entries.add(entry(Kind.AUTHORITY, authority.urn(), authorityVersion, "", documentation.toString()));
      }
    }
  }

  private void addActor(List<DomainObject> entries, Extensions.ActorDescriptor actor, String componentVersion) {
    var version = actor.version == null || actor.version.isBlank() ? componentVersion : actor.version;
    boolean actorMatches = matches(actor.urn, version);
    var children = new ArrayList<DomainObject>();
    if (kinds.contains(Kind.VERB)) {
      for (var verb : actor.verbs) {
        if (usable(verb) && (actorMatches || matches(verb.serviceInfo.getName(), version))) {
          children.add(callable(Kind.VERB, verb, version));
        }
      }
    }
    if (usable(actor.adapter) && kinds.contains(Kind.AGENT_ADAPTER)
        && (actorMatches || matches(actor.adapter.serviceInfo.getName(), version))) {
      children.add(callable(Kind.AGENT_ADAPTER, actor.adapter, version));
    }
    if (kinds.contains(Kind.AGENT) && (actorMatches || !children.isEmpty())) {
      var agent = entry(Kind.AGENT, actor.urn, version, actor.description, "");
      agent.put("javaClass", actor.javaClassName);
      children.sort(ORDER);
      agent.getChildren().addAll(children);
      entries.add(agent);
    } else {
      entries.addAll(children);
    }
  }

  private void addFunction(List<DomainObject> entries, Kind kind,
      Extensions.FunctionDescriptor function, String version) {
    if (usable(function) && matches(function.serviceInfo.getName(), version)) {
      entries.add(callable(kind, function, version));
    }
  }

  private static boolean usable(Extensions.FunctionDescriptor function) {
    return function != null && !function.error && function.serviceInfo != null;
  }

  private DomainObject callable(Kind kind, Extensions.FunctionDescriptor function, String version) {
    var info = function.serviceInfo;
    var name = info.getName();
    var details = new StringBuilder();
    var arguments = info.listArguments().stream().map(ServiceInfo.Argument::getName).toList();
    if (kind == Kind.VERB) {
      arguments = describeVerb(details, verbMethods.apply(function));
    } else {
      describeArguments(details, "Parameters", info.listArguments());
      describeArguments(details, "Inputs", info.listInputs());
      describeArguments(details, "Outputs", info.listOutputs());
      if (!info.getType().isEmpty()) details.append("\n\nReturns: ").append(info.getType());
      if (!info.getTargets().isEmpty()) details.append("\n\nApplies to: ").append(info.getTargets());
      if (!info.getMediaTypes().isEmpty()) details.append("\n\nMedia types: ").append(info.getMediaTypes());
    }
    var entry = entry(kind, name, version, info.getDescription(), details.toString());
    var callName = kind == Kind.VERB ? name.substring(name.lastIndexOf('.') + 1) : name;
    var syntax = (kind == Kind.ANNOTATION ? "@" : "") + callName
        + "(" + String.join(", ", arguments) + ")";
    entry.put(SYNTAX, syntax);
    entry.put(MARKDOWN, "## " + name + "\n\n`" + syntax + "`\n\n"
        + entry.description() + "\n\n" + details.toString().strip());
    return entry;
  }

  private static List<String> describeVerb(StringBuilder details, Method method) {
    if (method == null) return List.of("…");
    var annotation = method.getAnnotation(Verb.class);
    var names = new ArrayList<String>();
    for (var parameter : method.getParameters()) {
      if (RuntimeAgent.Scope.class.isAssignableFrom(parameter.getType())) continue;
      var argument = parameter.getAnnotation(Verb.Argument.class);
      var name = argument != null && !argument.name().isBlank() ? argument.name() : parameter.getName();
      var syntax = parameter.isVarArgs() ? name + "..." : name;
      names.add(argument != null && argument.optional() ? "[" + syntax + "]" : syntax);
      var type = argument != null && argument.type() != Object.class ? argument.type() : parameter.getType();
      appendParameter(details, name, type.getSimpleName(), argument != null && argument.optional(),
          argument == null ? "" : argument.description());
      if (argument != null && !argument.requiresAgent().isBlank()) {
        details.append(" (agent `").append(argument.requiresAgent()).append("`)");
      }
    }
    if (annotation != null && annotation.fires() != Void.class) {
      details.append("\n\nEmits: `").append(annotation.fires().getSimpleName()).append("`");
    }
    var returns = annotation != null && annotation.returns() != Void.class
        ? annotation.returns() : method.getReturnType();
    if (returns != void.class) {
      details.append("\n\nReturns: `").append(returns.getSimpleName()).append("`");
    }
    return names;
  }

  private static void describeArguments(StringBuilder details, String heading, List<ServiceInfo.Argument> arguments) {
    if (arguments.isEmpty()) return;
    details.append("\n\n### ").append(heading);
    for (var argument : arguments) {
      var types = argument.getType().stream().map(Enum::name).collect(Collectors.joining(" | "));
      appendParameter(details, argument.getName(), types, argument.isOptional(), argument.getDescription());
      if (!argument.getEnumValues().isEmpty()) details.append(" Values: ").append(argument.getEnumValues());
      if (argument.getDefaultValue() != null) details.append(" Default: `").append(argument.getDefaultValue()).append("`");
    }
  }

  private DomainObject adapter(Kind kind, AdapterDescriptor adapter) {
    var syntax = kind == Kind.UNIVERSAL_ADAPTER
        ? "klab:" + adapter.getName() + ":<namespace>:<resource>" : adapter.getName();
    var details = new StringBuilder("Adapter syntax: `").append(syntax).append("`");
    if (adapter.getParameters() != null) {
      for (Adapter.Parameter parameter : adapter.getParameters()) {
        appendParameter(details, parameter.getName(), Objects.toString(parameter.getType(), ""),
            parameter.isOptional(), parameter.getDescription());
        if (parameter.getEnumValues() != null && !parameter.getEnumValues().isEmpty()) {
          details.append(" Values: ").append(parameter.getEnumValues());
        }
      }
    }
    var result = entry(kind, adapter.getName(), adapter.getVersion().toString(),
        adapter.getMetadata().get(Metadata.DC_DESCRIPTION, String.class), details.toString());
    result.put(SYNTAX, syntax);
    return result;
  }

  private static void appendParameter(StringBuilder details, String name, String type,
      boolean optional, String description) {
    details.append("\n- `").append(name).append("`");
    if (!type.isBlank()) details.append(" (`").append(type).append("`)");
    if (optional) details.append(" (optional)");
    if (description != null && !description.isBlank()) details.append(" — ").append(description);
  }

  private DomainObject entry(Kind kind, String urn, String version, String description, String details) {
    var text = Objects.toString(description, "");
    return DomainObject.create(
        DomainObject.TYPE, kind.type(), DomainObject.URN, urn, DomainObject.NAME, urn,
        DomainObject.VERSION, version, DomainObject.DESCRIPTION, text,
        MARKDOWN, ("## " + urn + "\n\n" + text + "\n\n" + details.strip()).strip(),
        SERVICE_IDS, List.of(serviceId));
  }

  private boolean selected(Kind kind, String urn, String version) {
    return kinds.contains(kind) && matches(urn, version);
  }

  private boolean matches(String urn, String version) {
    return targets.isEmpty() || targets.contains(urn) || targets.contains(urn + "@" + version);
  }
}
