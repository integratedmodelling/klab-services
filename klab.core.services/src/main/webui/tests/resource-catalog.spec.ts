import { expect, test, type Page } from "@playwright/test";
import { installWorkflowEvents, workflowEvent } from "./workflow-events";
import { readFileSync } from "node:fs";

const builtInLicenses: Array<{ value: string }> = JSON.parse(readFileSync(new URL(
  "../../../../../klab.services.resources/src/main/resources/resource-license-presets.json", import.meta.url,
), "utf8"));

const urn = "resources:water:monitoring:river-flow";
const second = "resources:water:monitoring:river-level";

async function dashboard(page: Page, permissions: string[], resourceReviewEnabled = false, canPublish = false,
    defaultEditor: string | null = null, username = "fixture", sourceUrn = urn) {
  if (resourceReviewEnabled) await installWorkflowEvents(page);
  const requests: string[] = [];
  const writes: unknown[] = [];
  const presets = [...builtInLicenses];
  const resource = {
    urn: sourceUrn, owner: "hydrology", serviceId: "resources", stage: "STAGING", status: "AVAILABLE", reviewTier: 0,
    revision: { version: "1.0.0", timestamp: 100 }, files: ["river-flow.csv"], history: [],
    fields: { localName: "river flow", adapterType: "table", type: "NUMBER", geometry: "S2",
      metadata: { "dc:label": "River flow", "dc:description": "Daily discharge measurements", "test:value": 0.125 },
      parameters: { interpolate: true }, attributes: [], inputs: [], outputs: [] },
    adapterParameters: [{ name: "interpolate", type: "BOOLEAN", optional: true }],
    dimensions: [{ type: "SPACE", dimensionality: 2, shape: [100, 100] }],
    temporaryUpdate: permissions.includes("UPDATE"), permissions, canPublish, published: false,
    authoritativeResourceUrn: "",
    rights: permissions.includes("ADMINISTER") ? "hydrology" : null, notifications: [],
  };
  let removed = false;
  await page.route(/\/src\/services\/auth\.ts(?:\?.*)?$/, route => route.fulfill({
    contentType: "text/javascript",
    body: `
      export const authState = {ready: true, enabled: true, authenticated: true, username: ${JSON.stringify(username)}};
      export async function initializeAuthentication() {}
      export async function accessToken() { return "resource_catalog_fixture"; }
      export function invalidateServiceAuthentication() {}
      export async function login() {}
      export async function logout() {}
    `,
  }));
  await page.route("**/public/ui/config", route => route.fulfill({ json: {
    serviceType: "RESOURCES", title: "k.LAB Resources service", logoUrl: "klab-logo.svg",
    authentication: { enabled: true }, links: [], modules: {},
    panels: [{ id: "resources-overview", title: "Resource workspace", component: "resources-overview", requiresAuthentication: false }],
    pages: [{ name: "resource-catalog", title: "Resource catalog", component: "resources-workspace",
      description: "Find resources hosted by this service and manage the resources you can edit.",
      requiresAuthentication: true },
    { name: "workspaces", title: "Workspaces", component: "resources-workspaces", requiresAuthentication: true },
    { name: "workflows", title: "Workflows", component: "resources-workflows", requiresAuthentication: true }],
  } }));
  await page.route("**/public/status", route => route.fulfill({ json: { operational: true } }));
  await page.route("**/public/capabilities", route => route.fulfill({ json: { permissions, resourceReviewEnabled } }));
  await page.route("**/ui/resource-catalog", route => route.fulfill({
    path: "tests/theme.html", contentType: "text/html",
  }));
  await page.route(/\/api\/v1\/resource-catalog(?:[/?]|$)/, async route => {
    const request = route.request();
    expect(request.headers().authorization).toBe("Bearer resource_catalog_fixture");
    const url = new URL(request.url());
    const operation = request.method();
    requests.push(operation + " " + url.pathname);
    if (url.pathname.endsWith("/resource/review")) {
      const selected = url.searchParams.get("urn") === sourceUrn;
      return route.fulfill({ json: { stage: selected ? resource.stage : "STAGING", reviewTier: selected ? resource.reviewTier : 0 } });
    }
    if (url.pathname.endsWith("/licenses")) {
      const canAdd = permissions.includes("CREATE") || permissions.includes("ADMINISTER");
      if (operation === "GET") return route.fulfill({ json: { presets, canAdd } });
      expect(canAdd).toBe(true);
      const preset = request.postDataJSON();
      if (presets.some(existing => existing.value === preset.value)) {
        return route.fulfill({ status: 409, json: { detail: "The license tag is already in the catalog" } });
      }
      presets.push(preset);
      writes.push(preset);
      return route.fulfill({ json: preset });
    }
    if (url.pathname.endsWith("/validation")) {
      const validation = request.postDataJSON();
      writes.push(validation);
      const metadata = validation.fields.metadata ?? resource.fields.metadata;
      const issues = !metadata["dc:description"]
        ? [{ section: "METADATA", field: "description", message: "Add a description" }] : [];
      if (metadata["dc:license"] === "custom" && !metadata["im:license-url"]?.trim() && !metadata["im:license-text"]?.trim()) {
        issues.push({ section: "LICENSE", field: "licenseText", message: "Provide a URL or text for the custom license" });
      }
      return route.fulfill({ json: issues });
    }
    if (url.pathname.endsWith("/publication")) {
      expect(canPublish).toBe(true);
      if (operation === "GET") return route.fulfill({ json: [{ id: "shared", name: "Shared Resources", urnHost: "shared", defaultEditor }] });
      const submission = request.postDataJSON();
      writes.push(submission);
      resource.published = true;
      const { catalog, namespace, resourceId } = submission.coordinates;
      resource.authoritativeResourceUrn = ["shared", catalog, namespace, resourceId].join(":");
      return route.fulfill({ json: { service: "Shared Resources", urn: resource.authoritativeResourceUrn } });
    }
    if (url.pathname.endsWith("/geometry")) {
      const { time, encoding } = request.postDataJSON();
      if (encoding === "t1{time=0}") return route.fulfill({ json: {
        encoding, locator: true, hasSpace: false, space: null,
        time: { start: 0, end: null, type: "PHYSICAL", step: null, unit: null },
      } });
      const start = Date.UTC(2026, 0, 1, 6);
      const end = Date.UTC(2026, 0, 5, 6);
      return route.fulfill({ json: {
        encoding: time && time.end == null ? `T1{tpolicy=${time.policy.toLowerCase()},tscope=1,tunit=day,tstart=${start},ttype=grid}S2`
          : time ? "T1(3){tscope=2,tunit=day,ttype=grid}S2" : "S2",
        time: time ?? { start, end, type: "GRID", unit: "DAY", step: 1 },
        space: { west: -4, south: 39, east: -1, north: 42, grid: true, columns: 30, rows: 20 },
      } });
    }
    if (url.pathname.endsWith("/resource-catalog")) {
      return route.fulfill({ json: [
        ...removed ? [] : [{ urn: sourceUrn, label: "River flow", stage: resource.stage, description: "Daily discharge measurements", valid: true }],
        { urn: second, label: "River level", stage: "STAGING", valid: false },
      ].filter(hit => hit.label.toLowerCase().includes(url.searchParams.get("q") || "")) });
    }
    if (operation === "DELETE") {
      expect(url.searchParams.get("version")).toBe("1.0.1");
      removed = true;
      return route.fulfill({ json: { notifications: [] } });
    }
    if (operation === "PUT") {
      const body = request.postDataJSON();
      writes.push(body);
      if (url.pathname.endsWith("/access")) {
        resource.rights = body.rules;
        return route.fulfill({ status: 204 });
      }
      resource.revision = { version: body.version, timestamp: 101 };
      Object.assign(resource.fields, body.fields);
      return route.fulfill({ json: { notifications: [] } });
    }
    if (operation === "POST") {
      const body = request.postData() || "";
      expect(request.headers()["content-type"]).toContain("multipart/form-data");
      expect(body).toContain('"retainedFiles":[]');
      expect(body).toContain('filename="new-measurements.csv"');
      resource.files = ["new-measurements.csv"];
      resource.revision = { version: "1.0.1", timestamp: 101 };
      return route.fulfill({ json: { notifications: [] } });
    }
    const requestedUrn = url.searchParams.get("urn");
    return route.fulfill({ json: { ...resource, urn: requestedUrn, stage: requestedUrn === second ? "STAGING" : resource.stage } });
  });
  await page.goto("/ui/resource-catalog", { waitUntil: "domcontentloaded" });
  return { requests, writes, resource, initialMetadata: resource.fields.metadata };
}

