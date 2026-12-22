---
name: memory-bus-and-mappers
description: Decoupled MemoryBus / MMIO architecture, RAM mirroring, pluggable cartridge mappers (SNES LoROM/HiROM, NES NROM/MMC1/MMC3, GB MBC), .smc header stripping, open-bus semantics, and decoupled APU audio ring buffer design. Use when designing an emulator's memory map, cartridge loader, or audio subsystem.
---

# Memory Bus, Cartridge Mappers & APU Pipeline

Use this guide whenever designing or refactoring the memory bus, cartridge loading, MMIO registers, or audio pipeline of a retro emulator written from scratch.

## 1. Decoupled `MemoryBus` Interface
Keep CPU, PPU, APU, and Cartridges completely independent behind a tiny contract:
```java
public interface MemoryBus {
    int read8(int address);
    void write8(int address, int value);
    int peek8(int address); // Side-effect-free read for debuggers/disassemblers
}
```
- **Critical:** `peek8` MUST NOT clear interrupt flags, advance shift registers, or trigger MMIO side effects (e.g., reading `RDNMI`/`PPUSTATUS` via debugger must never break the running game!).
- Track a `lastBusValue` byte for **open-bus** reads on unmapped addresses instead of blindly returning `0x00` or crashing.

## 2. Mirroring & MMIO Routing
- Route explicitly by bank/page mask:
  - **NES:** `$0000–$1FFF` → 2 KB WRAM mirrored (`addr & 0x07FF`); `$2000–$3FFF` → 8 PPU registers mirrored (`0x2000 | (addr & 7)`); `$4000–$4017` → APU/OAM DMA/Joypad; `$8000–$FFFF` → Cartridge Mapper.
  - **SNES:** Banks `$00–$3F` and `$80–$BF` mirror low 8 KB WRAM (`$0000–$1FFF`), PPU/APU registers (`$2100–$21FF`), CPU I/O/DMA (`$4200–$44FF`), and ROM; Banks `$7E–$7F` hold full 128 KB WRAM.
- Implement **DMA transfers** cleanly inside the Bus/DMA controller (SNES `$420B` general DMA copies from CPU bus to PPU B-bus `$2100..$21FF` respecting transfer mode `0..7` and fixed/increment flags).

## 3. Pluggable Cartridge & Mapper Architecture
- Define a `Cartridge` / `Mapper` interface (`readRom`, `readSram`, `writeSram`, `hasBattery`, `getTitle`, `getCrc32`).
- **Always strip copier headers before mapping:**
  - SNES `.smc`: if `raw.length % 1024 == 512`, drop the first 512 bytes.
  - NES iNES: parse the 16-byte header (`NES\x1A`) separately from PRG/CHR ROM arrays.
- **SNES LoROM vs HiROM address translation:**
  - **LoROM:** each bank exposes a 32 KB slice at `$8000–$FFFF` → `romOffset = ((bank & 0x7F) * 0x8000 + (addr & 0x7FFF)) % rom.length`.
  - **HiROM:** full 64 KB banks at `$C0–$FF` (and upper halves mirrored in `$00–$3F`/`$80–$BF`) → `romOffset = ((bank & 0x3F) * 0x10000 + addr) % rom.length`.
- Guard SRAM reads/writes with modulo sizing (`addr % sram.length`) and persist battery-backed SRAM safely by ROM CRC32.

## 4. APU Audio Pipeline (Decoupled from Video FPS)
- Advance APU oscillators/timers using the same CPU cycle budget (do **not** tie pitch to `requestAnimationFrame`).
- Standard synthesis building blocks:
  - **Pulse / Square channels:** duty cycle table (`12.5%`, `25%`, `50%`, `75%`), frequency sweep, volume envelope.
  - **Triangle channel:** 32-step waveform table.
  - **Noise channel:** 15-bit LFSR feedback generator.
  - **SNES SPC700 / S-DSP:** separate 1.024 MHz audio CPU with BRR sample decoding, Gaussian interpolation, and echo FIR buffer.
- **Downsample** from CPU/APU sample rate (e.g., ~32 kHz / 1.789 MHz) to browser `44100` / `48000` Hz using a lock-free **ring buffer** (`float[]`), keeping audio latency bounded (~60–100 ms) so video pauses or slow frames never freeze the emulator.
