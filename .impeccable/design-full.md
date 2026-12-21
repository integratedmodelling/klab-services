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

## Overview

**Creative North Star: "A semantic web infrastructural stack for integrated science"**

The user describes k.LAB in these terms and prefers the clarity of scientific publishing. Give observations, identifiers and units enough room to be read together. Use clear headings and softly framed controls to help readers move from a summary to the evidence behind it.

Quasar is the preferred Web UI stack. This inventory records the current implementation for maintenance. The user has not approved the existing styling as a future visual identity. A redesign still needs an explicit choice of direction.

**Key Characteristics:**

- Keep task panels flat and separate adjacent regions with spacing and thin borders.
- Pair operational states with plain language. Keep semantic categories distinct from service health.
- Use the shared light and dark themes. Keep application overrides inside the k.Actors renderer.
- Retain visible field labels, keyboard focus and reduced-motion behavior.

The Web entry point is `klab.core.services/src/main/webui/src/main.ts`. The shared palette and font stacks live in `klab.core.services/src/main/webui/src/styles/theme.css`. The shell rules live in `klab.core.services/src/main/webui/src/styles.css`. Light desktop (1440px) and dark mobile (390px) were checked in Edge using the local dashboard fixture. Extension and renderer details below come from their source. These checks cover neither production authentication nor native IDE styling.

## Colors

Read the unprefixed tokens as the light theme and the matching dark-prefixed tokens as its dark counterpart. Installations can override the shared CSS properties.

### Primary

**Action blue** marks links, selected navigation, focus and primary actions. Use the paired action ink for labels on solid buttons. The pale selection fill highlights selected content. The chart and control accent follows the same action color.

### Secondary

Quasar secondary maps to muted text in the shell. The application renderer maps its own secondary to the application accent. Its local variables are defined in `klab.core.services/src/main/webui/src/styles/application-ui.css`.

### Neutral

Use the background for the page, the surface for panels and the alternate surface for source areas, counts and tags. Ink carries the task name or value. Muted text carries supporting information. Field borders are stronger than separators so a reader can identify editable regions.

### Status and semantics

Green, amber and red indicate success, warning and danger. Each has a companion background for messages. Semantic colors identify kinds of knowledge, including qualities, subjects and processes. Traits and roles share a color, as do extents and configurations. Domains use ink, unknowns use muted text and errors use danger.

**The Scope Rule.** Use the shared theme for service extensions. Keep application-specific color assignments inside the renderer so a local choice cannot recolor the dashboard.

## Typography

The shell uses the Segoe UI system stack. The dashboard title and section heading use semibold type and tighter tracking. The page title steps down on narrow screens. The introductory line is larger than ordinary controls. Metric labels stay close to their values and tabular digits keep changing figures aligned.

Identifiers use the Cascadia Code stack and can wrap at long unbroken strings. Review prose is limited to 72ch. Source fields use monospace with a taller line height and two-space tabs. Treat the font families as fallback lists. The browser chooses among installed faces.

## Layout

The dashboard centers its content within 1280px. The default gutter (32px) narrows at 900px (24px) and 580px (16px). Header links give way to the interfaces menu at 1100px. At 580px the header controls occupy their own row and the footer stacks.

The status strip has four cells in one row. At 900px it becomes two columns and the main content switches from two columns to one. At 580px the metrics stack and panel padding drops from 24px to 20px. The shell sets a minimum body width of 320px.

The Resources catalog uses two field columns with 14px row and 18px column gaps. At 640px it uses a single field column. The editor footer responds to its own width. At 34rem or less, actions form a two-column grid with an odd final control spanning both columns. At viewport heights up to 480px the footer scrolls with the content.

The review workspace stacks the candidate and feedback regions at 1000px. Its preparation fields stack at 600px. The k.Actors scaffold uses a header, a 240px drawer beside the main area and a footer. At 600px the drawer moves above the main area. Use the 20px application inset and 16px supporting regions when extending the scaffold.

## Elevation & Depth

The status strip, task panels and editor rest on a flat surface. A thin border and a change of tone separate content. Search results, menus and dialogs use the theme shadow. Modal dialogs add the theme overlay. Review progress can stay below the header while the resource editor keeps actions at the bottom.

**The Layer Rule.** Reserve the shared shadow for content that floats above the task. Use a border and spacing between adjacent task regions.

## Shapes

The shared radius (4px) applies to panel frames, form fields, menus and compact tags. Use a circular dot (8px) with the state label. The shared table editor has its own small control radius (5px) inside its embedded form.

## Components

### Buttons and navigation

The catalog footer pairs a filled save action with outlined alternatives. Flat buttons carry secondary actions in toolbars. Shell buttons and menu items have a minimum height of 44px. A pressed button shifts down 1px. The active header link has an action-colored bottom border (2px). Hover brings a neutral link to full ink and shows its border.

Keyboard focus uses a visible action outline (2px). Shell buttons and items leave a 2px offset. Review fields and focused application nodes use a wider outline and offset (3px). Keep the skip link and the theme switch reachable from the keyboard. The theme choice is shared across tabs when browser storage is available.

### Panels, metrics and tags

Keep the label, value and supporting note in that order. Health includes a progress indicator and operational state includes a text label beside the dot. Use compact alternate-surface tags for catalog states. Keep identity values selectable and permit long URNs to wrap.

### Fields and table setup

The catalog editor in `klab.services.resources.server/src/main/webui/extensions/ResourcesWorkspace.vue` uses outlined fields, a search control with a focus outline around the whole field and a footer that aligns version and action controls (44px). Give validation issues a field target. Keep the saved version and pending edits distinguishable.

The shared form in `klab.core.common/src/main/resources/klab/table-editor.js` presents source controls for the selected adapter and mapping controls for the selected profile. Its controls have a 36px minimum height. A pressed navigation button has an inset underline (3px). The column summary scrolls beneath fixed headings. Keep JSON under Advanced and trial selections separate from stored defaults.

### Review and feedback

The review forms in `klab.services.resources.server/src/main/webui/extensions/ResourcesReview.vue` and `klab.services.resources.server/src/main/webui/extensions/ReviewCyclesPanel.vue` pair labels with native controls. Fields have 12px padding and an 8px gap below labels. Disabled review fields use reduced opacity. The source area starts at 280px in the main review and resizes vertically. Keep the message visible when the spinner stops under reduced motion.

## Do's and Don'ts

- **Do** use Quasar and the shared service theme for new dashboard controls.
- **Do** keep units, URNs, validation messages and textual states legible in both themes.
- **Do** preserve keyboard focus, skip navigation and reduced-motion support.
- **Do** check narrow editor containers as well as narrow screens.
- **Don't** treat this implementation inventory as approval of a future visual identity.
- **Don't** use a status dot or semantic hue as the only identifier.
- **Don't** let application overrides leak into unrelated service pages.
- **Don't** infer production behavior or native IDE styles from a browser fixture.
