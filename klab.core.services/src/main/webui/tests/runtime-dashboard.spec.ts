import { expect, test, type BrowserContext } from "@playwright/test";
import { readFileSync } from "node:fs";

const twin = {
  id: "public.estuary", name: "Estuary habitat monitoring and restoration", description: "Public twin",
  persistence: "EXPLICIT_ACTION", contributors: 4, active: 2, idleTimeMs: 90 * 60_000,
};

async function dashboard(context: BrowserContext, authenticated: boolean) {
  await context.route(/\/src\/services\/auth\.ts(?:\?.*)?$/, route => route.fulfill({
    contentType: "text/javascript",
    body: `
      export const authState = {ready: true, enabled: true, authenticated: ${authenticated}, username: "alice"};
      export async function initializeAuthentication() {}
      export async function accessToken() { return "webui_fixture"; }
      export function invalidateServiceAuthentication() {}
      export async function login() {}
      export async function logout() {}
    `,
  }));
  await context.route("**/public/ui/config", route => route.fulfill({ json: {
    serviceType: "RUNTIME", title: "k.LAB Runtime service", logoUrl: "klab-logo.svg",
    authentication: { enabled: true }, links: [], modules: {},
    panels: [{
      id: "runtime-overview", title: "Digital twins", description: "Browse sessions and manage their digital twins.",
      component: "runtime-overview", requiresAuthentication: false,
    }],
    pages: [{ name: "session-monitor", title: "Digital twins", component: "runtime-workspace", requiresAuthentication: false }],
  } }));
  await context.route("**/public/status", route => route.fulfill({ json: { operational: true } }));
  await context.route("**/public/capabilities", route => route.fulfill({ json: {} }));
  await context.route("**/klab-logo.svg", route => route.fulfill({ path: "public/klab-logo.svg", contentType: "image/svg+xml" }));
  await context.route("**/runtime-twin/*/timeline", route => route.fulfill({ json: { start: null, end: null, events: [] } }));
  await context.route("**/ui/session-monitor?*", route =>
    route.fulfill({ path: "tests/theme.html", contentType: "text/html" }));
  await context.route("**/dt/*", route => {
    const base = new URL(route.request().url()).pathname.split("/dt/")[0] + "/";
    const body = readFileSync("tests/theme.html", "utf8").replace('<base href="/">', `<base href="${base}">`);
    return route.fulfill({ body, contentType: "text/html" });
  });
  if (!process.env.KLAB_CAPTURE_LIVE_MAP) await context.route("https://tile.openstreetmap.org/**", route => route.fulfill({
    contentType: "image/png",
    body: Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=", "base64"),
  }));
}

test("template launch retries rejoin their visit and new visits use another launch key", async ({ page, context }) => {
  await dashboard(context, true);
  const template = "/runtime/dt-templates/demo";
  await context.route(url => url.pathname === template, route => {
    const body = readFileSync("tests/theme.html", "utf8").replace('<base href="/">', '<base href="/runtime/">');
    return route.fulfill({ body, contentType: "text/html" });
  });
  await context.route("**/api/v1/twin-templates/demo", route => route.fulfill({
    json: { name: "Template basin", owner: true, needsExtent: false, idleTimeoutMinutes: 1 },
  }));
  const keys: string[] = [];
  await context.route("**/api/v1/twin-templates/demo/launch", route => {
    keys.push(route.request().postDataJSON().key);
    const twin = keys.length < 3 ? "instance.first" : "instance.second";
    return route.fulfill({ json: keys.length === 1 ? { id: "job", state: "INITIALIZING" } :
      { id: "job", state: "READY", url: "http://runtime.test/runtime/dt/" + twin } });
  });
  await context.route("**/api/v1/twin-deployments/job", route =>
    route.fulfill({ json: { id: "job", state: "INITIALIZING" } }));
  await page.goto(template);
  await expect.poll(() => keys.length).toBe(1);
  await page.reload();
  await expect(page).toHaveURL(/\/runtime\/dt\/instance\.first$/);
  await page.goto(template);
  await expect(page).toHaveURL(/\/runtime\/dt\/instance\.second$/);
  expect(keys[1]).toBe(keys[0]);
  expect(keys[2]).not.toBe(keys[0]);
});

test("the deployment extent picker works independently of a twin", async ({ page, context }) => {
  await dashboard(context, false);
  await context.route("**/runtime/deployment-extent", route => {
    const body = readFileSync("tests/theme.html", "utf8").replace('<base href="/">', '<base href="/runtime/">');
    return route.fulfill({ body, contentType: "text/html" });
  });
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  await page.goto("/runtime/deployment-extent");
  await expect(page.getByRole("heading", { name: "Select the twin’s spatial extent" })).toBeVisible();
  const field = page.getByLabel("West, south, east, north (WGS84)");
  await expect(field).toHaveValue(/^[-.\d]+(,[-.\d]+){3}$/);
  const initial = await field.inputValue();
  await page.getByRole("button", { name: "Zoom in" }).click();
  await expect(field).not.toHaveValue(initial);
  await page.getByRole("button", { name: "Copy extent" }).click();
  await expect(page.getByRole("status")).toHaveText("Extent copied. Paste it into the CLI.");
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(await field.inputValue());
});

