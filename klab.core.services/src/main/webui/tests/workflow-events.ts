import type { Page } from "@playwright/test";

/** Playwright's route.fulfill closes responses, so supply a controllable streaming body. */
export async function installWorkflowEvents(page: Page) {
  await page.addInitScript(() => {
    const fetch = window.fetch;
    window.fetch = async (input, init) => {
      const url = new URL(input instanceof Request ? input.url : String(input), location.href);
      if (!url.pathname.endsWith("/workflow-events")) return fetch(input, init);
      const headers = new Headers(init?.headers);
      if (headers.get("Accept") !== "text/event-stream" || !init?.signal
          || (url.pathname.includes("resource-catalog") && headers.get("Authorization") !== "Bearer resource_catalog_fixture"))
        throw new Error("Missing workflow stream headers or signal");
      const signal = init.signal;
      const encoder = new TextEncoder();
      const stream = new ReadableStream({
        start(controller) {
          function emit(event: Event) {
            const data = (event as CustomEvent<string>).detail;
            if (data === "disconnect") close();
            else controller.enqueue(encoder.encode(data));
          }
          function close() {
            window.removeEventListener("test-workflow-event", emit);
            signal.removeEventListener("abort", close);
            controller.close();
          }
          window.addEventListener("test-workflow-event", emit);
          signal.addEventListener("abort", close);
          controller.enqueue(encoder.encode("data:refresh\n\n"));
        },
      });
      return new Response(stream, { headers: { "Content-Type": "text/event-stream" } });
    };
  });
}

export async function workflowEvent(page: Page, data = "data:refresh\n\n") {
  await page.evaluate(detail => window.dispatchEvent(new CustomEvent("test-workflow-event", { detail })), data);
}
