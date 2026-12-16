---
name: browser-use
description: Use for requested website checks in Zephyr, Chrome, Firefox or other installed Android browsers.
---

## Installed browser

When the user requests an installed browser, find its exact package with `find_installed_apps`. For a known HTTPS address use one `open` call, for example `{"kind":"global","screen":"auto","browser_package":"com.android.chrome","uri":"https://example.org/"}`. Substitute the requested browser package and URL. For Firefox use its installed variant. Do not add `package_name` when passing a URI.

- `auto` reuses a matching private app window in this chat or creates one. Use `new_window` when a separate window is needed. Use `phone` only for visible work. If the user wants to resume a specific window, use the corresponding vd-ID.
- Without a known URL, launch with `package_name` instead and use the address field. Search or read the returned display for the actual page, domain and requested control. A launch request alone cannot confirm the page loaded. Browser tabs must be managed through that browser's UI.
- To locate an address field without guessing the UI language, call `screen_operation` with `{"screen":"vd-7","operation":"search","role":"input","limit":4}`. Replace the ID. Verify the browser toolbar or address field identity before typing. If the field is collapsed, search for a toolbar or `url_bar` by keyword and inspect its latest token. Never type a URL into an unrelated page form.
- If the browser is unavailable, already on the main screen or forbidden by Android, explain the limitation. Never switch to the main screen, another browser or a different account as a fallback. A WebView has a separate profile from an installed browser.

## Private HTTPS browsing

For an ordinary background website task load `phone-use`. Call `open` with `{"kind":"global","screen":"new_window","uri":"https://example.org/"}`, substituting the requested HTTPS URL. This creates a private Android WebView window and returns its vd-ID. Read that same display with `screen_operation` or an allowed screenshot and verify the page before reporting success. Reuse that window for subsequent navigation. External intents, local files and non-HTTPS navigation are unavailable. Do not open the phone screen or request shell permissions if this window is unavailable.

## Site check in Zephyr

Use this scenario when the user explicitly requests the site check UI or a particular engine. Obtain the HTTP or HTTPS URL and use the requested engine. If the user asks for both engines, repeat the check once with each engine.

1. Load the `phone-use` skill and follow its screen-access instructions.
2. Open Zephyr’s settings on the authorized display and select **Site check**.
3. Enter the URL, choose **Chromium WebView** or **GeckoView**, and select **Open website**.
4. Wait for navigation to finish or fail. Report the engine, final URL, title when available, and navigation status.
5. For a comparison, select the other engine and open the same URL again. Report each result separately.

When screen control cannot see Zephyr’s settings, give the user the path and ask them to open **Site check**.

## Direct connection

Use this route only when the user requests it for an HTTPS address. Zephyr Direct must be installed and excluded from the VPN tunnel.

1. Enter the requested address in **Site check** and select **Open in Zephyr Direct**. If the authorized display cannot open the companion, ask the user to select that action.
2. Pause at the confirmation dialog. The user must verify and confirm the host before loading.
3. After the user confirms, report the observed result. If direct routing is unavailable or navigation is blocked, report the error and stop.

## Chrome

For ordinary browsing outside the site check, verify that Chrome (`com.android.chrome`) is installed and use the `phone-use` skill to launch it on the authorized display. Use `orientation: "landscape"` when the website needs a wider viewport. Read links and page content through the display’s node tree.
