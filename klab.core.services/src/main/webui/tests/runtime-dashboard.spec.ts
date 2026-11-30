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
    panels: [{ id: "runtime-overview", title: "Digital twins", component: "runtime-overview", requiresAuthentication: false }],
    pages: [{ name: "session-monitor", title: "Digital twins", component: "runtime-workspace", requiresAuthentication: false }],
  } }));
  await context.route("**/public/status", route => route.fulfill({ json: { operational: true } }));
  await context.route("**/public/capabilities", route => route.fulfill({ json: {} }));
  await context.route("**/ui/session-monitor?*", route =>
    route.fulfill({ path: "tests/theme.html", contentType: "text/html" }));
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
  await context.route("**/public/runtime-dashboard/twins/public.estuary", route => route.fulfill({ json: twin }));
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
  await expect(detail.getByRole("heading", { name: twin.name })).toBeVisible();
  await expect(detail.getByText("The digital twin workspace is under development.")).toBeVisible();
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
