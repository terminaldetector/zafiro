---
name: video-generation
description: Create a paid video from a text prompt, check an existing render or download a finished MP4 using the current chat provider.
---

Use the video_generation tool for an explicit video request. The selected HTTPS provider must implement the OpenAI-compatible Videos API and accept the configured bearer key. Never ask for credentials in chat or pass keys, endpoints, local paths, or download links in tool arguments. The provider receives the prompt and may charge for each generation.

1. For a new video, use the requested subject, movement, duration, and orientation. Prefer one short render unless the user requests more. Example input for a compatible model is `{"operation":"create","model":"sora-2","seconds":4,"size":"1280x720","prompt":"A small red sailboat crosses a misty bay at dawn. Slow lateral tracking shot."}`. Supported durations are 4, 8 or 12 seconds. Use 720x1280 for portrait. The service must support the requested model and size.
2. Wait for user approval in the app. Respect denial. If a create result is uncertain, do not retry automatically. Advise checking the provider's jobs first to prevent duplicate charges.
3. Preserve and report the returned job ID. A queued render runs on the provider. Continue other work while it renders. Check later with `{"operation":"status","id":"video_123"}` using the actual ID and the same provider. Do not poll in a tight loop or promise a notification.
4. Once completed, call `{"operation":"download","id":"video_123"}`. Only report a saved video after the tool returns a file path. Return that path and size to the user. Each download is limited to 128 MiB in the app's videos directory. Do not use shell commands or public uploads as a fallback.