test("sets up a mixed file without entering JSON and keeps trial parameters out of the save", async ({page})=>{
  const {resource,writes}=await dashboard(page,["READ","UPDATE","UPDATE_METADATA"]);
  resource.fields.adapterType="table.csv";
  Object.assign(resource.fields.parameters,{source:'{"file":"river-flow.csv"}',mode:"quality",
    mapping:'{"measures":["score","active"],"select":"score","fields":{"active":{"type":"boolean"}}}',profiles:"{}"});
  let reads=0;
  await page.route("**/resource-catalog/tables/preview",async route=>{
    const body=route.request().postData()!;
    reads++;
    if(body.includes('"invocation":null')) return route.fulfill({json:{columns:[
      {label:"score",position:1,candidate:"integer",missing:0},{label:"active",position:2,candidate:"boolean",missing:1}],rows:4}});
    expect(body).toContain('"invocation":{"select":"active"}');
    return route.fulfill({json:{rows:3,type:"BOOLEAN",invocation:urn+"#select=active"}});
  });
  await (await findRiver(page)).press("Enter");
  await page.getByText("Adapter parameters",{exact:true}).first().click();
  await expect(page.getByRole("button",{name:"Read columns"})).toBeEnabled();
  expect(reads).toBe(0);
  await page.getByRole("button",{name:"Read columns"}).click();
  await expect(page.getByText("boolean",{exact:true})).toBeVisible();
  await page.locator(".table-editor").screenshot({path:"test-results/table-wide.png"});
  await page.getByRole("button",{name:"Mapping",exact:true}).click();
  await page.getByLabel("Default measure").selectOption("active");
  await page.getByRole("button",{name:"Try selection"}).click();
  await page.getByRole("combobox",{name:"Measure",exact:true}).selectOption("active");
  await page.getByRole("button",{name:"Check selection"}).click();
  await expect(page.getByText(/BOOLEAN · 3 matching/)).toBeVisible();
  await page.setViewportSize({width:390,height:844});
  await page.locator(".table-editor").screenshot({path:"test-results/table-narrow.png"});
  await page.getByRole("button",{name:"Save new version"}).click();
  await expect.poll(()=>writes.length).toBe(2); // automatic validation, then the explicit save
  const fields=(writes[1] as {fields:{parameters:Record<string,string>}}).fields;
  expect(JSON.parse(fields.parameters.mapping).select).toBe("active");
  expect(fields.parameters.select).toBeUndefined();
  expect(reads).toBe(2);

});

test("validates changed table mappings and switches fields with each profile mode", async ({page}) => {
  const {resource}=await dashboard(page,["READ","UPDATE","UPDATE_METADATA"]);
  resource.fields.adapterType="table.sql";
  Object.assign(resource.fields.parameters,{source:'{"connection":"approved","view":"stations"}',mode:"quality"});
  let reads=0;
  await page.route("**/resource-catalog/tables/preview",route=>{
    expect(route.request().postData()).toContain('"invocation":{}');
    reads++;
    return route.fulfill({json:{problem:"Choose a measure for the default profile"}});
  });
  await (await findRiver(page)).press("Enter");
  await page.getByText("Adapter parameters",{exact:true}).first().click();
  const editor=page.locator(".table-editor");
  await editor.getByText("Manage profiles").click();
  await editor.getByLabel("Profile name").fill("stations");
  await editor.getByRole("button",{name:"Add",exact:true}).click();
  const mode=editor.getByLabel("Use as");
  await expect(mode.locator("option[value=dictionary]")).toHaveCount(0);
  await mode.selectOption("codes");
  await expect(editor.getByLabel("Concept URN")).toBeVisible();
  await mode.selectOption("lookup");
  await expect(editor.getByLabel("Ordered columns")).toBeVisible();
  await mode.selectOption("objects");
  await expect(editor.getByLabel("Identifier fields")).toBeVisible();
  await editor.getByLabel("Spatial match").selectOption("join");
  await editor.getByLabel("Resource URN").fill("local:owner:geo:stations");
  await editor.getByLabel("Feature property").fill("id");
  expect(reads).toBe(0);
  await page.getByRole("button",{name:"Validate",exact:true}).click();
  await expect(page.getByText("Choose a measure for the default profile",{exact:false}).first()).toBeVisible();
  expect(reads).toBe(1);
});

test("reads a new CSV once and proposes coordinates and typed measures", async ({page}) => {
  await dashboard(page,["READ","UPDATE","UPDATE_METADATA"]);
  await page.route("**/resource-catalog/tables",route=>route.fulfill({
    json:{service:"resources",adapters:["table.csv"]}}));
  let reads=0;
  await page.route("**/resource-catalog/tables/preview",route=>{
    reads++;
    const body=route.request().postData()!;
    expect(body).toContain('filename="points.csv"');
    if (reads===1) return route.fulfill({json:{rows:1,columns:["x","y","score","active"].map((label,i)=>({
      position:i+1,label,candidate:i===3?"boolean":"number",missing:0
    }))}});
    expect(body).toContain(JSON.stringify('"measures":["score","active"]').slice(1,-1));
    expect(body).toContain("EPSG:4326");
    return route.fulfill({json:{rows:1,type:"NUMBER",invocation:"local:editor:draft:table"}});
  });
  await page.getByRole("button",{name:"New table"}).click();
  const dialog=page.getByRole("dialog");
  await dialog.locator('input[type="file"]').setInputFiles({
    name:"points.csv",mimeType:"text/csv",buffer:Buffer.from("x,y,score,active\n1,2,3,true")
  });
  await dialog.getByRole("button",{name:"Suggest mapping"}).click();
  await expect(dialog.getByLabel("Default measure")).toHaveValue("score");
  await expect(dialog.getByLabel("Spatial match")).toHaveValue("xy");
  expect(reads).toBe(1);
  await dialog.getByRole("button",{name:"Check table"}).click();
  await expect(dialog.getByText(/NUMBER · 1 matching/)).toBeVisible();
  expect(reads).toBe(2);
});

