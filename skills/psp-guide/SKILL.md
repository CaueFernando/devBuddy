---
name: psp-guide
description: Architecture and pitfalls for PlayStation Portable (PSP) emulation in Web/Spring Boot (EmulatorJS psp/PPSSPP WASM with COOP/COEP headers for SharedArrayBuffer), ISO/CSO PARAM.SFO and ICON0.PNG extraction, and Java HLE MIPS32r2 cores. Use when building PSP emulators, PSP libraries, or PPSSPP hubs.
---

# PlayStation Portable (PSP) Emulation Guide

Unlike PS2, **PSP is fully viable both in WebAssembly (Spring Boot + browser) and in pure Java HLE cores** (e.g., JPCSP-style). It requires **no BIOS** and uses a clean 32-bit MIPS32r2 CPU (`Allegrex`) with high-level OS syscalls.

## 1. Path A — Web / Spring Boot Emulator (`EmulatorJS` + `PPSSPP WASM`)
- **Supported formats:** `.iso`, `.cso`, `.pbp` (plus `.chd` on supported builds).
- **Stage aspect ratio:** PSP native screen is `480x272` (**widescreen `16:9`**) — use `aspect-ratio: 16/9`, NOT `4:3`!
- **URL with extension & graceful reload:**
  - Always set **`window.EJS_gameName`** AND make **`window.EJS_gameUrl`** end with the real extension (e.g., `/api/games/{id}/rom/game.iso` or `/api/games/{id}/rom/{fileName}`) — PPSSPP libretro uses the extension to identify `.iso`/`.cso`/`.pbp`.
  - Isolate `loader.js` inside a dedicated **`<iframe>`** so switching/stopping games resets EmulatorJS cleanly.
  - **Never hijack `ArrowUp/Down/Left/Right`** for tab/TV navigation while the Player screen is active (or when focus is in an input/textarea).
  - Keep `PARAM.SFO` extraction **graceful**: if a homebrew or unusual dump lacks valid metadata, fall back to filename metadata instead of deleting the uploaded ROM.
- **Player container:** MUST be a `<div>` with explicit dimensions (never point `window.EJS_player` at a `<canvas>`).
```js
function mountPspEmulator(gameUrl, fileName) {
  const stage = document.getElementById('game-stage');
  stage.innerHTML = '<div id="game"></div>';
  window.EJS_player = '#game';
  window.EJS_core = 'psp';
  window.EJS_gameUrl = gameUrl;     // ex.: /api/games/1/rom/game.iso
  window.EJS_gameName = fileName;   // ex.: game.iso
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

## 2. Fast Metadata & Cover Extraction (`ISO9660`, `PARAM.SFO`, `ICON0.PNG`, `.cso`)
Inside a PSP disc image (ISO9660), extract the game's real title, ID, and cover icon in milliseconds without reading the entire disc. **Do NOT invent simplified binary formats — use these exact layouts:**

### ISO9660 Directory Traversal Pitfall (CRITICAL)
- Always return **both `(lba, dataLen)`** from `findFile` — real `PSP_GAME/ICON0.PNG` files are typically **12 KB–40 KB** (never hardcode an `8192`-byte read cap).
- **Zero-padding at end of sector (`recLen == 0`):** real ISO9660 directories pad the remainder of each 2048-byte sector with `0x00`. When `recLen == 0`, you **MUST advance `scanned` to the next sector boundary** — calling `break` without advancing `scanned` causes an **infinite loop** on 100% of real PSP ISOs:
  ```java
  if (recLen == 0) {
      scanned = ((scanned / SECTOR_SIZE) + 1) * SECTOR_SIZE;
      break;
  }
  ```

### Real PSP `PARAM.SFO` Binary Layout (20-byte header + 16-byte index table)
Magic is `\x00PSF`, **bytes `4..7` are `version` (NOT `numEntries`!)**:
| Offset | Size | Field |
|---|---|---|
| `0` | 4 | Magic: `0x00 'P' 'S' 'F'` |
| `4` | 4 | `version` (`uint32 LE`, typically `0x00000101`) |
| `8` | 4 | `keyTableStart` (`uint32 LE`) |
| `12` | 4 | `dataTableStart` (`uint32 LE`) |
| `16` | 4 | `tablesEntries` (`uint32 LE`, actual entry count) |

Followed by `tablesEntries` index entries starting at offset **`20`**, each **16 bytes**:
- `+0` (`uint16 LE`): `keyOffset` (relative to `keyTableStart`, NUL-terminated ASCII key)
- `+2` (`uint16 LE`): `dataFmt` (`0x0004` = UTF-8 without NUL, `0x0204` = UTF-8 NUL-terminated, `0x0404` = `uint32 LE`)
- `+4` (`uint32 LE`): `dataLen` (actual value byte length)
- `+8` (`uint32 LE`): `dataMaxLen` (allocated slot size)
- `+12` (`uint32 LE`): `dataOffset` (relative to `dataTableStart`)

Common keys: `TITLE`, `DISC_ID` (e.g., `ULUS10041`, `ULES00151`, `NPJH50443`), `CATEGORY` (`UG` = UMD Game), `PSP_SYSTEM_VER`. Strip trailing `\0` bytes for `0x0204` strings.

- `PSP_GAME/ICON0.PNG`: official `144×80` PNG thumbnail — read using its real `dataLen` from the ISO9660 directory entry.

### Real `.cso` (`CISO`) Binary Layout (24-byte header + `blockCount + 1` offsets)
| Offset | Size | Field |
|---|---|---|
| `0` | 4 | Magic: `"CISO"` |
| `4` | 4 | `headerSize` (`uint32 LE`, usually `0x18` = 24) |
| `8` | 8 | `totalBytes` (`uint64 LE`, uncompressed ISO size) |
| `16` | 4 | `blockSize` (`uint32 LE`, usually `2048`) |
| `20` | 1 | `version` (`uint8`, `1`) |
| `21` | 1 | `align` (`uint8`, left-shift count, usually `0`) |
| `22` | 2 | reserved |
| `24` | `4 × (N + 1)` | `offsets[0..N]` (`uint32 LE`, where `N = totalBytes / blockSize`) |

For block `i`:
- `boolean plain = (offsets[i] & 0x80000000) != 0;`
- `long pos = (offsets[i] & 0x7FFFFFFFL) << align;`
- `long nextPos = (offsets[i + 1] & 0x7FFFFFFFL) << align;`
- `int readLen = (int) (nextPos - pos);`
- **There is NO length prefix before compressed bytes!** If `plain`, read `blockSize` raw bytes at `pos`; otherwise read `readLen` bytes at `pos` and inflate with raw `zlib` deflate (`new Inflater(true)` in Java).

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
