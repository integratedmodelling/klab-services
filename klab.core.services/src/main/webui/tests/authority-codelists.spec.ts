import { test, expect } from "@playwright/test";
test("declared closed lists retain admin controls and community lists advertise proposals", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html?closed");
  await page.getByRole("button", { name: "Refresh", exact: true }).click();
  await expect(page.getByText("Provider-declared codelist: closed to new proposals; administrators can manage codes.")).toBeVisible();
  await expect(page.getByRole("button", { name: "Add code", exact: true })).toBeEnabled();
  await page.goto("/tests/authority-codelists.html?community");
  await page.getByRole("button", { name: "Refresh", exact: true }).click();
  await expect(page.getByText("Community codelist: accepts proposals.")).toBeVisible();
});
test("review transmits exact proposal and displayed revision", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html");
  await page.getByRole("button", { name: "Refresh", exact: true }).click();
  await page.getByRole("button", { name: "Review", exact: true }).click();
  await page.getByLabel("Approved alias").fill("DomesticCat");
  await page.getByLabel("Reason or suggested alternative").fill("Use the preferred community name");
  await page.getByRole("button", { name: "Accept", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Pending proposals (0)" })).toBeVisible();
  const calls = await page.evaluate(() => (window as unknown as { calls: unknown[] }).calls);
  expect(calls.at(-1)).toMatchObject({ operation: "REVIEW", authority: "TAXA", namespace: "taxonomy.species",
    proposalId: "p1", expectedRevision: 7, decision: "ACCEPT", approvedAlias: "DomesticCat" });
});

test("repository admin can create and delete a list and edit migrated codes", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html?repository");
  await page.getByRole("row").filter({hasText: "CommunityCat"}).getByRole("button", {name: "Edit"}).click();
  await expect(page.getByLabel("Alias", {exact: true})).toHaveValue("CommunityCat");
  await page.getByRole("button", {name: "New codelist"}).click();
  await page.getByLabel("New codelist namespace").fill("taxonomy.working");
  await page.getByRole("button", {name: "Create codelist"}).click();
  await expect(page.getByLabel("Codelist", {exact: true})).toHaveValue("taxonomy.working");
  page.once("dialog", dialog => dialog.accept());
  await page.getByRole("button", {name: "Delete codelist"}).click();
  await expect(page.getByLabel("Codelist", {exact: true})).toHaveValue("taxonomy.species");
});

test("TAXA administrators can rename a namespace and its catalog independently", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html?repository");
  await page.getByRole("button", {name: "Rename codelist", exact: true}).click();
  await page.getByLabel("New codelist namespace").fill("biology.taxa");
  await page.getByRole("button", {name: "Save rename"}).click();
  await expect(page.getByLabel("Codelist", {exact: true})).toHaveValue("biology.taxa");
  await expect(page.getByRole("cell", {name: "biology.taxa:FelisCatus"})).toBeVisible();
  await page.getByRole("button", {name: "Rename catalog", exact: true}).click();
  await expect(page.getByLabel("Catalog", {exact: true})).toHaveValue("species");
  await page.getByLabel("New catalog name").fill("accepted-species");
  await page.getByRole("button", {name: "Save rename"}).click();
  await expect(page.getByRole("status")).toHaveText("Catalog renamed to accepted-species.");
  await expect(page.getByRole("cell", {name: "CommunityCat", exact: true})).toBeVisible();
  const calls = await page.evaluate(() => (window as unknown as {calls: unknown[]}).calls);
  expect(calls.slice(-2)).toEqual([
    {operation:"RENAME_LIST",authority:"TAXA",namespace:"taxonomy.species",newName:"biology.taxa",expectedRevision:7},
    {operation:"RENAME_CATALOG",authority:"TAXA",catalog:"species",newName:"accepted-species",expectedRevision:8}
  ]);
});