test("creates a table through the file and live setup dialog",async({page})=>{
  await dashboard(page,["READ","UPDATE","UPDATE_METADATA"]);
  await page.route("**/resource-catalog/tables",route=>route.fulfill({json:route.request().method()==="GET"?
    {service:"resources",adapters:["table.csv","table.excel","table.sql","table.sdmx","table.sparql"]}:
    {resources:[{resourceUrn:urn}]}}));
  await page.getByRole("button",{name:"New table"}).click();
  const dialog=page.getByRole("dialog");
  await expect(dialog.getByLabel("Table file",{exact:false})).toBeVisible();
  await dialog.getByLabel("Table adapter").click();
  await page.getByRole("option",{name:"SQL",exact:true}).click();
  await expect(dialog.getByLabel("Connection")).toBeVisible();
  await dialog.getByLabel("Connection").fill("stats");
  await dialog.getByLabel("Statement name").fill("rates_by_year");
  await dialog.getByRole("button",{name:"Mapping",exact:true}).click();
  await dialog.getByLabel("Measures",{exact:true}).fill("rate");
  await expect(dialog.getByText("Stored parameters (JSON object)")).toHaveCount(0);
  await page.screenshot({path:"test-results/table-create.png",fullPage:true});
  for(const [label,value] of [["Owner","hydrology"],["Catalog","rivers"],["Resource name","levels"],
     ["Display label","Levels"],["Originator","Team"],["Contact","curator"],["Description","Water levels"]])
    await dialog.getByLabel(label,{exact:true}).fill(value);
  await dialog.getByLabel("License",{exact:true}).click();
  await page.getByRole("option").first().click();
  await dialog.getByRole("button",{name:"Create table"}).click();
  await expect(page.getByRole("heading",{name:"River flow"})).toBeVisible();
});

for (const [adapter,visible,absent] of [
  ["table.csv@1.0.0","Character set","Sheet number"],
  ["table.excel","Sheet number","Character set"],
  ["table.sql","Operation","Agency"],
  ["table.sdmx","Agency","Statement name"],
  ["table.sparql","Statement name","Operation"],
]) {
  test("opens the right table form for "+adapter+" without reading the data source",async({page})=>{
    const {resource}=await dashboard(page,["READ"]);
    resource.fields.adapterType=adapter;
    let previews=0;
    await page.route("**/resource-catalog/tables/preview",r=>{previews++;return r.abort()});
    await (await findRiver(page)).press("Enter");
    await page.getByText("Adapter parameters",{exact:true}).first().click();
    const editor=page.locator(".table-editor");
    await expect(editor.getByLabel(visible,{exact:true})).toBeDisabled();
    await expect(editor.getByLabel(absent,{exact:true})).toHaveCount(0);
    await expect(editor.getByRole("button",{name:"Check table"})).toHaveCount(0);
    expect(previews).toBe(0);
  });
}

test("validates the draft and submits only the saved resource to a shared service", async ({ page }) => {
  const { requests, writes } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"], false, true);
  await (await findRiver(page)).press("Enter");
  const publish = page.getByRole("button", { name: "Publish", exact: true });
  const validate = page.getByRole("button", { name: "Validate", exact: true });
  await expect(publish).toBeEnabled();
  expect(requests.filter(request => request.includes("/validation"))).toHaveLength(1);
  expect(requests.filter(request => request.includes("/publication"))).toHaveLength(0);
  expect(writes[0]).toEqual({ revision: { version: "1.0.0", timestamp: 100 }, version: null, fields: {} });

  await page.getByRole("tab", { name: "Metadata & license", exact: true }).click();
  const description = page.getByRole("textbox", { name: "Description", exact: true });
  await description.clear();
  await expect(publish).toBeDisabled();
  await page.getByRole("tab", { name: "Overview", exact: true }).click();
  await validate.click();
  await expect(page.getByRole("tab", { name: "Metadata & license, validation issues" })).toBeVisible();
  await page.getByRole("button", { name: "1 validation issue", exact: true }).click();
  await page.getByRole("menuitem", { name: /Add a description/ }).click();
  await expect(page.getByRole("tabpanel")).toContainText("Add a description");
  await expect(description).toBeFocused();
  await expect(description).toHaveAttribute("aria-invalid", "true");
  await expect(publish).toBeDisabled();
  await page.getByRole("textbox", { name: "Description", exact: true }).fill("Revised discharge measurements");
  await expect(publish).toBeDisabled();
  await page.getByRole("button", { name: "Validate", exact: true }).click();
  await expect(page.getByText("Resource validation passed.")).toBeVisible();
  expect(writes.at(-1)).toMatchObject({
    revision: { version: "1.0.0", timestamp: 100 }, version: "1.0.1",
    fields: { metadata: { "dc:description": "Revised discharge measurements" } },
  });
  await page.getByRole("button", { name: "Save new version", exact: true }).click();
  await expect(page.getByRole("status").filter({ hasText: "All changes saved" })).toBeVisible();
  await expect(publish).toBeDisabled();
  await validate.click();
  await expect(publish).toBeEnabled();
  await publish.click();
  const dialog = page.getByRole("dialog", { name: "Publish resource" });
  const submit = dialog.getByRole("button", { name: "Submit for review" });
  await expect(dialog.getByRole("checkbox")).toHaveCount(0);
  await expect(submit).toBeDisabled();
  await dialog.getByRole("textbox", { name: "Intended editor username" }).fill("reviewer");
  await submit.click();
  const confirmation = page.getByRole("dialog", { name: "Confirm publication" });
  await expect(confirmation.getByText("You can’t edit the URN after submission.")).toBeVisible();
  expect(requests.filter(request => request.startsWith("POST") && request.includes("/publication"))).toHaveLength(0);
  await confirmation.getByRole("button", { name: "Publish", exact: true }).click();
  await expect(page.getByText(/Submitted to Shared Resources for review/)).toBeVisible();
  expect(writes.at(-1)).toEqual({
    revision: { version: "1.0.1", timestamp: 101 }, target: "shared", intendedEditor: "reviewer",
    coordinates: { catalog: "water", namespace: "monitoring", resourceId: "river-flow" },
  });
  expect(requests.filter(request => request.includes("/validation"))).toHaveLength(4);
  expect(requests.filter(request => request.includes("/publication"))).toEqual([
    "GET /api/v1/resource-catalog/resource/publication",
    "POST /api/v1/resource-catalog/resource/publication",
  ]);
});

test("validates automatically once per editable resource when opening the editor", async ({ page }) => {
  const { requests } = await dashboard(page, ["READ", "UPDATE_METADATA"]);
  const search = await findRiver(page);
  await search.press("Enter");
  await expect(page.getByText("Resource validation passed.")).toBeVisible();
  await page.getByRole("tab", { name: "Metadata & license", exact: true }).click();
  expect(requests.filter(request => request.includes("/validation"))).toHaveLength(1);

  await search.click();
  await page.getByRole("option", { name: /River level/ }).click();
  await expect.poll(() => requests.filter(request => request.includes("/validation")).length).toBe(2);
  await expect(page.getByText("Resource validation passed.")).toBeVisible();

  await search.click();
  await page.getByRole("option", { name: /River flow/ }).click();
  await expect(page.getByRole("heading", { name: "River flow" })).toBeFocused();
  expect(requests.filter(request => request.includes("/validation"))).toHaveLength(2);
});

