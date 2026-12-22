---
name: psp-guide
description: Architecture and pitfalls for PlayStation Portable (PSP) emulation in Web/Spring Boot (EmulatorJS psp/PPSSPP WASM with COOP/COEP headers for SharedArrayBuffer), ISO/CSO PARAM.SFO and ICON0.PNG extraction, and Java HLE MIPS32r2 cores. Use when building PSP emulators, PSP libraries, or PPSSPP hubs.
---

# PlayStation Portable (PSP) Emulation Guide

Unlike PS2, **PSP is fully viable both in WebAssembly (Spring Boot + browser) and in pure Java HLE cores** (e.g., JPCSP-style). It requires **no BIOS** and uses a clean 32-bit MIPS32r2 CPU (`Allegrex`) with high-level OS syscalls.

## 1. Path A — Web / Spring Boot Emulator (`EmulatorJS` + `PPSSPP WASM`)
- **Supported formats:** `.iso`, `.cso`, `.pbp` (plus `.chd` on supported builds).
- **Stage aspect ratio:** PSP native screen is `480x272` (**widescreen `16:9`**) — use `aspect-ratio: 16/9`, NOT `4:3`!
- **Player container:** MUST be a `<div>` with explicit dimensions (never point `window.EJS_player` at a `<canvas>`).
```js
function mountPspEmulator(gameUrl) {
  const stage = document.getElementById('game-stage');
  stage.innerHTML = '<div id="game"></div>';
  window.EJS_player = '#game';
  window.EJS_core = 'psp';
  window.EJS_gameUrl = gameUrl;
  window.EJS_pathtodata = 'https://cdn.emulatorjs.org/stable/data/';
  window.EJS_startOnLoaded = true;
  // Enable WASM threads ONLY when crossOriginIsolated is true:
  if (window.crossOriginIsolated) {
    window.EJS_threads = true;
  }
  const script = document.createElement('script');
  script.src = 'https://cdn.emulatorjs.org/stable/data/loader.js';
  document.body.appendChild(script);
}
```

### Critical: `COOP` / `COEP` Headers for `SharedArrayBuffer`
`PPSSPP WASM` performs much better (or requires) `SharedArrayBuffer` when threaded. Add a servlet `Filter` in Spring Boot:
```java
@Component
public class CrossOriginIsolationFilter implements Filter {
    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        HttpServletResponse http = (HttpServletResponse) res;
        http.setHeader("Cross-Origin-Opener-Policy", "same-origin");
        // Prefer 'credentialless' when loading external CDNs (e.g. cdn.emulatorjs.org)
        // that may omit Cross-Origin-Resource-Policy headers; use 'require-corp' if strictly self-hosted.
        http.setHeader("Cross-Origin-Embedder-Policy", "credentialless");
        chain.doFilter(req, res);
    }
}
```
- Verify in browser via `inspect_web_page` → `eval_js: "window.crossOriginIsolated"` (should return `true` on `localhost` / HTTPS).
- **Large ISO/CSO files (200 MB–1.8 GB):**
  - Never load the whole file into `byte[]` or `File.arrayBuffer()`.
  - Configure `spring.servlet.multipart.max-file-size=2048MB` and `spring.servlet.multipart.max-request-size=2048MB` if supporting backend upload.
  - Serve local disc images with streaming / HTTP `Range` support (`ResourceRegion` or `FileSystemResource`).

### PSP Control Deck Layout
PSP hardware has: **Analog Nub**, **D-Pad**, **Cross (`✕`), Circle (`○`), Square (`□`), Triangle (`△`)**, **L / R** shoulders, **Start**, **Select** (no L2/R2 and no right analog stick). Reflect this cleanly in the UI control deck / legend.

## 2. Fast Metadata & Cover Extraction (`PARAM.SFO` & `ICON0.PNG`)
Inside a PSP disc image (ISO9660), you can extract the game's real title, ID, and cover icon in milliseconds without reading the entire disc:
- `PSP_GAME/PARAM.SFO`: binary key-value table (magic `\x00PSF`):
  - `TITLE`: official game name
  - `DISC_ID`: serial (e.g., `ULUS10041`, `ULES00151`, `NPJH50443`)
  - `CATEGORY`: `UG` (UMD Game), `MG` (Memory Stick), etc.
  - `PSP_SYSTEM_VER`: minimum firmware version
- `PSP_GAME/ICON0.PNG`: official `144×80` PNG thumbnail ready to display in the library card!
- **For `.cso` (compressed ISO):** magic is `"CISO"` (4 bytes), header stores uncompressed size (uint64 LE at `+8`), block size (uint32 LE at `+16`, usually `2048`), and an array of uint32 block offsets (top bit `0x80000000` indicates an uncompressed block; otherwise raw `zlib` deflate — `Inflater(true)` in Java). Decompress only the sectors needed for PVD/`PARAM.SFO`/`ICON0.PNG`.

## 3. Path B — Pure Java HLE Core (JPCSP-Style / Homebrew)
If explicitly writing a PSP emulator from scratch in Java:
- **CPU (`Allegrex` MIPS32r2):**
  - Fixed 32-bit instructions, 32 GPRs (`$r0` is always hardwired to `0`), `HI`/`LO` multiply-divide registers, and **branch delay slots** (the instruction immediately after a branch/jump executes before the branch takes effect!).
  - Mask unsigned math carefully (`Integer.toUnsignedLong(...)`, `>>>` logical right shift).
  - Add VFPU lazily only when games need vector instructions.
- **HLE Kernel & Syscalls (no BIOS required):**
  - Load `.ELF` / `.PBP` executables directly into emulated user RAM (`0x08800000+`).
  - Intercept `syscall` / NID-resolved imports for core modules: `sceDisplay` (framebuffer flip/VBlank), `sceCtrl` (buttons/analog), `sceKernel` (threads/semaphores/memory), `sceIo` (file I/O), `sceAudio` (PCM output), and `sceGe` (GPU command lists).
- **GE (Graphics Engine):** parse 32-bit display-list commands (`op = cmd >>> 24`, `arg = cmd & 0x00FFFFFF`) and submit geometry/textures to OpenGL/LWJGL (desktop) or WebGL (browser).
- Scope honestly: start with simple `.ELF`/`.PBP` homebrews before promising commercial game compatibility.

## 4. Path C — Native PPSSPP Hub & Samsung TV (Tizen)
- For smooth 1080p/4K 60fps on a **Samsung Smart TV (Tizen)** (where browser WASM threads/memory are restricted), run native **PPSSPP** on the PC and stream to the TV via **Moonlight/Sunshine** or WebRTC H.264:
  ```text
  PPSSPPWindows64.exe --fullscreen "<path-to-iso-or-cso>"
  ```
- Reuse `ps2-guide` rules for Tizen 10-foot UI (5% safe area, D-pad spatial focus, `keyCode === 10009` Back key, H.264 preference).

## 5. Verification Checklist
- Verify `window.crossOriginIsolated` when running `EJS_core = 'psp'` with threads.
- Verify stage uses `16:9` aspect ratio and `<div>` container (never `<canvas>`).
- Never commit copyrighted ISOs, `.cso`, or `.pbp` games; test ISO/`PARAM.SFO` parsing with synthetic fixtures in unit tests.
