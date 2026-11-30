export const endpoint = "runtime-dashboard";

export function catalogEndpoint(authenticated: boolean) {
  return authenticated ? endpoint : `public/${endpoint}`;
}

export const persistenceOptions = [
  { value: "SERVICE_SHUTDOWN", label: "Until service shutdown", icon: "power_settings_new" },
  { value: "EXPLICIT_ACTION", label: "Until explicitly deleted", icon: "storage" },
  { value: "IDLE_TIMEOUT", label: "Delete after inactivity", icon: "timer" },
  { value: "REINITIALIZED_ON_TIMEOUT", label: "Reset after inactivity", icon: "restart_alt" },
  { value: "ONE_OFF", label: "Until the scope ends", icon: "hourglass_empty" },
] as const;

export function persistencePolicy(value: string) {
  return persistenceOptions.find((option) => option.value === value);
}

export function formatIdleTime(milliseconds: number | null | undefined) {
  if (milliseconds == null) return "—";
  const minutes = Math.floor(milliseconds / 60_000);
  if (minutes < 1) return "<1m";
  if (minutes < 60) return `${minutes}m`;
  if (minutes < 1_440) return `${Math.floor(minutes / 60)}h`;
  return `${Math.floor(minutes / 1_440)}d`;
}

export interface TwinPage {
  id: string;
  name: string;
  description?: string;
  persistence: string;
}

export interface TwinMetrics {
  contributors: number | null;
  active: number | null;
  idleTimeMs: number | null;
}

export interface Twin extends TwinPage, TwinMetrics {
  canDelete: boolean;
}

export interface Session {
  id: string;
  name: string;
  canCreateTwin: boolean;
  canDelete: boolean;
  twins: Twin[];
}

export interface Workspace {
  canCreateSession: boolean;
  sessions: Session[];
}