test("fills URLs and usage from license presets and lets custom licenses set usage", async ({ page }) => {
  const { requests, writes, initialMetadata } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA"]);
  Object.assign(initialMetadata, { "im:license-url": "https://example.test/legacy-terms" });
  await (await findRiver(page)).press("Enter");
  await expect(page.getByText("Resource validation passed.")).toBeVisible();
  await page.getByRole("tab", { name: "Metadata & license", exact: true }).click();
  const license = page.getByRole("combobox", { name: "License", exact: true });
  const usage = page.getByRole("combobox", { name: "Usage", exact: true });
  const url = page.getByRole("textbox", { name: "License URL", exact: true });
  await expect(page.getByText("Custom license", { exact: true })).toBeVisible();
  await expect(url).toHaveValue("https://example.test/legacy-terms");
  await license.click();
  await page.getByRole("option", { name: "CC BY 4.0", exact: true }).click();
  await expect(url).toHaveValue("https://creativecommons.org/licenses/by/4.0/");
  await expect(page.getByText("Open", { exact: true })).toBeVisible();
  await license.click();
  await page.getByRole("option", { name: "CC BY-NC 4.0", exact: true }).click();
  await expect(url).toHaveValue("https://creativecommons.org/licenses/by-nc/4.0/");
  await expect(page.getByText("Restricted", { exact: true })).toBeVisible();
  await license.click();
  await page.getByRole("option", { name: "Custom license", exact: true }).click();
  await expect(url).toHaveValue("");
  await expect(page.getByText("Restricted", { exact: true })).toHaveCount(0);
  expect(requests.filter(request => request.includes("/validation"))).toHaveLength(1);
  const validate = page.getByRole("button", { name: "Validate", exact: true });
  await validate.click();
  await expect(page.getByText("Provide a URL or text for the custom license", { exact: true })).toBeVisible();
  await url.fill("https://example.test/new-terms");
  await usage.click();
  await expect(page.getByRole("option")).toHaveCount(2);
  await page.getByRole("option", { name: "Open", exact: true }).click();
  await validate.click();
  await expect(page.getByText("Resource validation passed.")).toBeVisible();
  expect(writes.at(-1)).toMatchObject({
    fields: { metadata: { "dc:license": "custom", "im:license-url": "https://example.test/new-terms", "im:usage": "open" } },
  });
  await page.getByRole("button", { name: "Save new version", exact: true }).click();
  await expect(page.getByText("Resource version saved.", { exact: true })).toBeVisible();
  await expect(page.getByText("Custom license", { exact: true })).toBeVisible();
  await expect(page.getByText("Open", { exact: true })).toBeVisible();
  await expect(url).toHaveValue("https://example.test/new-terms");
  expect(requests.filter(request => request.includes("/validation"))).toHaveLength(3);
});

