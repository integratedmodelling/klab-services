package org.integratedmodelling.klab.runtime.table;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult.*;

/** Two text projections of the same captured result. Neither requires a live context. */
public final class ObservationTableText {
  private ObservationTableText() {}

  private record Leaf(String key, String caption) {}
  private record Detail(int number, String caption, View view) {}

  public static String markdown(ObservationTableResult result) {
    var out = new StringBuilder();
    var percent = new DecimalFormat("0.0#", DecimalFormatSymbols.getInstance(Locale.ROOT));
    markdown(result.root(), out, new ArrayList<>(), "", percent);
    return out.toString().stripTrailing();
  }

  private static void markdown(View view, StringBuilder out, List<Detail> pending, String heading,
                               DecimalFormat percent) {
    String title = escape(view.title());
    out.append("### ").append(heading).append(title).append("\n\n");
    if (!view.subtitle().isEmpty()) out.append(escape(view.subtitle())).append("\n\n");
    if (view.rows().stream().anyMatch(Header::nonAdditive)
        || view.columns().stream().anyMatch(Header::nonAdditive))
      out.append("Overlapping members can contribute to more than one group. Totals use their union.\n\n");
    var rows = leaves(view.rows());
    var columns = leaves(view.columns());
    out.append("| |");
    for (var col : columns) out.append(' ').append(col.caption()).append(" |");
    out.append("\n| --- |").append(" --- |".repeat(columns.size())).append('\n');
    // Version 1 emits the bounded rectangle in row-major order, including empty cells.
    int firstChild = pending.size();
    for (int r = 0; r < rows.size(); r++) {
      out.append("| ").append(rows.get(r).caption()).append(" |");
      for (int c = 0; c < columns.size(); c++) {
        var cell = view.cells().get(r * columns.size() + c);
        if (cell.table() != null) {
          int id = pending.size() + 1;
          String where = rows.get(r).caption() + " / " + columns.get(c).caption();
          pending.add(new Detail(id, where, cell.table()));
          out.append(" Detail ").append(id).append(" |");
        } else {
          var s = cell.scalar();
          String value = switch (s.status()) {
            case VALUE -> "%".equals(s.unit()) && s.realValue() != null
                ? percent.format(s.realValue()) + "%" : value(s);
            case EMPTY -> "Empty";
            case NO_DATA -> "No data";
            case UNDEFINED -> "Undefined";
          };
          out.append(' ').append(value).append(" |");
        }
      }
      out.append('\n');
    }
    int lastChild = pending.size();
    for (int i = firstChild; i < lastChild; i++) {
      var child = pending.get(i);
      out.append('\n');
      markdown(child.view(), out, pending, "Detail " + child.number() + " (" + child.caption() + ") — ", percent);
    }
  }

  private static String value(Scalar scalar) {
    if (scalar.integerValue() != null) return scalar.integerValue().toString();
    return scalar.realValue() == null ? "" : scalar.realValue().toString();
  }

  public static String csv(ObservationTableResult result) {
    var out = new StringBuilder("parent,row,column,field,value,unit,status,eligible,valid\r\n");
    csv(result.root(), "", out);
    return out.toString();
  }

  private static void csv(View view, String parent, StringBuilder out) {
    var rows = leaves(view.rows());
    var columns = leaves(view.columns());
    for (var cell : view.cells()) {
      String row = rows.get(cell.row()).key();
      String column = columns.get(cell.column()).key();
      if (cell.table() != null) {
        csv(cell.table(), parent + "/rows/" + pointerToken(row) + "/columns/" + pointerToken(column), out);
      } else {
        var s = cell.scalar();
        var fields = List.of(parent, row, column, cell.field(), value(s), s.unit(), s.status().name(),
            Long.toString(s.eligible()), Long.toString(s.valid()));
        for (int i = 0; i < fields.size(); i++) {
          if (i > 0) out.append(',');
          String field = fields.get(i);
          if (field.indexOf('"') >= 0 || field.indexOf(',') >= 0 || field.indexOf('\r') >= 0 || field.indexOf('\n') >= 0)
            out.append('"').append(field.replace("\"", "\"\"")).append('"');
          else out.append(field);
        }
        out.append("\r\n");
      }
    }
  }

  private static List<Leaf> leaves(List<Header> headers) {
    var result = new ArrayList<Leaf>();
    for (var header : headers) flatten(header, "", "", result);
    return result;
  }

  private static void flatten(Header header, String key, String caption, List<Leaf> leaves) {
    key += "/" + pointerToken(header.key());
    String label = escape(header.title());
    if (!header.subtitle().isEmpty()) label += "<br>" + escape(header.subtitle());
    if (!label.isEmpty()) caption += (caption.isEmpty() ? "" : " / ") + label;
    if (header.children().isEmpty()) leaves.add(new Leaf(key, caption));
    else for (var child : header.children()) flatten(child, key, caption, leaves);
  }

  private static String pointerToken(String key) {
    return key.replace("~", "~0").replace("/", "~1");
  }

  private static String escape(String text) {
    var out = new StringBuilder();
    for (char ch : text.replace("\r\n", "\n").replace('\r', '\n').toCharArray()) {
      switch (ch) {
        case '\n' -> out.append("<br>");
        case '&' -> out.append("&amp;");
        case '<' -> out.append("&lt;");
        case '>' -> out.append("&gt;");
        case '\\', '|', '*', '_', '`', '[', ']', '~', '#', '!', '-', '+' -> out.append('\\').append(ch);
        default -> out.append(ch);
      }
    }
    return out.toString();
  }
}
