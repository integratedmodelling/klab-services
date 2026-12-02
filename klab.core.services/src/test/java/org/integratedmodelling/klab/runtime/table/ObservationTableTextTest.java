package org.integratedmodelling.klab.runtime.table;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult.*;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.junit.jupiter.api.Test;

class ObservationTableTextTest {
  private Header leaf(String key, String title, String subtitle) {
    return new Header(key, title, subtitle, false, 1, List.of());
  }

  @Test void markdownAndCsvKeepCaptionsStatusExactIntegersAndParentCoordinates() {
    var implicit = leaf("", "", "");
    var child = new View("Breakdown", "", List.of(implicit), List.of(leaf("p", "Share", "%")),
        List.of(new Cell(0, 0, "p", new Scalar(Status.UNDEFINED, "%", null, null, 2, 0), null)));
    String id = "n,\"q\"\n";
    var columns = List.of(new Header("g", "Group", "", false, 1, List.of(leaf(id, "Count", ""))),
        leaf("detail", "Detail", ""));
    var cells = new ArrayList<>(List.of(new Cell(0, 0, id,
        new Scalar(Status.VALUE, "1", 9007199254740993L, null, 9007199254740993L, 9007199254740993L), null),
        new Cell(0, 1, "detail", null, child)));
    var root = new View("Read | <tag>", "Snapshot", List.of(leaf("r/1", "One", "north\nbound")), columns, cells);
    cells.clear();
    var result = new ObservationTableResult(1, "reports.test", "twin", 7, "r1",
        StorageScan.Slice.of(Scheduler.Event.initialization()), 9007199254740993L, 9007199254740993L, root);
    assertEquals("""
        ### Read \\| &lt;tag&gt;

        Snapshot

        | | Group / Count | Detail |
        | --- | --- | --- |
        | One<br>north<br>bound | 9007199254740993 | Detail 1 |

        ### Detail 1 (One<br>north<br>bound / Detail) — Breakdown

        | | Share<br>% |
        | --- | --- |
        |  | Undefined |""", ObservationTableText.markdown(result));
    assertEquals("parent,row,column,field,value,unit,status,eligible,valid\r\n"
        + ",/r~11,\"/g/n,\"\"q\"\"\n\",\"n,\"\"q\"\"\n\",9007199254740993,1,VALUE,9007199254740993,9007199254740993\r\n"
        + "/rows/~1r~011/columns/~1detail,/,/p,p,,%,UNDEFINED,2,0\r\n",
        ObservationTableText.csv(result));
  }

  @Test void malformedSpansCoordinatesAndPayloadsCannotReachARenderer() {
    var head = leaf("a", "A", "");
    assertThrows(IllegalArgumentException.class, () -> new Header("g", "G", "", false, 2, List.of(head)));
    assertThrows(IllegalArgumentException.class, () -> new Cell(0, 0, "a", null, null));
    assertThrows(IllegalArgumentException.class, () -> new Scalar(Status.EMPTY, "1", 0L, null, 0, 0));
    var zero = new Scalar(Status.VALUE, "1", 0L, null, 1, 0);
    assertThrows(IllegalArgumentException.class, () -> new View("v", "", List.of(head), List.of(head),
        List.of(new Cell(0, 1, "a", zero, null))));
    assertThrows(IllegalArgumentException.class, () -> new View("v", "", List.of(head), List.of(head), List.of()));
  }
}
