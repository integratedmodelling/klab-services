import { expect, test } from "@playwright/test";

test("configures storage and confirms a restore at desktop and mobile widths", async ({ page }) => {
  const backup = {
    name: "resources-manual-12345678-1234-1234-1234-123456789012-1796641660358-12345678-1234-1234-1234-123456789012.klabbackup",
    size: 8382, modifiedAt: 1796641660358,
  };
  const writes: string[] = [];
  let databaseRequests = 0;
  let permissions = ["ADMINISTER"];
  const status = {
    activeBackend: "nitrite", configuredBackend: "nitrite", mongoDatabase: null as string | null,
    backupDirectory: "C:\\Resources\\backups", intervalMinutes: 0, backupsToKeep: 7,
    backupKeyAvailable: true, restartRequired: false, pendingRestore: null as string | null,
    backups: [] as typeof backup[],
  };

  await page.route(/\/src\/services\/auth\.ts(?:\?.*)?$/, route => route.fulfill({
    contentType: "text/javascript",
    body: `
      export const authState = {ready: true, enabled: true, authenticated: true, username: "admin"};
      export async function initializeAuthentication() {}
      export async function accessToken() { return "fixture_admin"; }
      export function invalidateServiceAuthentication() {}
      export async function login() {}
      export async function logout() {}
    `,
  }));
  await page.route("**/public/ui/config", route => route.fulfill({ json: {
    serviceType: "RESOURCES", title: "k.LAB Resources service", logoUrl: "klab-logo.svg",
    authentication: { enabled: true }, links: [], modules: {}, panels: [],
    pages: [{ name: "database", title: "Database", component: "resources-database",
      description: "Configure durable Resources storage and backups.", requiresAuthentication: true, administration: true }],
  } }));
  await page.route("**/public/status", route => route.fulfill({ json: { operational: true } }));
  await page.route("**/public/capabilities", route => route.fulfill({ json: { permissions } }));
  await page.route(/\/ui\/(administration|database)$/, route => route.fulfill({
    path: "tests/theme.html", contentType: "text/html",
  }));
  await page.route("**/api/v1/admin/settings**", route => route.fulfill({ json: [] }));
  await page.route("**/api/v1/admin/database**", route => {
    databaseRequests++;
    const request = route.request();
    expect(request.headers().authorization).toBe("Bearer fixture_admin");
    const method = request.method();
    if (method === "PUT") {
      writes.push("configure");
      const { backend, mongoDatabase, intervalMinutes } = request.postDataJSON();
      expect(request.postDataJSON().mongoUri).toBe("mongodb://user:test@mongo.example");
      Object.assign(status, { configuredBackend: backend, mongoDatabase, intervalMinutes, restartRequired: true });
    } else if (method === "POST" && request.url().endsWith("/backup")) {
      writes.push("backup");
      status.backups = [backup];
      return route.fulfill({ json: backup });
    } else if (method === "POST") {
      writes.push("restore");
      expect(request.postDataJSON().backup).toBe(backup.name);
      status.pendingRestore = backup.name;
    } else if (method === "DELETE") {
      writes.push("cancel");
      status.pendingRestore = null;
    }
    return route.fulfill({ json: status });
  });

  await page.goto("/ui/administration");
  await expect(page.getByRole("heading", { name: "Administration" })).toBeVisible();
  await expect(page.getByRole("link", { name: "Database", exact: true })).toHaveCount(0);
  expect(databaseRequests).toBe(0);
  await page.getByRole("tab", { name: "Database", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Storage" })).toBeVisible();
  await page.getByLabel("Database backend").click();
  await page.getByRole("option", { name: "MongoDB" }).click();
  await page.getByLabel("MongoDB database", { exact: true }).fill("resources");
  await page.getByLabel("MongoDB connection URI").fill("mongodb://user:test@mongo.example");
  await page.getByLabel("Automatic backup interval (minutes)").fill("60");
  await page.getByRole("button", { name: "Save settings" }).click();
  await expect(page.getByText("Database settings saved.")).toBeVisible();
  await expect(page.getByLabel("MongoDB connection URI")).toHaveValue("");
  await page.getByRole("button", { name: "Back up now" }).click();
  await expect(page.getByText("Encrypted backup created.")).toBeVisible();
  const restore = page.getByRole("button", { name: /^Restore backup from/ });
  await expect(restore).toBeVisible();
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: test.info().outputPath("desktop.png"), fullPage: true });
  await restore.click();
  await expect(page.getByRole("dialog").getByText(backup.name, { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "Cancel", exact: true })).toBeFocused();
  await page.screenshot({ path: test.info().outputPath("desktop-restore.png"), animations: "disabled" });
  await page.getByRole("button", { name: "Cancel", exact: true }).click();
  await expect(page.getByRole("dialog")).toBeHidden();

  await page.setViewportSize({ width: 390, height: 844 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: test.info().outputPath("mobile.png"), fullPage: true });
  await restore.click();
  await expect(page.getByRole("heading", { name: "Restore this backup?" })).toBeVisible();
  await expect(page.getByRole("dialog").getByText(backup.name, { exact: true })).toBeVisible();
  await page.screenshot({ path: test.info().outputPath("mobile-restore.png"), animations: "disabled" });
  await page.getByRole("button", { name: "Cancel", exact: true }).click();
  expect(writes).toEqual(["configure", "backup"]);
  await restore.click();
  await page.getByRole("button", { name: "Queue restore" }).click();
  await expect(page.getByText("Restore queued for the next service restart.")).toBeVisible();
  await page.getByRole("button", { name: "Cancel restore" }).click();
  await expect(page.getByText("Queued restore cancelled.")).toBeVisible();
  expect(writes).toEqual(["configure", "backup", "restore", "cancel"]);

  await page.goto("/ui/database");
  await expect(page.getByRole("tab", { name: "Database", exact: true })).toHaveAttribute("aria-selected", "true");
  await expect(page.getByRole("heading", { name: "Storage" })).toBeVisible();

  permissions = ["READ"];
  const authorizedRequests = databaseRequests;
  await page.goto("/ui/database");
  await expect(page.getByText("Administrator permission is required to manage this service.")).toBeVisible();
  await expect(page.getByRole("tab", { name: "Database", exact: true })).toHaveCount(0);
  expect(databaseRequests).toBe(authorizedRequests);
});
