package org.integratedmodelling.klab.services.statistics;

import static org.integratedmodelling.klab.services.statistics.CreditPolicy.check;

import java.util.*;
import java.util.regex.Pattern;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.geom.prep.*;
import org.locationtech.jts.io.*;

/** Native XY only. A map cell is an intersection cohort, never an allocation of the work. */
final class ReportSpace {
  private static final GeometryFactory FACTORY = new GeometryFactory();
  private static final Pattern PROJ = Pattern.compile("[,{]proj=([^,}]+)");
  private static final Pattern SHAPE = Pattern.compile("[,{]shape=([^,}]+)");
  private static final Pattern BOX = Pattern.compile("[,{]bbox=\\[([^\\]]+)\\]");
  record Grid(String crs, List<Double> extent, int columns, int rows) {}
  record Match(boolean known,boolean selected,List<String> cells) {}
  private final List<PreparedGeometry> areas = new ArrayList<>();
  private final Map<String,Match> cache = new HashMap<>();
  final Grid grid;
  private final double left,bottom,dx,dy;

  ReportSpace(String crs,List<String> regions,List<Double> extent) {
    if (crs==null) crs="EPSG:4326";
    check(crs.matches("[A-Za-z0-9._:-]{1,128}"),"Invalid CRS");
    if (extent==null) {
      check(crs.equals("EPSG:4326"),"Specify an extent in native coordinates");
      extent=List.of(-180d,-90d,180d,90d);
    }
    check(extent.size()==4 && extent.stream().allMatch(v->v!=null && Double.isFinite(v)),"Use west,south,east,north");
    grid=new Grid(crs,List.copyOf(extent),36,18);
    left=extent.get(0);
    bottom=extent.get(1);
    dx=(extent.get(2)-left)/grid.columns;
    dy=(extent.get(3)-bottom)/grid.rows;
    check(Double.isFinite(dx) && Double.isFinite(dy) && dx>0 && dy>0,"Invalid map extent");
    if (regions!=null) {
      check(regions.size()<=16,"Select at most 16 regions");
      for (var region : regions) {
        var g=geometry(region);
        check(g!=null && g.getDimension()==2,"Use valid polygon or multipolygon WKT");
        areas.add(PreparedGeometryFactory.prepare(g));
      }
    }
  }

  private static Geometry geometry(String wkt) {
    if (wkt==null || wkt.length()>131072 ||
        !wkt.matches("(?is)(MULTI)?(POINT|LINESTRING|POLYGON)\\s*\\([\\d.,+\\-()eE\\s]+\\)")) return null;
    try {
      var g=new WKTReader(FACTORY).read(wkt);
      if (g.isEmpty() || !g.isValid()) return null;
      for (var point:g.getCoordinates()) if (!Double.isFinite(point.x) || !Double.isFinite(point.y)) return null;
      return g;
    } catch (ParseException | RuntimeException invalid) { return null; }
  }

  private static String field(Pattern p,String text) {
    var matcher=p.matcher(text);
    if (!matcher.find()) return null;
    String value=matcher.group(1);
    return matcher.find() ? null : value;
  }

  private Geometry parse(String text) {
    if (text==null || !grid.crs.equals(field(PROJ,text))) return null;
    String shape=field(SHAPE,text);
    if (shape!=null) {
      if (shape.startsWith(grid.crs+" ")) shape=shape.substring(grid.crs.length()+1);
      return geometry(shape.replace("&comma;",",").strip());
    }
    if (text.contains("shape=")) return null;
    var box=field(BOX,text);
    if (box==null) return null;
    try {
      var b=Arrays.stream(box.trim().split("\\s+")).mapToDouble(Double::parseDouble).toArray();
      if (b.length!=4 || !Arrays.stream(b).allMatch(Double::isFinite) || b[0]>b[1] || b[2]>b[3]) return null;
      return FACTORY.toGeometry(new Envelope(b[0],b[1],b[2],b[3]));
    } catch (NumberFormatException invalid) { return null; }
  }

  Match match(String text) {
    if (cache.size()>=256) cache.clear();
    return cache.computeIfAbsent(text,this::locate);
  }

  private Match locate(String text) {
    var shape=parse(text);
    if (shape==null) return new Match(false,areas.isEmpty(),List.of());
    if (!areas.isEmpty() && areas.stream().noneMatch(a->a.intersects(shape)))
      return new Match(true,false,List.of());
    var cells=new ArrayList<String>();
    var e=shape.getEnvelopeInternal();
    var prepared=PreparedGeometryFactory.prepare(shape);
    int x0=Math.max(0,(int)Math.floor((e.getMinX()-left)/dx));
    int y0=Math.max(0,(int)Math.floor((e.getMinY()-bottom)/dy));
    int x1=Math.min(grid.columns-1,(int)Math.floor((e.getMaxX()-left)/dx));
    int y1=Math.min(grid.rows-1,(int)Math.floor((e.getMaxY()-bottom)/dy));
    for (int y=y0;y<=y1;y++) for (int x=x0;x<=x1;x++) {
      var cell=FACTORY.toGeometry(new Envelope(left+x*dx,left+(x+1)*dx,bottom+y*dy,bottom+(y+1)*dy));
      if (prepared.intersects(cell) && (shape.getDimension()!=2 || !shape.touches(cell)))
        cells.add(x+","+y);
    }
    return new Match(true,true,List.copyOf(cells));
  }
}
