---
name: image-generation
description: Create a new image from a text prompt when the user explicitly requests image generation.
---

Use the image_gen tool directly in the active chat. The selected HTTPS provider must offer the OpenAI Images API or be OpenRouter. Ask the user to select a compatible provider in settings if needed. Never request credentials in chat. Creating an image can incur a charge. The app presents the request for approval.

- Write a concise prompt including the subject, setting, style, composition, and any exact visible text the user requested. Leave out unrelated private details.
- Omit model for gpt-image-1 (google/gemini-2.5-flash-image on OpenRouter) or use an image model ID the user specifies. For OpenRouter use models supporting both text and image output. The size selects an aspect ratio there. Omit size for the provider default. For GPT Image use 1024x1024, 1536x1024 or 1024x1536 when requested.
- One successful call returns a preview for this conversation and an original_path under generated_images/. Use the original for exports. Creating another variation needs a new request and approval.
- Do not retry an interrupted, failed, or ambiguous request automatically. The provider may already have charged the user. Report the failure code and explain what needs checking.
