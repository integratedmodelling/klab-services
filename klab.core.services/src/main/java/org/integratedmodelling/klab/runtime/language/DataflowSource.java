package org.integratedmodelling.klab.runtime.language;

import java.io.StringReader;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.GrammarUtil;
import org.eclipse.xtext.common.TerminalsStandaloneSetup;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.parser.IParser;
import org.eclipse.xtext.util.Strings;
import org.integratedmodelling.klab.api.lang.DocumentSerializer;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument.*;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocumentBuilder;
import org.integratedmodelling.languages.ObservationStandaloneSetup;
import org.integratedmodelling.languages.observation.ClosedObservable;
import org.integratedmodelling.languages.observation.ExecutableDocument;
import org.integratedmodelling.languages.observation.ExecutionApply;
import org.integratedmodelling.languages.observation.ExecutionDeclaration;
import org.integratedmodelling.languages.observation.ExecutionObservation;
import org.integratedmodelling.languages.observation.ExecutionPortReference;
import org.integratedmodelling.languages.observation.ExecutionReference;
import org.integratedmodelling.languages.observation.ExecutionValue;
import org.integratedmodelling.languages.observation.InlineStoredValue;
import org.integratedmodelling.languages.observation.PayloadStoredValue;
import org.integratedmodelling.languages.services.ObservationGrammarAccess;

/** Canonical .obs source and generated-parser adapter for finite reconstruction documents. */
public final class DataflowSource implements DocumentSerializer<DataflowDocument> {
  private static final Pattern MODEL_KEY = Pattern.compile("model(?:\\.(?:[2-9]|[1-9][0-9]+))?");
  private static final Pattern LONG_DIGITS = Pattern.compile("[0-9]{10,}");

  // Isolate parsing from workspace resource sets and their cross-document linkers.
  private static final class Language {
    static final IParser PARSER;
    static final Set<String> RESERVED;

    static {
      TerminalsStandaloneSetup.doSetup();
      var injector = new ObservationStandaloneSetup().createInjector();
      PARSER = injector.getInstance(IParser.class);
      var access = injector.getInstance(ObservationGrammarAccess.class);
      var keywords = new HashSet<>(GrammarUtil.getAllKeywords(access.getGrammar()));
      GrammarUtil.containedKeywords(access.getObservationLocalNameRule())
          .forEach(keyword -> keywords.remove(keyword.getValue()));
      RESERVED = Set.copyOf(keywords);
    }
  }

  /** Convert a proposed name to an observation local name. The caller handles collisions. */
  public static String localName(String proposed) {
    var name = proposed.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
    return name.isEmpty() || !Character.isLowerCase(name.charAt(0)) || Language.RESERVED.contains(name)
        ? "df_" + name
        : name;
  }

  public static DataflowDocument parse(String source) {
    var parsed = Language.PARSER.parse(new StringReader(source));
    if (parsed.hasSyntaxErrors()) {
      var error = parsed.getSyntaxErrors().iterator().next();
      throw new IllegalArgumentException(
          "Invalid dataflow at line " + error.getStartLine() + ": "
              + error.getSyntaxErrorMessage().getMessage());
    }
    if (!(parsed.getRootASTElement() instanceof ExecutableDocument document)) {
      throw new IllegalArgumentException("Expected a dataflow document");
    }
    if (document.getCoverage() != null || document.getMetadata() != null) {
      throw new IllegalArgumentException("Unsupported dataflow header metadata or coverage");
    }
    var builder = new DataflowDocumentBuilder(
        document.getName(), document.getVersion(), Mode.valueOf(document.getMode().name()));
    for (var requirement : document.getRequirements()) {
      builder.require(new Requirement(RequirementKind.valueOf(requirement.getKind().name()),
          requirement.getIdentity(), requirement.getVersion(), requirement.getChecksum()));
    }
    for (var declaration : document.getDeclarations()) {
      builder.add(declaration(declaration));
    }
    return builder.build();
  }

