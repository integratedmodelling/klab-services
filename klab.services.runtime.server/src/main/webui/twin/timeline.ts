export interface Period { start: number; end: number }
export interface TimelineEntry extends Period {
  id: string;
  type?: string;
  name?: string;
  changes: number;
  observation?: string;
  activity?: string;
  revision?: string;
}
export interface TwinHistory { start: number | null; end: number | null; events: TimelineEntry[] }
export interface TimeSelection extends Period {
  kind: "time";
  event?: string;
  revision?: string;
  observation?: string;
  activity?: string;
}
export type TwinSelection = TimeSelection | { kind: "focus"; id: string | null }
  | { kind: "display"; id: string; visible: boolean } | { kind: "observable"; urn: string }
  | { kind: "location"; lat: number; lon: number } | null;
export interface ExplorerParts {
  map?: boolean; timeline?: boolean; panel?: boolean; composer?: boolean;
  observer?: boolean; maptools?: boolean; graphs?: boolean; searchoptions?: boolean;
  zoom?: boolean; resizable?: boolean; collapsed?: boolean;
}

export function selectEntry(entry: TimelineEntry): TimeSelection {
  const { start, end, observation, activity, revision } = entry;
  return { kind: "time", start, end, event: entry.id,
    ...(observation && { observation }), ...(activity && { activity }), ...(revision && { revision }) };
}

export function typeLabel(type?: string) {
  return type?.split(":").pop()?.replace(/([a-z])([A-Z])/g, "$1 $2").replace(/_/g, " ") || "Time slices";
}
export function eventLabel(entry: TimelineEntry) {
  return entry.name || (entry.type ? typeLabel(entry.type) : "Time slice");
}

const date = new Intl.DateTimeFormat(undefined, { timeZone: "UTC", day: "numeric", month: "short", year: "numeric" });
const shortDate = new Intl.DateTimeFormat(undefined, { timeZone: "UTC", day: "numeric", month: "short" });
const time = new Intl.DateTimeFormat(undefined, { timeZone: "UTC", hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23" });
function clockLabel(instant: number) {
  const ms = new Date(instant).getUTCMilliseconds();
  return time.format(instant) + (ms ? "." + String(ms).padStart(3, "0") : "");
}
export function periodLabel(period: Period) {
  const a = date.format(period.start), b = date.format(period.end);
  if (a !== b) return a + " – " + b;
  return a + " · " + clockLabel(period.start) + (period.start === period.end ? "" : " – " + clockLabel(period.end)) + " UTC";
}
export function eventPeriodLabel(period: Period) {
  const a = date.format(period.start), b = date.format(period.end);
  if (a === b) return periodLabel(period);
  return a + " " + clockLabel(period.start) + " – " + b + " " + clockLabel(period.end) + " UTC";
}

const day = 86_400_000;
const tickSteps = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10_000, 15_000, 30_000,
  60_000, 120_000, 300_000, 600_000, 900_000, 1_800_000, 3_600_000, 7_200_000, 10_800_000, 14_400_000,
  21_600_000, 43_200_000, day, 2 * day, 5 * day, 7 * day, 14 * day];
export function timeTicks(range: Period, width: number) {
  const span = range.end - range.start;
  const target = span / Math.max(1, Math.min(6, Math.floor(width / 110)));
  const step = tickSteps.find(s => s >= target) ?? Math.ceil(target / day) * day;
  const crossDate = date.format(range.start) !== date.format(range.end);
  const instants = [range.start];
  // Both ends stay readable even when a zoomed window cuts through a regular tick interval.
  const margin = span * Math.min(.5, 95 / Math.max(1, width));
  for (let at = Math.ceil(range.start / step) * step; at < range.end; at += step)
    if (at - range.start >= margin && range.end - at >= margin) instants.push(at);
  if (span > 0) instants.push(range.end);
  return instants.map(at => {
    let label = date.format(at);
    if (step < day) {
      label = step < 1000 ? time.format(at) + "." + String(new Date(at).getUTCMilliseconds()).padStart(3, "0") : clockLabel(at);
      if (crossDate) label = shortDate.format(at) + " " + label;
    }
    return { at, position: span ? (at - range.start) / span : 0, label };
  });
}

export interface Mark { left: number; right: number; entries: TimelineEntry[] }
export interface Lane { type: string; tracks: Mark[][] }

/** At most two tracks per type. Merge pixel collisions in the last track into a selectable list. */
export function layoutLanes(events: TimelineEntry[], window: Period, width: number): Lane[] {
  const lanes = new Map<string, Lane>();
  const span = Math.max(1, window.end - window.start);
  const min = Math.min(1, 16 / Math.max(1, width));
  for (const entry of events) {
    if (entry.end < window.start || entry.start > window.end) continue;
    const type = entry.type || "";
    const instant = type ? entry.start : entry.end;
    if (!type && instant > window.end) continue;
    const left = Math.max(0, Math.min(1 - min, (instant - window.start) / span));
    const right = Math.min(1, Math.max(left + min, (entry.end - window.start) / span));
    let lane = lanes.get(type);
    if (!lane) { lane = { type, tracks: [[]] }; lanes.set(type, lane); }
    let track = lane.tracks.find(row => !row.length || row[row.length - 1].right <= left);
    if (!track && type && lane.tracks.length < 2) {
      track = []; lane.tracks.push(track);
    }
    if (track) track.push({ left, right, entries: [entry] });
    else {
      const last = lane.tracks[lane.tracks.length - 1].at(-1)!;
      last.entries.push(entry);
      last.right = Math.max(right, last.right);
    }
  }
  return [...lanes.values()].sort((a, b) => a.type.localeCompare(b.type));
}
