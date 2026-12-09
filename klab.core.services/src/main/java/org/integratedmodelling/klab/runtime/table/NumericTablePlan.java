package org.integratedmodelling.klab.runtime.table;

import org.integratedmodelling.common.services.client.engine.TableModel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult.Header;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;

/** Compiles numeric snapshots with a common binning operand and independently valid count operands. */
final class NumericTablePlan {
  static final int MAX_CELLS = 16_384;
  static final int MAX_DEPTH = TableModel.MAX_DEPTH;
  static final Range ALL = new Range(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, true);

  record Range(double low, double high, boolean missing) {
    Range intersect(Range other) {
      return new Range(Math.max(low, other.low), Math.min(high, other.high), missing && other.missing);
    }
  }

  record Member(String key, String title, Range range, boolean total) {
    Header header(List<Header> children) {
      return new Header(key, title, "", total, children.isEmpty() ? 1 : children.size(), children);
    }
  }

  record ZoneAxis(String name, int port, boolean centre, boolean allowOverlap, boolean outside) {}
  record Axis(List<Member> members, Range domain, boolean implicit, double[] cuts, ZoneAxis zones) {}
  enum Margin { NONE, ROW, COLUMN }
  enum Reduction { COUNT, AREA, MEAN }
  record Measure(int source, Margin margin, Reduction reduction, String unit, boolean areaWeight) {
    Measure share(Margin margin) { return new Measure(source, margin, reduction, "%", areaWeight); }
  }
  record Field(String id, String title, String subtitle, Measure measure, Layout child) {}
  record Layout(String title, String subtitle, Axis rows, Axis columns, List<Field> fields, int size) {}

  final int binSource;
  final int support;
  final Set<Integer> objectPorts;
  final boolean spatial;
  final boolean initialization;
  final Layout root;
  final double[] cuts;

  NumericTablePlan(KimSymbolDefinition definition, TableModel model) {
    if (!"table".equals(definition.getDefineClass())) throw error("definition", "expected define table");
    var spec = map(definition.getValue(), "table");
    keys(spec, "table", "version", "inputs", "support", "dimensions", "measures", "time", "refresh",
        "title", "subtitle", "rows", "columns", "cells", "totals");
    if (!(spec.get("version") instanceof Number version) || version.doubleValue() != 1)
      throw error("version", "expected 1");
    var time = map(spec.containsKey("time") ? spec.get("time") : Map.of(), "time");
    keys(time, "time", "mode", "at");
    if (!string(time, "mode", "snapshot").equals("snapshot"))
      throw error("time.mode", "only snapshot is implemented");
    String at = string(time, "at", "focus");
    if (!(at.equals("init") || at.equals("focus"))) throw error("time.at", "expected init or focus");
    initialization = at.equals("init");
    if (!string(spec, "refresh", "on_request").equals("on_request"))
      throw error("refresh", "only on_request is implemented");
    var compiler = new Compiler(model, spec);
    root = compiler.layout(spec, definition.getName(), "table", 0);
    binSource = compiler.binSource;
    support = spec.containsKey("support") ? compiler.source(spec, "support", "support") : -1;
    objectPorts = Set.copyOf(compiler.objectPorts);
    if (support >= 0 && (objectPorts.contains(support) || binSource >= 0 && support != binSource))
      throw error("support", "expected the numeric binning input when bins are used");
    spatial = !objectPorts.isEmpty() || compiler.measures.values().stream()
        .anyMatch(m -> m.reduction() != Reduction.COUNT);
    cuts = compiler.usedCuts.stream().mapToDouble(Double::doubleValue).toArray();
  }

  private static final class Compiler {
    final Map<String, Integer> sources = new HashMap<>();
    int binSource = -1;
    final Set<Integer> objectPorts = new HashSet<>();
    final Map<String, Dimension> dimensions = new HashMap<>();
    final Map<String, Measure> measures = new HashMap<>();
    final TreeSet<Double> usedCuts = new TreeSet<>();