  private static Declaration declaration(ExecutionDeclaration declaration) {
    String name = local(declaration.getName());
    return switch (declaration) {
      case org.integratedmodelling.languages.observation.ValueDefinition d ->
          new ValueDefinition(name, d.getType(), value(d.getValue()));
      case org.integratedmodelling.languages.observation.ObservationDefinition d -> {
        var links = new TreeMap<String, String>();
        for (var link : d.getLinks())
          if (links.put(link.getRole(), reference(link, "target")) != null)
            throw new IllegalArgumentException("Duplicate link role on " + name);
        if (!links.isEmpty() && !links.keySet().equals(Set.of("source", "target")))
          throw new IllegalArgumentException("Expected source and target links on " + name);
        yield new ObservationDefinition(name, observable(d.getObservable()), d.getIdentity(),
            reference(d, "context"), d.getGeometry(), value(d.getValue()), metadata(d.getMetadata(), d.getAnnotations()),
            java.util.List.copyOf(links.values()));
      }
      case ExecutionObservation d -> observation(d);
      case ExecutionReference d ->
          new ReferenceStep(name, d.getIdentity(), observable(d.getObservable()));
      default -> throw new IllegalArgumentException("Unsupported " + declaration.eClass().getName());
    };
  }

  private static ObservationStep observation(ExecutionObservation d) {
    return new ObservationStep(local(d.getName()), observable(d.getObservable()), reference(d, "context"),
        d.getStrategy(), d.getGeometry(),
        d.getComputations().stream().map(DataflowSource::apply).toList(),
        metadata(d.getMetadata(), d.getAnnotations()),
        d.getChildren().stream().map(DataflowSource::observation).toList());
  }

  private static Apply apply(ExecutionApply apply) {
    var args = apply.getArguments().stream()
        .map(arg -> new Argument(local(arg.getName()), value(arg.getValue())))
        .toList();
    return new Apply(apply.getImplementation(), apply.getVersion(), args, local(apply.getPort()));
  }

  private static String local(String name) {
    if (name.contains(".")) {
      throw new IllegalArgumentException("Expected a local name: " + name);
    }
    return name;
  }

  private static String observable(ClosedObservable observable) {
    return NodeModelUtils.getNode(observable.getObservable()).getText().strip();
  }

  // IParser produces an unlinked AST. Bind the exact local spelling against the builder's symbols,
  // never against a workspace index (which may contain unrelated declarations with that name).
  private static String reference(EObject object, String feature) {
    var nodes = NodeModelUtils.findNodesForFeature(object, object.eClass().getEStructuralFeature(feature));
    return nodes.isEmpty() ? null : local(NodeModelUtils.getTokenText(nodes.getFirst()));
  }