test("a service without its repository credential can browse all codes", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html?repository-readonly");
  await expect(page.getByRole("status")).toContainText("Read-only");
  await expect(page.getByText("CommunityCat", {exact:true})).toBeVisible();
  for (const name of ["New codelist", "Rename codelist", "Rename catalog", "Delete codelist", "Add code", "Edit", "Remove", "Review"])
    await expect(page.getByRole("button", {name, exact:true})).toHaveCount(0);
});

test("the authority form edits typed values and saves the displayed revision", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html?repository-rules");
  await page.getByRole("row").filter({hasText: "CommunityCat"}).getByRole("button", {name: "Edit rule"}).click();
  await expect(page.getByRole("heading", {name: "Interpretation rule · Forest"})).toBeFocused();
  await page.getByLabel("Minimum", {exact:true}).fill("0.750000000000000000001");
  await page.getByRole("button", {name:"Save rule"}).click();
  const saved = await page.evaluate(() => (window as unknown as { calls: {operation:string;definition:string}[] }).calls.at(-1)!);
  expect(saved).toMatchObject({operation:"UPDATE_DEFINITION",alias:"CommunityCat",expectedRevision:7});
  expect(saved.definition).toContain('"minimum":0.750000000000000000001');
});
test("reader does not see review controls", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html?reader");
  await expect(page.getByText("ManagedCat", { exact: true })).toBeVisible();
  for (const name of ["Review", "Edit", "Remove", "Add code"])
    await expect(page.getByRole("button", { name, exact: true })).toHaveCount(0);
  await expect(page.getByText("Review history")).toHaveCount(0);
});

test("configured lists support direct edits while community entries are read-only", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html");
  await page.getByRole("button", { name: "Refresh", exact: true }).click();
  await expect(page.getByRole("tab", { name: "TAXA" })).toHaveAttribute("aria-selected", "true");
  await expect(page.getByLabel("Codelist", { exact: true })).toHaveValue("taxonomy.species");
  const community = page.getByRole("row").filter({ hasText: "CommunityCat" });
  await expect(community.getByText("Read-only")).toBeVisible();
  await expect(community.getByRole("button")).toHaveCount(0);
  await page.getByLabel("Alias", { exact: true }).fill("NewCat");
  await page.getByLabel("Authority code", { exact: true }).fill("3DXV3");
  await page.getByRole("button", { name: "Add code", exact: true }).click();
  await page.getByRole("row").filter({ hasText: "ManagedCat" }).getByRole("button", { name: "Edit", exact: true }).click();
  await page.getByLabel("Alias", { exact: true }).fill("RenamedCat");
  await page.getByRole("button", { name: "Save changes", exact: true }).click();
  page.on("dialog", dialog => dialog.accept());
  await page.getByRole("row").filter({ hasText: "ManagedCat" }).getByRole("button", { name: "Remove", exact: true }).click();
  const calls = await page.evaluate(() => (window as unknown as { calls: unknown[] }).calls);
  expect(calls).toEqual(expect.arrayContaining([
    expect.objectContaining({ operation: "CREATE", authority: "TAXA", namespace: "taxonomy.species", alias: "NewCat", identity: "3DXV3", expectedRevision: 7 }),
    expect.objectContaining({ operation: "UPDATE", alias: "ManagedCat", approvedAlias: "RenamedCat", expectedRevision: 7 }),
    expect.objectContaining({ operation: "DELETE", alias: "ManagedCat", expectedRevision: 7 })
  ]));
});

