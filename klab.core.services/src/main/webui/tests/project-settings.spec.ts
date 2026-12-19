import { expect, test, type Page } from "@playwright/test";
import { installWorkflowEvents, workflowEvent } from "./workflow-events";

const metadata = {
  "citation": "Original",
  "citation.title": "A description long enough to open in a separate viewer without widening the metadata card.",
  "citation.year": 2026,
  "public": false,
  "missing": null,
  "authors": [{ name: "A. Author" }],
};

async function openProject(page: Page, editable = true, theme = "light", git = false) {
  let savedMetadata = metadata;
  let savedTwin: unknown = null;
  const updateRequests: { body: string; path: string }[] = [];
  const requests: string[] = [];
  const lock = { editable, canLock: true, locked: editable, owned: editable };
  await page.route("**/api/v1/workspaces**", async route => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    const method = request.method();
    requests.push(method + " " + path);
    switch (path.split("/").at(-1)) {
      case "lock": return route.fulfill({ json: lock });
      case "navigation": return route.fulfill({ json: [{ urn: "sample.project", children: [] }] });
      case "twin-initialization": return route.fulfill({ json: {
        rootNamespace: "project", rootPresent: true, diagnostics: [],
        steps: [{ kind: "GRID", urn: "project.lattice", order: 20, offset: 45 },
          { kind: "OBSERVER", urn: "project.observer", order: 1, offset: 80 }],
      } });
      case "project":
        if (method === "PUT") {
          updateRequests.push({ body: request.postData()!, path });
          const settings = request.postDataJSON().settings;
          savedMetadata = settings.metadata;
          if (settings.removeDigitalTwin) savedTwin = null;
          else if (settings.digitalTwin) savedTwin = settings.digitalTwin;
          return route.fulfill({ json: [] });
        }
        return route.fulfill({ json: { urn: "sample.project", description: "Example project", version: "1.0",
          metadata: savedMetadata, digitalTwin: savedTwin, documents: [], lock, administrator: false, snapshot: false,
          canManageRepository: git, settingsRevision: "revision-1",
          repository: git ? { branch: "main", branches: ["main"], remote: true, status: "CLEAN", files: {} } : undefined } });
      default: return route.fulfill({ json: [{ urn: "sample", projects: ["sample.project"] }] });
    }
  });
  await page.goto("/tests/project-settings.html?theme=" + theme);
  await page.getByText("sample.project", { exact: true }).click();
  await expect(page.getByRole("heading", { name: "Project settings" })).toBeVisible();
  return { requests, updateRequests };
}

test("saves a missing Git credential in Workspace and retries with only its ID", async ({ page }) => {
  await openProject(page, true, "light", true);
  const endpoint = "https://example.org/team/project.git";
  const operations: unknown[] = [];
  const saves: unknown[] = [];
  await page.route("**/workspaces/repository?*", route => {
    operations.push(route.request().postDataJSON());
    return route.fulfill({ json: operations.length === 1 ? { credentialChoices: [], credentialEndpoint: endpoint } : [] });
  });
  await page.route("**/credentials", route => {
    saves.push(route.request().postDataJSON());
    return saves.length === 1 ? route.fulfill({ status: 400 }) : route.fulfill({ json: { key: "stored" } });
  });
  await page.getByRole("button", { name: "Revision control" }).click();
  await page.getByLabel("Repository operation").selectOption("SYNC_AND_PUBLISH");
  await page.getByLabel("Commit message").fill("Update");
  await page.getByRole("button", { name: "Run", exact: true }).click();
  const form = page.getByRole("form", { name: "Add Git credential" });
  await expect(form).toContainText(endpoint);
  await form.getByLabel("Git username").fill("editor");
  const token = form.getByLabel("Personal access token");
  await token.fill("test-secret");
  await form.getByText("Save and run").click();
  await expect(page.getByText(/Could not save the Git credential/)).toBeVisible();
  await expect(token).toHaveValue("");
  expect(operations).toHaveLength(1);
  await form.getByLabel("Credential name").fill("Team");
  await token.fill("test-secret");
  await form.getByText("Save and run").click();
  await expect(form).toHaveCount(0);
  await expect.poll(() => operations.length).toBe(2);
  expect(saves[1]).toEqual({ host: endpoint, credentials: { name: "Team", scheme: "token",
    parameters: { username: "editor", token: "test-secret" } } });
  const edit = { operation: "SYNC_AND_PUBLISH", parameter: "Update" };
  expect(operations).toEqual([edit, { ...edit, credentialId: "stored" }]);
});

