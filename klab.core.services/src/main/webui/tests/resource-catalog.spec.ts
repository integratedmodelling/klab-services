import { expect, test, type Page } from "@playwright/test";

const urn = "resources:water:monitoring:river-flow";
const second = "resources:water:monitoring:river-level";

async function dashboard(page: Page, permissions: string[]) {
  const requests: string[] = [];
  const writes: unknown[] = [];
  const resource = {
    urn, owner: "hydrology", serviceId: "resources", stage: "STAGING", status: "AVAILABLE", reviewTier: 0,
    revision: { version: "1.0.0", timestamp: 100 }, files: ["river-flow.csv"], history: [],
    fields: { localName: "river flow", adapterType: "table", type: "NUMBER", geometry: "S2",
      metadata: { "dc:label": "River flow", "dc:description": "Daily discharge measurements", "test:value": 0.125 },
      parameters: { interpolate: true }, attributes: [], inputs: [], outputs: [] },
    adapterParameters: [{ name: "interpolate", type: "BOOLEAN", optional: true }],
    dimensions: [{ type: "SPACE", dimensionality: 2, shape: [100, 100] }],
    temporaryUpdate: permissions.includes("UPDATE"), permissions, published: false,
    rights: permissions.includes("ADMINISTER") ? "hydrology" : null, notifications: [],
  };
  let removed = false;
  await page.route(/\/src\/services\/auth\.ts(?:\?.*)?$/, route => route.fulfill({
    contentType: "text/javascript",
    body: `
      export const authState = {ready: true, enabled: true, authenticated: true, username: "fixture"};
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
    { name: "workspaces", title: "Workspaces", component: "resources-workspaces", requiresAuthentication: true }],
  } }));
  await page.route("**/public/status", route => route.fulfill({ json: { operational: true } }));
  await page.route("**/public/capabilities", route => route.fulfill({ json: { permissions } }));
  await page.route("**/ui/resource-catalog", route => route.fulfill({
    path: "tests/theme.html", contentType: "text/html",
  }));
  await page.route(/\/api\/v1\/resource-catalog(?:[/?]|$)/, async route => {
    const request = route.request();
    expect(request.headers().authorization).toBe("Bearer resource_catalog_fixture");
    const url = new URL(request.url());
    const operation = request.method();
    requests.push(operation + " " + url.pathname);
    if (url.pathname.endsWith("/geometry")) {
      const { time } = request.postDataJSON();
      const start = Date.UTC(2026, 0, 1, 6);
      const end = Date.UTC(2026, 0, 5, 6);
      return route.fulfill({ json: {
        encoding: time ? "T1(3){tscope=2,tunit=day,ttype=grid}S2" : "S2",
        time: time ?? { start, end, type: "GRID", unit: "DAY", step: 1 },
        space: { west: -4, south: 39, east: -1, north: 42, grid: true, columns: 30, rows: 20 },
      } });
    }
    if (url.pathname.endsWith("/resource-catalog")) {
      return route.fulfill({ json: [
        ...removed ? [] : [{ urn, label: "River flow", stage: "STAGING", description: "Daily discharge measurements" }],
        { urn: second, label: "River level", stage: "STAGING" },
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
    return route.fulfill({ json: { ...resource, urn: url.searchParams.get("urn") } });
  });
  await page.goto("/ui/resource-catalog");
  return { requests, writes };
}

async function findRiver(page: Page) {
  const search = page.getByRole("combobox", { name: "Find a resource" });
  await search.fill("river");
  await expect(page.getByRole("option", { name: /River flow/ })).toBeVisible();
  return search;
}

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
  expect(requests).toHaveLength(2);
  await page.getByRole("tab", { name: "Metadata & license" }).click();
  await page.getByLabel("Display label").fill("River discharge");
  await page.getByRole("button", { name: "Save new version" }).click();
  await expect(page.getByRole("heading", { name: "River discharge" })).toBeVisible();
  expect(writes).toEqual([{ revision: { version: "1.0.0", timestamp: 100 }, version: "1.0.1",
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
  expect(writes[0]).toMatchObject({ fields: { geometry: "T1(3){tscope=2,tunit=day,ttype=grid}S2" } });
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
  expect(requests.filter(request => request.startsWith("POST"))).toHaveLength(1);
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
  expect(requests).toHaveLength(2);
  expect(writes).toHaveLength(0);

  await page.goBack();
  await page.getByRole("link", { name: "Dashboard", exact: true }).click();
  await page.getByRole("link", { name: "Open the resource catalog", exact: true }).click();
  await expect(page.getByLabel("Display label")).toHaveValue("Unsaved river label");
  expect(requests).toHaveLength(2);
});

test("read-only access on mobile keeps editor fields and removal locked", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await dashboard(page, ["READ"]);
  const search = await findRiver(page);
  await search.press("Enter");
  await expect(page.getByText("Read only", { exact: true })).toBeVisible();
  await expect(page.getByLabel("Local name")).toHaveAttribute("readonly", "");
  await expect(page.getByRole("button", { name: "Save new version" })).toHaveCount(0);
  await page.getByRole("tab", { name: "Access" }).click();
  await expect(page.getByText("You have read access to this resource.")).toBeVisible();
  await expect(page.getByRole("button", { name: "Remove resource" })).toHaveCount(0);
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await page.screenshot({ path: info.outputPath("catalog-mobile.png") });
  await page.getByRole("button", { name: "Switch to dark theme" }).click();
  await page.setViewportSize({ width: 320, height: 720 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320);
  await expect(page.getByRole("tab", { name: "Access" })).toHaveCSS("color", "rgb(155, 189, 255)");
  await page.screenshot({ path: info.outputPath("catalog-mobile-dark.png"), animations: "disabled" });
});
