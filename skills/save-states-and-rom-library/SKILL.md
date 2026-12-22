---
name: save-states-and-rom-library
description: Browser-side persistence for retro emulators using IndexedDB (ROM library, CRC32 metadata, SRAM battery auto-saves) and multi-slot Save States with canvas thumbnails, plus SNES/NES/GB/MD header parsing. Use when adding ROM libraries, persistence, save states, or header validation.
---

# Save States & ROM Library (IndexedDB + Header Parsing)

Use this guide whenever building a persistent ROM library, SRAM/battery saves, multi-slot save states, or ROM header inspection in a web emulator.

## 1. Why IndexedDB (Never `localStorage` for ROMs)
- `localStorage` has a ~5 MB limit and only stores strings — ROMs (512 KB–32 MB+ for SNES/GBA, hundreds of MB for PS1) and binary save states **must** go into **IndexedDB** (or OPFS for very large disc images).
- Use a small, clean promise wrapper over IndexedDB with 3 object stores:
  - `roms`: `{ id (crc32 hex), name, system, size, region, mapper, addedAt, lastPlayedAt, blob }`
  - `states`: `{ key ("<romId>:slot<N>"), romId, slot, updatedAt, stateBlob, thumbnailDataUrl }`
  - `sram`: `{ romId, updatedAt, data (ArrayBuffer) }`

## 2. Multi-Slot Save States with Thumbnails
- Provide quick slots (`S1`/`L1`, `S2`/`L2`, `S3`/`L3` or a compact slot strip) showing whether each slot is occupied and its timestamp/thumbnail on hover.
- Capture a lightweight thumbnail from the active `<canvas>` right before saving:
```js
function captureThumbnail(canvas, maxWidth = 160) {
  if (!canvas || !canvas.width || !canvas.height) return '';
  try {
    const scale = maxWidth / canvas.width;
    const thumb = document.createElement('canvas');
    thumb.width = Math.max(1, Math.round(canvas.width * scale));
    thumb.height = Math.max(1, Math.round(canvas.height * scale));
    thumb.getContext('2d').drawImage(canvas, 0, 0, thumb.width, thumb.height);
    return thumb.toDataURL('image/webp', 0.75);
  } catch {
    return ''; // Canvas may be tainted or WebGL preserveDrawingBuffer=false
  }
}
```
- Provide export/import of `.state` and `.srm` files so users never lose progress if they clear browser storage.
- For **EmulatorJS**, hook into `EJS_emulator.gameManager.getState()` / `loadState(uint8Array)` (confirm exact API method availability before calling and guard with clear UI error messages).

## 3. ROM Header Parsing & Sanitization
Always compute CRC32 on the **headerless** ROM bytes so identical games share saves regardless of copier headers.

### SNES (`.sfc`, `.smc`)
- **Copier header detection:** if `bytes.length % 1024 === 512`, strip the first `512` bytes before parsing/hashing.
- **LoROM vs HiROM header offsets** (within headerless bytes):
  - LoROM header starts at `0x7FC0`
  - HiROM header starts at `0xFFC0`
  - Score each candidate: valid ASCII title (21 bytes at `+0x00`), checksum + complement equals `0xFFFF` (`(complement ^ checksum) === 0xFFFF` at `+0x1C..+0x1F`). Higher score wins.
  - Region byte at `+0x19` (`0x00` Japan, `0x01` North America, `0x02` Europe/PAL).

### NES (`.nes`)
- Magic header `4E 45 53 1A` (`"NES\x1A"`).
- PRG ROM size = `bytes[4] * 16384`, CHR ROM size = `bytes[5] * 8192`.
- Mapper ID = `(bytes[6] >> 4) | (bytes[7] & 0xF0)`.

### Game Boy / GBC (`.gb`, `.gbc`)
- Nintendo logo starts at `0x0104`, title at `0x0134..0x0143`, cartridge type (MBC) at `0x0147`, RAM size at `0x0149`.

## 4. CRC32 Helper (Zero Dependencies)
```js
const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xEDB88320 ^ (c >>> 1)) : (c >>> 1);
    t[i] = c >>> 0;
  }
  return t;
})();

function crc32Hex(bytes) {
  let c = 0xFFFFFFFF;
  for (let i = 0; i < bytes.length; i++) c = CRC_TABLE[(c ^ bytes[i]) & 0xFF] ^ (c >>> 8);
  return ((c ^ 0xFFFFFFFF) >>> 0).toString(16).padStart(8, '0').toUpperCase();
}
```

## 5. UX & Safety Rules
- Never upload copyrighted ROMs to remote servers; keep ROM storage local (browser IndexedDB or explicit local backend folder when requested).
- Always show clear **empty**, **loading**, and **error** states (e.g., invalid extension, corrupt/truncated file, quota exceeded).
- Offer a delete/clear option for each library item and confirm when clearing all saved states.
