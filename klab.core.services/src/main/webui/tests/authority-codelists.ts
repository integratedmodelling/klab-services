import { createApp, h } from "vue";
import { Quasar } from "quasar";
import FullPageExtension from "../src/components/FullPageExtension.vue";
import { serviceApi } from "../src/services/api";
import "@quasar/extras/material-icons/material-icons.css";
import "quasar/dist/quasar.css";
import "../src/styles/theme.css";
import "../src/styles.css";
const calls: unknown[] = [], changes: unknown[] = [];
Object.assign(window, { calls, changes });
window.addEventListener("klab-authority-definitions", event => changes.push((event as CustomEvent).detail));
const proposal = { id: "p1", namespace: "taxonomy.species", alias: "FelisCatus", identity: "3DXV3", status: "PENDING" };
const extra: Record<string, { entries: unknown[] }> = {};
let namespace = "taxonomy.species", catalog = "species", revision = 7;
const inventory = location.search.includes("inventory"), empty = location.search.includes("empty");
const taxa = { urn: "klab.authority.taxa", searchable: true };
const land = { urn: "klab.authority.land", searchable: true, codelists: ["corine_2018_rules_v1"] };
const wrb = { urn: "klab.authority.wrb", searchable: true };
const chem = { urn: "klab.authority.pubchem", searchable: true };
const un = { urn: "klab.authority.un", searchable: true, subAuthorities: ["ICC", "M49"] };
const local = { urn: "fixture.codelists", searchable: false };
const providers = [taxa, land, wrb, chem, un, local, { urn: "unbound.provider", searchable: true }];
const taxaBinding = { localId: "TAXA", provider: taxa, rootIdentity: "biology:Taxon" };
const page = { name: "authorities", title: "Authorities", component: "authorities", description: "", order: 0, requiresAuthentication: true };
const context = {
  auth: { authenticated: true, ready: true },
  config: { pages: [page], modules: { "test-catalogs": "/tests/fixtures/authority-catalog-page.js" },
    authorityPages: [{ providerUrn: land.urn, name: "catalogs", title: "Catalogs", component: "test-catalogs", order: 10 }] },
  capabilities: { components: empty ? [] : [{ authorities: inventory ? providers : [taxa] }],
    authorityBindings: empty ? [] : inventory ? [taxaBinding, { localId: "LAND", provider: land },
      { localId: "ECOSYSTEM", provider: land }, { localId: "WRB", provider: wrb }, { localId: "CHEM", provider: chem },
      { localId: "UN.ICC", provider: un }, { localId: "UN.M49", provider: un }, { localId: "LOCAL", provider: local }] : [taxaBinding],
    permissions: location.search.includes("reader") ? ["READ"] : ["ADMINISTER"] },
  api: { request: async (path: string, init: RequestInit) => {
    const command = JSON.parse(String(init.body)); calls.push(command);
    if (path === "api/v1/authority/search") {
      const catalogs = command.authority === "LAND" ? { corine_2018_rules_v1: "CORINE 2018" }
        : command.authority === "TAXA" ? { species: catalog } : {};
      const codelists = command.authority === "TAXA" ? [namespace] : [];
      if (!command.query && !command.catalog && !command.filter)
        return { status: "OK", matches: [], total: 0, nextOffset: -1, catalogs, codelists };
      if (command.query === "slow") await new Promise(resolve => setTimeout(resolve, 350));
      if (command.query === "offline") return { status: "UNAVAILABLE", notifications: [{ message: "Provider unavailable" }] };
      const count = command.query === "missing" ? 0 : 21;
      const matches = Array.from({ length: Math.min(command.limit, count - command.offset) }, (_, i) => ({
        id: String(i + command.offset), label: command.authority + " " + (command.query || command.catalog) + " " + (i + command.offset),
        locator: command.authority + ":" + (i + command.offset),
        description: "**Definition**\n\n[Provider guide](https://example.test/guide)",
      }));
      return { status: "OK", matches, total: count, nextOffset: command.offset + matches.length < count ? command.offset + matches.length : -1,
        catalogs, codelists, memberships: Object.fromEntries(matches.map(match => [match.id,
          command.authority === "LAND" ? ["CORINE 2018"] : codelists])) };
    }
    if (path !== "api/v1/authority/codelists") throw Error("Unexpected request");
    if (command.operation === "RELOAD_REPOSITORY" && location.search.includes("reload-http"))
      return serviceApi.request(path, init);
    if (command.authority !== "TAXA") {
      const repository = command.authority === "LAND" && location.search.includes("repository")
        ? { revision: "git-before", writable: !location.search.includes("readonly") } : undefined;
      return { revision: 1, proposals: [], repository, codelists: {
        [command.authority.toLowerCase() + ".classes"]: { entries: repository
          ? [{ code: "OldWater", value: "old-water" }] : [] }
      } };
    }
    if (command.operation === "GET_DEFINITION") return { revision: 7, editor: {
      title: "Interpretation rule · Forest", schema: JSON.stringify({ type: "object", properties: {
        composition: {type:"string"}, minimum: {type:"number"} }, required: ["composition", "minimum"] }),
      value: JSON.stringify({composition: "land:Forest", minimum: 0.6})
    }};
    if (command.operation === "CREATE_LIST") extra[command.namespace] = { entries: [] };
    if (command.operation === "DELETE_LIST") delete extra[command.namespace];
    if (command.operation === "RENAME_LIST") { namespace = command.newName; proposal.namespace = namespace; revision++; }
    if (command.operation === "RENAME_CATALOG") { catalog = command.newName; revision++; }
    return { revision, catalogNames: { species: catalog }, repository: location.search.includes("repository")
      ? { revision: "abc123", writable: !location.search.includes("readonly") } : undefined,
      policies: { [namespace]: { listId: catalog,
      providerDeclared: !location.search.includes("community"), acceptsProposals: !location.search.includes("closed"),
      entryEditor: location.search.includes("rules") } },
      codelists: { [namespace]: { entries: [
      { code: "CommunityCat", value: "3DXV3" }, { code: "ManagedCat", value: "3DXV3" }
    ] }, ...extra },
      proposals: [
        { ...proposal, id: "community", alias: "CommunityCat", approvedAlias: "CommunityCat", status: "ACCEPTED" },
        { ...proposal, id: "managed", alias: "ManagedCat", approvedAlias: "ManagedCat", status: "MANAGED" },
        { ...proposal, status: command.operation === "REVIEW" ? "ACCEPTED" : "PENDING" }] };
  } }
};
createApp({ render: () => h(FullPageExtension, { page, context: context as never }) }).use(Quasar).mount("#app");
