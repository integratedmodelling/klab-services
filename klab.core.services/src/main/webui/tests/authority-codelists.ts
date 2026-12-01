import { createApp, h } from "vue";
import AuthorityCodelists from "../../../../../klab.services.reasoner.server/src/main/webui/extensions/AuthorityCodelists.vue";
const calls: unknown[] = [];
Object.assign(window, { calls });
const proposal = { id: "p1", namespace: "taxonomy.species", alias: "FelisCatus", identity: "3DXV3", status: "PENDING" };
const extra: Record<string, { entries: unknown[] }> = {};
const context = {
  capabilities: { authorityBindings: [{ localId: "TAXA" }], permissions: location.search.includes("reader") ? ["READ"] : ["ADMINISTER"] },
  api: { request: async (_path: string, init: RequestInit) => {
    const command = JSON.parse(String(init.body)); calls.push(command);
    if (command.operation === "GET_DEFINITION") return { revision: 7, editor: {
      title: "Interpretation rule · Forest", schema: JSON.stringify({ type: "object", properties: {
        composition: {type:"string"}, minimum: {type:"number"} }, required: ["composition", "minimum"] }),
      value: JSON.stringify({composition: "land:Forest", minimum: 0.6})
    }};
    if (command.operation === "CREATE_LIST") extra[command.namespace] = { entries: [] };
    if (command.operation === "DELETE_LIST") delete extra[command.namespace];
    return { revision: 7, repository: location.search.includes("repository")
      ? { revision: "abc123", writable: !location.search.includes("readonly") } : undefined,
      policies: { "taxonomy.species": { listId: "species",
      providerDeclared: !location.search.includes("community"), acceptsProposals: !location.search.includes("closed"),
      entryEditor: location.search.includes("rules") } },
      codelists: { "taxonomy.species": { entries: [
      { code: "CommunityCat", value: "3DXV3" }, { code: "ManagedCat", value: "3DXV3" }
    ] }, ...extra },
      proposals: [
        { ...proposal, id: "community", alias: "CommunityCat", approvedAlias: "CommunityCat", status: "ACCEPTED" },
        { ...proposal, id: "managed", alias: "ManagedCat", approvedAlias: "ManagedCat", status: "MANAGED" },
        { ...proposal, status: command.operation === "REVIEW" ? "ACCEPTED" : "PENDING" }] };
  } }
};
createApp({ render: () => h(AuthorityCodelists, { context: context as never }) }).mount("#app");
