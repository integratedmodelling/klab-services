package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;

/** Each successful insert is independently committed before it can be acknowledged. */
final class UsageInbox {
  @FunctionalInterface interface Connections { Connection open() throws SQLException; }
  private final Connections connections;
  private static final ObjectMapper JSON = new ObjectMapper();
  final CreditLedger ledger;
  final IncidentReports incidents;
  final HubReports hub;

  UsageReports reports(String issuer,UsageReports.Query query,String identity) throws SQLException {
    var report=new UsageReports(connections,issuer,query,identity);
    if (identity.startsWith("spatial/")) {
      try (var db=connections.open()) { IncidentReports.audit(db,issuer,identity,"spatial report"); }
    }
    return report;
  }

  String support(String issuer,String actor,String geometry) throws SQLException {
    if (!actor.startsWith("spatial/")) throw new SecurityException();
    try (var db=connections.open(); var s=db.prepareStatement(
        "SELECT native_encoding FROM usage_geometry WHERE issuer=? AND geometry_key=?")) {
      IncidentReports.audit(db,issuer,actor,"geometry/"+geometry);
      s.setString(1,issuer);
      s.setString(2,geometry);
      try (var rows=s.executeQuery()) {
        if (!rows.next()) throw new CreditLedger.Missing();
        return rows.getString(1);
      }
    }
  }

  UsageInbox(Connections connections) throws SQLException {
    this.connections = connections;
    ledger = new CreditLedger(connections);
    incidents = new IncidentReports(connections);
    hub = new HubReports(connections);
    try (var db = connections.open(); var s = db.createStatement()) {
      s.execute("""
          CREATE TABLE IF NOT EXISTS usage_inbox (
            issuer varchar(128) NOT NULL, producer varchar(128) NOT NULL, epoch varchar(128) NOT NULL,
            kind varchar(16) NOT NULL, source_id varchar(128) NOT NULL, digest char(64) NOT NULL,
            occurred_ms bigint NOT NULL, received_ms bigint NOT NULL, twin_url varchar(1024) NOT NULL,
            project_urn varchar(512), project_revision varchar(256), template_id varchar(256),
            parent_url varchar(1024), subject_id varchar(256), operation varchar(256) NOT NULL,
            fingerprint char(64), payload text NOT NULL,
            PRIMARY KEY (issuer, producer, epoch, kind, source_id))
          """);
      for (String column : List.of("twin_url", "project_urn", "parent_url", "fingerprint"))
        s.execute("CREATE INDEX IF NOT EXISTS usage_" + column
            + " ON usage_inbox (issuer, " + column + ", occurred_ms)");
      Measurements.create(s);
      CreditLedger.create(s);
      IncidentReports.create(s);
      HubReports.create(s);
    }
  }

  private static void bind(PreparedStatement sql, Producer source, Item item) throws SQLException {
    sql.setString(1, source.issuer());
    sql.setString(2, source.runtime());
    sql.setString(3, source.epoch());
    sql.setString(4, item.kind().name());
    sql.setString(5, item.id());
  }

