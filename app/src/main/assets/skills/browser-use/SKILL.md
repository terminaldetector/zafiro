---
name: browser-use
description: Use for user-requested website checks in Zephyr or ordinary browsing with Chrome.
---

## Site check in Zephyr

Use this scenario for a website the user asks to check. Obtain the HTTP or HTTPS URL and use the requested engine. If the user asks for both engines, repeat the check once with each engine.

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
