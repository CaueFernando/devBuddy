---
name: ps2-guide
description: Architecture and pitfalls for PlayStation 2 (PS2) emulation hubs, PCSX2 launcher/streaming, ISO9660 SYSTEM.CNF streaming parser, Play! WASM (COOP/COEP), and Samsung Smart TV (Tizen OS) 10-foot clients. Use when building PS2 emulators, PS2 libraries, or Smart TV gaming/streaming apps.
---

# PlayStation 2 (PS2) & Samsung Smart TV (Tizen) Guide

Use this guide whenever building a PS2 emulation hub, launcher, browser experiment, or Samsung Smart TV (Tizen OS) client for PS2 games.

## 1. Critical Pitfalls (Anti-Loop / Anti-Stub)
- **`EJS_core = 'ps2'` does NOT exist in EmulatorJS:** unlike SNES (`snes9x`) and PS1 (`pcsx_rearmed`), PCSX2 relies on native x86-64/ARM64 JIT recompilation, 128-bit SIMD, and Vulkan/Direct3D 12/OpenGL. Attempting to load a PS2 core from EmulatorJS CDN causes infinite 404s.
- **Never load PS2 ISOs into RAM:** PS2 images are typically **2 GB to 4.7 GB** (DVD-9 up to 8.5 GB). Never call `Files.readAllBytes()`, `byte[]` buffers for the whole file, or browser `File.arrayBuffer()`. Always read by sector/chunk (`FileChannel`, `RandomAccessFile`, HTTP `Range`, or browser `File.slice()`).
- **Do not write a commercial-compatible PS2 emulator from scratch:** PS2 hardware combines an Emotion Engine (128-bit MIPS R5900), two Vector Units (`VU0`/`VU1`), a full PS1 CPU as IOP, the Graphics Synthesizer (`GS`), and `SPU2`. Writing a commercial core from scratch is infeasible and ends in stubs.

## 2. Choose the Right Architecture Path

### Path A — Recommended for PC & Samsung Smart TV (Tizen): Console Hub + Host Streaming
- **Host (PC with GPU):** runs real **PCSX2** natively, manages local `.iso`/`.chd` libraries, BIOS files (user-supplied), per-game `.ini` settings, and `.ps2` memory cards.
  - Typical PCSX2 CLI launch flags:
    ```text
    pcsx2-qt -batch -fullscreen -- "<path-to-iso-or-chd>"
    ```
    (Optional: `-nogui` / `-slowboot` / `-bigpicture` depending on PCSX2 version — always check installed binary flags.)
- **TV Client (Samsung Tizen OS / Smart TV):** Tizen TVs run a lightweight ARM SoC without Vulkan JIT access inside web apps, so the practical way to play PS2 smoothly on a Samsung TV is **low-latency streaming from the PC**:
  - **Moonlight / Sunshine** (ready-made NVENC/AMF H.264/HEVC streaming — Moonlight has a Tizen community build installable in Developer Mode).
  - Or a **custom WebRTC 10-foot web client** (H.264 hardware-decoded video stream + `RTCDataChannel` / WebSocket input bridge back to the host).

### Path B — Experimental Browser-Only: Play! WASM (`purei/Play-`)
- **Play!** is the main PS2 emulator with a WebAssembly build, useful only on capable desktop browsers for experimentation (compatibility and speed are far behind native PCSX2, and too heavy for Smart TV CPUs).
- Mandatory HTTP headers on the backend (Spring Boot / Nginx / Vite) to enable `SharedArrayBuffer`:
  ```text
  Cross-Origin-Opener-Policy: same-origin
  Cross-Origin-Embedder-Policy: require-corp
  ```
- Read disc images via `File.slice()` / random-access streaming, never full-file buffering.

### Path C — Educational Only (Homebrews)
- If the user explicitly asks to build a PS2 core from scratch for learning, scope honestly to an **`.ELF` loader + subset of MIPS R5900 instructions** executing tiny homebrew demos — never claim commercial game support.

## 3. Fast ISO9660 `SYSTEM.CNF` Reader (Zero-RAM-Explosion)
Extract a PS2 game's serial (e.g., `SLUS_203.12`) and region in **milliseconds** by reading only a few 2048-byte sectors from the disc image (`.iso`):
1. Seek to sector `16` (Primary Volume Descriptor: `offset = 16L * 2048L = 32768L`) and read `2048` bytes.
2. Verify PVD magic: byte `0 == 0x01` and bytes `1..5 == "CD001"`.
3. Read Root Directory Record at PVD offset `156` (34 bytes):
   - Root extent LBA (uint32 LE) at record offset `+2`
   - Root data length (uint32 LE) at record offset `+10`
4. Scan directory records at `rootLba * 2048L` (each record length = byte `0`, identifier length = byte `32`, identifier = bytes `33..33+len-1`) until matching `SYSTEM.CNF;1` (or `SYSTEM.CNF`).
5. Read only that file's extent (usually < 256 bytes) and parse `BOOT2 = cdrom0:\SLUS_203.12;1`:
   - Prefix map: `SLUS`/`SCUS` = NTSC-U (USA), `SLPS`/`SLPM`/`SCPS` = NTSC-J (Japan), `SLES`/`SCES` = PAL (Europe).
   - For `.chd` (compressed hunks), invoke `chdman info -i game.chd` or fall back gracefully to filename metadata.

## 4. Samsung Smart TV (Tizen OS) Web App Rules
When building a UI intended for **Samsung Tizen TV** (`.wgt` package via Tizen Studio or TV browser):
- **10-Foot UI & Safe Area:** design for `1920x1080` viewing from the couch with `padding: 4% 5%` (overscan margin), large typography (`>= 22px` body, `>= 32px` titles), and generous card spacing.
- **No Hover Dependency:** TV remotes and gamepads have no mouse cursor. Implement explicit **spatial D-pad focus navigation** (`ArrowUp`/`Down`/`Left`/`Right` + `Enter`) with a bold, unmistakable `:focus` / `:focus-visible` ring and scale (`transform: scale(1.04)`).
- **Tizen Remote Keys:**
  - Always handle the Samsung Back button: **`keyCode === 10009`** (call `tizen.application.getCurrentApplication().exit()` only on the root screen; otherwise navigate back/close modal).
  - Register optional media/color keys via `tizen.tvinputdevice.registerKey(...)` (guarded with `if (window.tizen?.tvinputdevice)` so the app still runs cleanly in desktop browsers).
- **Hardware Video Decoding:** prefer **H.264** (`video/mp4; codecs="avc1.4d002a"`) over software codecs when streaming to Tizen for lowest decode latency.
- **Controller Fallback:** TV browser/WebView Gamepad API behavior varies by Tizen version; always offer a **phone QR-code WebSocket controller** fallback alongside Bluetooth/USB gamepad support.
- **Avoid Heavy Effects:** skip expensive CSS `backdrop-filter: blur(...)` stacks and massive DOM lists that drop frames on TV WebKit/Chromium engines.

## 5. Verification Honesty
- Never claim a commercial PS2 game runs smoothly on Tizen CPU or in headless browser tests.
- Validate ISO metadata parsing with a small synthetic ISO9660 byte fixture in unit tests (never commit copyrighted ISOs or BIOS files).
- Validate 10-foot UI focus states and safe-area overflow using `inspect_web_page` at desktop/1080p dimensions.