  Reply receive(Producer source, List<Event> events, List<Item> items) throws SQLException {
    List<Ack> results = new ArrayList<>();
    try (var db = connections.open();
         var find = db.prepareStatement("""
             SELECT digest FROM usage_inbox
             WHERE issuer=? AND producer=? AND epoch=? AND kind=? AND source_id=?
             """);
         var insert = db.prepareStatement("""
             INSERT INTO usage_inbox (issuer,producer,epoch,kind,source_id,digest,occurred_ms,
             received_ms,twin_url,project_urn,project_revision,template_id,parent_url,subject_id,
             operation,fingerprint,payload) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
             """)) {
      db.setAutoCommit(false);
      int count = events == null ? items.size() : events.size();
      for (int i = 0; i < count; i++) {
        Event event = events == null ? null : events.get(i);
        if (events != null && (event == null || !event.valid())) {
          results.add(new Ack(null, Status.INVALID));
          continue;
        }
        var item = event == null ? items.get(i) : event.item(source);
        if (item == null || item.kind() == null || !key(item.id()) || item.digest() == null
            || !item.digest().matches("[0-9a-f]{64}")) {
          results.add(new Ack(null, Status.INVALID));
          continue;
        }
        try {
          if (event != null) {
            bind(insert, source, item);
            insert.setString(6, item.digest());
            insert.setLong(7, event.at());
            insert.setLong(8, System.currentTimeMillis());
            insert.setString(9, event.twin().url());
            insert.setString(10, event.twin().project());
            insert.setString(11, event.twin().revision());
            insert.setString(12, event.twin().template());
            insert.setString(13, event.twin().parentUrl());
            insert.setString(14, event.subject());
            insert.setString(15, event.operation());
            insert.setString(16, event.fault() == null ? null : event.fault().fingerprint());
            insert.setString(17, JSON.writeValueAsString(event));
            try {
              insert.executeUpdate();
            } catch (SQLException conflict) {
              db.rollback();
              if (!"23505".equals(conflict.getSQLState())) throw conflict;
              event = null;
            }
            if (event != null) {
              if (event.measurement() != null)
                Measurements.insert(db,source.issuer(),item.digest(),event);
              if (event.kind()==Kind.COMMIT) CreditLedger.enqueue(db,source.issuer(),item.digest());
              if (event.kind()==Kind.INCIDENT) IncidentReports.index(db,item.digest(),event.fault());
              db.commit();
              results.add(new Ack(item, Status.ACCEPTED));
              continue;
            }
          }
          bind(find, source, item);
          try (var rows = find.executeQuery()) {
            results.add(new Ack(item, !rows.next() ? Status.MISSING
                : item.digest().equals(rows.getString(1)) ? Status.DUPLICATE : Status.CONFLICT));
          }
          db.commit();
        } catch (SQLException | java.io.IOException failure) {
          db.rollback();
          results.add(new Ack(item, Status.RETRY));
        }
      }
    }
    return new Reply(VERSION, source, results);
  }

  List<Measurements.Total> totals(String issuer,java.util.Map<String,String> q) throws SQLException {
    try (var db = connections.open()) { return Measurements.totals(db,issuer,q); }
  }

  record Counts(String dimension, long commits, long incidents, long lastReceivedMs) {}

  /** One row belongs to one executing twin. INHERITS currently supports one template base. */
  List<Counts> counts(String issuer, String by, String twin, String project, boolean descendants)
      throws SQLException {
    String dimension = switch (by) {
      case "twin" -> "twin_url";
      case "hierarchy" -> "COALESCE(parent_url,twin_url)";
      case "project" -> "project_urn";
      case "producer" -> "producer";
      default -> throw new IllegalArgumentException();
    };
    String filter = " WHERE issuer=?"
        + (project == null ? "" : " AND project_urn=?")
        + (twin == null ? "" : descendants ? " AND (twin_url=? OR parent_url=?)" : " AND twin_url=?");
    try (var db = connections.open(); var query = db.prepareStatement(
        "SELECT " + dimension + ",SUM(CASE WHEN kind='COMMIT' THEN 1 ELSE 0 END),"
        + "SUM(CASE WHEN kind='INCIDENT' THEN 1 ELSE 0 END),MAX(received_ms) FROM usage_inbox"
        + filter + " GROUP BY " + dimension + " ORDER BY 1 LIMIT 1001")) {
      int pos = 1;
      query.setString(pos++, issuer);
      if (project != null) query.setString(pos++, project);
      if (twin != null) {
        query.setString(pos++, twin);
        if (descendants) query.setString(pos, twin);
      }
      try (var rows = query.executeQuery()) {
        var result = new ArrayList<Counts>();
        while (rows.next())
          result.add(new Counts(rows.getString(1), rows.getLong(2), rows.getLong(3), rows.getLong(4)));
        return result;
      }
    }
  }
}