test("edits both deployment modes, checks initialization on demand, and explicitly removes the definition", async ({ page }, info) => {
  const { requests, updateRequests } = await openProject(page);
  const settings = page.getByRole("region", { name: "Digital twin deployment" });
  const mode = settings.getByLabel("Deployment mode");
  const save = page.getByRole("button", { name: "Save settings" });
  const timeout = settings.getByLabel("Idle timeout (minutes)");
  await expect(mode).toHaveValue("none");
  await mode.selectOption("direct");
  await settings.getByLabel("Display name").fill("Basin twin");
  await settings.getByLabel("Behavior URN").fill("water.basin.explorer");
  await settings.getByLabel("Dependency project URNs").fill("project:example.water.shared\nexample.terrain");
  await settings.getByLabel("Persistence", { exact: true }).selectOption("IDLE_TIMEOUT");
  await timeout.fill("0");
  await save.click();
  await expect(page.getByText("Enter a positive idle timeout in whole minutes.")).toBeVisible();
  expect(updateRequests).toHaveLength(0);
  await timeout.fill("45");
  await save.click();
  await expect.poll(() => updateRequests.length).toBe(1);
  expect(JSON.parse(updateRequests[0].body).settings.digitalTwin).toEqual({ name: "Basin twin",
    behaviorUrn: "water.basin.explorer", dependencies: ["project:example.water.shared", "example.terrain"],
    persistence: "IDLE_TIMEOUT", idleTimeoutMinutes: 45 });
  await expect(save).toBeDisabled();

  await mode.selectOption("template");
  await timeout.fill("120");
  await settings.getByLabel("Users allowed to keep their twins").fill("bob, alice, bob");
  await settings.getByLabel("Groups allowed to keep their twins").fill("Researchers\nReviewers");
  await save.click();
  await expect.poll(() => updateRequests.length).toBe(2);
  expect(JSON.parse(updateRequests[1].body).settings.digitalTwin).toEqual({ name: "Basin twin",
    behaviorUrn: "water.basin.explorer", dependencies: ["project:example.water.shared", "example.terrain"],
    template: { hierarchical: false, idleTimeoutMinutes: 120,
      persistentUsers: ["alice", "bob"], persistentGroups: ["Researchers", "Reviewers"] } });
  await expect(save).toBeDisabled();
  await expect(mode).toHaveValue("template");
  expect(requests.filter(path => path.includes("twin-initialization"))).toHaveLength(0);
  await settings.getByRole("button", { name: "Check saved initialization" }).click();
  await expect(settings.getByRole("listitem")).toHaveText(["project.lattice grid · order 20", "project.observer observer · order 1"]);
  expect(requests.filter(path => path.includes("twin-initialization"))).toHaveLength(1);
  await settings.screenshot({ path: info.outputPath("template-project-settings.png") });

  await mode.selectOption("none");
  await save.click();
  await expect.poll(() => updateRequests.length).toBe(3);
  expect(JSON.parse(updateRequests[2].body).settings.removeDigitalTwin).toBe(true);
  expect(JSON.parse(updateRequests[2].body).settings.digitalTwin).toBeUndefined();
  await expect(save).toBeDisabled();
});