test("guests can open a public twin from a compact badge in a separate tab", async ({ page, context }) => {
  await dashboard(context, false);
  await page.clock.install();
  let catalogReads = 0;
  let runtimeTwin = twin;
  await context.route("**/public/runtime-dashboard", route => {
    catalogReads++;
    expect(route.request().headers().authorization).toBeUndefined();
    return route.fulfill({ json: {
      canCreateSession: false, sessions: [{ id: "public", name: "Shared twins", canCreateTwin: false, twins: [runtimeTwin] }],
    } });
  });
  await context.route("**/public/runtime-twin/public.estuary", route => route.fulfill({ json: {
    name: twin.name, observers: [], observerId: null, observedGeoJson: null, canObserve: false,
  } }));
  await page.goto("/tests/theme.html");
  const badge = page.getByRole("link", { name: /Estuary habitat/ });
  await expect(badge).toHaveAccessibleName(/explicitly deleted.*4 contributors.*2 active users/);
  await expect(badge.getByText("1h", { exact: true })).toBeVisible();
  runtimeTwin = { ...twin, idleTimeMs: 3 * 60 * 60_000 };
  await page.clock.fastForward("30:05");
  await expect(badge.getByText("3h", { exact: true })).toBeVisible();
  expect(catalogReads).toBe(2);
  runtimeTwin = { ...twin, idleTimeMs: 0, contributors: 5, active: 0 };
  await page.clock.fastForward(20_000);
  await expect(badge.getByText("<1m", { exact: true })).toBeVisible();
  await expect(badge).toHaveAccessibleName(/5 contributors.*0 active users/);
  expect(catalogReads).toBe(3);
  await expect(page.getByRole("button", { name: "New session" })).toHaveCount(0);
  await expect(page.getByRole("button", { name: /Create new twin/ })).toHaveCount(0);
  await expect(page.getByRole("button", { name: /Delete (session|digital twin)/ })).toHaveCount(0);
  for (const width of [1440, 1024, 768, 390, 320]) {
    await page.setViewportSize({ width, height: 900 });
    await badge.scrollIntoViewIfNeeded();
    await expect.poll(() => badge.evaluate((row) => row.scrollWidth <= row.clientWidth),
      { message: `Badge fits at ${width}px` }).toBe(true);
    await expect.poll(() => page.evaluate(() => {
      if (document.documentElement.scrollWidth <= innerWidth) return [];
      return [...document.querySelectorAll("main *, header *")]
        .filter((element) => element.getBoundingClientRect().right > innerWidth + 1)
        .slice(0, 10).map((element) => element.className || element.tagName);
    }), { message: `Dashboard fits at ${width}px` }).toEqual([]);
  }
  const opened = page.waitForEvent("popup");
  await badge.click();
  const detail = await opened;
  await expect(detail).toHaveURL(/\/dt\/public\.estuary$/);
  await expect(detail.getByText(twin.name, { exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(detail.getByLabel("Observed geometry map")).toBeVisible();
  await expect(detail.getByText("No observed geometry yet")).toBeVisible();
});

test("a public twin opens and refreshes directly under a Runtime path prefix", async ({ page, context }) => {
  await dashboard(context, false);
  const requests: string[] = [];
  page.on("request", request => {
    const url = new URL(request.url());
    if (request.resourceType() === "fetch" && url.hostname === "127.0.0.1") requests.push(url.pathname);
  });
  const responseSizes = new Map<string, number>();
  page.on("requestfinished", async request => {
    if (request.resourceType() !== "fetch") return;
    const response = await request.response();
    if (response?.ok()) responseSizes.set(new URL(request.url()).pathname, (await response.body()).length);
  });
  await context.route("**/public/runtime-twin/public.estuary", route => {
    expect(route.request().headers().authorization).toBeUndefined();
    return route.fulfill({ json: {
      name: twin.name, observers: [], observerId: null, observedGeoJson: null, canObserve: false,
    } });
  });
  await page.goto("/ui/session-monitor?twin=public.estuary");
  await expect(page.getByRole("region", { name: twin.name })).toBeVisible();
  await expect(page.getByText("No modeled events")).toBeVisible();
  const legacyPaths = ["/public/ui/config", "/public/status", "/public/capabilities",
    "/public/runtime-twin/public.estuary", "/public/runtime-twin/public.estuary/timeline"];
  expect([...requests].sort()).toEqual([...legacyPaths].sort());
  await expect.poll(() => responseSizes.size).toBe(5);
  requests.length = 0;
  await page.goto("/runtime/dt/public.estuary");
  await expect(page.getByRole("region", { name: twin.name })).toBeVisible();
  await expect(page.getByText("No modeled events")).toBeVisible();
  await page.reload();
  await expect(page.getByRole("region", { name: twin.name })).toBeVisible();
  await expect(page.getByText("No modeled events")).toBeVisible();
  expect(requests).toEqual([
    "/runtime/public/ui/config", "/runtime/public/runtime-twin/public.estuary", "/runtime/public/runtime-twin/public.estuary/timeline",
    "/runtime/public/ui/config", "/runtime/public/runtime-twin/public.estuary", "/runtime/public/runtime-twin/public.estuary/timeline",
  ]);
  await expect.poll(() => responseSizes.size).toBe(8);
  const legacyBytes = legacyPaths.reduce((sum, path) => sum + responseSizes.get(path)!, 0);
  const directBytes = requests.slice(0, 3).reduce((sum, path) => sum + responseSizes.get(path)!, 0);
  expect(directBytes).toBeLessThan(legacyBytes);
  console.log(`Twin view JSON (legacy/direct): ${legacyPaths.length}/3 requests, ${legacyBytes}/${directBytes} bytes.`);
});

test("a read-only publication uses only its guest projection and rechecks on refresh", async ({ page, context }) => {
  await dashboard(context, true);
  const key = "published-0123456789abcdef0123456789abcdef";
  const projection = "/runtime/public/twin-publications/" + key;
  const requests: string[] = [];
  let revoked = false;
  page.on("request", request => {
    if (request.resourceType() === "fetch") requests.push(new URL(request.url()).pathname);
  });
  await context.route("**" + projection, route => {
    expect(route.request().method()).toBe("GET");
    expect(route.request().headers().authorization).toBeUndefined();
    return revoked ? route.fulfill({ status: 404 }) : route.fulfill({
      json: { title: "Public marsh", summary: "Approved public note", bounds: [-3, 43, -2, 44],
        facts: [{ label: "Survey season", value: "Summer" }] },
    });
  });
  await page.goto("/runtime/dt/" + key);
  await expect(page.getByRole("region", { name: "Public marsh" })).toBeVisible();
  await expect(page.getByText("Approved public note")).toBeVisible();
  await expect(page.getByText("Summer")).toBeVisible();
  await expect(page.getByRole("button", { name: "Compose an observation" })).toHaveCount(0);
  await expect(page.getByRole("button", { name: "Provenance" })).toHaveCount(0);
  revoked = true;
  await page.reload();
  await expect(page.getByRole("alert")).toHaveText("Digital twin unavailable.");
  await expect(page.getByText("Approved public note")).toHaveCount(0);
  expect(requests).toEqual([projection, projection]);
});

test("private federated twin sign-in returns to the same URL and checks the signed-in identity", async ({ page, context }) => {
  await dashboard(context, false);
  await context.unroute(/\/src\/services\/auth\.ts(?:\?.*)?$/);
  await context.route(/\/keycloak-js\.js(?:\?.*)?$/, route => route.fulfill({
    contentType: "text/javascript",
    body: `export default class Keycloak {
      async init() {
        const returned = new URL(location.href);
        const identity = returned.searchParams.get('identity');
        if (identity) {
          sessionStorage.setItem('test-identity', identity);
          returned.searchParams.delete('identity');
          history.replaceState(null, '', returned);
        }
        this.token = sessionStorage.getItem('test-identity');
        return this.authenticated = !!this.token;
      }
      async updateToken() {}
      async login({ redirectUri }) {
        const callback = new URL(redirectUri);
        callback.searchParams.set('identity', 'alice');
        location.assign(callback);
      }
    }`,
  }));
  await context.route("**/public/ui/config", route => route.fulfill({ json: {
    authentication: { enabled: true, url: "https://identity.test", realm: "test", clientId: "runtime" },
  } }));
  await context.route("**/public/ui/authentication", route => {
    const identity = route.request().headers().authorization?.split(" ").at(-1);
    expect(["alice", "bob"]).toContain(identity);
    return route.fulfill({ json: { token: `webui_${identity}`, username: identity, expiresAt: Date.now() + 300_000 } });
  });
  const key = "~" + Buffer.from("federation/private").toString("base64url");
  const twinPath = `/runtime/dt/${key}`;
  const dataPath = `/runtime/runtime-twin/${key}`;
  const reads: (string | undefined)[] = [];
  const visibleName = "Private watershed";
  await context.route(`**/public/runtime-twin/${key}`, route => route.fulfill({ status: 404 }));
  await context.route(`**${dataPath}`, route => {
    const token = route.request().headers().authorization;
    reads.push(token);
    return token === "Bearer webui_alice" ? route.fulfill({ json: {
      name: visibleName, observers: [], observerId: null, observedGeoJson: null, canObserve: true,
    } }) : route.fulfill({ status: 404 });
  });
  await context.route(`**/runtime-dashboard/twins/${key}/presence`, route => route.fulfill({ status: 204 }));
  const catalogReads: string[] = [];
  page.on("request", request => {
    if (/\/runtime-dashboard\/?$/.test(new URL(request.url()).pathname)) catalogReads.push(request.url());
  });
  await page.goto(twinPath);
  await expect(page.getByRole("alert").filter({ hasText: "Digital twin unavailable." })).toBeVisible();
  await expect(page.getByText(visibleName)).toHaveCount(0);
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("region", { name: visibleName })).toBeVisible();
  await expect(page).toHaveURL(new RegExp(`${twinPath}$`));
  await page.reload();
  await expect(page.getByRole("region", { name: visibleName })).toBeVisible();
  await page.evaluate(() => sessionStorage.setItem("test-identity", "bob"));
  await page.reload();
  await expect(page.getByRole("alert").filter({ hasText: "Digital twin unavailable." })).toBeVisible();
  await expect(page.getByText(visibleName)).toHaveCount(0);
  expect(reads).toEqual(["Bearer webui_alice", "Bearer webui_alice", "Bearer webui_bob"]);
  expect(catalogReads).toEqual([]);
});

test("direct twin apps isolate viewers and keep the standard explorer available", async ({ page, context }) => {
  await dashboard(context, true);
  const internal = "project.internal";
  const external = "project.external";
  const failing = "project.unavailable";
  const launches: { twinId: string; urn: string; idempotencyKey: string }[] = [];
  await context.route("**/runtime/dt/*", route => {
    const body = readFileSync("tests/theme.html", "utf8").replace('<base href="/">', '<base href="/runtime/">');
    return route.fulfill({ body, contentType: "text/html" });
  });
  await context.route("**/runtime/runtime-twin/*", route => route.fulfill({ json: {
    name: twin.name, observers: [], observerId: null, observedGeoJson: null, canObserve: false,
  } }));
  await context.route("**/runtime/runtime-twin/*/interface", route => {
    const twinId = new URL(route.request().url()).pathname.split("/").at(-2);
    expect(route.request().headers().authorization).toBe("Bearer webui_fixture");
    return route.fulfill({ json: { twinId, urn: twinId === internal ? "internal.app" : "external.app" } });
  });
  await context.route("**/runtime/api/v1/ui/instances", route => {
    const request = route.request().postDataJSON();
    launches.push(request);
    if (request.twinId === failing) return route.fulfill({ status: 404 });
    const label = request.urn === "internal.app" ? "Internal twin interface" : "External twin interface";
    return route.fulfill({ json: { id: request.idempotencyKey, urn: request.urn, stylesheets: {},
      state: { lastAcceptedSequence: 0, snapshot: { protocolVersion: 1, revision: 1,
        root: { id: "root", type: "container", properties: {}, events: [], children: [
          { id: "title", type: "text", properties: { label }, events: [], children: [] },
        ] },
      } },
    } });
  });
  await context.route("**/runtime/api/v1/ui/instances/*/ticket", route => route.fulfill({ json: { ticket: "fixture" } }));
  await context.routeWebSocket("**/runtime/ui-bus", socket => {
    socket.onMessage(() => socket.send(JSON.stringify({ type: "ready", value: { lastAcceptedSequence: 0 } })));
  });
  const other = await context.newPage();
  await Promise.all([page.goto("/runtime/dt/" + internal), other.goto("/runtime/dt/" + internal)]);
  await expect(page.getByText("Internal twin interface")).toBeVisible();
  await expect(other.getByText("Internal twin interface")).toBeVisible();
  expect(new Set(launches.map(launch => launch.idempotencyKey)).size).toBe(2);
  expect(launches.every(launch => launch.twinId === internal)).toBe(true);

  await page.getByRole("button", { name: "Open standard explorer" }).click();
  await expect(page.getByRole("region", { name: twin.name })).toBeVisible();
  await expect(page).toHaveURL(new RegExp("/dt/" + internal + "$"));

  await page.goto("/runtime/dt/" + external);
  await expect(page.getByText("External twin interface")).toBeVisible();
  expect(launches.at(-1)).toMatchObject({ twinId: external, urn: "external.app" });

  await page.goto("/runtime/dt/" + failing);
  await expect(page.getByText("The twin application is unavailable. The standard explorer is open.")).toBeVisible();
  await expect(page.getByRole("region", { name: twin.name })).toBeVisible();
  await expect(page).toHaveURL(new RegExp("/dt/" + failing + "$"));
});

test("a twin-bound k.Actors app can compose independent explorer panels", async ({ page, context }) => {
  await dashboard(context, true);
  const key = "field.estuary";
  const node = (id: string, type: string, properties: Record<string, unknown> = {}) =>
    ({ id, type, properties, events: ["select"], children: [] });
  const explorer = node("overview", "explorer", { timeline: false, panel: false, composer: false, observer: false, maptools: false });
  const snapshot = { protocolVersion: 1, revision: 1, root: {
    id: "root", type: "container", properties: {}, events: [], children: [explorer],
  } };
  await context.route("**/runtime-twin/" + key + "/interface", route => route.fulfill({ json: { twinId: key, urn: "examples.field" } }));
  await context.route("**/api/v1/ui/instances", route => route.fulfill({ json: { id: "field", urn: "examples.field",
    state: { lastAcceptedSequence: 0, snapshot }, stylesheets: {} } }));
  await context.route("**/api/v1/ui/instances/field/ticket", route => route.fulfill({ json: { ticket: "field-ticket" } }));
  const inputs: { nodeId: string; name: string; value: any }[] = [];
  let present = () => {};
  await context.routeWebSocket("**/ui-bus", socket => {
    present = () => { snapshot.revision++; socket.send(JSON.stringify({ type: "snapshot", value: snapshot })); };
    socket.onMessage(data => {
      const frame = JSON.parse(String(data));
      if (frame.ticket) socket.send(JSON.stringify({ type: "ready", value: { lastAcceptedSequence: 0 } }));
      if (frame.type === "input") {
        inputs.push(frame.value);
        const map = snapshot.root.children.find(n => n.id === "map");
        if (map) map.properties.value = frame.value.value;
        present(); socket.send(JSON.stringify({ type: "ack", value: frame.value.sequence }));
      }
    });
  });
  const path = "**/runtime-twin/" + key;
  const reads: string[] = [];
  page.on("request", r => { if (r.resourceType() === "fetch" && r.url().includes("/runtime-twin/")) reads.push(new URL(r.url()).pathname); });
  await context.route(path, route => route.fulfill({ json: { name: "Field estuary", observers: [], observerId: null, canObserve: true } }));
  await context.route(path + "/can-observe", route => route.fulfill({ json: true }));
  await context.route(path + "/observations", route => route.fulfill({ json: [{ id: "64", kind: "observation", name: "Channel" }] }));
  await context.route(path + "/observations/64/geometry*", route => route.fulfill({ json: { name: "Channel", quality: false,
    geoJson: JSON.stringify({ type: "Point", coordinates: [-2.9, 43.3] }) } }));
  await context.route(path + "/timeline", route => route.fulfill({ json: { start: 0, end: 100, events: [
    { id: "t", start: 0, end: 50, changes: 1, revision: "r1" }] } }));
  await page.goto("/runtime/dt/" + key);
  const app = page.locator(".actor-application");
  await expect(app.getByLabel("Observed geometry map")).toBeVisible();
  await expect(app.getByRole("region", { name: "Event timeline" })).toHaveCount(0);
  await expect(app.getByRole("button", { name: "Digital twin control panel" })).toHaveCount(0);
  await expect(app.getByRole("button", { name: "Compose an observation" })).toHaveCount(0);
  expect(reads.filter(r => r.endsWith("/timeline") || r.endsWith("/observations"))).toEqual([]);
  snapshot.root.children = [node("map", "twinmap"), node("history", "timeline", { zoom: false, resizable: false, collapsed: true }),
    node("tree", "twincontrols", { graphs: false }), node("search", "semanticcomposer")];
  present();
  await expect(app.getByRole("combobox", { name: "Compose a concept" })).toBeVisible();
  await expect(app.getByRole("button", { name: "Zoom in timeline" })).toHaveCount(0);
  await expect(app.getByRole("button", { name: "Dataflow" })).toHaveCount(0);
  expect(reads.filter(r => r.endsWith("/timeline"))).toHaveLength(0);
  await app.getByRole("button", { name: "Expand timeline" }).click();
  await app.getByRole("checkbox", { name: "Show Channel on the map" }).check();
  await expect(app.locator(".leaflet-twin-observations-pane svg path")).toHaveCount(1);
  await app.getByRole("button", { name: "Time slice", exact: true }).click();
  await expect.poll(() => inputs.at(-1)).toMatchObject({ nodeId: "history", name: "select",
    value: { kind: "time", start: 0, end: 50, revision: "r1" } });
  expect(reads.filter(r => r.endsWith("/timeline"))).toHaveLength(1);
});

test("the twin map browses observations, switches observers and retains map controls", async ({ page, context }) => {
  test.setTimeout(60_000);
  await dashboard(context, true);
  const twinPath = "/ui/session-monitor?twin=public.estuary";
  const observers = [{ id: "11", name: "Field observer", cohort: "Survey team" },
    { id: "12", name: "River observer", cohort: "Survey team" }];
  await context.route(/\/runtime-twin\/public\.estuary(?:\?observer=\d+)?$/, route => {
    const observerId = new URL(route.request().url()).searchParams.get("observer") || "11";
    return route.fulfill({ json: {
      name: twin.name, observers, observerId, canObserve: true,
      observedGeoJson: JSON.stringify({ type: "Point", coordinates: observerId === "11" ? [-2.93, 43.26] : [-2.87, 43.24] }),
    } });
  });
  const treeRequests: string[] = [];
  await context.route(/\/runtime-twin\/public\.estuary\/observations(?:\?.*)?$/, route => {
    const params = new URL(route.request().url()).searchParams;
    treeRequests.push(params.toString());
    const meadow = { id: "31", name: "River meadow", kind: "observation" };
    return route.fulfill({ json: params.has("q") ? [meadow] : params.has("parent") ? [
      meadow, { id: "32", name: "Elevation", kind: "observation" },
      { id: "33", name: "Survey time", kind: "observation" },
    ] : [{ id: "21", name: "Habitats", kind: "cohort" }] });
  });
  const footprintRequests: string[] = [];
  const detailRequests: string[] = [];
  await context.route(/\/runtime-twin\/public\.estuary\/observations\/\d+\/details$/, route => {
    const id = new URL(route.request().url()).pathname.split("/").at(-2)!;
    detailRequests.push(id);
    return route.fulfill({ json: {
      observable: id === "31" ? "w:Meadow" : "w:Surveyor", semanticType: id === "31" ? "SUBJECT" : "AGENT",
      resolved: true, hasValues: false, dimensions: ["SPACE"], perceivedDimensions: ["SPACE"],
      metadata: id === "31" ? { source: "Field survey" } : {},
    } });
  });
  await context.route(/\/runtime-twin\/public\.estuary\/observations\/\d+\/geometry$/, route => {
    const id = new URL(route.request().url()).pathname.split("/").at(-2)!;
    footprintRequests.push(id);
    if (id === "32") return route.fulfill({ json: {
      name: "Elevation", quality: true, geoJson: null, image: {
        png: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jK2QAAAAASUVORK5CYII=",
        bounds: [-2.929, 43.259, -2.926, 43.262],
      },
    } });
    if (id === "33") return route.fulfill({ json: { name: "Survey time", quality: true, geoJson: null } });
    return route.fulfill({ json: {
      name: "River meadow", quality: false,
      geoJson: JSON.stringify({ type: "Point", coordinates: [-2.932, 43.26] }),
    } });
  });
  await context.route("**/runtime-dashboard/twins/public.estuary/presence", route => route.fulfill({ status: 204 }));
  await context.route("**/runtime-twin/public.estuary/semanticSearch", route => {
    const request = route.request().postDataJSON();
    const match = { id: "w:Meadow", name: "Meadow", matchType: "CONCEPT" };
    return route.fulfill({ json: {
      searchId: 7, requestId: request.requestId, errors: [],
      ...(request.searchMode === "SELECT"
        ? { declaration: "w:Meadow", code: [{ value: "w:Meadow" }], matches: [] }
        : { code: [], matches: [match] }),
    } });
  });
  await context.route("**/runtime-twin/public.estuary/observe", route => {
    expect(route.request().postDataJSON()).toMatchObject({ expression: "w:Meadow", observer: "12", focus: "31" });
    return route.fulfill({ json: 19 });
  });
  await context.route("**/jobs/status/19", route => route.fulfill({ json: { status: "FINISHED" } }));
  await context.route("**/jobs/retrieve/19", route => route.fulfill({ json: { id: 35, empty: false } }));
  const graphRequests: string[] = [];
  await context.route("**/runtime-twin/public.estuary/graphs/dataflow", route => {
    graphRequests.push("dataflow");
    return route.fulfill({ json: {
      root: "flow", truncated: false,
      nodes: [
        { id: "flow", name: "Dataflow", kind: "Dataflow", detail: "" },
        { id: "actuator", name: "Read elevation", kind: "Actuator", detail: "geo:Elevation",
          openEO: { root: { id: "processes", children: [{
            id: "openeo-0", labels: [{ text: "openEO process graph" }], metadata: { expandable: true },
            children: [
              { id: "load", labels: [{ text: "load_collection (source)" }] },
              { id: "reduce", labels: [{ text: "reduce_dimension (output)" }], children: [{
                id: "callback", labels: [{ text: "Callback: reducer" }], metadata: { expandable: true },
                children: [{ id: "mean", labels: [{ text: "mean (source) · result" }] }],
              }] },
            ],
            edges: [{ id: "data", sources: ["load"], targets: ["reduce"], labels: [{ text: "data" }] }],
          }] } } },
      ],
      links: [{ id: "output", source: "flow", target: "actuator", kind: "HAS_CHILD" }],
    } });
  });
  await page.goto(twinPath);
  await expect(page.locator(".leaflet-overlay-pane svg path")).toHaveCount(1);
  const observerButton = page.getByRole("button", { name: "Field observer", exact: true });
  await expect(observerButton).toBeVisible();
  expect(detailRequests).toEqual([]);
  expect(treeRequests).toEqual([]);
  await page.getByRole("button", { name: "Digital twin control panel" }).click();
  const panel = page.getByRole("region", { name: "Digital twin control panel" });
  const handle = (await panel.locator(".panel-handle").boundingBox())!;
  await page.mouse.move(handle.x + 20, handle.y + 10);
  await page.mouse.down();
  await page.mouse.move(handle.x + 100, handle.y + 50, { steps: 4 });
  await page.mouse.up();
  await expect.poll(async () => (await panel.boundingBox())!.x).toBeGreaterThan(handle.x + 50);
  await page.getByRole("button", { name: "Children of Habitats" }).click();
  const meadow = page.getByRole("button", { name: "River meadow", exact: true });
  await meadow.click();
  await expect(meadow).toHaveAttribute("aria-pressed", "true");
  expect(footprintRequests).toEqual([]);
  expect(detailRequests).toEqual([]);
  await meadow.dblclick();
  const meadowCard = page.getByRole("dialog", { name: "River meadow" });
  await expect(meadowCard.getByText("w:Meadow")).toBeVisible();
  await expect(meadowCard.getByText("Field survey")).toBeVisible();
  await meadowCard.getByRole("button", { name: "Close details" }).click();
  expect(detailRequests).toEqual(["31"]);
  const meadowLayer = page.getByRole("checkbox", { name: "Show River meadow on the map" });
  const elevationLayer = page.getByRole("checkbox", { name: "Show Elevation on the map" });
  const surveyLayer = page.getByRole("checkbox", { name: "Show Survey time on the map" });
  const paths = page.locator(".leaflet-twin-observations-pane svg path");
  await meadowLayer.check();
  await expect(paths).toHaveCount(1);
  await elevationLayer.check();
  const elevationImage = page.locator(".leaflet-twin-observations-pane").getByAltText("Elevation");
  await expect(elevationImage).toBeVisible();
  await expect.poll(() => elevationImage.evaluate((image: HTMLImageElement) => image.naturalWidth)).toBeGreaterThan(0);
  await expect(paths).toHaveCount(1);
  await elevationLayer.uncheck();
  await expect(elevationImage).toHaveCount(0);
  await expect(paths).toHaveCount(1);
  await expect(paths.first()).toHaveAttribute("stroke", "#1d5aa3");
  await surveyLayer.check();
  await expect(page.getByText("No computed spatial values are available for Survey time.")).toBeVisible();
  await expect(surveyLayer).not.toBeChecked();
  await expect(paths).toHaveCount(1);
  expect(footprintRequests).toEqual(["31", "32", "33"]);
  await page.getByRole("searchbox", { name: "Search observations" }).fill("meadow");
  await expect(meadowLayer).toBeChecked();
  await expect(paths).toHaveCount(1);
  await observerButton.click();
  await expect(page.getByRole("dialog").getByText("Perceived geometry")).toBeVisible();
  const riverObserver = page.getByRole("dialog").getByRole("button", { name: "River observer" });
  await riverObserver.click();
  await expect(riverObserver).toHaveAttribute("aria-pressed", "true");
  await expect(page.getByRole("dialog", { name: "River observer" }).getByText("w:Surveyor")).toBeVisible();
  await page.getByRole("button", { name: "Close details" }).click();
  expect(detailRequests).toEqual(["31", "11", "12"]);
  expect(graphRequests).toEqual([]);
  await page.getByRole("button", { name: "Dataflow" }).click();
  const flow = page.getByRole("region", { name: "Dataflow explorer" });
  await expect(flow.getByRole("heading", { name: "Dataflow" })).toBeVisible();
  await expect(flow.locator(".sprotty-node")).toHaveCount(2);
  await expect(flow.locator(".sprotty-edge .arrow")).toBeVisible();
  await flow.getByRole("searchbox", { name: "Filter graph elements" }).fill("elevation");
  await expect(flow.getByRole("button", { name: "Dataflow", exact: true })).toHaveCount(0);
  const actuator = flow.getByRole("button", { name: /Read elevation/ });
  await actuator.click();
  await expect(actuator).toHaveAttribute("aria-pressed", "true");
  await expect(flow.locator(".sprotty-node.selected")).toHaveCount(1);
  await expect(flow.getByLabel("Selected graph element")).toContainText("geo:Elevation");
  await flow.getByRole("button", { name: "Fit graph" }).click();
  expect(graphRequests).toEqual(["dataflow"]);
  const expandOpenEO = async () => {
    await flow.getByRole("button", { name: "openEO processes" }).click();
    const diagram = flow.getByRole("region", { name: "Process diagram" });
    const process = diagram.getByRole("button", { name: /openEO process graph/ });
    await expect(process).toHaveAttribute("aria-expanded", "false");
    await expect(diagram.getByText("load_collection (source)", { exact: true })).toHaveCount(0);
    await process.click();
    await expect(diagram.getByText("load_collection (source)", { exact: true })).toBeVisible();
    await expect(diagram.locator(".sprotty-edge .arrow")).toBeVisible();
    const callback = diagram.getByRole("button", { name: /Callback: reducer/ });
    await callback.click();
    await expect(diagram.getByText("mean (source) · result", { exact: true })).toBeVisible();
    await process.click();
    await expect(diagram.getByText("mean (source) · result", { exact: true })).toHaveCount(0);
  };
  await expandOpenEO();
  expect(graphRequests).toEqual(["dataflow"]);
  await flow.getByRole("button", { name: "Reload graph" }).click();
  await expect.poll(() => graphRequests).toEqual(["dataflow", "dataflow"]);
  await expect(flow.getByRole("button", { name: "Reload graph" })).toBeEnabled();
  await expect(flow.locator(".sprotty-edge .arrow")).toBeVisible();
  await actuator.click();
  await expandOpenEO();
  await page.getByRole("button", { name: "Back to map" }).click();
  await expect(panel.getByRole("searchbox")).toHaveValue("meadow");
  expect(treeRequests).toEqual(["", "parent=21", "q=meadow"]);
  await page.getByRole("button", { name: "Options", exact: true }).click();
  await page.getByRole("radio", { name: "No base map" }).check();
  await expect(page.locator(".leaflet-tile")).toHaveCount(0);
  await expect(page.locator(".leaflet-overlay-pane svg path")).toHaveCount(1);
  await expect(paths).toHaveCount(1);
  await page.getByRole("button", { name: "Close control panel" }).click();
  await page.getByRole("button", { name: "Options", exact: true }).click();
  await page.getByRole("button", { name: "Search options" }).click();
  await expect(page.getByRole("radio", { name: "Semantics" })).toBeChecked();
  await page.getByRole("button", { name: "Search options" }).click();
  await page.getByRole("button", { name: "Compose an observation" }).click();
  await page.getByRole("combobox", { name: "Compose a concept" }).fill("Meadow");
  await page.getByRole("option", { name: /Meadow/ }).click();
  await page.getByRole("button", { name: "Observe confirmed expression" }).click();
  await expect(page.getByText("Observation completed.")).toBeVisible();
  await expect(page.getByText("Observation completed.")).toBeHidden({ timeout: 8000 });
  await page.getByRole("button", { name: "Options", exact: true }).click();
  await page.getByRole("button", { name: "Notification history" }).click();
  await expect(page.getByRole("dialog", { name: "Notification history" }).getByText("Observation completed.")).toBeVisible();
  await page.getByRole("button", { name: "Close notification history" }).click();
  await expect(page.getByRole("dialog", { name: "Notification history" })).toHaveCount(0);
  await page.setViewportSize({ width: 390, height: 844 });
  const map = page.getByLabel("Observed geometry map");
  await expect(map).toBeVisible();
  await expect.poll(() => page.locator(".map-stage").evaluate(stage => {
    const map = stage.querySelector(".map-canvas")!.getBoundingClientRect();
    const observer = stage.querySelector(".observer-overlay button")!.getBoundingClientRect();
    const composer = stage.querySelector(".composer-bar")!.getBoundingClientRect();
    return observer.top - map.top < 20 && map.right - observer.right < 20 && composer.right < observer.left;
  })).toBe(true);
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});

test("the timeline browses full history locally and selects committed map periods", async ({ page, context }) => {
  await dashboard(context, false);
  const browserErrors: string[] = [];
  page.on("pageerror", error => browserErrors.push(error.message));
  const path = "**/public/runtime-twin/public.estuary";
  const first = Date.UTC(2026, 8, 1), day = 86_400_000;
  const marsh = { type: "Polygon", coordinates: [[[-2.98, 43.33], [-2.95, 43.31], [-2.92, 43.30],
    [-2.90, 43.31], [-2.95, 43.33], [-2.97, 43.35], [-2.98, 43.33]]] };
  await context.route(path, route => route.fulfill({ json: { name: twin.name, observers: [], observerId: null,
    observedGeoJson: JSON.stringify(marsh), canObserve: false } }));
  const events = [
    { id: "spring", type: "estuary:TidalFlood", name: "Spring tide", start: first + day, end: first + 4*day,
      observation: "51", activity: "301", changes: 3 },
    { id: "surge", type: "estuary:TidalFlood", name: "Storm surge", start: first + 2*day, end: first + 3*day, changes: 2 },
    { id: "crest", type: "estuary:TidalFlood", name: "Second crest", start: first + 2*day, end: first + 3*day, changes: 1 },
    { id: "survey", type: "ecology:BirdSurvey", name: "Autumn survey", start: first + 6*day, end: first + 9*day, changes: 0 },
    { id: "step", start: first + 4*day, end: first + 5*day, revision: "slice-5", changes: 2 },
  ];
  let historyReads = 0, footprintReads = 0;
  let historyEnd = first + 10 * day;
  await context.route(path + "/timeline", route => {
    historyReads++;
    return route.fulfill({ json: { start: first, end: historyEnd, events: events.filter(e => e.end <= historyEnd) } });
  });
  await context.route(path + "/timeline/301/51/geometry", route => {
    footprintReads++;
    return route.fulfill({ json: { quality: false, geoJson: JSON.stringify({ type: "Point", coordinates: [-2.95, 43.33] }) } });
  });
  await context.route(path + "/observations", route => route.fulfill({ json: [{ kind: "observation", id: "32", name: "Water depth" }] }));
  const reads: string[] = [];
  await context.route(path + "/observations/32/geometry*", route => {
    reads.push(new URL(route.request().url()).search);
    return route.fulfill({ json: { quality: true, name: "Water depth", image: {
      bounds: [-2.97, 43.31, -2.94, 43.33], png: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=" } } });
  });
  await page.goto("/runtime/dt/public.estuary");
  const timeline = page.getByRole("region", { name: "Event timeline" });
  await expect(timeline.getByRole("button", { name: "Spring tide" })).toBeVisible();
  await expect(timeline.getByText("Bird Survey", { exact: true })).toBeVisible();
  await timeline.getByRole("button", { name: "Spring tide" }).hover();
  await expect(page.getByRole("tooltip")).toContainText("3 changed observations");
  await timeline.getByRole("button", { name: /2 overlapping/ }).click();
  await page.getByRole("button", { name: /Second crest/ }).click();
  await expect(page.getByRole("region", { name: "Event details" })).toContainText("1 changed observation");
  await page.keyboard.press("Escape");
  await timeline.getByRole("button", { name: "Zoom in timeline" }).click();
  await timeline.getByRole("button", { name: "Pan later" }).click();
  await timeline.getByRole("button", { name: "Fit entire history" }).click();
  expect([historyReads, footprintReads, reads.length]).toEqual([1, 0, 0]);
  await page.getByRole("button", { name: "Digital twin control panel" }).click();
  await page.getByRole("checkbox", { name: "Show Water depth on the map" }).check();
  await expect(page.getByAltText("Water depth")).toBeVisible();
  await page.getByRole("button", { name: "Close control panel" }).click();
  await timeline.getByRole("button", { name: "Spring tide" }).click();
  await expect(page.locator(".leaflet-twin-observations-pane svg path")).toHaveCount(1);
  await expect.poll(() => reads.at(-1)).toBe(`?from=${first+day}&to=${first+4*day}`);
  expect(footprintReads).toBe(1);
  await page.keyboard.press("Escape");
  await timeline.getByRole("button", { name: "Time slice", exact: true }).click();
  await expect.poll(() => reads.at(-1)).toContain("revision=slice-5");
  await expect(page.locator(".leaflet-twin-observations-pane svg path")).toHaveCount(0);
  await page.keyboard.press("Escape");
  await expect(page.getByRole("region", { name: "Event details" })).toHaveCount(0);
  const axis = timeline.getByRole("slider");
  await axis.scrollIntoViewIfNeeded();
  const box = (await axis.boundingBox())!;
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  const before = reads.length;
  await page.mouse.move(box.x + box.width * .7, box.y + box.height / 2, { steps: 7 });
  expect(reads.length).toBe(before);
  await page.mouse.up();
  await expect.poll(() => reads.length).toBe(before + 1);
  await axis.press("Home");
  await expect.poll(() => reads.at(-1)).toBe(`?from=${first}&to=${first}`);
  await timeline.getByRole("button", { name: "Latest", exact: true }).click();
  await expect.poll(() => reads.at(-1)).toBe("");
  const handle = timeline.getByRole("separator");
  for (let i = 0; i < 16; i++) await handle.press("ArrowUp");
  const size = () => page.locator(".twin-map").evaluate(el =>
    el.querySelector(".twin-timeline")!.getBoundingClientRect().height / el.getBoundingClientRect().height);
  expect(await size()).toBeLessThanOrEqual(.33);
  await handle.dblclick();
  await page.mouse.click(10, 230);
  await expect(page.getByRole("tooltip")).toHaveCount(0);
  if (process.env.KLAB_CAPTURE_LIVE_MAP)
    await expect.poll(() => page.locator("img.leaflet-tile-loaded").count()).toBeGreaterThan(3);
  await page.screenshot({ path: "../../../../target/ui-scaffolding-validation/twin-timeline-desktop.png" });
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(axis).toBeVisible();
  const heading = page.getByRole("heading", { name: twin.name });
  await expect.poll(() => heading.evaluate(el => Math.max(el.scrollWidth - el.clientWidth, el.scrollHeight - el.clientHeight))).toBeLessThanOrEqual(1);
  expect(await size()).toBeLessThanOrEqual(.33);
  await page.screenshot({ path: "../../../../target/ui-scaffolding-validation/twin-timeline-mobile.png" });
  await timeline.getByRole("button", { name: "Minimize timeline" }).click();
  await expect(axis).toHaveCount(0);
  await timeline.getByRole("button", { name: "Expand timeline" }).click();
  await expect(axis).toBeVisible();
  expect(historyReads).toBe(1);

  await page.setViewportSize({ width: 1280, height: 720 });
  historyEnd = first + day;
  await timeline.getByRole("button", { name: "Refresh timeline" }).click();
  await expect(axis.getByText(/04:00:00/)).toBeVisible();
  const labels = await axis.locator(".axis-tick").allTextContents();
  expect(new Set(labels).size).toBe(labels.length);
  expect(parseFloat(await axis.getByText(/04:00:00/).evaluate(el => (el as HTMLElement).style.left))).toBeCloseTo(100 / 6);
  await timeline.screenshot({ path: "../../../../target/ui-scaffolding-validation/twin-timeline-day.png" });
  historyEnd = first + 900;
  await timeline.getByRole("button", { name: "Refresh timeline" }).click();
  await expect(axis.getByText("00:00:00.900")).toBeVisible();
  expect(parseFloat(await axis.getByText("00:00:00.200").evaluate(el => (el as HTMLElement).style.left))).toBeCloseTo(200 / 9);
  await timeline.screenshot({ path: "../../../../target/ui-scaffolding-validation/twin-timeline-millisecond.png" });
  expect(browserErrors).toEqual([]);
});

test.describe("touch timeline", () => {
  test.use({ hasTouch: true, isMobile: true, viewport: { width: 390, height: 844 } });
  test("opens event details and resets the map period by tap", async ({ page, context }) => {
    await dashboard(context, false);
    const path = "**/public/runtime-twin/public.estuary";
    await context.route(path, route => route.fulfill({ json: { name: twin.name, observers: [], observerId: null,
      observedGeoJson: null, canObserve: false } }));
    await context.route(path + "/timeline", route => route.fulfill({ json: { start: 0, end: 100, events: [
      { id: "survey", start: 35, end: 65, type: "ecology:Survey", name: "Bird survey", changes: 1 }] } }));
    await page.goto("/runtime/dt/public.estuary");
    const timeline = page.getByRole("region", { name: "Event timeline" });
    await timeline.getByRole("button", { name: "Bird survey" }).tap();
    const details = page.getByRole("region", { name: "Event details" });
    await expect(details).toContainText("1 changed observation");
    await details.getByRole("button", { name: "Close event details" }).tap();
    await timeline.getByRole("button", { name: "Latest", exact: true }).tap();
    await timeline.getByRole("button", { name: "Minimize timeline" }).tap();
    await expect(timeline.getByRole("slider")).toHaveCount(0);
    await timeline.getByRole("button", { name: "Expand timeline" }).tap();
    await expect(timeline.getByRole("slider")).toBeVisible();
  });
});

test("the embedded twin URL renders the public map without dashboard chrome", async ({ page, context, baseURL }) => {
  await dashboard(context, false);
  await context.route("**/public/runtime-twin/public.estuary", route => route.fulfill({ json: {
    name: twin.name, observers: [], observerId: null, observedGeoJson: null, canObserve: false,
  } }));
  await context.route("**/public/runtime-twin/public.estuary/observations", route => route.fulfill({ json: [
    { id: "31", name: "River meadow", kind: "observation" },
  ] }));
  await context.route("**/public/runtime-twin/public.estuary/graphs/provenance", route => route.fulfill({ json: {
    root: "provenance", truncated: false,
    nodes: [
      { id: "provenance", name: "Provenance", kind: "Provenance", detail: "" },
      { id: "activity", name: "Observe meadow", kind: "Activity", detail: "RESOLUTION" },
      { id: "agent", name: "Surveyor", kind: "Agent", detail: "USER" },
    ],
    links: [
      { id: "root-activity", source: "provenance", target: "activity", kind: "HAS_CHILD" },
      { id: "activity-agent", source: "activity", target: "agent", kind: "BY_AGENT" },
    ],
  } }));
  let requests = 0;
  let releaseFirst = () => {};
  const firstResponse = new Promise<void>(resolve => { releaseFirst = resolve; });
  await context.route("**/public/runtime-twin/public.estuary/observations/31/geometry", async route => {
    const first = ++requests === 1;
    if (first) await firstResponse;
    await route.fulfill({ json: {
      name: "River meadow", quality: false,
      geoJson: JSON.stringify({ type: "Point", coordinates: [-2.93, 43.26] }),
    } }).catch(error => { if (!first) throw error; });
  });
  await page.setContent(`<iframe title="Twin" src="${baseURL}/ui/session-monitor?twin=public.estuary&amp;embed=1" width="680" height="510"></iframe>`);
  const frame = page.frameLocator('iframe[title="Twin"]');
  await expect(frame.getByLabel("Observed geometry map")).toBeVisible();
  await expect(frame.getByRole("link", { name: "Open in Runtime" })).toHaveAttribute("target", "_blank");
  await expect(frame.getByRole("link", { name: "Open in Runtime" })).toHaveAttribute("href", "dt/public.estuary");
  await expect(frame.getByRole("link", { name: "Service dashboard" })).toHaveCount(0);
  await expect(frame.getByRole("button", { name: "Compose an observation" })).toBeDisabled();
  await frame.getByRole("button", { name: "Digital twin control panel" }).click();
  const showMeadow = frame.getByRole("checkbox", { name: "Show River meadow on the map" });
  const paths = frame.locator(".leaflet-twin-observations-pane svg path");
  await showMeadow.check();
  await expect.poll(() => requests).toBe(1);
  await showMeadow.uncheck();
  releaseFirst();
  await showMeadow.check();
  await expect(paths).toHaveCount(1);
  expect(requests).toBe(2);
  await showMeadow.uncheck();
  await expect(paths).toHaveCount(0);
  await frame.getByRole("button", { name: "Provenance", exact: true }).click();
  const provenance = frame.getByRole("region", { name: "Provenance explorer" });
  await expect(provenance.locator(".sprotty-node")).toHaveCount(3);
  await expect(provenance.locator(".sprotty-edge")).toHaveCount(2);
  await provenance.getByRole("button", { name: "Back to map" }).click();
  await expect(frame.getByLabel("Observed geometry map")).toBeVisible();
});

test("deletion requires confirmation and leaves the other twins and sessions in place", async ({ page, context }) => {
  await dashboard(context, true);
  const ownedTwin = { ...twin, canDelete: true };
  const session = { id: "public", name: "Field surveys", canCreateTwin: true, canDelete: true, twins: [
    ownedTwin,
    { ...ownedTwin, id: "public.marsh", name: "Marsh" },
    { ...ownedTwin, id: "public.dune", name: "Dune" },
  ] };
  const shared = { id: "shared", name: "Shared session", canCreateTwin: false, canDelete: false, twins: [
    { ...twin, id: "shared.other", name: "Read-only twin", canDelete: false },
  ] };
  const sessions = [session, shared];
  await page.route("**/runtime-dashboard", route =>
    route.fulfill({ json: { canCreateSession: true, sessions } }));
  const deletes: string[] = [];
  await page.route("**/runtime-dashboard/twins/public.estuary", route => {
    expect(route.request().method()).toBe("DELETE");
    expect(route.request().headers().authorization).toBe("Bearer webui_fixture");
    deletes.push("twin");
    session.twins.shift();
    return route.fulfill({ status: 204 });
  });
  await page.route("**/runtime-dashboard/sessions/public", route => {
    expect(route.request().method()).toBe("DELETE");
    expect(route.request().postDataJSON()).toEqual(["public.marsh", "public.dune"]);
    deletes.push("session");
    sessions.shift();
    return route.fulfill({ status: 204 });
  });
  await page.goto("/tests/theme.html");
  const deleteTwin = page.getByRole("button", { name: /Delete digital twin Estuary/ });
  await expect(page.getByRole("button", { name: "Delete session Shared session" })).toHaveCount(0);
  await expect(page.getByRole("button", { name: /Delete digital twin Read-only/ })).toHaveCount(0);
  await deleteTwin.click();
  await expect(page.getByText(/and its data will be permanently deleted/)).toBeVisible();
  await page.getByRole("button", { name: "Cancel" }).click();
  expect(deletes).toEqual([]);
  await deleteTwin.click();
  await page.getByRole("button", { name: "Delete", exact: true }).click();
  await expect(deleteTwin).toHaveCount(0);
  await page.getByRole("button", { name: "Delete session Field surveys" }).click();
  await expect(page.getByText("All 2 digital twins in this session and their data will be permanently deleted.")).toBeVisible();
  await page.getByRole("button", { name: "Delete", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Field surveys" })).toHaveCount(0);
  await expect(page.getByRole("link", { name: /Read-only twin/ })).toBeVisible();
  expect(deletes).toEqual(["twin", "session"]);
});

test("the open panel picks up sessions and twins added and removed elsewhere", async ({ page, context }) => {
  await dashboard(context, true);
  await page.clock.install();
  const session = { id: "field", name: "Field surveys", canCreateTwin: true, twins: [] as typeof twin[] };
  const sessions = [] as (typeof session)[];
  await context.route("**/runtime-dashboard", route => {
    expect(route.request().headers().authorization).toBe("Bearer webui_fixture");
    return route.fulfill({ json: { canCreateSession: true, sessions } });
  });
  await page.goto("/tests/theme.html");
  await expect(page.getByText("No sessions available.")).toBeVisible();

  sessions.push(session);
  await page.clock.fastForward(20_000);
  await expect(page.getByRole("heading", { name: session.name })).toBeVisible();
  await expect(page.getByText("No digital twins yet.")).toBeVisible();
  const preamble = page.locator(".twin-preamble");
  await expect(preamble.getByText("Browse sessions and manage their digital twins.")).toBeVisible();
  await expect(preamble.getByRole("button", { name: "New session" })).toBeVisible();
  await expect(preamble.getByRole("button", { name: "Refresh digital twins" }).locator(".q-icon"))
    .toHaveCSS("font-size", "15px");
  expect(await preamble.locator(".preamble-row").evaluate((row) => {
    const description = row.querySelector("p")!.getBoundingClientRect();
    const toolbar = row.querySelector(".toolbar")!.getBoundingClientRect();
    return Math.abs(description.top + description.height / 2 - toolbar.top - toolbar.height / 2) < 1
      && Math.abs(row.getBoundingClientRect().right - toolbar.right) < 1;
  })).toBe(true);
  await expect(page.locator(".extension-card .q-separator")).toHaveCount(0);
  await expect(page.locator(".session-list .session").first()).toHaveCSS("border-top-width", "0px");
  await expect(page.getByRole("button", { name: "New session" })).toHaveCSS("font-size", "12px");
  await expect(page.getByRole("button", { name: /Create new twin/ })).toHaveCSS("font-size", "12px");

  await page.getByRole("button", { name: /Create new twin/ }).click();
  const draft = page.getByRole("textbox", { name: "Name" });
  await draft.fill("Unsubmitted twin");
  session.twins.push(twin);
  await page.clock.fastForward(20_000);
  await expect(page.locator(".twin-badge").filter({ hasText: "Estuary habitat" })).toHaveCount(1);
  const badge = page.getByRole("link", { name: /Estuary habitat/ });
  await expect(draft).toHaveValue("Unsubmitted twin");
  await page.getByRole("button", { name: "Cancel" }).click();
  await expect(badge).toBeVisible();

  session.twins.pop();
  await page.clock.fastForward(20_000);
  await expect(badge).toHaveCount(0);
  await expect(page.getByText("No digital twins yet.")).toBeVisible();

  sessions.pop();
  await page.clock.fastForward(20_000);
  await expect(page.getByRole("heading", { name: session.name })).toHaveCount(0);
  await expect(page.getByText("No sessions available.")).toBeVisible();
});

test("signed-in users can create a session and configure a twin in it", async ({ page, context }) => {
  await dashboard(context, true);
  const sessions = [{ id: "personal", name: "Personal session", canCreateTwin: true, twins: [] as typeof twin[] }];
  await page.route("**/runtime-dashboard", route => {
    expect(route.request().headers().authorization).toBe("Bearer webui_fixture");
    return route.fulfill({ json: { canCreateSession: true, sessions } });
  });
  await page.route("**/runtime-dashboard/sessions", route => {
    expect(route.request().postDataJSON()).toEqual({ name: "Field surveys" });
    const session = { id: "field", name: "Field surveys", canCreateTwin: true, twins: [] };
    sessions.push(session);
    return route.fulfill({ json: session });
  });
  await page.route("**/runtime-dashboard/sessions/field/twins", route => {
    expect(route.request().postDataJSON()).toMatchObject({
      name: twin.name, description: twin.description, persistence: "EXPLICIT_ACTION", access: "*",
    });
    sessions[1].twins.push(twin);
    return route.fulfill({ json: twin });
  });
  await page.goto("/tests/theme.html");
  await page.getByRole("button", { name: "New session" }).click();
  await page.getByRole("textbox", { name: "Name" }).fill("Field surveys");
  await page.getByRole("button", { name: "Create session" }).click();
  await page.getByRole("button", { name: "Create new twin in Field surveys" }).click();
  await page.getByRole("textbox", { name: "Name" }).fill(twin.name);
  await page.getByRole("textbox", { name: "Description" }).fill(twin.description);
  await page.getByText("Until service shutdown", { exact: true }).click();
  await page.getByRole("option", { name: "Until explicitly deleted" }).click();
  await page.getByRole("textbox", { name: "Access permissions" }).fill("*");
  await page.getByRole("button", { name: "Create twin", exact: true }).click();
  await expect(page.getByRole("link", { name: /Estuary habitat/ })).toBeVisible();
});

test("the project deployment form previews and opens a twin on the Runtime", async ({ page, context }) => {
  await dashboard(context, true);
  await context.route("**/runtime-dashboard", route => route.fulfill({ json: { canCreateSession: true, sessions: [] } }));
  await context.route("**/api/v1/twin-deployments/prepare", route => {
    expect(route.request().headers()["content-type"]).toBe("application/json");
    expect(route.request().postDataJSON()).toMatchObject({
      folder: "stage4.basin", kind: "PROJECT", dependencies: ["project:stage4.shared", "stage4.terrain"],
    });
    return route.fulfill({ json: {
      id: "plan", project: "stage4.basin", revision: "0123456789abcdef", name: "Basin",
      dependencies: [{ project: "stage4.shared", revision: "one" }, { project: "stage4.terrain", revision: "two" }],
      needsExtent: true, initialization: { steps: [{ urn: "basin:grid", kind: "GRID" }], diagnostics: [] },
    } });
  });
  await context.route("**/api/v1/twin-deployments/confirm", route => {
    expect(route.request().headers()["content-type"]).toBe("application/json");
    expect(route.request().postDataJSON()).toMatchObject({ plan: "plan", bounds: [-3, 43, -2, 44] });
    return route.fulfill({ json: { id: "job", state: "INITIALIZING", url: null, error: null } });
  });
  await context.route("**/api/v1/twin-deployments/job", route => route.fulfill({ json: {
    id: "job", state: "READY", url: "http://localhost/runtime/dt/field.basin", error: null,
  } }));
  await page.goto("/tests/theme.html?deployProject=stage4.basin");
  await expect(page.getByRole("textbox", { name: "Project URN" })).toHaveValue("stage4.basin");
  await page.getByRole("checkbox", { name: "Override project dependencies" }).click();
  await page.getByRole("textbox", { name: "Dependency project URNs" }).fill("project:stage4.shared, stage4.terrain");
  await page.getByRole("button", { name: "Preview deployment" }).click();
  await expect(page.getByRole("listitem").filter({ hasText: "stage4.shared" })).toBeVisible();
  await expect(page.getByText("basin:grid", { exact: true })).toBeVisible();
  await page.getByRole("textbox", { name: "West, south, east, north (WGS84)" }).fill("-3,43,-2,44");
  await page.getByRole("button", { name: "Deploy twin" }).click();
  await expect(page.getByRole("link", { name: "Open twin" })).toHaveAttribute("href", "http://localhost/runtime/dt/field.basin");
});