test("installed authorities, separate bindings and scoped provider modules", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html?inventory");
  await expect(page.getByRole("heading", { name: "Authorities" })).toBeVisible();
  const authorities = page.getByRole("tablist", { name: "Authorities", exact: true });
  await expect(authorities.getByRole("tab")).toHaveCount(9);
  const ecosystem = authorities.getByRole("tab", { name: "ECOSYSTEM" });
  await ecosystem.focus();
  await ecosystem.press("ArrowRight");
  await expect(authorities.getByRole("tab", { name: "LAND" })).toBeFocused();
  await expect(page.getByLabel("Codelist", { exact: true })).toHaveValue("land.classes");
  await page.getByRole("tab", { name: "Catalogs" }).click();
  await page.getByRole("button", { name: "Find classes in LAND" }).click();
  await expect(page.getByLabel("Search identities")).toHaveValue("");
  await expect(page.getByLabel("Catalog or codelist")).toHaveValue("catalog:corine_2018_rules_v1");
  await expect(page.getByText("LAND corine_2018_rules_v1 0", { exact: true })).toBeVisible();
  await expect(page.getByRole("listitem").first().locator(".codelist-chip")).toHaveText("CORINE 2018");
  await ecosystem.click();
  await expect(page.getByLabel("Codelist", { exact: true })).toHaveValue("ecosystem.classes");
  for (const binding of ["TAXA", "WRB", "CHEM", "UN.ICC", "UN.M49"]) {
    await authorities.getByRole("tab", { name: binding, exact: true }).click();
    await expect(page.getByRole("tab", { name: "Catalogs" })).toHaveCount(0);
    await page.getByRole("tab", { name: "Search" }).click();
    await page.getByLabel("Search identities").fill("probe");
    await page.getByRole("button", { name: "Search", exact: true }).click();
    await expect(page.getByText(binding + " probe 0", { exact: true })).toBeVisible();
  }
  await page.getByRole("tab", { name: "LOCAL", exact: true }).click();
  await expect(page.getByRole("tab", { name: "Search" })).toHaveCount(0);
  await expect(page.getByRole("tab", { name: "Catalogs" })).toHaveCount(0);
  await authorities.getByRole("tab", { name: "unbound.provider" }).click();
  await page.getByRole("tab", { name: "Search" }).click();
  await expect(page.getByRole("status")).toHaveText("Search requires a worldview binding.");
  const calls = await page.evaluate(() => (window as unknown as { calls: {authority:string}[] }).calls);
  expect(calls.some(call => call.authority === "unbound.provider")).toBe(false);
  await page.goto("/tests/authority-codelists.html?empty");
  await expect(page.getByRole("status")).toHaveText("No authorities are available on this Reasoner.");
});

test("codelist edits, provider tools and search retain independent state without fetching again", async ({ page }) => {
  await page.goto("/tests/authority-codelists.html?inventory&repository");
  await page.getByRole("tab", { name: "TAXA", exact: true }).click();
  await page.getByRole("row").filter({ hasText: "ManagedCat" }).getByRole("button", { name: "Edit", exact: true }).click();
  await page.getByLabel("Alias", { exact: true }).fill("UnsubmittedCat");
  await page.getByRole("tab", { name: "Search" }).click();
  await page.getByLabel("Search identities").fill("cat");
  await page.getByLabel("Catalog or codelist").selectOption("codelist:taxonomy.species");
  await page.getByRole("button", { name: "Search", exact: true }).click();
  await page.getByRole("button", { name: "Next" }).click();
  await expect(page.getByText("TAXA cat 20", { exact: true })).toBeVisible();

  await page.getByRole("tab", { name: "LAND", exact: true }).click();
  await expect(page.getByLabel("Codelist", { exact: true })).toHaveValue("land.classes");
  await page.getByRole("tab", { name: "Catalogs" }).click();
  await page.getByLabel("Catalog filter").fill("Wetlands");
  await page.getByRole("button", { name: "Find classes in LAND" }).click();
  await expect(page.getByText("LAND corine_2018_rules_v1 0", { exact: true })).toBeVisible();
  const before = await page.evaluate(() => (window as unknown as { calls: unknown[] }).calls.length);
  await page.getByRole("tab", { name: "Catalogs" }).click();
  await expect(page.getByLabel("Catalog filter")).toHaveValue("Wetlands");
  await page.getByRole("tab", { name: "TAXA", exact: true }).click();
  await expect(page.getByLabel("Search identities")).toHaveValue("cat");
  await expect(page.getByLabel("Catalog or codelist")).toHaveValue("codelist:taxonomy.species");
  await expect(page.getByText("TAXA cat 20", { exact: true })).toBeVisible();
  await page.getByRole("tab", { name: "Codelists" }).click();
  await expect(page.getByLabel("Alias", { exact: true })).toHaveValue("UnsubmittedCat");
  expect(await page.evaluate(() => (window as unknown as { calls: unknown[] }).calls.length)).toBe(before);
});