  private static List<String> modelKeys(Map<String, String> fields) {
    return fields.keySet().stream().filter(key -> MODEL_KEY.matcher(key).matches())
        .sorted(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder())).toList();
  }

  private static Map<String, String> metadata(org.integratedmodelling.languages.observable.Map map,
      List<org.integratedmodelling.languages.observable.Annotation> annotations) {
    var result = new TreeMap<String, String>();
    if (map != null) for (var entry : map.getEntries()) {
      var key = entry.getClassifierString();
      if (key == null && entry.getClassifierName() != null) {
        var label = entry.getClassifierName();
        key = label.substring(0, label.length() - 1);
      }
      var value = entry.getValue().getString();
      if (key == null || value == null || result.putIfAbsent(key, value) != null) {
        throw new IllegalArgumentException("Expected unique text metadata entries at " + key);
      }
    }
    if (!annotations.isEmpty()) {
      var keys = modelKeys(result);
      if (!keys.isEmpty() && keys.size() != annotations.size())
        throw new IllegalArgumentException("Model annotations and metadata differ");
      int i = 0;
      for (var annotation : annotations) {
        var args = annotation.getParameters();
        if (!"@model".equals(annotation.getName()) || args == null || args.getSingleValue() == null
            || args.getSingleValue().getString() == null || args.getSingleValue().getString().isBlank()
            || !args.getPairs().isEmpty() || !args.getInlineMetadata().isEmpty()
            || !annotation.getInlineMetadata().isEmpty())
          throw new IllegalArgumentException("Expected @model with one quoted model URN");
        var urn = args.getSingleValue().getString();
        var key = !keys.isEmpty() ? keys.get(i) : i == 0 ? "model" : "model." + (i + 1);
        if (!urn.equals(result.computeIfAbsent(key, ignored -> urn)))
          throw new IllegalArgumentException("Conflicting model metadata for " + key);
        i++;
      }
    }
    return result;
  }

  private static Value value(ExecutionValue expression) {
    return switch (expression) {
      case null -> null;
      case ExecutionPortReference port -> new PortReference(reference(port, "node"), port.getPort());
      case PayloadStoredValue payload ->
          new Payload(payload.getResource(), payload.getChecksum(), payload.getMediaType());
      case ClosedObservable semantic -> new ObservableValue(observable(semantic));
      case InlineStoredValue stored -> {
        var literal = stored.getValue();
        if (literal.getString() != null) {
          yield new Text(literal.getString());
        }
        if (literal.getBoolean() != null) {
          yield new BooleanValue(Boolean.parseBoolean(literal.getBoolean()));
        }
        if (literal.getNumber() != null) {
          var spelling = new StringBuilder();
          for (var token : NodeModelUtils.getNode(literal.getNumber()).getLeafNodes()) {
            if (!token.isHidden()) {
              spelling.append(token.getText());
            }
          }
          yield new NumberValue(new BigDecimal(spelling.toString()));
        }
        if (literal.getObservable() != null) {
          yield new ObservableValue(NodeModelUtils.getNode(literal.getObservable()).getText().strip());
        }
        throw new IllegalArgumentException("Unsupported literal in dataflow");
      }
      default -> throw new IllegalArgumentException("Unsupported value " + expression.eClass().getName());
    };
  }

  @Override
  public String serialize(DataflowDocument document) {
    var builder = new DataflowDocumentBuilder(document.name(), document.version(), document.mode());
    document.requirements().forEach(builder::require);
    document.declarations().forEach(builder::add);
    builder.build();

    var out = new StringBuilder("dataflow ").append(document.name())
        .append(" version ").append(document.version())
        .append(" mode ").append(document.mode().name().toLowerCase(Locale.ROOT));
    if (!document.requirements().isEmpty()) {
      out.append("\nrequires {\n");
      for (var requirement : document.requirements()) {
        out.append("  ").append(requirement.kind().name().toLowerCase(Locale.ROOT))
            .append(' ').append(quote(requirement.identity()));
        optional(out, " version ", requirement.version());
        optional(out, " checksum ", requirement.checksum());
        out.append(";\n");
      }
      out.append('}');
    }
    out.append(";\n");
    for (var declaration : document.declarations()) {
      out.append('\n');
      switch (declaration) {
        case ValueDefinition d -> out.append("define value ").append(d.name())
            .append(" type ").append(quote(d.type())).append(" as ").append(stored(d.value()));
        case ReferenceStep d -> out.append("reference ").append(d.name())
            .append(" to ").append(quote(d.identity())).append(" as ").append(closed(d.observable()));
        case ObservationDefinition d -> {
          models(out, d.metadata());
          out.append("define observation ").append(d.name()).append(" {\n")
              .append("  observable ").append(closed(d.observable())).append(";\n")
              .append("  identity ").append(quote(d.identity())).append(";\n");
          if (d.within() != null) {
            out.append("  within ").append(d.within()).append(";\n");
          }
          attributes(out, d.geometry(), d.metadata());
          if (!d.participants().isEmpty())
            out.append("  links {\n    \"source\" to ").append(d.participants().getFirst())
                .append(";\n    \"target\" to ").append(d.participants().getLast()).append(";\n  }\n");
          if (d.value() != null) {
            out.append("  value ").append(stored(d.value())).append(";\n");
          }
          out.append('}');
        }
        case ObservationStep d -> observation(out, d);
      }
      out.append(";\n");
    }
    // A successful parse alone would allow an embedded observable to inject declarations.
    String source = out.toString();
    if (!document.equals(parse(source))) {
      throw new IllegalArgumentException("Cannot represent dataflow losslessly");
    }
    return source;
  }

  private static void observation(StringBuilder out, ObservationStep d) {
    models(out, d.metadata());
    out.append("observe ").append(d.name()).append(" as ").append(closed(d.observable()));
    if (d.within() != null) {
      out.append(" within ").append(d.within());
    }
    optional(out, " using ", d.strategy());
    out.append(" {\n");
    attributes(out, d.geometry(), d.metadata());
    for (var child : d.children()) {
      var nested = new StringBuilder();
      observation(nested, child);
      out.append('\n').append(nested.append(';').toString().indent(2));
    }
    for (var call : d.computation()) {
      out.append("  apply ").append(quote(call.implementation()))
          .append(" version ").append(quote(call.version())).append(" (");
      for (int i = 0; i < call.arguments().size(); i++) {
        var arg = call.arguments().get(i);
        out.append(i == 0 ? "\n    " : ",\n    ").append(arg.name())
            .append(" = ").append(argument(arg.value()));
      }
      if (!call.arguments().isEmpty()) {
        out.append("\n  ");
      }
      out.append(") output ").append(call.output()).append(";\n");
    }
    out.append('}');
  }

  private static void models(StringBuilder out, Map<String, String> metadata) {
    for (var key : modelKeys(metadata))
      out.append("@model(").append(quote(metadata.get(key))).append(")\n");
  }

  private static void attributes(StringBuilder out, String geometry, Map<String, String> metadata) {
    if (geometry != null) {
      out.append("  geometry ").append(quote(geometry)).append(";\n");
    }
    if (!metadata.isEmpty()) {
      out.append("  metadata {");
      int count = 0;
      for (var entry : new TreeMap<>(metadata).entrySet()) {
        out.append(count++ == 0 ? "\n    " : ",\n    ")
            .append(quote(entry.getKey())).append(": ").append(quote(entry.getValue()));
      }
      out.append("\n  };\n");
    }
  }

  private static String argument(Value value) {
    return switch (value) {
      case PortReference ref -> "ref " + ref.node() + (ref.output() == null ? "" : " output " + ref.output());
      case ObservableValue semantic -> closed(semantic.observable());
      default -> stored(value);
    };
  }

  private static String stored(Value value) {
    return switch (value) {
      case Text text -> "literal " + quote(text.value());
      case NumberValue number -> "literal " + decimal(number.value());
      case BooleanValue bool -> "literal " + bool.value();
      case ObservableValue semantic -> "literal " + closed(semantic.observable());
      case Payload payload -> "payload " + quote(payload.resource()) + " checksum "
          + quote(payload.checksum()) + " media " + quote(payload.mediaType());
      case PortReference ignored -> throw new IllegalArgumentException("Cannot store a reference");
    };
  }

  // Observable.xtext parses the integer and fractional parts through separate signed INTs.
  // Shift the decimal point when either part overflows, retaining every digit and the scale.
  private static String decimal(BigDecimal value) {
    String ordinary = value.toString();
    var tokens = LONG_DIGITS.matcher(ordinary);
    while (tokens.find()) {
      if (fitsInt(tokens.group())) continue;
      String digits = value.unscaledValue().abs().toString();
      for (int split = Math.min(10, digits.length()); split >= Math.max(1, digits.length() - 10); split--) {
        String whole = digits.substring(0, split);
        String fraction = digits.substring(split);
        long exponent = (long) fraction.length() - value.scale();
        if (fitsInt(whole) && fitsInt(fraction) && Math.abs(exponent) <= Integer.MAX_VALUE) {
          return (value.signum() < 0 ? "-" : "") + whole
              + (fraction.isEmpty() ? "" : "." + fraction) + (exponent >= 0 ? "E+" : "E") + exponent;
        }
      }
      throw new IllegalArgumentException("Dataflow number exceeds observation grammar precision");
    }
    return ordinary;
  }

  private static boolean fitsInt(String digits) {
    return digits.length() < 10 || (digits.length() == 10 && digits.compareTo("2147483647") <= 0);
  }

  private static String closed(String observable) {
    return "{{ " + observable + " }}";
  }

  private static void optional(StringBuilder out, String keyword, String value) {
    if (value != null) {
      out.append(keyword).append(quote(value));
    }
  }

  private static String quote(String text) {
    return "\"" + Strings.convertToJavaString(text, false)
        .replace("\u0085", "\\u0085").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        + "\"";
  }
}