    Compiler(TableModel model, Map<?, ?> spec) {
      for (int i = 0; i < model.ports().size(); i++)
        for (String alias : model.ports().get(i).aliases()) sources.put(alias, i);
      var dims = map(spec.containsKey("dimensions") ? spec.get("dimensions") : Map.of(), "dimensions");
      for (var entry : dims.entrySet()) {
        String name = name(entry.getKey(), "dimensions");
        if (!model.usesDimension(name)) continue;
        dimensions.put(name, dimension(name, map(entry.getValue(), "dimensions." + name)));
      }
      var defs = map(spec.get("measures"), "measures");
      for (var entry : defs.entrySet()) {
        String name = name(entry.getKey(), "measures");
        if (!model.usesMeasure(name)) continue;
        var measure = map(entry.getValue(), "measures." + name);
        String op = string(measure, "op", null);
        String path = "measures." + name;
        switch (op) {
          case "count" -> {
            keys(measure, path, "op", "source");
            measures.put(name, new Measure(measure.containsKey("source") ? source(measure, "source", path) : -1,
                Margin.NONE, Reduction.COUNT, "1", false));
          }
          case "area" -> {
            keys(measure, path, "op", "unit");
            measures.put(name, new Measure(-1, Margin.NONE, Reduction.AREA,
                string(measure, "unit", "m2"), false));
          }
          case "mean" -> {
            keys(measure, path, "op", "source", "weight", "unit");
            String weight = choice(measure, "weight", path, "area", "sample");
            measures.put(name, new Measure(source(measure, "source", path), Margin.NONE, Reduction.MEAN,
                string(measure, "unit", ""), weight.equals("area")));
          }
          case "share" -> {}
          default -> throw error(path, "unsupported reduction " + op);
        }
      }
      for (var entry : defs.entrySet()) {
        String name = name(entry.getKey(), "measures");
        if (!model.usesMeasure(name) || measures.containsKey(name)) continue;
        var measure = map(entry.getValue(), "measures." + name);
        keys(measure, "measures." + name, "op", "of", "over");
        var base = measures.get(string(measure, "of", null));
        if (base == null || base.margin != Margin.NONE || base.reduction == Reduction.MEAN)
          throw error("measures." + name, "share requires a count or area measure");
        var margin = switch (string(measure, "over", null)) {
          case "row" -> Margin.ROW;
          case "column" -> Margin.COLUMN;
          default -> throw error("measures." + name, "expected row or column marginal");
        };
        measures.put(name, base.share(margin));
      }
      if (objectPorts.contains(binSource)
          || measures.values().stream().anyMatch(m -> objectPorts.contains(m.source())))
        throw error("inputs", "an object collection cannot supply numeric values");
    }

    private Dimension dimension(String name, Map<?, ?> spec) {
      String path = "dimensions." + name;
      if (spec.containsKey("objects")) {
        keys(spec, path, "objects", "membership", "overlap", "outside");
        int port = source(spec, "objects", path);
        objectPorts.add(port);
        var zones = new ZoneAxis(name, port,
            choice(spec, "membership", path, "centre", "fraction").equals("centre"),
            choice(spec, "overlap", path, "error", "all").equals("all"),
            choice(spec, "outside", path, "drop", "bucket").equals("bucket"));
        return new Dimension(new double[0], new Axis(List.of(), ALL, false, new double[0], zones));
      }
      keys(spec, path, "bins", "cuts", "labels", "missing");
      var source = sources.get(spec.get("bins"));
      if (source == null) throw error(path, "expected a numeric bins operand");
      if (binSource >= 0 && binSource != source)
        throw error(path, "cross-classification of different bin operands requires the general reducer");
      binSource = source;
      var bounds = list(spec.get("cuts"), path + ".cuts");
      if (bounds.size() >= MAX_CELLS) throw error(path, "bin budget exceeded");
      double[] cuts = new double[bounds.size()];
      for (int i = 0; i < cuts.length; i++) {
        if (!(bounds.get(i) instanceof Number number) || !Double.isFinite(number.doubleValue()))
          throw error(path, "cuts must be finite numbers");
        cuts[i] = number.doubleValue() == 0 ? 0 : number.doubleValue();
        if (i > 0 && cuts[i] <= cuts[i - 1]) throw error(path, "cuts must increase strictly");
      }
      List<?> labels = spec.containsKey("labels") ? list(spec.get("labels"), path + ".labels") : null;
      if (labels != null && labels.size() != cuts.length + 1) throw error(path, "expected one label per bin");
      var members = new ArrayList<Member>();
      for (int i = 0; i <= cuts.length; i++) {
        double low = i == 0 ? Double.NEGATIVE_INFINITY : cuts[i - 1];
        double high = i == cuts.length ? Double.POSITIVE_INFINITY : cuts[i];
        String title = labels == null ? "[" + low + ", " + high + ")" : text(labels.get(i), path + ".labels");
        members.add(new Member(name + "/" + i, title, new Range(low, high, false), false));
      }
      String policy = string(spec, "missing", "drop");
      if (!(policy.equals("drop") || policy.equals("bucket"))) throw error(path, "unknown missing policy");
      boolean missing = policy.equals("bucket");
      if (missing) members.add(new Member(name + "/missing", "Missing", new Range(0, 0, true), false));
      return new Dimension(cuts,
          new Axis(List.copyOf(members), new Range(ALL.low, ALL.high, missing), false, cuts, null));
    }

    int source(Map<?, ?> spec, String key, String path) {
      var source = sources.get(spec.get(key));
      if (source == null) throw error(path + "." + key, "expected a declared input alias");
      return source;
    }

