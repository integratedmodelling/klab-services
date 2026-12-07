import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";
const chart = JSON.parse(readFileSync(new URL("./workflow.json", import.meta.url), "utf8"));
const raw = JSON.parse(readFileSync(new URL("./workflow-raw.json", import.meta.url), "utf8"));

for (const server of [false, true]) test(`keeps nested contents clickable after container selection (${server ? "server" : "browser"} layout)`, async ({ page }) => {
  const nested = { root: {
    id: "outer", width: 650, height: 450, metadata: { name: "Outer container" },
    children: [{ ...structuredClone(chart.root), x: 40, y: 60 }],
  } };
  await page.route("**/chart", route => route.fulfill({ json: nested }));
  await page.goto(`/tests/flowchart.html${server ? "?server" : ""}`);
  const nodes = page.locator(".flowchart-canvas .sprotty-node");
  const inspector = page.locator(".flowchart-inspector pre");
  await expect(nodes).toHaveCount(6);
  const outer = nodes.nth(0);
  const container = nodes.nth(1);
  // Click exposed backgrounds, then the contents, using real hit testing.
  for (let attempt = 0; attempt < 2; attempt++) {
    await outer.click({ position: { x: 12, y: 12 } });
    await expect(inspector).toContainText("Outer container");
    await container.click({ position: { x: 12, y: 12 } });
    await expect(inspector).toContainText('"workflowId": "review"');
    await page.locator(".flowchart-canvas .leaf").filter({ hasText: "Review" }).locator("rect.sprotty-node").click();
    await expect(inspector).toContainText("Work on Review");
    await outer.click({ position: { x: 12, y: 12 } });
    await page.locator('.flowchart-canvas g[id$="state:6:Review:in"] .sprotty-port').click();
    await expect(page.locator(".flowchart-inspector select")).toHaveValue("state:6:Review:in");
  }
});

for (const server of [false, true]) test(`renders ${server ? "Java" : "browser"} ELK layout and inspects metadata`, async ({ page }) => {
  const errors: string[] = []; page.on("pageerror", error => errors.push(error.message));
  await page.route("**/chart", route => route.fulfill({ json: server ? chart : raw }));
  await page.goto(`/tests/flowchart.html${server ? "?server" : ""}`);
  await expect(page.locator(".flowchart-canvas .sprotty-node")).toHaveCount(5);
  await expect(page.locator(".flowchart-canvas .sprotty-edge")).toHaveCount(6);
  await expect(page.locator(".flowchart-canvas")).toContainText("Resource review");
  await page.locator(".flowchart-inspector select").selectOption("state:6:Review");
  await expect(page.locator(".flowchart-inspector pre")).toContainText("Work on Review");
  await page.getByRole("button", { name: "Fit diagram", exact: true }).click();
  await page.screenshot({ path: `test-results/workflow-${server ? "server" : "client"}.png` });
  expect(errors).toEqual([]);
});

test("handles URL changes, errors, unmounting and multiple instances", async ({ page }) => {
  const errors: string[] = []; page.on("pageerror", error => errors.push(error.message));
  await page.route("**/chart", route => route.fulfill({ json: chart }));
  const other = structuredClone(chart); other.root.labels[0].text = "Another workflow";
  await page.route("**/other", route => route.fulfill({ json: other }));
  await page.route("**/missing", route => route.fulfill({ status: 404 }));
  await page.goto("/tests/flowchart.html?server&two");
  await expect(page.locator(".flowchart-canvas svg")).toHaveCount(2);
  await page.getByRole("button", { name: "Change URL" }).click();
  await expect(page.locator(".flowchart-canvas").first()).toContainText("Another workflow");
  await page.getByRole("button", { name: "Fail URL" }).click();
  await expect(page.getByRole("alert")).toContainText("404");
  await page.getByRole("button", { name: "Toggle", exact: true }).click();
  await expect(page.locator(".flowchart-canvas")).toHaveCount(1);
  await page.getByRole("button", { name: "Toggle", exact: true }).click();
  await expect(page.getByRole("alert")).toContainText("404");
  expect(errors).toEqual([]);
});