test("previews the twin project before creating the reviewed source", async ({ page }) => {
  const requests: { operation: string; input: Record<string, unknown> }[] = [];
  await page.route("**/api/v1/workspaces**", route => route.fulfill({
    json: [{ urn: "sample", projects: [] }],
  }));
  await page.route("**/api/v1/twin-project-builder/*", route => {
    const operation = route.request().url().split("/").at(-1)!;
    requests.push({ operation, input: route.request().postDataJSON() });
    return route.fulfill({ json: operation === "preview"
      ? { revision: "preview", namespace: "water.basin", files: { "src/water.basin.kim": "namespace water.basin;" },
        errors: [], warnings: ["Select a deployment extent."] }
      : { workspace: "sample", project: "example.water.basin", namespace: "water.basin" } });
  });
  await page.goto("/tests/project-settings.html?signed-in");
  await page.getByRole("button", { name: "Build twin project" }).click();
  const builder = page.getByRole("region", { name: "Build twin project" });
  await builder.getByLabel("Project name").fill("example.water.basin");
  await builder.getByRole("button", { name: "Preview project" }).click();
  await expect(builder.getByText("namespace water.basin;")).toBeVisible();
  expect(requests.map(item => item.operation)).toEqual(["preview"]);
  await builder.getByLabel("Grid span in metres (optional)").fill("1000");
  await expect(builder.getByRole("button", { name: "Create project" })).toHaveCount(0);
  await builder.getByRole("button", { name: "Preview project" }).click();
  await builder.getByRole("button", { name: "Create project" }).click();
  await expect(page.getByText("Created example.water.basin.")).toBeVisible();
  expect(requests.map(item => item.operation)).toEqual(["preview", "preview", "create"]);
  expect(requests[2].input).toEqual({ revision: "preview", project: requests[1].input });
});

test("shows review activity on the right of each associated workspace tree item", async ({ page }) => {
  await page.route("**/api/v1/workspaces", route => route.fulfill({
    json: [{ urn: "sample", projects: ["sample.project"] }],
  }));
  await page.route("**/api/v1/workspaces/navigation?*", route => route.fulfill({
    json: [{ urn: "sample.project", activity: { workflowIds: ["project-flow"] }, children: [{
      label: "Habitat", kind: "document",
      document: { id: "ONTOLOGY:habitat", path: "src/habitat.kwv", errors: 0, warnings: 0 },
      activity: { commentCount: 2, workflowIds: ["authoring-flow", "review-flow"] },
      children: [{ kind: "concept", label: "Wetland" }],
    }] }],
  }));
  await page.goto("/tests/project-settings.html");
  const projectWorkflow = page.getByTitle("1 workflow: project-flow", { exact: true });
  await expect(projectWorkflow).toBeVisible();
  await page.getByRole("button", { name: "Expand sample.project", exact: true }).click();
  const comments = page.getByTitle("2 comments", { exact: true });
  const documentWorkflows = page.getByTitle("2 workflows: authoring-flow, review-flow", { exact: true });
  await expect(comments).toBeVisible();
  await expect(documentWorkflows).toBeVisible();
  const rightEdge = async (item: typeof comments) => {
    const bounds = (await item.boundingBox())!;
    return bounds.x + bounds.width;
  };
  expect(await rightEdge(documentWorkflows)).toBeCloseTo(await rightEdge(projectWorkflow), 0);
  expect(await rightEdge(comments)).toBeLessThan(await rightEdge(documentWorkflows));
  await page.getByRole("button", { name: "Expand Habitat", exact: true }).click();
  await expect(page.getByText("Wetland", { exact: true })).toBeVisible();
  await expect(page.locator(".workspace-node-activity")).toHaveCount(3);
});


