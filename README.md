# Fahim Agent

**Fahim Agent** is an autonomous Android agent: you give it tasks, it sees the
screen, thinks with Google's Gemini API, and acts for you — tapping, typing,
opening apps, searching, scrolling and replying to chats. Up to **3 agents**
run at once, each with its **own colored cursor arrow** (teal, gold, magenta)
and its **own task**.

## What it can do

- **See the screen** — compact accessibility-tree snapshot every step, plus
  optional live screenshots (screen vision) sent to Gemini
- **Act** — tap by label or coordinates, type into fields, swipe, back, home,
  recents
- **Open apps** and **search** (Google / YouTube / Play Store)
- **Reply to chats** — through chat notifications' direct-reply action
  (no need to open the app)
- **Voice tasks** — press the mic, speak the task, it starts
- **Speaks back** — optional spoken status (TTS)

## Grants needed (all user-visible, nothing hidden)

| Grant | Why |
|---|---|
| Control service (Accessibility) | lets agents tap/type/read the screen |
| Notification access | lets agents reply via chat notifications |
| Microphone | voice tasks |
| Screen capture (per session) | screen vision — the AI sees screenshots |
| Gemini API key | paste one from aistudio.google.com (free tier) |

## Honest limits

- Agents take turns on the one real touch screen — they interleave, they do
  not tap in parallel.
- Password, OTP and payment screens are **always refused** — those stay yours.
- Banking apps, DRM/secure screens and some bot-protected screens may resist
  automation.
- STOP is always available: console button or the running notification.
- Gemini free tier has rate limits; the agent retries and gives up honestly.

## Build

GitHub Actions builds a signed release APK (`agent-build.yml`). The signing
keystore is minted on the first run and committed as a base64 backup;
`FAHIM_AGENT_KS_PASS` holds the password.

Identity: `com.fahim.agent`, made by fahim. No ads, no accounts, no telemetry.
