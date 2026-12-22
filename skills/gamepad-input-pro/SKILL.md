---
name: gamepad-input-pro
description: Production-grade Gamepad API polling, deadzone handling, persistent remapping, multi-player routing, keyboard/EmulatorJS bridging, and multi-touch mobile controls for web emulators. Use when implementing or fixing controller, joystick, gamepad, or touch controls in a browser emulator.
---

# Gamepad & Multi-Touch Input Pro (Web Emulators)

Use this guide whenever implementing or debugging joystick, gamepad, keyboard, or mobile touch controls for browser-based emulators (EmulatorJS, Nostalgist.js, or custom WASM/Canvas cores).

## 1. Web Gamepad API Polling (Never `setInterval`)
- **Always poll inside `requestAnimationFrame`**, not `setInterval` — polling on the animation frame avoids missed inputs, input jitter, and wasted background ticks.
- Listen to `gamepadconnected` and `gamepaddisconnected` events to update the UI status badge (`Gamepad: Xbox Wireless` vs `Gamepad: Off`), AND still scan `navigator.getGamepads()` each frame (some browsers omit the connect event after reload until a button is pressed).
- Guard against `null` slots in `navigator.getGamepads()` (Chrome leaves sparse holes when controllers disconnect).

```js
const DEADZONE = 0.25;
const prevState = new Map(); // playerIndex -> Set<string>

function applyDeadzone(value) {
  return Math.abs(value) < DEADZONE ? 0 : value;
}

function pollGamepads() {
  const pads = navigator.getGamepads ? navigator.getGamepads() : [];
  for (let i = 0; i < pads.length; i++) {
    const pad = pads[i];
    if (!pad || !pad.connected) continue;
    const pressed = new Set();

    // Standard mapping: D-pad = 12..15, Face = 0..3, Shoulders = 4..5, Select/Start = 8..9
    const isStandard = pad.mapping === 'standard';
    if (isStandard) {
      if (pad.buttons[12]?.pressed) pressed.add('UP');
      if (pad.buttons[13]?.pressed) pressed.add('DOWN');
      if (pad.buttons[14]?.pressed) pressed.add('LEFT');
      if (pad.buttons[15]?.pressed) pressed.add('RIGHT');
      if (pad.buttons[0]?.pressed) pressed.add('B');
      if (pad.buttons[1]?.pressed) pressed.add('A');
      if (pad.buttons[2]?.pressed) pressed.add('Y');
      if (pad.buttons[3]?.pressed) pressed.add('X');
      if (pad.buttons[4]?.pressed) pressed.add('L');
      if (pad.buttons[5]?.pressed) pressed.add('R');
      if (pad.buttons[8]?.pressed) pressed.add('SELECT');
      if (pad.buttons[9]?.pressed) pressed.add('START');
    } else {
      // Generic fallback for non-standard USB gamepads
      pad.buttons.forEach((btn, idx) => {
        if (btn?.pressed) pressed.add(`BTN_${idx}`);
      });
    }

    // Left analog stick mapped to D-pad with deadzone
    const ax = applyDeadzone(pad.axes[0] ?? 0);
    const ay = applyDeadzone(pad.axes[1] ?? 0);
    if (ax < -DEADZONE) pressed.add('LEFT');
    if (ax > DEADZONE) pressed.add('RIGHT');
    if (ay < -DEADZONE) pressed.add('UP');
    if (ay > DEADZONE) pressed.add('DOWN');

    emitButtonDiff(i, pressed);
  }
  requestAnimationFrame(pollGamepads);
}
```

## 2. Diff-Based Event Dispatch (Edge Triggered)
- **Never spam `keydown` every frame** — compute the diff between `prevState` and `pressed`:
  - Newly pressed buttons → dispatch `keydown` (or core `press(player, button)`).
  - Newly released buttons → dispatch `keyup` (or core `release(player, button)`).
- Always release all held keys on `visibilitychange` (tab hidden), `blur`, or `gamepaddisconnected` to prevent **stuck buttons**.

## 3. Bridging to EmulatorJS / Canvas / `<iframe>`
- When targeting **EmulatorJS**, prefer checking `window.EJS_emulator?.gameManager?.simulateInput(player, buttonIndex, value)` when available, OR dispatch synthetic `KeyboardEvent('keydown' | 'keyup', { key, code, keyCode, which: keyCode, bubbles: true, cancelable: true })` to the emulator's target `window` / `<canvas>` (or `iframe.contentWindow`).
- Remember EmulatorJS often handles `Gamepad` natively; **avoid double-firing** (do not forward the same physical gamepad button as a keyboard event if EmulatorJS already reads that exact gamepad natively for Player 1 — expose a toggle or route custom/touch/remote inputs cleanly).
- Focus the stage container or `<canvas>` when the user clicks inside it, and call `event.preventDefault()` on `ArrowUp`, `ArrowDown`, `ArrowLeft`, `ArrowRight`, and `Space` while the emulator is focused so the page never scrolls mid-game.

## 4. Persistent Remapping & Multi-Player
- Store custom keyboard and gamepad mappings in `localStorage` under a versioned key (e.g., `emu_bindings_v1`) with a one-click **"Restaurar padrão"** button.
- Support at least Player 1 and Player 2 slot mapping cleanly (`playerIndex = 0 | 1`).

## 5. Multi-Touch Controls (Mobile & Tablet)
- Use **Pointer Events** (`pointerdown`, `pointermove`, `pointerup`, `pointercancel`), **never `click` or single-touch handlers**.
- Set `touch-action: none; user-select: none; -webkit-user-select: none;` on D-pad and button containers so swiping across directions does not scroll or zoom.
- Track active `pointerId`s in a `Map<pointerId, buttonName>` and handle `pointermove` across the D-pad surface (`document.elementFromPoint(e.clientX, e.clientY)`) so players can slide smoothly between `UP`, `RIGHT`, and diagonals (`UP + RIGHT`) while holding `B`/`Y` with the other thumb.
- Call `releasePointer(pointerId)` on both `pointerup` and `pointercancel`.

## 6. Verification Checklist
- Verify with `inspect_web_page` using `eval_js` that dispatching synthetic `keydown`/`keyup` events produces no console errors and updates any live input-readout HUD.
- Check mobile layout (`include_mobile: true`) to confirm touch controls remain clickable without horizontal overflow.
- Never claim physical Xbox/PS5 hardware was tested if only synthetic events were run — report honestly what was validated.
