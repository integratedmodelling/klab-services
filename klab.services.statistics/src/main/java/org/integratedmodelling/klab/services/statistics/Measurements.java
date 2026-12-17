package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;

import java.sql.*;
import java.util.*;

/** Projections share the inbox transaction. Receipt digests include issuer, producer, epoch and key. */
final class Measurements {
  private Measurements() {}

  static void create(Statement s) throws SQLException {
    if ("H2".equals(s.getConnection().getMetaData().getDatabaseProductName()))
      s.execute("ALTER TABLE usage_inbox ADD CONSTRAINT IF NOT EXISTS usage_digest UNIQUE(digest)");
    else s.execute("CREATE UNIQUE INDEX IF NOT EXISTS usage_digest ON usage_inbox(digest)");
    s.execute("CREATE INDEX IF NOT EXISTS usage_subject ON usage_inbox(issuer,subject_id,occurred_ms)");
    s.execute("""
        CREATE TABLE IF NOT EXISTS usage_geometry (
          geometry_key char(64) PRIMARY KEY, issuer varchar(128) NOT NULL, native_encoding text NOT NULL)
        """);
    String receipt = "receipt char(64) REFERENCES usage_inbox(digest) ON DELETE CASCADE, ";
    s.execute("CREATE TABLE IF NOT EXISTS usage_sample (" + receipt + """
        outcome varchar(32), elapsed_ms bigint, transferred_bytes bigint, PRIMARY KEY(receipt))
        """);
    s.execute("""
        CREATE TABLE IF NOT EXISTS usage_bounds (
          geometry_key char(64) PRIMARY KEY REFERENCES usage_geometry ON DELETE CASCADE,
          crs varchar(128), min_x double precision, max_x double precision,
          min_y double precision, max_y double precision)
        """);
    s.execute("CREATE INDEX IF NOT EXISTS usage_bounds_xy ON usage_bounds(crs,min_x,max_x,min_y,max_y)");
    s.execute("CREATE TABLE IF NOT EXISTS usage_measurement (" + receipt + """
        principal varchar(16), actor varchar(256), automatic boolean, groups_known boolean,
        gaps text, empty_reason varchar(256), PRIMARY KEY(receipt))
        """);
    s.execute("CREATE TABLE IF NOT EXISTS usage_membership (" + receipt + """
        group_id varchar(256), PRIMARY KEY(receipt,group_id))
        """);
    s.execute("CREATE INDEX IF NOT EXISTS usage_group_id ON usage_membership(group_id,receipt)");
    s.execute("CREATE TABLE IF NOT EXISTS usage_observation (" + receipt + """
        observation_id varchar(128), observable text, geometry_key char(64) REFERENCES usage_geometry,
        PRIMARY KEY(receipt,observation_id))
        """);
    s.execute("CREATE INDEX IF NOT EXISTS usage_footprint ON usage_observation(geometry_key,receipt)");
    s.execute("CREATE TABLE IF NOT EXISTS usage_work (" + receipt + """
        ordinal integer, operation varchar(256), meter varchar(32), quantity bigint,
        geometry_key char(64) REFERENCES usage_geometry, modeled_start bigint, modeled_end bigint,
        elapsed_ms bigint, PRIMARY KEY(receipt,ordinal))
        """);
    s.execute("CREATE INDEX IF NOT EXISTS usage_modeled ON usage_work(modeled_start,modeled_end)");
    s.execute("""
        CREATE TABLE IF NOT EXISTS usage_asset (
          receipt char(64), ordinal integer, slot integer, asset_role varchar(16),
          urn text, revision varchar(512), provider varchar(256), PRIMARY KEY(receipt,ordinal,slot),
          FOREIGN KEY(receipt,ordinal) REFERENCES usage_work ON DELETE CASCADE)
        """);
    s.execute("""
        CREATE TABLE IF NOT EXISTS usage_output (
          receipt char(64), ordinal integer, observation_id varchar(128),
          PRIMARY KEY(receipt,ordinal,observation_id),
          FOREIGN KEY(receipt,ordinal) REFERENCES usage_work ON DELETE CASCADE,
          FOREIGN KEY(receipt,observation_id) REFERENCES usage_observation ON DELETE CASCADE)
        """);
  }