async function discussionFixture(page: Page, mode: "community" | "none" | "workflow" = "community", anchored = false) {
  if (mode === "workflow") await installWorkflowEvents(page);
  const reviews = { project: false, document: false };
  const document = { id: "ONTOLOGY:habitat", label: "Habitat", path: "src/habitat.kwv", urn: "demo.habitat",
    type: "ONTOLOGY", language: "kwv", extension: "kwv", errors: 0, warnings: 0 };
  const lines = Array.from({ length: 240 }, (_, index) => "// line " + (index + 1));
  const lock = { editable: false, canLock: false, locked: false, owned: false };
  type Message = { id: string; author: string; timestamp: string; text: string };
  type Entry = { thread: { id: string; original: Message; replies: Message[]; statementUrn?: string;
    resolution?: { author: string; timestamp: string } }; canResolve: boolean; orphaned?: boolean;
    statement?: { revision: string; label: string; start: number; end: number } };
  const message = (id: string, text: string, author = "alice") => ({ id, author, text, timestamp: "2026-12-07T10:00:00Z" });
  const entries: Entry[] = anchored ? Array.from({ length: 30 }, (_, index) => {
    const line = index * 8 + 1;
    const start = lines.slice(0, line - 1).reduce((length, text) => length + text.length + 1, 0);
    return { canResolve: true, thread: { id: "line-" + line, original: message("m-" + line, "Comment on statement " + line),
      replies: [], statementUrn: "habitat:Statement" + line }, statement: { revision: "saved", label: "Statement " + line, start, end: start + 2 } };
  }) : [];
  if (anchored) entries.push({ canResolve: true, orphaned: true, thread: {
    id: "removed", original: message("removed", "Comment on the removed statement"), replies: [], statementUrn: "habitat:Removed",
  } });
  await page.route("**/api/v1/workspaces**", route => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname.replace("/api/v1/workspaces", "");
    if (path === "/navigation") {
      const count = entries.filter(entry => !entry.thread.resolution && !entry.orphaned).length;
      return route.fulfill({ json: [{ urn: "sample.project", children: [{
        kind: "document", label: "Habitat", document, activity: count ? { commentCount: count } : undefined,
        children: [3, 7].map(line => ({
          kind: "concept", label: "Statement " + line,
          offset: lines.slice(0, line - 1).join("\n").length + 1,
          length: lines.slice(line - 1, line + 1).join("\n").length,
        })),
      }] }] });
    }
    if (path === "/project") return route.fulfill({ json: {
      urn: "sample.project", metadata: {}, documents: [document], lock, communityReview: mode === "community",
    } });
    if (path === "/source") return route.fulfill({ json: { document, revision: "saved", text: lines.join("\n"), diagnostics: [], lock } });
    if (path === "/comments/access") return route.fulfill({ json: {
      canComment: mode === "community", canViewComments: mode === "community", canStartWorkflow: mode === "workflow",
      workflowActive: url.searchParams.has("document") ? reviews.document : reviews.project,
      workflows: mode === "workflow" ? ["review-existing"] : [],
    } });
    if (path === "/workflows") {
      expect(url.searchParams.get("document")).toBe("ONTOLOGY:habitat");
      if (request.method() === "GET") return route.fulfill({ json: [
        { urn: "workflow:ontology-review-pilot", name: "Ontology review", stages: [{ id: "bootstrap" }] },
      ] });
      expect(request.postDataJSON()).toMatchObject({ workflow: "workflow:ontology-review-pilot", stage: "bootstrap", title: "Habitat review" });
      return route.fulfill({ json: { id: "created-flow", currentStateIds: ["bootstrap-stage"], states: { "bootstrap-stage": {} } } });
    }
    if (path === "/comments" && request.method() === "POST") {
      expect(request.postDataJSON().cursor).toEqual({ revision: "saved", offset: expect.any(Number) });
      const entry = { canResolve: true, thread: { id: "first", original: message("first", request.postDataJSON().text), replies: [] } };
      entries.push(entry);
      return route.fulfill({ json: entry });
    }
    if (path === "/comments/first/replies") {
      entries[0].thread.replies.push(message("reply", request.postDataJSON().text, "bob"));
      return route.fulfill({ json: entries[0] });
    }
    if (path === "/comments/first/resolve") {
      entries[0].thread.resolution = { author: "alice", timestamp: "2026-12-07T10:15:00Z" };
      return route.fulfill({ json: entries[0] });
    }
    if (path === "/comments") return route.fulfill({ json: entries.filter(entry =>
      (url.searchParams.get("includeResolved") === "true" || !entry.thread.resolution)
      && (url.searchParams.get("includeOrphaned") === "true" || !entry.orphaned)) });
    return route.fulfill({ json: [{ urn: "sample", projects: ["sample.project"] }] });
  });
  await page.goto("/tests/project-settings.html");
  await page.getByRole("button", { name: "Expand sample.project", exact: true }).click();
  const access = page.waitForResponse(response => response.url().includes("/comments/access?") && response.url().includes("document="));
  await page.getByText("Habitat", { exact: true }).click();
  await access;
  return reviews;
}

