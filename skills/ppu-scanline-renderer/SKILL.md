---
name: ppu-scanline-renderer
description: Scanline-accurate PPU rendering architecture into a flat ARGB framebuffer, covering planar tile decoding (2bpp/4bpp), scrolling, BGR555 palette conversion, OAM sprite evaluation, priorities, DMA/HDMA, and VBlank NMI timing. Use when implementing or debugging a retro console PPU or video renderer.
---

# PPU Scanline Renderer (Retro Emulators)

Use this guide whenever building or fixing a retro PPU / video renderer (SNES, NES, Game Boy, Master System) from scratch.

## 1. Architecture: Flat ARGB Framebuffer (Never Draw Shapes per Tile)
- Render into a single pre-allocated `int[] framebuffer` (packed `0xFFRRGGBB`, e.g., `256 * 224` SNES, `256 * 240` NES, `160 * 144` GB).
- Advance the PPU **by scanline or dot**, driven by the exact cycles returned by `cpu.step()`.
- Present the finished framebuffer once per `VBlank` (e.g., via WebSocket binary RGB/RGBA frame, `BufferedImage`, or `ImageData` → `putImageData`).
- Track `frameReady` flag cleanly so UI threads never read half-rendered frames.

## 2. Planar Bitplane Tile Decoding
Retro consoles store tile pixels in **planar bitplanes**, not linear RGBA bytes:
- **2bpp (NES, GB, SNES Mode 0 / BG3):** each 8-pixel row uses 2 bytes (`bp0`, `bp1`):
  ```java
  int bit = 7 - x;
  int colorIdx = ((bp0 >> bit) & 1) | (((bp1 >> bit) & 1) << 1);
  ```
- **4bpp (SNES Mode 1 BG1/BG2 & Sprites):** each 8×8 tile is 32 bytes — bytes `0..15` hold planes `0,1` interleaved by row, bytes `16..31` hold planes `2,3` interleaved by row:
  ```java
  int rowLo = row * 2;
  int rowHi = 16 + row * 2;
  int colorIdx = ((vram[base + rowLo] >> bit) & 1)
      | (((vram[base + rowLo + 1] >> bit) & 1) << 1)
      | (((vram[base + rowHi] >> bit) & 1) << 2)
      | (((vram[base + rowHi + 1] >> bit) & 1) << 3);
  ```
- Color index `0` is **transparent** for sprites and overlay BG layers; only the backdrop color (palette entry `0`) renders underneath everything.

## 3. Color Palette Conversion
- **SNES CGRAM (BGR555, 2 bytes little-endian per color):**
  ```java
  int r5 = bgr555 & 0x1F;
  int g5 = (bgr555 >> 5) & 0x1F;
  int b5 = (bgr555 >> 10) & 0x1F;
  // Scale 5-bit (0..31) accurately to 8-bit (0..255)
  int r = (r5 << 3) | (r5 >> 2);
  int g = (g5 << 3) | (g5 >> 2);
  int b = (b5 << 3) | (b5 >> 2);
  int argb = 0xFF000000 | (r << 16) | (g << 8) | b;
  ```
- Always check the **Forced Blank** bit (e.g., SNES `INIDISP` `$2100` bit 7): when set to 1, output solid black — when cleared to 0 and brightness (`bits 0..3`) is `0xF`, output full brightness. Failing to scale brightness makes screens appear stuck black!

## 4. Scanline Loop, Scrolling & VBlank NMI
- Keep per-scanline timing explicit (e.g., NTSC SNES: 262 scanlines per frame, ~1364 master cycles per scanline, visible lines `1..224`, `VBlank` starts at line `225`).
- On `VBlank` start:
  1. Set the `VBlank` status flag (`RDNMI` `$4210` bit 7 on SNES; `PPUSTATUS` `$2002` bit 7 on NES).
  2. Latch `frameReady = true`.
  3. Trigger CPU **NMI** only if NMI enable bit is set (e.g., `NMITIMEN` `$4200` bit 7).
- Clear the `VBlank` flag when the status register is read (per hardware spec) and at frame end.

## 5. OAM Sprites & Priority
- Evaluate sprites **per scanline** into a small bounded buffer (respecting hardware limits like 8 sprites/line on NES, 32 sprites/line on SNES, or offer an optional toggle to lift limits).
- Honor horizontal/vertical flip bits, palette index, size bits (`8x8` vs `16x16` etc.), and priority bits between background layers and sprites.
- Render using a per-pixel priority buffer (`byte[] layerPrio`) to avoid overlapping bugs where low-priority sprites appear in front of high-priority walls/HUD.

## 6. Debugging Black-Screen PPU Bugs Quickly
When a custom emulator renders solid black, check in this exact order:
1. Is `INIDISP`/masking forced blank still ON, or brightness = 0?
2. Is `PC` stuck in an infinite wait loop polling the `VBlank` status register (`$4210`/`$2002`) because NMI/VBlank never flips?
3. Are palette entries non-zero in CGRAM/VRAM after DMA runs?
4. Count non-black / distinct colors in `framebuffer` inside a unit test before debugging the Web canvas!
