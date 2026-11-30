import { expect, test, type BrowserContext } from "@playwright/test";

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
  await context.route("**/ui/session-monitor?*", route =>
    route.fulfill({ path: "tests/theme.html", contentType: "text/html" }));
  await context.route("https://tile.openstreetmap.org/**", route => route.fulfill({
    contentType: "image/png",
    body: Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=", "base64"),
  }));
}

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
  await expect(detail.getByText(twin.name, { exact: true })).toBeVisible();
  await expect(detail.getByLabel("Observed geometry map")).toBeVisible();
  await expect(detail.getByText("No observed geometry yet")).toBeVisible();
});

test("the twin map browses observations, switches observers and retains map controls", async ({ page, context }) => {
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
  await context.route(/\/runtime-twin\/public\.estuary\/observations(?:\?.*)?$/, route => {
    const params = new URL(route.request().url()).searchParams;
    const meadow = { id: "31", name: "River meadow", kind: "observation" };
    return route.fulfill({ json: params.has("q") ? [meadow] : params.has("parent") ? [
      meadow, { id: "32", name: "Elevation", kind: "observation" },
      { id: "33", name: "Survey time", kind: "observation" },
    ] : [{ id: "21", name: "Habitats", kind: "cohort" }] });
  });
  const footprintRequests: string[] = [];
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
        { id: "actuator", name: "Read elevation", kind: "Actuator", detail: "geo:Elevation" },
      ],
      links: [{ id: "output", source: "flow", target: "actuator", kind: "HAS_CHILD" }],
    } });
  });
  await page.goto(twinPath);
  await expect(page.locator(".leaflet-overlay-pane svg path")).toHaveCount(1);
  await expect(page.getByText("Field observer", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Twin tools" }).click();
  await page.getByRole("button", { name: "Observation tree" }).click();
  await page.getByRole("button", { name: "Children of Habitats" }).click();
  const meadow = page.getByRole("button", { name: "River meadow", exact: true });
  await meadow.click();
  await expect(meadow).toHaveAttribute("aria-pressed", "true");
  expect(footprintRequests).toEqual([]);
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
  await page.getByRole("button", { name: "Pin overlay" }).click();
  await expect(page.getByRole("button", { name: "Pin overlay" })).toHaveAttribute("aria-pressed", "true");
  await page.getByRole("button", { name: "Observers", exact: true }).click();
  await page.getByRole("button", { name: "River observer" }).click();
  await expect(page.getByRole("button", { name: "River observer" })).toHaveAttribute("aria-pressed", "true");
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
  await flow.getByRole("button", { name: "Reload graph" }).click();
  await expect.poll(() => graphRequests).toEqual(["dataflow", "dataflow"]);
  await expect(flow.locator(".sprotty-edge .arrow")).toBeVisible();
  await page.getByRole("button", { name: "Back to map" }).click();
  await page.getByRole("button", { name: "Options" }).click();
  await page.getByRole("radio", { name: "No base map" }).check();
  await expect(page.locator(".leaflet-tile")).toHaveCount(0);
  await expect(page.locator(".leaflet-overlay-pane svg path")).toHaveCount(1);
  await expect(paths).toHaveCount(1);
  await page.getByRole("button", { name: "Close overlay" }).click();
  await page.getByRole("button", { name: "Compose an observation" }).hover();
  await page.getByRole("combobox", { name: "Compose a concept" }).fill("Meadow");
  await page.getByRole("option", { name: /Meadow/ }).click();
  await page.getByRole("button", { name: "Observe confirmed expression" }).click();
  await expect(page.getByText("Observation completed.")).toBeVisible();
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.getByLabel("Observed geometry map")).toBeVisible();
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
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
  await expect(frame.getByRole("link", { name: "Service dashboard" })).toHaveCount(0);
  await expect(frame.getByRole("button", { name: "Compose an observation" })).toBeDisabled();
  await frame.getByRole("button", { name: "Twin tools" }).click();
  await frame.getByRole("button", { name: "Observation tree" }).click();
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
