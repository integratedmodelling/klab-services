import type { AuthState } from "./services/auth";
import type { ServiceApi } from "./services/api";

export interface AuthenticationSettings {
  enabled: boolean;
  url?: string;
  realm: string;
  clientId: string;
}

export interface DashboardPanel {
  id: string;
  title: string;
  description: string;
  component: string;
  order: number;
  requiresAuthentication: boolean;
}

export interface DashboardLink {
  label: string;
  href: string;
  external: boolean;
}

export interface FullPageComponent {
  name: string;
  title: string;
  description: string;
  component: string;
  order: number;
  requiresAuthentication: boolean;
  administration?: boolean;
}

export interface AuthorityPage {
  providerUrn: string;
  name: string;
  title: string;
  component: string;
  order: number;
}

export interface DashboardAuthorityProvider {
  urn: string;
  searchable?: boolean;
  codelists?: string[];
  subAuthorities?: string[];
}

export interface DashboardAuthorityBinding {
  localId: string;
  rootIdentity?: string;
  sourceHash?: string;
  componentUrn?: string;
  provider?: DashboardAuthorityProvider;
}

/** Props passed to an installed provider's authority pages. Unbound providers have no binding. */
export interface AuthorityPageContext {
  context: DashboardContext;
  provider?: DashboardAuthorityProvider;
  binding?: DashboardAuthorityBinding;
}

export interface DashboardConfiguration {
  serviceType: string;
  title: string;
  subtitle: string;
  logoUrl: string;
  authentication: AuthenticationSettings;
  panels: DashboardPanel[];
  pages: FullPageComponent[];
  authorityPages?: AuthorityPage[];
  modules: Record<string, string>;
  links: DashboardLink[];
}

export interface DashboardContext {
  api: ServiceApi;
  auth: AuthState;
  config: DashboardConfiguration;
  status: Record<string, unknown> | null;
  capabilities: Record<string, unknown> | null;
  refresh: () => Promise<void>;
  pageLocation?: PageLocation;
  openPage?: (page: string, query?: Record<string, string>) => void;
  registerNavigationGuard?: (guard: UnsavedWorkGuard) => () => void;
}

export interface PageLocation {
  read(): URL;
  replace(url: URL): void;
}

export interface UnsavedWorkGuard {
  isDirty: () => boolean;
  isBusy: () => boolean;
  canSave: () => boolean;
  save: () => Promise<boolean>;
  discard: () => void;
}