test("reader searches with pagination, empty results and provider failures", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto("/tests/authority-codelists.html?reader");
  await page.getByRole("tab", { name: "Search" }).click();
  const input = page.getByLabel("Search identities");
  const submit = page.getByRole("button", { name: "Search", exact: true });
  const scope = page.getByLabel("Catalog or codelist");
  await expect(input).toHaveValue("");
  await expect(scope.locator("option:checked")).toHaveText("All codes");
  await expect(scope.locator("option", { hasText: "taxonomy.species" })).toHaveCount(1);
  await input.fill("slow");
  await submit.click();
  await input.fill("cat");
  await scope.selectOption("codelist:taxonomy.species");
  await submit.click();
  await expect(page.getByRole("status")).toHaveText("1–20 of 21 matches for “cat”");
  const first = page.getByRole("listitem").first();
  await expect(first.locator(".codelist-chip")).toHaveText("taxonomy.species");
  await first.getByText("Description", { exact: true }).click();
  await expect(first.getByRole("link", { name: "Provider guide" })).toHaveAttribute("href", "https://example.test/guide");
  await input.fill("unsubmitted draft");
  await page.getByRole("button", { name: "Next" }).click();
  await expect(page.getByText("TAXA cat 20", { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "Next" })).toBeDisabled();
  await page.getByRole("button", { name: "Previous" }).click();
  await expect(page.getByText("TAXA cat 0", { exact: true })).toBeVisible();
  for (const [query, role, message] of [
    ["missing", "status", "No identities match “missing” in taxonomy.species."],
    ["offline", "alert", "Provider unavailable"],
  ] as const) {
    await input.fill(query);
    await submit.click();
    await expect(page.getByRole(role)).toHaveText(message);
  }
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
});


test("LAND Git reload refreshes visible codelists and broadcasts even if the codelist blob stays the same", async ({ page }) => {
  const request = "**/api/v1/authority/codelists";
  let release!: () => void;
  const wait = new Promise<void>(resolve => { release = resolve; });
  await page.route(request, async route => {
    await wait;
    await route.fulfill({ json: { revision: 2, proposals: [], repository: { revision: "git-after", writable: false },
      codelists: { "land.classes": { entries: [{ code: "NewWater", value: "new-water" }] } } } });
  });
  await page.goto("/tests/authority-codelists.html?inventory&repository&readonly&reload-http");
  await page.getByRole("tab", { name: "LAND", exact: true }).click();
  await expect(page.getByText("OldWater", { exact: true })).toBeVisible();
  const reload = page.getByRole("button", { name: "Reload from Git", exact: true });
  await expect(reload).toBeEnabled();
  await reload.click();
  await expect(page.getByRole("button", { name: "Reloading from Git…" })).toBeDisabled();
  await expect(page.getByText("Checking Git for an updated authority configuration…")).toBeVisible();
  release();
  await expect(page.getByText("Reloaded authority configuration from Git.")).toBeVisible();
  await expect(page.getByText("NewWater", { exact: true })).toBeVisible();
  await expect(page.getByText("OldWater", { exact: true })).toHaveCount(0);
  await reload.click();
  await expect(page.getByText("Reloaded authority configuration from Git.")).toBeVisible();
  const state = await page.evaluate(() => {
    const { calls, changes } = window as unknown as {
      calls: { operation: string }[]; changes: { authority: string }[];
    };
    return { calls, changes };
  });
  expect(state.calls.filter(command => command.operation === "RELOAD_REPOSITORY")).toEqual([
    { operation: "RELOAD_REPOSITORY", authority: "LAND", expectedRevision: 1 },
    { operation: "RELOAD_REPOSITORY", authority: "LAND", expectedRevision: 2 },
  ]);
  expect(state.calls.filter(command => command.operation === "LIST")).toHaveLength(2);
  expect(state.changes.map(change => change.authority)).toEqual(["LAND", "LAND"]);
});

