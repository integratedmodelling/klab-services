import type { PageLocation } from "../types";

export const browserPageLocation: PageLocation = {
  read: () => new URL(window.location.href),
  replace: url => window.history.replaceState(window.history.state, "", url),
};