test("adds a service license through the chooser and selects the stored preset", async ({ page }) => {
  const { requests, writes } = await dashboard(page, ["READ", "CREATE", "UPDATE", "UPDATE_METADATA"]);
  await (await findRiver(page)).press("Enter");
  await expect(page.getByText("Resource validation passed.")).toBeVisible();
  await page.getByRole("tab", { name: "Metadata & license", exact: true }).click();
  await expect.poll(() => requests.filter(request => request === "GET /api/v1/resource-catalog/licenses")).toHaveLength(1);
  const license = page.getByRole("combobox", { name: "License", exact: true });
  await license.click();
  await page.getByRole("option", { name: "Add…", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "Add license" });
  const add = dialog.getByRole("button", { name: "Add and select" });
  await expect(add).toBeDisabled();
  await dialog.getByRole("textbox", { name: "License tag" }).fill("CC-BY-4.0");
  await dialog.getByRole("textbox", { name: "Label", exact: true }).fill("Survey terms 1.0");
  await dialog.getByRole("textbox", { name: "License URL" }).fill("https://example.test/survey/1.0");
  await dialog.getByRole("combobox", { name: "Usage" }).click();
  await page.getByRole("option", { name: "Restricted", exact: true }).click();
  await add.click();
  await expect(dialog.getByRole("alert")).toContainText("The license tag is already in the catalog");
  await dialog.getByRole("textbox", { name: "License tag" }).fill("SURVEY-1.0");
  await add.click();
  await expect(dialog).toBeHidden();
  expect(writes.at(-1)).toEqual({
    value: "SURVEY-1.0", label: "Survey terms 1.0", url: "https://example.test/survey/1.0", usage: "restricted",
  });
  await expect(page.getByText("Survey terms 1.0", { exact: true })).toBeVisible();
  await expect(page.getByRole("textbox", { name: "License URL" })).toHaveValue("https://example.test/survey/1.0");
  await expect(page.getByText("Restricted", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Save new version", exact: true }).click();
  await expect(page.getByText("Resource version saved.", { exact: true })).toBeVisible();
  expect(writes.at(-1)).toMatchObject({ fields: { metadata: {
    "dc:license": "SURVEY-1.0", "im:license-url": "https://example.test/survey/1.0", "im:usage": "restricted",
  } } });
  expect(requests.filter(request => request.endsWith("/validation"))).toHaveLength(1);
});

test("prefills an eligible publisher and allows a different intended editor", async ({ page }) => {
  const { requests, writes } = await dashboard(page,
    ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"], false, true, "fixture");
  await (await findRiver(page)).press("Enter");
  await page.getByRole("button", { name: "Validate", exact: true }).click();
  await page.getByRole("button", { name: "Publish", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "Publish resource" });
  const editor = dialog.getByRole("textbox", { name: "Intended editor username" });
  const submit = dialog.getByRole("button", { name: "Submit for review" });
  await expect(editor).toHaveValue("fixture");
  await expect(submit).toBeEnabled();
  await editor.fill("other,editor");
  await expect(submit).toBeDisabled();
  await editor.fill("other-editor");
  await submit.click();
  const confirmation = page.getByRole("dialog", { name: "Confirm publication" });
  await expect(confirmation.getByText("You can’t edit the URN after submission.")).toBeVisible();
  expect(requests.filter(request => request.startsWith("POST") && request.includes("/publication"))).toHaveLength(0);
  await confirmation.getByRole("button", { name: "Publish", exact: true }).click();
  await expect(page.getByText(/Submitted to Shared Resources for review/)).toBeVisible();
  expect(writes.at(-1)).toMatchObject({ intendedEditor: "other-editor" });
  expect(requests.filter(request => request.includes("/publication"))).toHaveLength(2);
});

test("requires a destination catalog for staging and confirms the edited URN before publishing", async ({ page }) => {
  const { requests, writes } = await dashboard(page,
    ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"], false, true, "fixture", "fixture",
    "resources:staging:monitoring:river-flow");
  await page.getByRole("combobox").fill("river");
  await page.getByRole("option", { name: /River flow/ }).click();
  await page.getByRole("button", { name: "Validate", exact: true }).click();
  await page.getByRole("button", { name: "Publish", exact: true }).click();

  const dialog = page.getByRole("dialog", { name: "Publish resource" });
  const catalog = dialog.getByRole("textbox", { name: "Catalog", exact: true });
  const namespace = dialog.getByRole("textbox", { name: "Namespace", exact: true });
  const resourceId = dialog.getByRole("textbox", { name: "Resource ID", exact: true });
  const submit = dialog.getByRole("button", { name: "Submit for review" });
  await expect(dialog.getByRole("textbox", { name: "URN service" })).toHaveAttribute("readonly", "");
  await expect(dialog.getByRole("textbox", { name: "URN service" })).toHaveValue("shared");
  await expect(catalog).toHaveValue("");
  await expect(namespace).toHaveValue("monitoring");
  await expect(resourceId).toHaveValue("river-flow");
  await expect(submit).toBeDisabled();
  await catalog.fill("staging");
  await expect(catalog).toHaveAttribute("aria-invalid", "true");
  await expect(submit).toBeDisabled();
  await catalog.fill("hydrology");
  await namespace.fill("surface:water");
  await expect(namespace).toHaveAttribute("aria-invalid", "true");
  await expect(submit).toBeDisabled();
  await namespace.fill("surface.water");
  await resourceId.fill("river-flow_2");

  await submit.click();
  const confirmation = page.getByRole("dialog", { name: "Confirm publication" });
  await expect(confirmation.getByText("shared:hydrology:surface.water:river-flow_2", { exact: true })).toBeVisible();
  await confirmation.getByRole("button", { name: "Back" }).click();
  await expect(catalog).toHaveValue("hydrology");
  await expect(namespace).toHaveValue("surface.water");
  await expect(resourceId).toHaveValue("river-flow_2");
  expect(requests.filter(request => request.startsWith("POST") && request.includes("/publication"))).toHaveLength(0);
  await submit.click();
  await confirmation.getByRole("button", { name: "Publish", exact: true }).click();
  await expect(page.getByText(/Submitted to Shared Resources for review/)).toBeVisible();
  expect(writes.at(-1)).toMatchObject({
    coordinates: { catalog: "hydrology", namespace: "surface.water", resourceId: "river-flow_2" },
  });
});

test("reuses the five latest successful resource text submissions with Ctrl+Space", async ({ page }) => {
  await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"]);
  await (await findRiver(page)).press("Enter");
  await page.getByRole("tab", { name: "Metadata & license", exact: true }).click();
  const description = page.getByRole("textbox", { name: "Description", exact: true });
  const save = page.getByRole("button", { name: "Save new version", exact: true });
  const saved = page.getByRole("status").filter({ hasText: "All changes saved" });
  for (let index = 1; index <= 6; index++) {
    await description.fill("Discharge entry " + index);
    await save.click();
    await expect(saved).toBeVisible();
  }
  await page.route("**/api/v1/resource-catalog/resource?*", route =>
    route.request().method() === "PUT" ? route.fulfill({ status: 409, json: { detail: "Resource revision changed." } })
      : route.fallback());
  await description.fill("Rejected draft");
  await save.click();
  await expect(page.getByRole("alert")).toContainText("Resource revision changed.");
  await description.press("Control+Space");
  const history = page.locator('[aria-label="Recent submissions"]');
  await expect(history.getByRole("button")).toHaveText([
    "Discharge entry 6", "Discharge entry 5", "Discharge entry 4", "Discharge entry 3", "Discharge entry 2",
  ]);
  await expect(history.getByRole("button").first()).toBeFocused();
  await page.keyboard.press("ArrowDown");
  await page.keyboard.press("Enter");
  await expect(description).toHaveValue("Discharge entry 5");
  await expect(description).toBeFocused();
  await expect(history).toHaveCount(0);
});

test("remembers submitted text across tabs and sessions by account and service", async ({ page, browser }) => {
  test.setTimeout(60_000);
  const permissions = ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"];
  async function openDescription(tab: Page, username = "fixture") {
    await dashboard(tab, permissions, false, false, null, username);
    await (await findRiver(tab)).press("Enter");
    await tab.getByRole("tab", { name: "Metadata & license", exact: true }).click();
    return tab.getByRole("textbox", { name: "Description", exact: true });
  }
  const description = await openDescription(page);
  const legacyKey = await page.evaluate(() => {
    const key = "klab.submitted-text." + JSON.stringify([
      new URL("api/v1/", document.baseURI).href, "fixture", "resource.dc:description",
    ]);
    sessionStorage.setItem(key, JSON.stringify(["Earlier tab-only notes"]));
    return key;
  });
  await description.press("Control+Space");
  await expect(page.getByRole("button", { name: "Earlier tab-only notes", exact: true })).toBeVisible();
  await expect.poll(() => page.evaluate(key => localStorage.getItem(key), legacyKey))
    .toBe(JSON.stringify(["Earlier tab-only notes"]));
  await page.keyboard.press("Escape");
  await description.fill("Persistent discharge notes");
  await page.getByRole("button", { name: "Save new version", exact: true }).click();
  await expect(page.getByRole("status").filter({ hasText: "All changes saved" })).toBeVisible();

  const nextTab = await page.context().newPage();
  const nextDescription = await openDescription(nextTab);
  const suggestion = (tab: Page) => tab.getByRole("button", { name: "Persistent discharge notes", exact: true });
  await nextDescription.press("Control+Space");
  await expect(suggestion(nextTab)).toBeVisible();
  await nextTab.keyboard.press("Escape");
  await expect(suggestion(nextTab)).toHaveCount(0);

  const otherAccount = await page.context().newPage();
  const otherDescription = await openDescription(otherAccount, "other-account");
  await otherDescription.press("Control+Space");
  await expect(suggestion(otherAccount)).toHaveCount(0);

  await nextTab.evaluate(() => document.querySelector("base")!.setAttribute("href", "/other-service/"));
  await nextDescription.press("Control+Space");
  await expect(suggestion(nextTab)).toHaveCount(0);

  const reopened = await browser.newContext({ storageState: await page.context().storageState(),
    baseURL: new URL(page.url()).origin });
  try {
    const reopenedTab = await reopened.newPage();
    const reopenedDescription = await openDescription(reopenedTab);
    await reopenedDescription.press("Control+Space");
    await suggestion(reopenedTab).click();
    await expect(reopenedDescription).toHaveValue("Persistent discharge notes");
  } finally { await reopened.close(); }
});

test("recalls submitted review details when starting a workflow on another resource", async ({ page }) => {
  const { resource } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"], true);
  await page.route("**/api/v1/resource-catalog/resource/workflows?*", route =>
    route.request().method() === "POST"
      ? route.fulfill({ json: { id: "created-flow", status: "ACTIVE", currentStateIds: [], states: {} } })
      : route.fulfill({ json: [{ urn: "urn:klab:workflow:resource-review@1.0", name: "Resource review",
          stages: [{ id: "editing" }], recommended: true }] }));
  await page.route("**/api/v1/workflows/*/flowchart", route =>
    route.fulfill({ path: "tests/workflow.json", contentType: "application/json" }));
  await page.route("**/api/v1/flows/**", route => route.fulfill({ status: 404 }));
  await (await findRiver(page)).press("Enter");
  await page.getByRole("button", { name: "Start workflow", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "Start workflow" });
  await dialog.getByRole("textbox", { name: "Stage title" }).fill("Check the discharge series");
  await dialog.getByRole("textbox", { name: "Stage description" }).fill("Compare the station coverage.");
  await dialog.getByRole("button", { name: "Start workflow", exact: true }).click();
  await expect(dialog).toHaveCount(0);

  resource.stage = "REVIEWING";
  await page.getByRole("link", { name: "Resource catalog", exact: true }).click();
  await expect(page.getByRole("button", { name: "Start workflow", exact: true })).toBeDisabled();
  await findRiver(page);
  await page.getByRole("option", { name: /River level/ }).click();
  await page.getByRole("button", { name: "Start workflow", exact: true }).click();
  const nextDescription = dialog.getByRole("textbox", { name: "Stage description" });
  await nextDescription.press("Control+Space");
  await page.getByRole("group", { name: "Recent submissions" })
    .getByRole("button", { name: "Compare the station coverage." }).click();
  await expect(nextDescription).toHaveValue("Compare the station coverage.");
});

test("aligns the editor footer controls across desktop and mobile widths", async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 900 });
  await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"]);
  await (await findRiver(page)).press("Enter");
  const footer = page.locator(".editor-footer");
  const version = footer.locator(".q-field__control");
  const validate = footer.getByRole("button", { name: "Validate", exact: true });
  const update = footer.getByRole("button", { name: "Update in place", exact: true });
  const save = footer.getByRole("button", { name: "Save new version", exact: true });
  await expect(footer).toBeVisible();

  for (const width of [1280, 900, 390, 320]) {
    await page.setViewportSize({ width, height: 900 });
    const [field, check, replace, saveVersion, panel] =
      await Promise.all([version, validate, update, save, footer].map(item => item.boundingBox()));
    if (!field || !check || !replace || !saveVersion || !panel) throw new Error("Footer controls are missing");
    for (const control of [field, check, replace, saveVersion]) {
      expect(control.height).toBeCloseTo(field.height, 0);
      expect(control.height).toBeGreaterThanOrEqual(44);
      expect(control.x).toBeGreaterThanOrEqual(panel.x);
      expect(control.x + control.width).toBeLessThanOrEqual(panel.x + panel.width + 1);
    }
    expect(check.y).toBeCloseTo(field.y, 0);
    expect(saveVersion.y).toBeCloseTo(replace.y, 0);
  }
});