  private static void row(PreparedStatement insert, Object... fields) throws SQLException {
    for (int i=0; i<fields.length; i++) insert.setObject(i+1,fields[i]);
    insert.addBatch();
  }

  // Optional envelope index in native coordinates. Never infer a CRS or replace the original shape.
  private static final java.util.regex.Pattern BOX = java.util.regex.Pattern.compile(
      "(?:[,{])bbox=\\[([^\\]]{1,160})\\]");
  private static final java.util.regex.Pattern CRS = java.util.regex.Pattern.compile(
      "(?:[,{])proj=([^,}]{1,128})");

  private static void bounds(PreparedStatement insert,String key,String value) throws SQLException {
    var box = BOX.matcher(value);
    var crs = CRS.matcher(value);
    if (!box.find() || !crs.find()) return;
    var parts = box.group(1).trim().split("\\s+");
    String projection = crs.group(1);
    if (parts.length != 4 || box.find() || crs.find()) return;
    try {
      var b = Arrays.stream(parts).mapToDouble(Double::parseDouble).toArray();
      if (Arrays.stream(b).allMatch(Double::isFinite) && b[0]<=b[1] && b[2]<=b[3])
        row(insert,key,projection,b[0],b[1],b[2],b[3]);
    } catch (NumberFormatException ignored) { /* opaque support */ }
  }

  static void insert(Connection db, String issuer, String receipt, Event event) throws SQLException {
    var m = event.measurement();
    try (var header = db.prepareStatement("INSERT INTO usage_measurement VALUES (?,?,?,?,?,?,?)");
         var groups = db.prepareStatement("INSERT INTO usage_membership VALUES (?,?)");
         var geometry = db.prepareStatement("INSERT INTO usage_geometry VALUES (?,?,?) ON CONFLICT DO NOTHING");
         var bounds = db.prepareStatement("INSERT INTO usage_bounds VALUES (?,?,?,?,?,?) ON CONFLICT DO NOTHING");
         var samples = db.prepareStatement("INSERT INTO usage_sample VALUES (?,?,?,?)");
         var observed = db.prepareStatement("INSERT INTO usage_observation VALUES (?,?,?,?)");
         var work = db.prepareStatement("INSERT INTO usage_work VALUES (?,?,?,?,?,?,?,?,?)");
         var assets = db.prepareStatement("INSERT INTO usage_asset VALUES (?,?,?,?,?,?,?)");
         var outputs = db.prepareStatement("INSERT INTO usage_output VALUES (?,?,?)")) {
      var a = m.authority();
      if (event.sample() != null)
        row(samples,receipt,event.sample().outcome().name(),event.sample().elapsedMs(),event.sample().bytes());
      row(header,receipt,a.principal().name(),a.actor(),a.automatic(),a.groups()!=null,
          String.join(",",m.gaps()),m.emptyReason());
      if (a.groups()!=null) for (var group : a.groups()) row(groups,receipt,group);
      var keys = new HashMap<Integer,String>();
      for (var value : m.geometries()) {
        String key = digest(issuer,"klab-geometry-1",value);
        keys.put(keys.size(),key);
        row(geometry,key,issuer,value);
        bounds(bounds,key,value);
      }
      for (var o : m.observations())
        row(observed,receipt,o.id(),o.observable(),keys.get(o.support()));
      int ordinal = 0;
      for (var w : m.work()) {
        row(work,receipt,ordinal,w.operation(),w.meter().name(),
            w.quantity()==null ? null : Long.valueOf(w.quantity()),keys.get(w.support()),
            w.start(),w.end(),w.elapsedMs());
        int slot = 0;
        for (var asset : w.assets())
          row(assets,receipt,ordinal,slot++,asset.role().name(),asset.urn(),asset.revision(),asset.provider());
        for (var id : w.outputs()) row(outputs,receipt,ordinal,id);
        ordinal++;
      }
      for (var statement : List.of(header,samples,groups,geometry,bounds,observed,work,assets,outputs))
        statement.executeBatch();
    }
  }

  record Total(String dimension,String meter,String quantity,long contributions,long unknown,long incomplete) {}

