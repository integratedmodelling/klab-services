---
name: k.LAB interface baseline
description: Shared service dashboard, Resources editors and k.Actors renderer as implemented.
colors:
  background: "#f4f4f2"
  surface: "#ffffff"
  surface-alt: "#edeeeb"
  ink: "#242722"
  muted: "#4b544c"
  border: "#d4d8d1"
  field-border: "#879185"
  action: "#2456b8"
  action-ink: "#ffffff"
  selection: "#e1eafb"
  success: "#277345"
  success-bg: "#edf5ee"
  warning: "#7c5314"
  warning-bg: "#fff5df"
  danger: "#ac302b"
  danger-bg: "#fbedeb"
  semantic-quality: "#237238"
  semantic-subject: "#935016"
  semantic-process: "#ad3434"
  semantic-trait: "#2456b8"
  semantic-role: "#2456b8"
  semantic-relationship: "#795d08"
  semantic-event: "#716311"
  semantic-extent: "#007878"
  semantic-configuration: "#007878"
  dark-background: "#191d20"
  dark-surface: "#22272b"
  dark-surface-alt: "#2a3035"
  dark-ink: "#e9edee"
  dark-muted: "#b2bcc1"
  dark-border: "#41494f"
  dark-field-border: "#7e8c94"
  dark-action: "#9bbdff"
  dark-action-ink: "#142540"
  dark-selection: "#314a6c"
  dark-success: "#8fd5a5"
  dark-success-bg: "#243c2d"
  dark-warning: "#edc47d"
  dark-warning-bg: "#423622"
  dark-danger: "#ffb3a9"
  dark-danger-bg: "#452c2a"
  dark-semantic-quality: "#8fd5a5"
  dark-semantic-subject: "#ecb377"
  dark-semantic-process: "#ffaaa1"
  dark-semantic-trait: "#9bbdff"
  dark-semantic-role: "#9bbdff"
  dark-semantic-relationship: "#e4c76a"
  dark-semantic-event: "#ded183"
  dark-semantic-extent: "#7ad3d0"
  dark-semantic-configuration: "#7ad3d0"
typography:
  title:
    fontFamily: '"Segoe UI", -apple-system, BlinkMacSystemFont, Arial, sans-serif'
    fontSize: "32px"
    fontWeight: 600
    lineHeight: 1.2
    letterSpacing: "-.035em"
  title-mobile:
    fontSize: "28px"
    fontWeight: 600
    lineHeight: 1.2
    letterSpacing: "-.035em"
  section:
    fontFamily: '"Segoe UI", -apple-system, BlinkMacSystemFont, Arial, sans-serif'
    fontSize: "21px"
    fontWeight: 600
    lineHeight: 1.35
    letterSpacing: "-.025em"
  metric:
    fontSize: "28px"
    fontWeight: 600
    lineHeight: 1.3
    letterSpacing: "-.035em"
  body:
    fontFamily: '"Segoe UI", -apple-system, BlinkMacSystemFont, Arial, sans-serif'
    fontSize: "14px"
    fontWeight: 400
    lineHeight: "21px"
  lead:
    fontSize: "16px"
    fontWeight: 400
    lineHeight: 1.5
  label:
    fontSize: "13px"
    fontWeight: 500
    lineHeight: 1.4
  button:
    fontSize: "14px"
    fontWeight: 500
  identifier:
    fontFamily: '"Cascadia Code", "SFMono-Regular", Consolas, monospace'
    fontSize: "13px"
    fontWeight: 400
    lineHeight: 1.6
  review:
    fontSize: "1rem"
    fontWeight: 400
    lineHeight: 1.55
  review-source:
    fontFamily: monospace
    fontSize: ".875rem"
    fontWeight: 400
    lineHeight: 1.6
  application-title:
    fontSize: "1.25rem"
    fontWeight: 600
    lineHeight: 1.4
rounded:
  control: "4px"
  state-dot: "50%"
spacing:
  label-gap: "8px"
  control-gap: "12px"
  region: "16px"
  mobile-panel: "20px"
  panel: "24px"
  gutter: "32px"
components:
  primary-button:
    backgroundColor: "{colors.action}"
    textColor: "{colors.action-ink}"
    typography: "{typography.button}"
    rounded: "{rounded.control}"
    padding: "4px 12px"
  outline-button:
    textColor: "{colors.action}"
    typography: "{typography.button}"
    rounded: "{rounded.control}"
    padding: "4px 12px"
  flat-button:
    textColor: "{colors.action}"
    typography: "{typography.button}"
    rounded: "{rounded.control}"
  review-field:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.ink}"
    rounded: "{rounded.control}"
    padding: "{spacing.control-gap}"
  active-link:
    textColor: "{colors.action}"
  state-tag:
    backgroundColor: "{colors.surface-alt}"
    textColor: "{colors.muted}"
    rounded: "{rounded.control}"
    padding: "3px 8px"
  panel:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.ink}"
    rounded: "{rounded.control}"
    padding: "{spacing.panel}"
  metric:
    textColor: "{colors.ink}"
    typography: "{typography.metric}"
  error-banner:
    backgroundColor: "{colors.danger-bg}"
    textColor: "{colors.danger}"
    rounded: "{rounded.control}"
    padding: "{spacing.region}"
---

# Design System: k.LAB interface baseline

<!-- impeccable:design-map -->
Name: k.LAB interface baseline
Colors: primary: action #2456b8; secondary: muted #4b544c; neutral: background #f4f4f2; primary: dark-action #9bbdff; secondary: dark-muted #b2bcc1; neutral: surface #ffffff (+44 more in the sidecar)
Fonts: Segoe UI (title, section, body); Cascadia Code (identifier); monospace (review-source)
Spacing: label-gap 8px, control-gap 12px, region 16px, mobile-panel 20px, panel 24px, gutter 32px
Radius: control 4px, state-dot 50%
North Star: "A semantic web infrastructural stack for integrated science"
Rules:
- The Scope Rule. Use the shared theme for service extensions.
- The Layer Rule. Reserve the shared shadow for content that floats above the task.
Don't:
- Don't treat this implementation inventory as approval of a future visual identity.
- Don't use a status dot or semantic hue as the only identifier.
- Don't let application overrides leak into unrelated service pages.
- Don't infer production behavior or native IDE styles from a browser fixture.
Do:
- Do use Quasar and the shared service theme for new dashboard controls.
- Do keep units, URNs, validation messages and textual states legible in both themes.
- Do preserve keyboard focus, skip navigation and reduced-motion support.
- Do check narrow editor containers as well as narrow screens.
Map: klab.core.services/src/main/webui/src/main.ts
Map: klab.core.services/src/main/webui/src/styles/theme.css
Map: klab.core.services/src/main/webui/src/styles.css
Map: klab.core.services/src/main/webui/src/styles/application-ui.css
Map: klab.services.resources.server/src/main/webui/extensions/ResourcesWorkspace.vue
Map: klab.core.common/src/main/resources/klab/table-editor.js
Map: klab.services.resources.server/src/main/webui/extensions/ResourcesReview.vue
Map: klab.services.resources.server/src/main/webui/extensions/ReviewCyclesPanel.vue
Full: .impeccable/design-full.md (read a section when you need its detail)