test("opens an empty community discussion and keeps resolved replies in history", async ({ page }) => {
  await discussionFixture(page);
  await expect(page.getByRole("button", { name: "Project review", exact: true })).toHaveCount(0);
  await page.getByRole("button", { name: "Split view", exact: true }).click();
  const comment = page.getByRole("button", { name: "Comment", exact: true });
  await expect(comment).toHaveCSS("border-top-width", "0px");
  await comment.click();
  await expect(page.getByRole("heading", { name: "Comments", exact: true })).toHaveCount(0);
  await expect(page.locator(".monaco-editor .view-lines")).toBeVisible();
  await expect(page.getByText("No open comments.")).toBeVisible();
  await page.getByRole("textbox", { name: "New comment" }).fill("Community question");
  await page.getByRole("button", { name: "Post comment" }).click();
  await expect(page.getByTitle("1 comment", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Reply", exact: true }).click();
  await page.getByRole("textbox", { name: "Reply", exact: true }).fill("A traceable reply");
  await page.getByRole("button", { name: "Post reply" }).click();
  await expect(page.getByText("A traceable reply")).toBeVisible();
  await page.getByRole("button", { name: "Resolve", exact: true }).click();
  await expect(page.getByText("No open comments.")).toBeVisible();
  await expect(page.getByTitle("1 comment", { exact: true })).toHaveCount(0);
  await page.getByLabel("Show resolved").check();
  await expect(page.getByText("A traceable reply")).toBeVisible();
  await expect(page.getByText(/Resolved by alice/)).toBeVisible();
});

test("tracks external review changes while the workspace workflow menu is visible", async ({ page }) => {
  await page.clock.install();
  const reviews = await discussionFixture(page, "workflow");
  const split = page.getByRole("button", { name: "Split view", exact: true });
  const start = page.getByRole("button", { name: "Start workflow", exact: true });
  let checks = 0;
  page.on("request", request => { if (request.url().includes("/comments/access?")) checks++; });
  reviews.document = true;
  await split.click();
  await expect(start).toBeDisabled();
  reviews.document = false;
  await workflowEvent(page, ":keepalive\n\n");
  await page.clock.fastForward(60_000);
  expect(checks).toBe(1);
  await workflowEvent(page, "data:ref");
  await workflowEvent(page, "resh\r\n\r\n");
  await expect(start).toBeEnabled();
  await split.click();
  await workflowEvent(page);
  await page.clock.fastForward(30_000);
  expect(checks).toBe(2);

  await page.getByRole("button", { name: "sample.project", exact: true }).click();
  await expect(split).toBeEnabled();
  reviews.project = true;
  await split.click();
  await expect(start).toBeDisabled();
  reviews.project = false;
  await workflowEvent(page);
  await expect(start).toBeEnabled();
});

test("disables Start workflow only for the project or document under review", async ({ page }) => {
  const reviews = await discussionFixture(page, "workflow");
  const split = page.getByRole("button", { name: "Split view", exact: true });
  const start = page.getByRole("button", { name: "Start workflow", exact: true });
  const reload = page.getByRole("button", { name: "Reload from service" });
  reviews.project = true;
  await page.getByRole("button", { name: "sample.project", exact: true }).click();
  await split.click();
  await expect(start).toBeDisabled();
  await page.getByRole("button", { name: "Workflows", exact: true }).click();
  await expect(page.getByRole("button", { name: "review-existing" })).toBeEnabled();

  await page.getByText("Habitat", { exact: true }).click();
  await split.click();
  await expect(start).toBeEnabled();
  reviews.document = true;
  await reload.click();
  await split.click();
  await expect(start).toBeDisabled();
  await page.getByRole("button", { name: "Workflows", exact: true }).click();
  await expect(page.getByRole("button", { name: "Review material" })).toBeEnabled();

  reviews.document = false;
  await reload.click();
  await split.click();
  await expect(start).toBeEnabled();
});

test("authorizes workflow creation from the selected workspace document", async ({ page }) => {
  await discussionFixture(page, "none");
  await expect(page.getByRole("button", { name: "Split view", exact: true })).toHaveCount(0);
  await page.unroute("**/api/v1/workspaces**");
  const reviews = await discussionFixture(page, "workflow");
  await page.getByRole("button", { name: "Split view", exact: true }).click();
  await expect(page.getByRole("button", { name: "Comment", exact: true })).toHaveCount(0);
  await page.route("**/ui/workflows?**", route => route.fulfill({ body: "Workflow destination" }));
  await page.getByRole("button", { name: "Start workflow", exact: true }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByRole("combobox", { name: "Workflow", exact: true })).toHaveValue("workflow:ontology-review-pilot");
  await dialog.getByLabel("Stage title").fill("Habitat review");
  const submit = dialog.getByRole("button", { name: "Start workflow", exact: true });
  reviews.document = true;
  await workflowEvent(page);
  await expect(submit).toBeDisabled();
  reviews.document = false;
  await workflowEvent(page);
  await expect(submit).toBeEnabled();
  await expect(dialog.getByLabel("Stage title")).toHaveValue("Habitat review");
  await submit.click();
  await expect(page).toHaveURL(/ui\/workflows\?flow=created-flow&stage=bootstrap-stage/);
});

test("previews the comment target and resizes the editor split with the keyboard and pointer", async ({ page }) => {
  await discussionFixture(page);
  await page.getByRole("button", { name: "Full screen", exact: true }).click();
  await page.getByRole("button", { name: "Split view", exact: true }).click();
  await page.getByRole("button", { name: "Comment", exact: true }).click();
  const target = page.locator("#workspace-comment-target");
  const editor = page.locator(".monaco-editor");
  await expect(target).toHaveText("demo.habitat");
  await editor.click({ position: { x: 90, y: 30 } });
  await page.keyboard.press("Control+Home");
  await expect(target).toHaveText("demo.habitat");
  await page.keyboard.press("ArrowDown");
  await page.keyboard.press("ArrowDown");
  await expect(target).toHaveText("// line 3");
  await page.keyboard.press("ArrowDown");
  await expect(target).toHaveText("// line 3");
  await page.keyboard.press("ArrowDown");
  await expect(target).toHaveText("// line 7");
  await page.keyboard.press("Control+End");
  await expect(target).toHaveText("demo.habitat");

  const divider = page.getByRole("separator", { name: "Resize editor split" });
  await expect(divider).toHaveAttribute("aria-orientation", "vertical");
  const originalWidth = (await editor.boundingBox())!.width;
  await divider.press("ArrowRight");
  await expect(divider).toHaveAttribute("aria-valuenow", "55");
  await expect.poll(async () => (await editor.boundingBox())!.width).toBeGreaterThan(originalWidth);
  const position = (await divider.boundingBox())!;
  const x = position.x + position.width / 2;
  const y = position.y + position.height / 2;
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x + 70, y, { steps: 4 });
  await page.mouse.up();
  await expect.poll(async () => Number(await divider.getAttribute("aria-valuenow"))).toBeGreaterThan(55);
});

test("expands the comments for statements in the Monaco viewport", async ({ page }, info) => {
  await discussionFixture(page, "community", true);
  await page.getByRole("button", { name: "Full screen", exact: true }).click();
  await page.getByRole("button", { name: "Split view", exact: true }).click();
  await page.getByRole("button", { name: "Comment", exact: true }).click();
  const first = page.getByRole("button", { name: /^Statement 1 alice/ });
  await expect(first).toHaveAttribute("aria-expanded", "true");
  const last = page.getByRole("button", { name: /^Statement 233 alice/ });
  await expect(last).toHaveAttribute("aria-expanded", "false");
  const threads = page.locator(".discussion-threads");
  await page.locator(".monaco-editor").click({ position: { x: 120, y: 120 } });
  await page.keyboard.press("Control+End");
  await expect(page.locator(".view-line").filter({ hasText: "// line 240" })).toBeVisible();
  await expect(last).toHaveAttribute("aria-expanded", "true");
  await expect(first).toHaveAttribute("aria-expanded", "false");
  await expect.poll(() => threads.evaluate(node => node.scrollTop)).toBeGreaterThan(0);
  await expect(page.getByRole("button", { name: /habitat:Removed/ })).toHaveCount(0);
  await page.getByLabel("Show orphaned").check();
  await expect(page.getByRole("button", { name: /habitat:Removed.*Orphaned/ })).toBeVisible();
  await page.screenshot({ path: info.outputPath("statement-comments-desktop.png") });
});

test("keeps the comments and borderless split menu usable on a phone", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await discussionFixture(page, "community", true);
  await page.getByRole("button", { name: "Full screen", exact: true }).click();
  await page.getByRole("button", { name: "Split view", exact: true }).click();
  const comment = page.getByRole("button", { name: "Comment", exact: true });
  await expect(comment).toHaveCSS("border-top-width", "0px");
  await comment.click();
  await expect(page.getByRole("region", { name: "Comments", exact: true })).toBeVisible();
  await expect(page.locator(".monaco-editor .view-lines")).toBeVisible();
  const divider = page.getByRole("separator", { name: "Resize editor split" });
  await expect(divider).toHaveAttribute("aria-orientation", "horizontal");
  const editor = page.locator(".monaco-editor");
  const originalHeight = (await editor.boundingBox())!.height;
  await divider.press("ArrowDown");
  await expect(divider).toHaveAttribute("aria-valuenow", "38");
  await expect.poll(async () => (await editor.boundingBox())!.height).toBeGreaterThan(originalHeight);
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await page.screenshot({ path: info.outputPath("statement-comments-phone.png") });
});

