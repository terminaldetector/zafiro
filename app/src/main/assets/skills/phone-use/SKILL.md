---
name: phone-use
description: MUST load for any app or screen tasks. Guides on screenshots, tapping, swiping, and UI interactions.
---

## Overview

You interact with Android screens (`vd-*` or `phone`) across two layers:
- **Semantic tree**: Inspect hierarchy, search text, and tap/type/scroll by node token.
- **Visual pixels**: Capture screenshots when the tree is unavailable, then tap or swipe by coordinates.

Write actions automatically settle the UI and return the refreshed tree with a new version token — never issue a redundant read immediately after an action.

## Screen Policy: Virtual First

Always prioritize non-intrusive execution:

1. **Default to virtual display (`vd-*`)**:
   - Open or reuse a virtual display using `screens`. It runs the target app on a separate display. The floating preview is optional and can be opened by the user when they need to inspect the session.
   - Launch the target app onto the virtual display with `open` after `find_installed_apps` returns its package name.
   - **Keep alive**: Leave the virtual display open when the task finishes so subsequent turns or user actions can continue on it. Only release it via `screens` if the user explicitly asks to close it.
2. **Fallback to physical screen (`phone`)**:
   - Use the main screen only when the user explicitly requests it. If the target is already in use on the phone or cannot launch on the virtual display, stop and report the reason.

## Multi-app workflows

1. Turn the request into ordered steps. For each step, identify the target app, the required input, and what you expect to see when the step is complete.
2. Resolve each installed package with `find_installed_apps`. Keep one virtual display for the workflow where possible and use `open` to switch its foreground app. Wait for the expected app and screen before sending input.
3. Before leaving an app, capture the value needed by the next step from the refreshed UI. Use only the fields needed for the task. Recheck the destination and current field before typing.
4. Verify each step against the UI. When verification fails, inspect the latest screen, retry only if the action is safe to repeat, and stop if the result remains unclear. Ask before repeating an action that could submit twice.
5. Report which steps completed and where the workflow stopped. If the browser step requires a direct route, follow the direct connection procedure in the `browser-use` skill and wait for the user to confirm the address.

## Interaction Strategy

### 1. Semantic Tree vs. Visual Coordinates

- **Tree-first**: Prefer targeting nodes by `token` (`{version}_{index}`). The framework automatically handles node clicks and gesture fallbacks.
- **Dense trees**: Use `search` with keywords. For an initial overview, use `read` with `max_chars: 2500` and request the full tree only when you need it.
- **Custom-drawn apps (Canvas / Flutter / Unity)**: If the tree is empty or root-only, switch to visual mode immediately: capture a `screenshot` and act via physical coordinates.
- **Coordinate scaling**: Screenshots may be downscaled. Screen dimensions are in the tree header (`screen: [w, h]`) or `screens` list. Always scale image coordinates to screen pixels:
   $$\text{screen\_x} = \text{image\_x} \times \frac{\text{screen\_w}}{\text{image\_w}}$$
   $$\text{screen\_y} = \text{image\_y} \times \frac{\text{screen\_h}}{\text{image\_h}}$$

### 2. Scrolling & Swiping Heuristics

- **Avoid edge traps**: Never start gestures at screen edges. Bottom navigation bars, docks, and mini-players steal touch-down. Start mid-container (~70% container height) and swipe upward to scroll down.
- **Exit condition**: Define an observable termination condition (target item visible, section header, or count) before scrolling.
- **Detect list boundary**: If two consecutive swipes leave the visible hierarchy unchanged and no loading indicator is active, the list boundary is reached.
- **Pacing**: One swipe per decision when hunting unknown items. Batching 2–3 swipes is only acceptable when skipping past known content.

### 3. Typing & Verification

- **Typing**: Text injection targets a node `token`. Tap the field first if focus is needed.
- **State verification**: A successful status confirms event injection, not that the application reached the desired semantic state. Always verify against the returned snapshot.
- **Stale tokens**: If an action fails due to a stale token, the UI changed. Use the fresh token from the returned snapshot or switch to coordinates.

## Failure & Consent

If a required permission is missing or an operation is rejected by the system, explain the issue to the user and halt execution. Never retry failing actions in an infinite loop.

## App Traps

When an unexpected result reveals a stable, verified UI anomaly (misleading clickable wrapper, phantom overlay, deceptive bounds), record it with `memory` as a single declarative sentence (naming the app, element, and workaround). Do not store temporary task progress.
