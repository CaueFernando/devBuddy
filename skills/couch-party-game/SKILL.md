---
name: couch-party-game
description: Architecture for Netflix, Jackbox, and AirConsole-style couch multiplayer party games with a TV/desktop host screen and smartphones joining via QR Code room codes over WebSocket. Use when building QR-code phone-controlled games, party lobbies, or second-screen multiplayer apps.
---

# Couch Party Games (Host Screen + QR Code Phone Controllers)

Use this guide when building local multiplayer "couch party" games where a **TV or desktop browser** displays the main game stage and **players join from their phones** by scanning a **QR Code**.

## 1. Core Topology (Big Screen + Mobile Controllers)
- **Single Backend (Spring Boot / Node.js):** serves:
  - `/` (or `/host`): the **10-foot Host Screen** (creates a room, shows QR Code + 4-letter room code, player lobby, main game canvas/UI, scoreboard).
  - `/join` (and `/join/{roomCode}`): the **mobile phone controller** (lightweight, zero install, joins room, displays custom game controller / buttons / prompt input).
  - `/ws/game` (WebSocket): bidirectional real-time channel with room isolation and heartbeat ping/pong.
- **Critical — Real LAN IP for QR Code URL:**
  - **NEVER encode `http://localhost:PORT/...` inside the QR Code!** Phones cannot reach the host PC via `localhost`.
  - Detect the host machine's non-loopback IPv4 LAN address (e.g., `192.168.x.x` / `10.x.x.x` via `NetworkInterface.getNetworkInterfaces()` in Java, skipping virtual/loopback/down interfaces) and build:
    `http://<LAN_IP>:<PORT>/join/<ROOM_CODE>`
  - Expose an endpoint like `GET /api/network-info` so the host UI displays the real URL (with manual override input in case of multiple NICs).
- **QR Code Generation:** use a proven library (`qrcode.js` / `ZXing` on Java) — never draw fake QR grids.

## 2. Room Lifecycle & Protocol
Keep the server **authoritative** and the JSON protocol tiny and explicit:
- Room code: **4 uppercase unambiguous letters** (exclude `O`, `I`, `0`, `1`).
- Room states: `LOBBY` → `COUNTDOWN` → `PLAYING` → `ROUND_END` → `GAME_OVER`.
- Player record: `{ playerId (UUID saved in localStorage), name, color, avatar, slot (1..N), connected, ready, lastSeenMs }`.
- Example messages:
  - Client → Server: `create_room`, `join_room`, `set_ready`, `input` (`{ dx, dy, buttons, seq }`), `answer` / `action`, `ping`.
  - Server → Host & Phones: `room_state`, `player_joined`, `player_left`, `game_state` (throttled ~20–30 Hz for HUD/host sync), `haptic` (`{ pattern: [40] }`), `pong`.

## 3. Smartphone Controller UX (Feel Native!)
- **Multi-touch with Pointer Events:** use `pointerdown`, `pointermove`, `pointerup`, `pointercancel` and set `touch-action: none; user-select: none; -webkit-user-select: none; overscroll-behavior: none;` on the entire controller view so thumbs never trigger scroll, pinch-zoom, or text selection.
- **Screen Wake Lock API:** request `navigator.wakeLock?.request('screen')` when entering the controller (re-request on `visibilitychange`) so phones don't dim/lock mid-match!
- **Haptic Feedback:** trigger `navigator.vibrate?.(25)` on button press or `navigator.vibrate?.([60, 40, 60])` on hits/events (always optional-chain because iOS Safari ignores it).
- **Dynamic Role Feedback:** show the player's **assigned color & name** clearly at the top, plus instant visual button press states (never rely only on server round-trip for pressed feedback).
- **Landscape Suggestion / Responsive Grid:** keep controls usable in portrait AND landscape without overflow (`100dvh` instead of `100vh`).

## 4. Resilience & Reconnection
- Save `{ playerId, roomCode, name }` in phone `localStorage`.
- On WebSocket disconnect (phone briefly locked or Wi-Fi hiccup):
  - Keep the player's slot reserved for **30–60 seconds** (mark `connected: false` visually on host).
  - Auto-reconnect with exponential backoff (`0.5s, 1s, 2s, 4s`) sending `{ type: 'join_room', roomCode, playerId }` to seamlessly restore their slot and score.
- Release all held inputs immediately whenever a phone disconnects or switches tabs (`visibilitychange`).

## 5. Host Screen (10-Foot UI & Game Loop)
- Design for couch viewing (`1920x1080` / `1280x720`): large QR Code, bold 4-letter code, high-contrast player pills, distinct colors per player (never two identical colors), and crisp sound effects unlocked on the Host's "Iniciar Jogo" click.
- Run a fixed-timestep game loop (`60 Hz` accumulator) and guard `requestAnimationFrame` delta clamping (`Math.min(dt, 0.05)`).

## 6. Verification Checklist
- Test multi-player room lifecycle with automated tests (create room, join 2+ players, reject wrong code, reconnect with same `playerId`, input broadcast).
- Use `inspect_web_page` on both `/` (host lobby showing QR + room code) and `/join/ABCD` with `include_mobile: true` to confirm zero console errors, responsive touch layout, and no horizontal overflow.
