import type { DashboardAuthorityBinding, DashboardAuthorityProvider, DashboardContext } from "@klab-dashboard/types";

export interface AuthorityTab {
  id: string;
  title: string;
  provider?: DashboardAuthorityProvider;
  binding?: DashboardAuthorityBinding;
}

export function authorityTabs(capabilities: DashboardContext["capabilities"]): AuthorityTab[] {
  const installed = new Map<string, DashboardAuthorityProvider>();
  const components = capabilities?.components;
  if (Array.isArray(components)) {
    for (const component of components) {
      for (const provider of component.authorities ?? []) {
        if (provider.urn) installed.set(provider.urn, provider);
      }
    }
  }
  const bound = new Map<string, AuthorityTab>();
  const bindings = capabilities?.authorityBindings;
  if (Array.isArray(bindings)) {
    for (const binding of bindings as DashboardAuthorityBinding[]) {
      if (!binding.localId) continue;
      const provider = binding.provider;
      bound.set(binding.localId, { id: "binding-" + binding.localId, title: binding.localId, provider, binding });
      if (provider) installed.delete(provider.urn);
    }
  }
  const unbound = [...installed.values()].map(provider => ({
    id: "provider-" + provider.urn, title: provider.urn, provider,
  }));
  return [...[...bound.values()].sort(byTitle), ...unbound.sort(byTitle)];
}

function byTitle(left: AuthorityTab, right: AuthorityTab) {
  return left.title.localeCompare(right.title);
}