test("LAND Git reload reports server conflict and outage diagnostics without replacing accepted rows", async ({ page }) => {
  let status = 409;
  await page.route("**/api/v1/authority/codelists", route => route.fulfill({ status,
    contentType: "application/problem+json", body: JSON.stringify({ detail: status === 409
      ? "The proposed revision has an invalid rule; the previous revision is retained."
      : "Git mirror could not be contacted." }) }));
  await page.goto("/tests/authority-codelists.html?inventory&repository&reload-http");
  await page.getByRole("tab", { name: "LAND", exact: true }).click();
  const reload = page.getByRole("button", { name: "Reload from Git", exact: true });
  await reload.click();
  await expect(page.getByRole("alert")).toContainText("The proposed revision has an invalid rule");
  await expect(page.getByText("OldWater", { exact: true })).toBeVisible();
  status = 503;
  await reload.click();
  await expect(page.getByRole("alert")).toContainText("Git mirror could not be contacted.");
  await expect(page.getByText("OldWater", { exact: true })).toBeVisible();
  expect(await page.evaluate(() => (window as unknown as { changes: unknown[] }).changes)).toEqual([]);
});

test("Git reload has no reader or local-only control and protects unsaved edits", async ({ page }) => {
  for (const search of ["inventory&repository&reader", "inventory"]) {
    await page.goto("/tests/authority-codelists.html?" + search);
    await page.getByRole("tab", { name: "LAND", exact: true }).click();
    await expect(page.getByLabel("Codelist", { exact: true })).toHaveValue("land.classes");
    await expect(page.getByRole("button", { name: "Reload from Git", exact: true })).toHaveCount(0);
  }
  await page.goto("/tests/authority-codelists.html?inventory&repository");
  await page.getByRole("tab", { name: "LAND", exact: true }).click();
  const reload = page.getByRole("button", { name: "Reload from Git", exact: true });
  await expect(reload).toBeEnabled();
  const alias = page.getByLabel("Alias", { exact: true });
  await alias.fill("UnsavedLandCode");
  await expect(reload).toBeDisabled();
  await alias.clear();
  await expect(reload).toBeEnabled();
});


test("switching authorities during a Git reload loads the new binding and ignores the old reply", async ({ page }) => {
  let release!: () => void;
  const wait = new Promise<void>(resolve => { release = resolve; });
  await page.route("**/api/v1/authority/codelists", async route => {
    await wait;
    await route.fulfill({ json: { revision: 2, proposals: [], repository: { revision: "git-after", writable: true },
      codelists: { "land.classes": { entries: [{ code: "NewWater", value: "new-water" }] } } } });
  });
  await page.goto("/tests/authority-codelists.html?inventory&repository&reload-http");
  await page.getByRole("tab", { name: "LAND", exact: true }).click();
  await page.getByRole("button", { name: "Reload from Git", exact: true }).click();
  await page.getByRole("tab", { name: "TAXA", exact: true }).click();
  await expect(page.getByLabel("Codelist", { exact: true })).toHaveValue("taxonomy.species");
  await expect(page.getByText("ManagedCat", { exact: true })).toBeVisible();
  release();
  await expect.poll(() => page.evaluate(() => (window as unknown as {
    changes: { authority: string }[];
  }).changes.map(change => change.authority))).toEqual(["LAND"]);
  await expect(page.getByLabel("Codelist", { exact: true })).toHaveValue("taxonomy.species");
  await expect(page.getByText("NewWater", { exact: true })).toHaveCount(0);
  await expect(page.getByText("Reloaded authority configuration from Git.")).toHaveCount(0);
});