  /** Filter multivalued links with EXISTS so outputs and memberships cannot multiply usage. */
  static List<Total> totals(Connection db,String issuer,Map<String,String> q) throws SQLException {
    String by = q.getOrDefault("by","project");
    String dimension = switch (by) {
      case "project" -> "i.project_urn";
      case "twin" -> "i.twin_url";
      case "hierarchy" -> "COALESCE(i.parent_url,i.twin_url)";
      case "user" -> "i.subject_id";
      case "group" -> "g.group_id";
      case "asset" -> "a.urn";
      case "geometry" -> "w.geometry_key";
      default -> throw new IllegalArgumentException();
    };
    String join = switch (by) {
      case "group" -> " LEFT JOIN usage_membership g ON g.receipt=i.digest";
      case "asset" -> " LEFT JOIN (SELECT DISTINCT receipt,ordinal,urn FROM usage_asset) a"
          + " ON a.receipt=w.receipt AND a.ordinal=w.ordinal";
      default -> "";
    };
    var args = new ArrayList<Object>();
    args.add(issuer);
    var where = new StringBuilder(" WHERE i.issuer=?");
    if (q.containsKey("bbox") != q.containsKey("crs")) throw new IllegalArgumentException();
    if (q.containsKey("bbox")) {
      var b = Arrays.stream(q.get("bbox").split(",",-1)).mapToDouble(Double::parseDouble).toArray();
      if (b.length!=4 || !Arrays.stream(b).allMatch(Double::isFinite) || b[0]>b[2] || b[1]>b[3])
        throw new IllegalArgumentException();
      where.append(" AND EXISTS (SELECT 1 FROM usage_bounds b WHERE b.geometry_key=w.geometry_key"
          + " AND b.crs=? AND b.min_x<=? AND b.max_x>=? AND b.min_y<=? AND b.max_y>=?)");
      Collections.addAll(args,q.get("crs"),b[2],b[0],b[3],b[1]);
    }
    for (var entry : q.entrySet()) {
      var value = entry.getValue();
      switch (entry.getKey()) {
        case "by","descendants","crs","bbox" -> { continue; }
        case "project" -> where.append(" AND i.project_urn=?");
        case "user" -> where.append(" AND i.subject_id=?");
        case "twin" -> {
          if ("true".equals(q.get("descendants"))) {
            where.append(" AND (i.twin_url=? OR i.parent_url=?)");
            args.add(value);
          } else where.append(" AND i.twin_url=?");
        }
        case "group" -> where.append(" AND EXISTS (SELECT 1 FROM usage_membership x WHERE x.receipt=i.digest AND x.group_id=?)");
        case "asset" -> where.append(" AND EXISTS (SELECT 1 FROM usage_asset x WHERE x.receipt=w.receipt AND x.ordinal=w.ordinal AND x.urn=?)");
        case "geometry" -> where.append(" AND w.geometry_key=?");
        case "from" -> {
          where.append(" AND (w.modeled_end>? OR (w.modeled_start=w.modeled_end AND w.modeled_start=?))");
          args.add(Long.valueOf(value));
          args.add(Long.valueOf(value));
          continue;
        }
        case "to" -> {
          where.append(" AND w.modeled_start<?");
          args.add(Long.valueOf(value));
          continue;
        }
        default -> throw new IllegalArgumentException();
      }
      args.add(value);
    }
    if (q.containsKey("from") && q.containsKey("to")
        && Long.parseLong(q.get("from")) >= Long.parseLong(q.get("to"))) throw new IllegalArgumentException();
    var totals = new ArrayList<Total>();
    try (var query = db.prepareStatement("SELECT " + dimension + """
          ,w.meter,SUM(w.quantity),COUNT(*),COUNT(*)-COUNT(w.quantity),
          SUM(CASE WHEN m.gaps<>'' THEN 1 ELSE 0 END)
          FROM usage_inbox i JOIN usage_work w ON w.receipt=i.digest
          JOIN usage_measurement m ON m.receipt=i.digest
          """ + join + where + " GROUP BY " + dimension + ",w.meter ORDER BY 1,2 LIMIT 1001")) {
      for (int i=0;i<args.size();i++) query.setObject(i+1,args.get(i));
      try (var rows = query.executeQuery()) {
        while (rows.next()) totals.add(new Total(rows.getString(1),rows.getString(2),rows.getString(3),
            rows.getLong(4),rows.getLong(5),rows.getLong(6)));
      }
    }
    return totals;
  }
}