test("saves and reloads the metadata with the existing project settings contract", async ({ page }) => {
  const { requests, updateRequests } = await openProject(page);
  await expect(page.getByRole("button", { name: "Save settings" })).toBeDisabled();
  const start = requests.length;
  const updated = { ...metadata, "citation": "Updated" };
  await page.getByRole("button", { name: "Edit value for citation", exact: true }).click();
  const value = page.getByRole("textbox", { name: "Value for citation", exact: true });
  await expect(value).toBeFocused();
  await value.fill("Updated");
  await value.press("Enter");
  await page.getByRole("button", { name: "Save settings" }).click();
  await expect(page.getByText("Project settings saved.")).toBeVisible();
  await expect.poll(() => requests.slice(start)).toEqual(["PUT /api/v1/workspaces/project", "GET /api/v1/workspaces/project"]);
  const expected = JSON.stringify({ revision: "revision-1", settings: { metadata: updated,
    permissions: null, definedWorldview: null, snapshot: null } });
  expect(updateRequests).toEqual([{ body: expected, path: "/api/v1/workspaces/project" }]);
  expect(Buffer.byteLength(expected)).toBe(325);
  await expect(page.getByText("Updated", { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "Save settings" })).toBeDisabled();
});

test("browses metadata without marking settings dirty", async ({ page }, info) => {
  const { updateRequests } = await openProject(page);
  const card = page.getByRole("region", { name: "Project metadata" });
  await card.getByRole("button", { name: "Collapse all paths" }).click();
  await expect(card.getByText("year", { exact: true })).toBeHidden();
  await expect(card.getByText("Original", { exact: true })).toBeVisible();
  await card.getByRole("button", { name: "Expand all paths" }).click();
  await expect(card.getByText("year", { exact: true })).toBeVisible();

  const viewer = card.getByRole("button", { name: "View full value for citation.title" });
  await viewer.click();
  const dialog = card.getByRole("dialog", { name: "citation.title" });
  await expect(dialog).toContainText(metadata["citation.title"]);
  await page.keyboard.press("Escape");
  await expect(dialog).toBeHidden();
  await expect(viewer).toBeFocused();

  await card.getByRole("button", { name: "Switch to flat view" }).click();
  await expect(card.getByText("citation.year", { exact: true })).toBeVisible();
  await card.getByRole("button", { name: "Edit value for citation.year" }).click();
  const year = card.getByRole("textbox", { name: "Value for citation.year" });
  await year.fill("invalid");
  await year.press("Enter");
  await expect(card.getByRole("alert")).toHaveText("Enter a finite number.");
  await year.press("Escape");
  await expect(card.getByText("2026", { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "Save settings" })).toBeDisabled();
  expect(updateRequests).toHaveLength(0);
  await page.screenshot({ path: info.outputPath("project-settings-light.png") });
});

