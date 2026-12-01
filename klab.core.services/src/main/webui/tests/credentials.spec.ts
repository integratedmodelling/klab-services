import { test, expect } from "@playwright/test";

const basic = { id: "basic", label: "Username and password", mechanism: "basic", fields: [
  { name: "username", label: "Username", secret: false, required: true },
  { name: "password", label: "Password", secret: true, required: true },
] };

test("credential editor reads only metadata and preserves write-only secrets when saving", async ({ page }) => {
  let sets = [{ key: "set-1", host: "https://github.com/org", description: "Repository", schema: "basic",
    parameters: { username: "git" }, configuredFields: ["username", "password"],
    privileges: { public: false, allowedUsers: ["alice"], allowedGroups: [], excludedUsers: [], excludedGroups: [] } }];
  const writes: any[] = [];
  await page.route("**/credentials/schemata", route => route.fulfill({ json: [basic] }));
  await page.route(/\/credentials(?:\?.*)?$/, async route => {
    const request = route.request();
    if (request.method() === "POST") {
      const payload = request.postDataJSON(); writes.push(payload);
      sets = [{ ...sets[0], description: payload.credentials.name }];
      return route.fulfill({ json: sets[0] });
    }
    if (request.method() === "DELETE") { sets = []; return route.fulfill({ json: true }); }
    return route.fulfill({ json: sets });
  });
  await page.goto("/tests/credentials.html");
  await page.getByRole("button", { name: "Edit", exact: true }).click();
  await expect(page.getByLabel("Password *")).toHaveValue("");
  await expect(page.getByLabel("Username *")).toHaveValue("git");
  await page.getByLabel("Name", { exact: true }).fill("Renamed repository");
  await page.getByRole("button", { name: "Save credential set", exact: true }).click();
  await expect.poll(() => writes.length).toBe(1);
  expect(writes[0].credentials.id).toBe("set-1");
  expect(writes[0].credentials.parameters).toEqual({ username: "git" });
  expect(writes[0].credentials.privileges.allowedUsers).toEqual(["alice"]);
  await expect(page.getByText("Renamed repository", { exact: true })).toBeVisible();
  page.on("dialog", dialog => dialog.accept());
  await page.getByRole("button", { name: "Delete", exact: true }).click();
  await expect(page.getByText("No credential sets configured.")).toBeVisible();
});

test("Git access token can be created, retained and rotated through its masked field", async ({ page }) => {
  const tokenSchema = { id: "token", label: "Git access token", mechanism: "basic", fields: [
    { name: "username", label: "Username", secret: false, required: true },
    { name: "token", label: "Personal access token", secret: true, required: true },
  ] };
  const stored = { key: "git-set", host: "https://github.com/org", description: "Repository", schema: "token",
    parameters: { username: "git" }, configuredFields: ["username", "token"],
    privileges: { public: false, allowedUsers: [], allowedGroups: [], excludedUsers: [], excludedGroups: [] } };
  const writes: Record<string, string>[] = [];
  await page.route("**/credentials/schemata", route => route.fulfill({ json: [basic, tokenSchema] }));
  await page.route("**/credentials", route => {
    if (route.request().method() === "POST") {
      writes.push(route.request().postDataJSON().credentials.parameters);
      return route.fulfill({ json: stored });
    }
    return route.fulfill({ json: writes.length ? [stored] : [] });
  });
  await page.goto("/tests/credentials.html");
  await page.getByLabel("Name", { exact: true }).fill(stored.description);
  await page.getByLabel("Endpoint URL").fill(stored.host);
  await page.getByLabel("Password *").fill("discard-on-schema-change");
  await page.getByRole("combobox", { name: "Authentication schema" }).click();
  await page.getByRole("option", { name: "Git access token" }).click();

  const token = page.getByLabel("Personal access token *");
  const username = page.getByLabel("Username *");
  const save = page.getByRole("button", { name: "Save credential set" });
  await expect(page.getByLabel("Password *")).toHaveCount(0);
  await expect(token).toHaveAttribute("type", "password");
  await expect(token).toHaveJSProperty("required", true);
  await username.fill("git");
  await token.fill("first-fixture-token");
  await save.click();
  await expect(page.getByRole("heading", { name: "Edit credential set" })).toBeVisible();
  expect(writes).toEqual([{ username: "git", token: "first-fixture-token" }]);
  await expect(token).toHaveValue("");
  await expect(token).toHaveJSProperty("required", false);
  await expect(username).toHaveJSProperty("required", true);
  await save.click();
  await expect.poll(() => writes.length).toBe(2);
  expect(writes[1]).toEqual({ username: "git" });
  await token.fill("replacement-fixture-token");
  await save.click();
  await expect.poll(() => writes.length).toBe(3);
  expect(writes[2]).toEqual({ username: "git", token: "replacement-fixture-token" });
  await expect(token).toHaveValue("");
});
