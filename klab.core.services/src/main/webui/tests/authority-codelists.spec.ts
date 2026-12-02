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
  await expect(page.getByText("LAND corine_2018_rules_v1 0", { exact: true })).toBeVisible();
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

test("reader searches with pagination, empty results and provider failures", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto("/tests/authority-codelists.html?reader");
  await page.getByRole("tab", { name: "Search" }).click();
  const input = page.getByLabel("Search identities");
  const submit = page.getByRole("button", { name: "Search", exact: true });
  await input.fill("slow");
  await submit.click();
  await input.fill("cat");
  await page.getByLabel("Filter (optional)").fill("taxonomy.species");
  await submit.click();
  await expect(page.getByRole("status")).toHaveText("1–20 of 21 matches for “cat”");
  const first = page.getByRole("listitem").first();
  await first.getByText("Description", { exact: true }).click();
  await expect(first.getByRole("link", { name: "Provider guide" })).toHaveAttribute("href", "https://example.test/guide");
  await input.fill("unsubmitted draft");
  await page.getByRole("button", { name: "Next" }).click();
  await expect(page.getByText("TAXA cat 20", { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "Next" })).toBeDisabled();
  await page.getByRole("button", { name: "Previous" }).click();
  await expect(page.getByText("TAXA cat 0", { exact: true })).toBeVisible();
  for (const [query, role, message] of [
    ["missing", "status", "No identities match “missing” in TAXA."],
    ["offline", "alert", "Provider unavailable"],
  ] as const) {
    await input.fill(query);
    await submit.click();
    await expect(page.getByRole(role)).toHaveText(message);
  }
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
});
