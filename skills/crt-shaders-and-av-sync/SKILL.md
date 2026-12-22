---
name: crt-shaders-and-av-sync
description: Pixel-perfect integer scaling, toggleable CRT scanline overlays and WebGL2 shaders, AudioWorklet ring-buffer output with autoplay unlock, and drift-free 60Hz frame pacing for emulators. Use when polishing display scaling, CRT effects, WebGL shaders, audio crackling, or FPS pacing.
---

# CRT Shaders, Pixel Scaling & A/V Sync

Use this guide when polishing video scaling, CRT visual filters, audio output, or frame pacing in a web emulator.

## 1. Pixel-Perfect Scaling & Aspect Ratio
- Always preserve crisp pixels on retro canvases:
```css
.emu-stage canvas {
  image-rendering: -moz-crisp-edges;
  image-rendering: pixelated;
  image-rendering: crisp-edges;
  width: 100%;
  height: 100%;
  object-fit: contain;
}
```
- Provide compact toolbar toggles for aspect mode:
  - **4:3** (classic CRT TV proportion — recommended default for SNES/NES/PS1).
  - **8:7 / 1:1 PAR** (square pixel proportion).
  - **Integer (1×/2×/3×)** when space allows (eliminates uneven pixel shimmer on scrolling games).
- Support fullscreen via `stageContainer.requestFullscreen()` (target the **stage wrapper**, not just the bare `<canvas>`, so overlays/CRT stay active).

## 2. Toggleable CRT Presentation

### Option A: Lightweight CSS Overlay (Works with EmulatorJS & Any DOM Stage)
Never block pointer events on the canvas! Use `pointer-events: none` and keep intensity subtle so dark games stay readable.
```css
.emu-stage.crt-on::after {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background:
    repeating-linear-gradient(
      to bottom,
      rgba(0, 0, 0, 0) 0px,
      rgba(0, 0, 0, 0) 2px,
      rgba(0, 0, 0, 0.22) 3px
    ),
    radial-gradient(ellipse at center, rgba(0,0,0,0) 62%, rgba(0,0,0,0.38) 100%);
  mix-blend-mode: multiply;
}
```

### Option B: WebGL2 CRT Fragment Shader (For Custom Framebuffer Cores)
For emulators you render directly from an `ImageData` / `Uint32Array` texture, compile a lightweight WebGL2 post-pass:
- Slight barrel distortion (`uv = uv * 2.0 - 1.0; uv *= 1.0 + 0.04 * dot(uv, uv);`)
- Soft horizontal scanlines modulated by `sin(uv.y * texHeight * PI * 2.0)`
- Subtle RGB aperture grille tint (`0.95..1.05`)
- Gentle vignette at screen borders
- Graceful fallback to 2D `putImageData` if WebGL2 context creation fails.

## 3. Drift-Free 60 Hz Frame Pacing
- Never rely on raw `setInterval(step, 16)` or assume `requestAnimationFrame` is always 60 Hz (many monitors run at 120 Hz / 144 Hz / 60.098 Hz NTSC).
- Use a fixed-timestep **accumulator**:
```js
const TARGET_DT = 1000 / 60.0988; // NTSC SNES/NES refresh (~16.639 ms)
let lastTs = 0;
let acc = 0;

function tick(ts) {
  if (!lastTs) lastTs = ts;
  const elapsed = Math.min(ts - lastTs, 100); // clamp after tab switch
  lastTs = ts;
  acc += elapsed * speedMultiplier; // 0.5x | 1x | 2x
  while (acc >= TARGET_DT) {
    core.stepFrame();
    acc -= TARGET_DT;
  }
  renderFramebuffer();
  requestAnimationFrame(tick);
}
```
- Clamp `elapsed` (e.g., `100 ms`) so switching browser tabs never triggers a runaway spiral of death.

## 4. Clean Audio Pipeline (Zero Crackling)
- **Autoplay unlock:** browsers suspend `AudioContext` until a user gesture. Call `audioCtx.resume()` inside the click/drop handler that starts or loads a ROM, and show a clear mute/unmute icon if suspended.
- **Volume/mute persistence:** apply gain smoothly with `gainNode.gain.setTargetAtTime(target, ctx.currentTime, 0.015)` (avoids pops when dragging the volume slider) and save preference in `localStorage`.
- **Custom core audio:** use **`AudioWorkletNode`** fed by a pre-allocated Float32 **ring buffer** (target ~60–100 ms cushion to absorb GC pauses). On buffer underrun, output silence smoothly or hold last sample — never throw errors or block the video thread.