    Layout layout(Map<?, ?> spec, String defaultTitle, String path, int depth) {
      if (depth > MAX_DEPTH) throw error(path, "table depth exceeds " + MAX_DEPTH);
      if (depth > 0) keys(spec, path, "title", "subtitle", "rows", "columns", "cells", "totals");
      var totals = list(spec.containsKey("totals") ? spec.get("totals") : List.of(), path + ".totals");
      var totalAxes = new HashSet<String>();
      for (var item : totals) {
        String axis = text(item, path + ".totals");
        if (!(axis.equals("rows") || axis.equals("columns")) || !totalAxes.add(axis))
          throw error(path + ".totals", "expected distinct axes");
      }
      var rows = axis(spec, "rows", path, totalAxes);
      var columns = axis(spec, "columns", path, totalAxes);
      var fields = new ArrayList<Field>();
      var ids = new HashSet<String>();
      long size = 0;
      for (var item : list(spec.get("cells"), path + ".cells")) {
        var field = map(item, path + ".cells");
        String id = string(field, "id", null);
        String where = path + ".cells." + id;
        keys(field, where, "id", "value", "table", "title", "subtitle");
        if (id.isBlank() || !ids.add(id) || field.containsKey("table") == field.containsKey("value"))
          throw error(where, "expected a unique field ID and exactly one of value or table");
        String title = string(field, "title", id);
        Layout child = null;
        Measure measure = null;
        if (field.containsKey("table")) {
          child = layout(map(field.get("table"), where), title, where + ".table", depth + 1);
        } else {
          measure = measures.get(string(field, "value", null));
          if (measure == null) throw error(where, "unknown measure " + field.get("value"));
        }
        size += (long) rows.members.size() * columns.members.size() * (1 + (child == null ? 0 : child.size));
        if (size > MAX_CELLS) throw error(where, "result exceeds " + MAX_CELLS + " logical cells");
        String unit = measure == null ? "" : measure.unit;
        fields.add(new Field(id, caption(title, unit, where),
            caption(string(field, "subtitle", ""), unit, where), measure, child));
      }
      if (fields.isEmpty()) throw error(path + ".cells", "expected at least one field");
      return new Layout(caption(string(spec, "title", defaultTitle), "", path),
          caption(string(spec, "subtitle", ""), "", path), rows, columns, List.copyOf(fields), (int) size);
    }

    private Axis axis(Map<?, ?> spec, String key, String path, Set<String> totals) {
      var names = list(spec.containsKey(key) ? spec.get(key) : List.of(), path + "." + key);
      if (names.isEmpty()) {
        if (totals.contains(key)) throw error(path + ".totals", "a total requires an explicit " + key + " dimension");
        return new Axis(List.of(new Member("", "", ALL, false)), ALL, true, new double[0], null);
      }
      if (names.size() != 1) throw error(path + "." + key, "this increment supports one bin dimension per axis");
      String name = text(names.getFirst(), path + "." + key);
      var dimension = dimensions.get(name);
      if (dimension == null) throw error(path + "." + key, "unknown bin dimension " + name);
      Arrays.stream(dimension.cuts).forEach(usedCuts::add);
      var axis = dimension.axis;
      if (!totals.contains(key)) return axis;
      var members = new ArrayList<>(axis.members);
      members.add(new Member(name + "/all", "All", axis.domain, true));
      return new Axis(List.copyOf(members), axis.domain, false, axis.cuts, axis.zones);
    }
  }

  private record Dimension(double[] cuts, Axis axis) {}

  private static String caption(String text, String unit, String path) {
    String resolved = unit.isEmpty() ? text : text.replace("{unit}", unit);
    if (resolved.contains("{") || resolved.contains("}")) throw error(path, "unsupported caption placeholder");
    return resolved;
  }

  private static IllegalArgumentException error(String path, String message) {
    return new IllegalArgumentException(path + ": " + message);
  }

  private static Map<?, ?> map(Object value, String path) {
    if (!(value instanceof Map<?, ?> map)) throw error(path, "expected a map");
    return map;
  }

  private static List<?> list(Object value, String path) {
    if (!(value instanceof List<?> list)) throw error(path, "expected a list");
    return list;
  }

  private static String string(Map<?, ?> map, String key, String fallback) {
    if (!map.containsKey(key) && fallback != null) return fallback;
    return text(map.get(key), key);
  }

  private static String choice(Map<?, ?> map, String key, String path, String first, String second) {
    var value = string(map, key, null);
    if (!(value.equals(first) || value.equals(second)))
      throw error(path + "." + key, "expected " + first + " or " + second);
    return value;
  }

  private static String text(Object value, String path) {
    if (!(value instanceof String text)) throw error(path, "expected text");
    return text;
  }

  private static String name(Object value, String path) {
    String name = text(value, path);
    if (name.isBlank()) throw error(path, "expected a nonblank name");
    return name;
  }

  private static void keys(Map<?, ?> map, String path, String... allowed) {
    var supported = Set.of(allowed);
    for (var key : map.keySet())
      if (!supported.contains(key)) throw error(path + "." + key, "unsupported table clause");
  }
}
