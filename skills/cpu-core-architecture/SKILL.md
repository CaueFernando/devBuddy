---
name: cpu-core-architecture
description: Engineering patterns for writing real retro CPU emulation cores (6502, 65C816, Z80, SM83, CHIP-8) from scratch in Java, Rust, C++, or TypeScript, including opcode tables, unsigned bit masking, exact flags, interrupts, and test-suite verification. Use when implementing or debugging a CPU emulator core.
---

# CPU Emulation Core Architecture (From Scratch)

Use this guide whenever building or debugging a real retro CPU core (6502, 65C816, Z80, Game Boy SM83, CHIP-8) in Java, Rust, C++, or TypeScript.

## 1. Fundamental Loop & Data-Driven Dispatch
- Structure the CPU around a clean `step()` method that:
  1. Checks pending interrupts (`NMI` edge-triggered, `IRQ` level-triggered when `I` flag clear).
  2. Fetches opcode byte at `PC` (`bus.read8(pc)`), increments `PC` with proper width masking.
  3. Dispatches via a **256-entry lookup table / switch** mapping opcode → `(addressingMode, operation, baseCycles)`.
  4. Returns exact **cycles consumed** so PPU, APU, and timers advance in lockstep.
- Keep CPU strictly decoupled from rendering and audio — it talks **only** through a `MemoryBus` interface (`read8`, `write8`, optional `read16`/`write16`).

## 2. Unsigned Arithmetic Pitfalls (Especially in Java!)
Java has **signed `byte` (-128..127) and `short` (-32768..32767)** — this is the #1 source of silent emulator bugs:
- Always store registers in `int` and mask on every write/operation:
  - 8-bit registers (`A`, `X`, `Y`, `SP`, `P`): `& 0xFF`
  - 16-bit registers (`PC`, effective address): `& 0xFFFF`
  - 24-bit addresses (65C816 bank:offset): `((bank & 0xFF) << 16) | (addr & 0xFFFF)`
- Never cast directly from `byte` without `& 0xFF` (`Byte.toUnsignedInt(b)`).
- Little-endian 16-bit reads: `lo | (hi << 8)` (never sign-extended!).

## 3. Exact Status Flags (`N`, `V`, `Z`, `C`)
- **Zero (`Z`):** `(result & 0xFF) == 0`
- **Negative (`N`):** `(result & 0x80) != 0`
- **ADC (Add with Carry):**
  ```java
  int carryIn = getFlag(FLAG_C) ? 1 : 0;
  int sum = a + val + carryIn;
  setFlag(FLAG_C, sum > 0xFF);
  setFlag(FLAG_V, (~(a ^ val) & (a ^ sum) & 0x80) != 0);
  a = sum & 0xFF;
  updateNZ(a);
  ```
- **SBC (Subtract with Carry):** on 6502/65C816, `SBC(val)` in binary mode is literally `ADC(val ^ 0xFF)` (reuses carry/overflow logic without sign errors).
- **BCD / Decimal Mode (`D` flag):**
  - 6502/65C816 honor `D` flag for `ADC`/`SBC` (NOTE: NES 2A03 disables BCD arithmetic even though the `D` bit still exists in `P`).
  - Handle nibble carry (`> 0x09` → `+ 0x06`, `> 0x99` → `+ 0x60`) explicitly and unit-test it.

## 4. Subtle Hardware Edge Cases
- **6502 `JMP ($xxFF)` page-wrap bug:** high byte wraps to `$xx00` instead of `$xx+1:00` (fixed on 65C02/65C816).
- **Stack (`SP`):** descends from `0xFF` in page `$0100..$01FF` on 6502; `JSR` pushes `PC - 1` (the last byte of the `JSR` instruction), `RTS` pulls and adds `+1`.
- **Page-crossing cycles:** indexed reads (`abs,X`, `abs,Y`, `(zp),Y`) add `+1` cycle when `(base & 0xFF00) != (addr & 0xFF00)`; taken branches add `+1`, plus another `+1` on page cross.
- **65C816 `M` and `X` flags:** track dynamic 8-bit vs 16-bit accumulator (`M`) and index (`X`) widths carefully, including clearing high byte of `X`/`Y` when `X` switches from 0→1, and honoring emulation mode (`E=1`) vs native mode (`E=0`).

## 5. Mandatory Verification Discipline
- **Never skip CPU tests to jump straight to games.** A single broken flag or addressing mode breaks every commercial ROM silently (classic black screen).
- Write deterministic unit tests covering:
  - Every addressing mode (including zero-page wrap and page crossing).
  - `ADC`/`SBC` overflow, carry, zero, negative, and BCD cases.
  - Stack push/pull, `JSR`/`RTS`, `PHP`/`PLP`, `NMI`/`IRQ`/`RTI`.
- When running a standard core, validate against public golden suites:
  - **NES 6502:** `nestest.nes` log comparison (exact `PC`, `A`, `X`, `Y`, `P`, `SP`, `CYC`).
  - **Game Boy SM83:** Blargg `cpu_instrs`.
  - **6502 / 65C816:** SingleStepTests JSON vectors (per-opcode register/memory/cycle checks).