test("shows resource labels and workflow context while retaining the URN as a tooltip", async ({ page }) => {
  await dashboard(page, ["READ", "UPDATE"]);
  await page.route("**/api/v1/flows/catalog", route => route.fulfill({ json: [
    { id: "review", assetUrn: urn, assetType: "RESOURCE", assetLabel: "River flow", name: "Resource review",
      title: "Editorial preparation", stage: "editing", editing: true },
  ] }));
  await page.getByRole("link", { name: "Workflows", exact: true }).click();
  const row = page.getByRole("button", { name: /River flow.*Resource review.*Editorial preparation/ });
  await expect(row).toBeVisible();
  await expect(row).toHaveAttribute("title", urn);
  await expect(row).not.toContainText(urn);
});

test("omits publication when the host authenticated as a shared service", async ({ page }) => {
  const { requests } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"], true);
  await (await findRiver(page)).press("Enter");
  await expect(page.getByRole("button", { name: "Validate", exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "Publish", exact: true })).toHaveCount(0);
  expect(requests.filter(request => request.includes("/publication"))).toHaveLength(0);
});

async function findRiver(page: Page) {
  const search = page.getByRole("combobox", { name: "Find a resource" });
  await search.fill("river");
  const validResult = page.getByRole("option", { name: /River flow/ });
  await expect(validResult.getByText(urn, { exact: true })).toHaveCSS("font-weight", "700");
  await expect(validResult.getByText(urn, { exact: true })).toHaveCSS("color", "rgb(39, 115, 69)");
  const otherResult = page.getByRole("option", { name: /River level/ });
  await expect(otherResult.getByText(second, { exact: true })).toHaveCSS("font-weight", "400");
  return search;
}

test("tracks remote reviews without reloading or validating the resource draft", async ({ page }) => {
  await page.clock.install();
  const { requests, resource } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA"], true);
  await (await findRiver(page)).press("Enter");
  const start = page.getByRole("button", { name: "Start workflow", exact: true });
  await expect(start).toBeEnabled();
  await page.getByRole("tab", { name: "Metadata & license", exact: true }).click();
  const description = page.getByRole("textbox", { name: "Description", exact: true });
  await description.fill("Unsaved measurements");
  await expect.poll(() => requests.filter(path => path.endsWith("/review")).length).toBe(1);
  const before = requests.length;
  resource.stage = "REVIEWING";
  resource.reviewTier = 1;
  await page.clock.fastForward(60_000);
  expect(requests.slice(before)).toEqual([]);
  await workflowEvent(page);
  await expect(start).toBeDisabled();
  await expect(page.getByText("Reviewing", { exact: true })).toBeVisible();
  await page.evaluate(() => {
    Object.defineProperty(document, "hidden", { configurable: true, value: true });
    document.dispatchEvent(new Event("visibilitychange"));
  });
  await page.clock.fastForward(30_000);
  expect(requests.slice(before)).toEqual(["GET /api/v1/resource-catalog/resource/review"]);
  resource.stage = "REVIEWED";
  resource.reviewTier = 2;
  await page.evaluate(() => {
    Reflect.deleteProperty(document, "hidden");
    document.dispatchEvent(new Event("visibilitychange"));
  });
  await expect(start).toBeEnabled();
  await expect(page.getByText("Reviewed", { exact: true })).toBeVisible();
  await expect(description).toHaveValue("Unsaved measurements");
  expect(requests.slice(before)).toEqual(Array(2).fill("GET /api/v1/resource-catalog/resource/review"));
  resource.stage = "REVIEWING";
  await workflowEvent(page, "disconnect");
  await page.clock.fastForward(1500);
  await expect(start).toBeDisabled();
  expect(requests.slice(before)).toEqual(Array(3).fill("GET /api/v1/resource-catalog/resource/review"));
});

test("ignores an outstanding review check after switching resources", async ({ page }) => {
  await page.clock.install();
  await dashboard(page, ["READ", "UPDATE"], true);
  let release!: () => void;
  const delayed = new Promise<void>(resolve => { release = resolve; });
  let checks = 0;
  await page.route("**/resource-catalog/resource/review?*", async route => {
    if (new URL(route.request().url()).searchParams.get("urn") === second) return route.fallback();
    checks++;
    await delayed;
    await route.fulfill({ json: { stage: "REVIEWING", reviewTier: 1 } });
  });
  await (await findRiver(page)).press("Enter");
  const start = page.getByRole("button", { name: "Start workflow", exact: true });
  await expect(start).toBeEnabled();
  await expect.poll(() => checks).toBe(1);
  await workflowEvent(page);
  await page.clock.fastForward(20_000);
  await findRiver(page);
  await page.getByRole("option", { name: /River level/ }).click();
  await expect(page.getByText(second, { exact: true }).first()).toBeVisible();
  release();
  expect(checks).toBe(1);
  await expect(start).toBeEnabled();
});

test("disables workflow creation while reviewing and enables it for the next staged resource", async ({ page }) => {
  const { requests, resource } = await dashboard(page, ["READ", "UPDATE", "ADMINISTER"], true);
  resource.stage = "REVIEWING";
  const search = await findRiver(page);
  await expect(page.getByRole("option", { name: /River flow/ })).toContainText("Reviewing");
  await search.press("Enter");
  const start = page.getByRole("button", { name: "Start workflow", exact: true });
  await expect(start).toBeVisible();
  await expect(start).toBeDisabled();
  await expect(page.getByText("Reviewing", { exact: true })).toBeVisible();
  resource.stage = "REVIEWED";
  await search.fill("river flow");
  await page.getByRole("option", { name: /River flow.*Reviewed/ }).click();
  await expect(start).toBeEnabled();
  await findRiver(page);
  await page.getByRole("option", { name: /River level/ }).click();
  await expect(start).toBeEnabled();
  expect(requests.filter(request => request.includes("/workflows"))).toHaveLength(0);
});