test("can add, rename, and remove fields and edit structured values", async ({ page }) => {
  const { updateRequests } = await openProject(page);
  await page.getByRole("button", { name: "Add field", exact: true }).click();
  const add = page.getByRole("dialog", { name: "Add metadata field" });
  await add.getByLabel("Key").fill("citation.subtitle");
  await add.getByLabel("Value", { exact: true }).fill("An example");
  await add.getByRole("button", { name: "Add field" }).click();

  const edit = page.getByRole("dialog", { name: "Edit metadata field" });
  await page.getByRole("button", { name: "Manage field authors" }).click();
  await edit.getByLabel("Key").fill("contributors");
  await edit.getByLabel("Value (JSON)").fill('[{"name":"A. Author"},{"name":"B. Author"}]');
  await edit.getByRole("button", { name: "Apply changes" }).click();
  await page.getByRole("button", { name: "Manage field missing" }).click();
  await edit.getByRole("button", { name: "Remove field" }).click();

  await page.getByRole("button", { name: "Edit value for public" }).click();
  await page.getByRole("switch", { name: "Value for public" }).check();
  await page.getByRole("button", { name: "Apply value" }).click();
  await page.getByRole("button", { name: "Save settings" }).click();
  await expect(page.getByText("Project settings saved.")).toBeVisible();
  expect(updateRequests).toHaveLength(1);
  const result = JSON.parse(updateRequests[0].body).settings.metadata;
  expect(result).toEqual({ "citation": "Original", "citation.title": metadata["citation.title"],
    "citation.year": 2026, "citation.subtitle": "An example", public: true,
    contributors: [{ name: "A. Author" }, { name: "B. Author" }] });
});