test("workflow catalog opens the selected stage and confirms a revision-bound transition", async ({ page }) => {
  const requests: string[] = [];
  let advanced = false, deleted = false;
  await page.route("**/api/v1/flows/**", route => {
    const request = route.request();
    const path = new URL(request.url()).pathname.split("/api/v1/flows/")[1]!;
    requests.push(path);
    if (path === "catalog") return route.fulfill({ json: [
      { id: "peer", editing: false, assetUrn: "another.project", title: "Peer review" },
      ...(deleted ? [] : [{ id: "mine", editing: true, assetUrn: "sample.project", title: "Habitat proposal", stage: "editing" }]),
    ] });
    if (path === "mine/workbench") return route.fulfill({ json: {
      canDelete: true, reviewCycles: false,
      workflow: {
        id: "asset-review", name: "Asset review", states: {
          editing: { id: "editing", attachments: [{ type: "evidence", mediaType: "text/plain", arity: 1 }] },
          peer: { id: "peer", attachments: [] },
        }, transitions: {
          initialize: { sourceStates: ["INIT"], targetState: "editing" },
          submit: { sourceStates: ["editing"], targetState: "peer" },
        },
      },
      flow: {
        id: "mine", workflowVersion: "1.1", assetUrn: "sample.project", status: "ACTIVE",
        revision: advanced ? 5 : 4, currentStateIds: advanced ? ["peer-stage"] : ["edit-stage"], history: [],
        states: {
          "edit-stage": { id: "edit-stage", schemaId: "editing", status: advanced ? "CLOSED" : "OPEN", title: "Habitat proposal", attachments: [] },
          ...(advanced ? { "peer-stage": { id: "peer-stage", schemaId: "peer", status: "OPEN", attachments: [] } } : {}),
        },
      },
      controls: advanced ? {} : { "edit-stage": { canEdit: true, canDelete: false, transitions: [
        { id: "submit", target: "peer", label: "Submit to reviewers" },
      ] } },
    } });
    if (path === "mine/transitions") {
      expect(request.postDataJSON()).toMatchObject({
        transitionId: "submit", sourceStateId: "edit-stage", expectedRevision: 4, targetState: { assignees: ["bailey"] },
      });
      advanced = true;
      return route.fulfill({ json: {} });
    }
    if (path === "mine" && request.method() === "DELETE") {
      deleted = true;
      return route.fulfill({ json: true });
    }
    return route.fulfill({ json: [] });
  });
  await page.goto("/tests/flowchart.html?workflows");
  await expect(page.getByRole("region", { name: "Editing", exact: true })).toBeVisible();
  await expect(page.getByRole("region", { name: "Reviewing", exact: true })).toBeVisible();
  expect(requests).toEqual(["catalog"]);
  await page.getByRole("button", { name: /Habitat proposal/ }).click();
  await expect(page.getByRole("navigation", { name: "Workflow stages" }).locator("[aria-current=step]")).toHaveText(/Editing/);
  await expect(page.getByRole("button", { name: "Continue", exact: true })).toBeDisabled();
  await expect(page.getByLabel("Attachment type")).toHaveValue("evidence");
  await page.screenshot({ path: "test-results/workflows-desktop.png" });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: "test-results/workflows-mobile.png" });
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await page.getByLabel("Next stage").selectOption("submit");
  await page.getByRole("button", { name: "Continue", exact: true }).click();
  await page.getByLabel("Next-stage assignees").fill("bailey");
  await page.getByRole("button", { name: "Confirm transition", exact: true }).click();
  await expect(page).toHaveURL(/flow=mine&stage=peer-stage/);
  expect(requests).toEqual(["catalog", "mine/workbench", "mine/states/edit-stage/actions", "mine/transitions", "catalog", "mine/workbench"]);
  await page.getByRole("button", { name: "Delete flow", exact: true }).click();
  const deletion = page.getByRole("dialog", { name: "Delete this flow and its history?" });
  await expect(deletion).toBeVisible();
  expect(deleted).toBe(false);
  await deletion.getByRole("button", { name: "Delete flow", exact: true }).click();
  await expect(page.getByRole("button", { name: /Habitat proposal/ })).toHaveCount(0);
  expect(deleted).toBe(true);
});