test("preselects resource review, previews only the selected definition and handles concurrent activation", async ({ page }, info) => {
  const workflow = "urn:klab:workflow:resource-review@1.0";
  const alternate = "urn:klab:workflow:asset-review@1.1";
  const diagramRequests: string[] = [];
  await dashboard(page, ["READ", "UPDATE"], true);
  await page.route("**/api/v1/resource-catalog/resource/workflows?*", route => {
    if (route.request().method() === "GET") {
      return route.fulfill({ json: [
        { urn: alternate, name: "Asset review", stages: [{ id: "editing" }] },
        { urn: workflow, name: "Resource review",
          stages: [{ id: "editing", description: "Prepare the resource for an editorial decision." }], recommended: true },
      ] });
    }
    expect(route.request().postDataJSON()).toMatchObject({ workflow, stage: "editing", title: "Review River flow" });
    return route.fulfill({ status: 409, json: { detail: "This asset already has an active workflow." } });
  });
  await page.route("**/api/v1/workflows/*/flowchart", route => {
    expect(route.request().headers().authorization).toBe("Bearer resource_catalog_fixture");
    const definition = decodeURIComponent(new URL(route.request().url()).pathname.split("/").at(-2)!);
    diagramRequests.push(definition);
    return route.fulfill({ path: "tests/workflow.json", contentType: "application/json" });
  });
  const search = await findRiver(page);
  await search.press("Enter");
  await page.getByRole("button", { name: "Start workflow", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "Start workflow" });
  const choice = dialog.getByRole("combobox", { name: "Workflow", exact: true });
  await expect(choice).toHaveValue(workflow);
  await expect(dialog.getByRole("textbox", { name: "Stage title" })).toHaveValue("Editing");
  await expect(dialog.getByRole("textbox", { name: "Stage description" })).toHaveValue("Prepare the resource for an editorial decision.");
  await expect(dialog.locator(".flowchart-canvas .sprotty-edge")).toHaveCount(6);
  expect(diagramRequests).toEqual([workflow]);
  const graphWidth = () => dialog.locator(".flowchart-canvas .sprotty-node").first()
    .evaluate(node => node.getBoundingClientRect().width);
  await expect.poll(graphWidth).toBeGreaterThan(280);
  await dialog.screenshot({ path: info.outputPath("resource-workflow-chooser.png") });
  await choice.selectOption(alternate);
  await expect.poll(() => diagramRequests).toEqual([workflow, alternate]);
  await choice.selectOption(workflow);
  await expect(dialog.locator(".flowchart-canvas .sprotty-edge")).toHaveCount(6);
  await dialog.getByRole("textbox", { name: "Stage title" }).fill("Review River flow");
  await dialog.getByRole("button", { name: "Start workflow" }).click();
  await expect(dialog.getByRole("alert")).toHaveText("This asset already has an active workflow.");
  await expect(dialog.getByRole("link", { name: "Open Workflows" })).toHaveAttribute("href", /asset=/);
  await expect(dialog.getByRole("button", { name: "Start workflow" })).toHaveCount(0);
  await dialog.getByRole("button", { name: "Cancel" }).click();
  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByRole("button", { name: "Start workflow", exact: true }).click();
  await expect.poll(graphWidth).toBeGreaterThan(180);
  await expect.poll(graphWidth).toBeLessThan(305);
  await dialog.screenshot({ path: info.outputPath("resource-workflow-chooser-mobile.png") });
});

test("keyboard search fetches one descriptor, saves its changed fields and confirms removal", async ({ page }, info) => {
  const { requests, writes } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER", "DELETE"]);
  const search = await findRiver(page);
  await page.screenshot({ path: info.outputPath("catalog-search.png") });
  expect(requests).toEqual(["GET /api/v1/resource-catalog"]);
  await search.press("ArrowDown");
  await expect(page.getByRole("option", { name: /River level/ })).toHaveAttribute("aria-selected", "true");
  await search.press("ArrowUp");
  await search.press("Enter");
  await expect(page.getByRole("heading", { name: "River flow" })).toBeFocused();
  expect(requests).toEqual([
    "GET /api/v1/resource-catalog",
    "GET /api/v1/resource-catalog/resource",
    "POST /api/v1/resource-catalog/resource/validation",
  ]);
  await page.getByRole("tab", { name: "Metadata & license" }).click();
  await page.getByLabel("Display label").fill("River discharge");
  await page.getByRole("button", { name: "Save new version" }).click();
  await expect(page.getByRole("heading", { name: "River discharge" })).toBeVisible();
  expect(writes.slice(1)).toEqual([{ revision: { version: "1.0.0", timestamp: 100 }, version: "1.0.1",
    temporary: false, fields: { metadata: { "dc:label": "River discharge",
      "dc:description": "Daily discharge measurements", "test:value": 0.125 } } }]);
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: info.outputPath("catalog-editor.png"), fullPage: true });
  await page.getByRole("tab", { name: "Access" }).click();
  await page.getByLabel("Access rules", { exact: true }).fill("hydrology,FIELD_TEAM");
  await page.getByRole("button", { name: "Save access rules" }).click();
  await expect(page.getByText("Access rules saved.")).toBeVisible();
  const remove = page.getByRole("region", { name: "Access" }).getByRole("button", { name: "Remove resource" });
  await remove.click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByText(urn)).toBeVisible();
  await dialog.getByRole("button", { name: "Cancel" }).click();
  expect(requests.filter(request => request.startsWith("DELETE"))).toHaveLength(0);
  await expect(dialog).toBeHidden();
  await remove.click();
  await dialog.getByRole("button", { name: "Remove resource" }).click();
  await expect(page.getByText("Resource removed from the catalog.")).toBeVisible();
});

test("previews grid coverage on demand and applies the time type, unit and step", async ({ page }, info) => {
  const { requests, writes } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"]);
  await page.route("https://tile.openstreetmap.org/**", route => route.fulfill({
    contentType: "image/gif", body: Buffer.from("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", "base64"),
  }));
  const search = await findRiver(page);
  await search.press("Enter");
  await expect(page.getByLabel("Adapter", { exact: true })).toHaveAttribute("readonly", "");
  expect(requests.filter(request => request.includes("/geometry"))).toHaveLength(0);
  await page.getByRole("tab", { name: "Geometry" }).click();
  await expect(page.getByRole("region", { name: "Map of the resource’s spatial extent" })).toBeVisible();
  await expect(page.getByText("30 × 20 cells", { exact: false })).toBeVisible();
  await expect(page.getByLabel("Time type")).toHaveValue("Grid");
  await expect(page.getByLabel("Time unit")).toHaveValue("Day");
  await page.getByLabel("Step", { exact: true }).fill("2");
  await page.getByRole("button", { name: "Apply time changes" }).click();
  await expect(page.getByLabel("Encoded geometry")).toHaveValue("T1(3){tscope=2,tunit=day,ttype=grid}S2");
  expect(requests.filter(request => request.includes("/geometry"))).toHaveLength(2);
  await page.screenshot({ path: info.outputPath("catalog-geometry.png") });
  await page.getByRole("button", { name: "Save new version" }).click();
  await expect(page.getByText("Resource version saved.")).toBeVisible();
  expect(writes.at(-1)).toMatchObject({ fields: { geometry: "T1(3){tscope=2,tunit=day,ttype=grid}S2" } });
});

test("explains an open grid while editing and saves pending changes across tabs", async ({ page }, info) => {
  const { requests, writes } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"]);
  await page.route("https://tile.openstreetmap.org/**", route => route.abort());
  await (await findRiver(page)).press("Enter");
  await page.getByRole("tab", { name: "Geometry" }).click();
  const summary = page.getByRole("region", { name: "What this geometry means" });
  await expect(summary).toContainText("Saved");
  await expect(summary).toContainText("Each interval needs coverage");
  await page.getByRole("checkbox", { name: "Until last applicable time" }).click();
  await expect(summary).toContainText("Pending changes");
  await expect(summary).toContainText("through the last applicable date");
  await expect(page.getByLabel("End (UTC)")).toBeDisabled();
  await page.getByRole("checkbox", { name: "Until last applicable time" }).click();
  await expect(summary).toContainText("Saved");
  await expect(summary).toContainText("exclusive");
  await page.getByRole("checkbox", { name: "Until last applicable time" }).click();
  await page.getByLabel("How to use time").click();
  await page.getByRole("option", { name: "Logical" }).click();
  await expect(summary).toContainText("last known state");
  await page.getByLabel("Step", { exact: true }).fill("0");
  await expect(summary).toContainText("positive step");
  await page.getByLabel("Step", { exact: true }).fill("1");
  await page.screenshot({path: info.outputPath("open-grid.png")});
  await page.getByRole("tab", { name: "Overview" }).click();
  expect(requests.filter(request => request.includes("/geometry"))).toHaveLength(1);
  await page.getByRole("button", { name: "Save new version" }).click();
  await expect(page.getByText("Resource version saved.")).toBeVisible();
  expect(writes.at(-1)).toMatchObject({fields: {geometry: expect.stringContaining("tpolicy=logical")}});
});

