import { createApp } from "vue";
import { Dark, Notify, Quasar } from "quasar";

import "@quasar/extras/material-icons/material-icons.css";
import "quasar/dist/quasar.css";

import App from "./App.vue";
import "./styles/theme.css";
import "./styles.css";
import { resolveExtension } from "./services/extensions";
import { initializeTheme } from "./services/theme";

const basePath = new URL(document.baseURI).pathname;
const relativePath = location.pathname.startsWith(basePath) ? location.pathname.slice(basePath.length) : "";
const twinKey = /^(?:api\/v1\/)?dt\/([^/]+)\/?$/.exec(relativePath)?.[1];
const twinPage = twinKey && resolveExtension("runtime-twin-page");
const templateId = /^dt-templates\/([^/]+)\/?$/.exec(relativePath)?.[1];
const templatePage = templateId && resolveExtension("runtime-twin-template");
const extentPicker = /^deployment-extent\/?$/.test(relativePath) && resolveExtension("runtime-deployment-extent");

const app = (twinPage ? createApp(twinPage, { twinKey })
  : templatePage ? createApp(templatePage, { templateId }) : createApp(extentPicker || App))
  .use(Quasar, {
    plugins: { Notify, Dark },
  });
initializeTheme();
app.mount("#app");