test("shows read-only metadata at a narrow viewport", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 850 });
  await openProject(page, false, "dark");
  const card = page.getByRole("region", { name: "Project metadata" });
  await expect(card).toBeVisible();
  await expect(card.getByRole("button", { name: "Add field" })).toHaveCount(0);
  await expect(card.getByRole("button", { name: /Manage field|Edit value for/ })).toHaveCount(0);
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await card.getByRole("button", { name: "View value for authors" }).click();
  await expect(page.getByRole("dialog", { name: "authors" })).toContainText("A. Author");
  await page.keyboard.press("Escape");
  await page.screenshot({ path: info.outputPath("project-settings-dark.png") });
});

test("the shared card supports custom rendering and callback-controlled enum edits", async ({ page }) => {
  await page.goto("/tests/project-settings.html?standalone");
  const card = page.getByRole("region", { name: "Parameters" });
  await expect(card.getByText("hidden", { exact: true })).toHaveCount(0);
  await expect(card.getByText("Custom value")).toBeVisible();
  await card.getByRole("button", { name: "Edit value for status" }).click();
  const value = card.getByRole("combobox", { name: "Value for status" });
  await value.selectOption("Decline");
  await card.getByRole("button", { name: "Apply value" }).click();
  await expect(card.getByRole("alert")).toHaveText("This change was declined.");
  await value.selectOption("Published");
  await card.getByRole("button", { name: "Apply value" }).click();
  await expect(card.getByText("Published", { exact: true })).toBeVisible();
});