test("replaces a stale preview while decoding a single instant", async ({ page }) => {
  const { requests } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"]);
  await page.route("https://tile.openstreetmap.org/**", route => route.abort());
  await (await findRiver(page)).press("Enter");
  await page.getByRole("tab", { name: "Geometry" }).click();
  const summary = page.getByRole("region", { name: "What this geometry means" });
  await expect(summary).toContainText("Saved");
  const raw = page.getByLabel("Encoded geometry");
  await raw.fill("t1{time=");
  await raw.fill("t1{time=0}");
  await expect(summary).toContainText("Reading geometry");
  await expect(summary).toContainText("single instant at 1970-01-01");
  await expect(summary).toContainText("No spatial constraint");
  await expect(summary).not.toContainText("last applicable");
  await expect(page.getByLabel("Until last applicable time")).toHaveCount(0);
  expect(requests.filter(request => request.includes("/geometry"))).toHaveLength(2);
});

test("saves selected file changes with the resource version", async ({ page }) => {
  const { requests } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER", "DELETE"]);
  const search = await findRiver(page);
  await search.press("Enter");
  await page.getByRole("tab", { name: "Files & history" }).click();
  await page.getByRole("button", { name: "Detach river-flow.csv" }).click();
  await page.getByLabel("Attach files").setInputFiles({
    name: "new-measurements.csv", mimeType: "text/csv", buffer: Buffer.from("date,discharge\n"),
  });
  await expect(page.getByText("Pending upload", { exact: false })).toBeVisible();
  await page.getByRole("button", { name: "Save new version" }).click();
  await expect(page.getByText("new-measurements.csv", { exact: true })).toBeVisible();
  expect(requests.filter(request => request === "POST /api/v1/resource-catalog/resource")).toHaveLength(1);
});

test("resource attachments and workspace edits survive links and browser history", async ({ page }) => {
  const { requests, writes } = await dashboard(page, ["READ", "UPDATE", "UPDATE_METADATA", "ADMINISTER"]);
  const workspaceRequests: string[] = [];
  const languageStarts: { version: number; text: string }[] = [];
  const lock = { editable: true, canLock: true, locked: true, owned: true };
  const document = { id: "sample.kim", label: "Sample namespace", language: "KIM", extension: "kim",
    path: "src/sample.kim", type: "MODEL_NAMESPACE", errors: 0, warnings: 0 };
  const navigation = [{ label: document.label, kind: "document", document }];
  let version = 0;
  await page.route("**/api/v1/workspaces**", route => {
    const request = route.request(), path = new URL(request.url()).pathname;
    workspaceRequests.push(request.method() + " " + path);
    switch (path.split("/").at(-1)) {
      case "lock": return route.fulfill({ json: lock });
      case "navigation": return route.fulfill({ json: [{ urn: "sample.project", children: navigation }] });
      case "project": return route.fulfill({ json: {
        urn: "sample.project", description: "Example project", version: "1.0", metadata: { citation: "Original" },
        documents: [document], lock, administrator: false, snapshot: false, canManageRepository: false,
        settingsRevision: "revision-1", navigation,
      } });
      case "source": return route.fulfill({ json: { document, text: "namespace sample;", revision: "source-1", diagnostics: [], lock } });
      case "lsp": {
        const snapshot = request.postDataJSON();
        languageStarts.push(snapshot);
        version = snapshot.version;
        return route.fulfill({ json: { id: "mock-language-session" } });
      }
      case "mock-language-session": {
        if (request.method() === "GET") return route.fulfill({ json: { version, diagnostics: [] } });
        if (request.method() === "PUT") version = request.postDataJSON().version;
        return route.fulfill({ status: 204 });
      }
      case "diagnostics": return route.fulfill({ json: [] });
      default: return route.fulfill({ json: [{ urn: "sample", projects: ["sample.project"] }] });
    }
  });

  const search = await findRiver(page);
  await search.press("Enter");
  await page.getByRole("tab", { name: "Metadata & license" }).click();
  await page.getByLabel("Display label").fill("Unsaved river label");
  await page.getByRole("tab", { name: "Files & history" }).click();
  await page.getByLabel("Attach files").setInputFiles({
    name: "new-measurements.csv", mimeType: "text/csv", buffer: Buffer.from("date,discharge\n"),
  });
  await page.getByRole("link", { name: "Workspaces", exact: true }).click();
  await page.getByText("sample.project", { exact: true }).click();
  await page.getByText(document.label, { exact: true }).click();
  const editor = page.getByRole("textbox", { name: "Source for Sample namespace" });
  await editor.press("End");
  await page.keyboard.insertText(" // session draft");
  await expect(page.getByRole("button", { name: "Save source" })).toBeEnabled();
  await expect.poll(() => languageStarts.length).toBe(1);

  await page.goBack();
  await expect(page).toHaveURL(/\/ui\/resource-catalog$/);
  await expect(page.getByText("Pending upload", { exact: false })).toBeVisible();
  await page.getByRole("tab", { name: "Metadata & license" }).click();
  await expect(page.getByLabel("Display label")).toHaveValue("Unsaved river label");
  await expect(search).toHaveValue("river");
  await expect(page.getByRole("dialog")).toHaveCount(0);
  await expect.poll(() => workspaceRequests.filter(request => request.startsWith("DELETE") && request.includes("/source/lsp/"))).toHaveLength(1);

  await page.goForward();
  await expect(page).toHaveURL(/\/ui\/workspaces$/);
  await expect(page.locator(".workspace-monaco .view-lines")).toContainText("session draft");
  await expect(page.getByRole("button", { name: "Save source" })).toBeEnabled();
  await expect.poll(() => languageStarts.at(-1)?.text).toBe("namespace sample; // session draft");
  expect(workspaceRequests.filter(request => request === "GET /api/v1/workspaces/project/lock")).toHaveLength(1);
  expect(workspaceRequests.filter(request => request === "GET /api/v1/workspaces/source")).toHaveLength(1);
  expect(workspaceRequests.filter(request => request === "POST /api/v1/workspaces/source/diagnostics")).toHaveLength(0);
  expect(requests).toHaveLength(4);
  expect(writes).toHaveLength(1);

  await page.goBack();
  await page.getByRole("link", { name: "Dashboard", exact: true }).click();
  await page.getByRole("link", { name: "Open the resource catalog", exact: true }).click();
  await expect(page.getByLabel("Display label")).toHaveValue("Unsaved river label");
  expect(requests).toHaveLength(4);
});

test("read-only access on mobile keeps editor fields and removal locked", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const { requests } = await dashboard(page, ["READ"]);
  const search = await findRiver(page);
  await search.press("Enter");
  await expect(page.getByText("Read only", { exact: true })).toBeVisible();
  await expect(page.getByLabel("Local name")).toHaveAttribute("readonly", "");
  await expect(page.getByRole("button", { name: "Save new version" })).toHaveCount(0);
  await page.getByRole("tab", { name: "Access" }).click();
  await expect(page.getByText("You have read access to this resource.")).toBeVisible();
  expect(requests.filter(request => request.includes("/validation"))).toHaveLength(0);
  await expect(page.getByRole("button", { name: "Remove resource" })).toHaveCount(0);
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await page.screenshot({ path: info.outputPath("catalog-mobile.png") });
  await page.getByRole("button", { name: "Switch to dark theme" }).click();
  await page.setViewportSize({ width: 320, height: 720 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320);
  await expect(page.getByRole("tab", { name: "Access" })).toHaveCSS("color", "rgb(155, 189, 255)");
  await page.screenshot({ path: info.outputPath("catalog-mobile-dark.png"), animations: "disabled" });
});
