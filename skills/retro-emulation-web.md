# Skill: Emulação Retrô Real na Web (SNES & PS1 via EmulatorJS)

Use esta receita sempre que o usuário pedir emulador de **SNES**, **PS1/PSX** ou consoles retrô rodando no navegador ou TV WebView.

## Regra Crítica de Engine (NÃO erre a biblioteca!)
- **PROIBIDO usar `jsnes` para SNES ou PS1:** `jsnes` emula apenas **NES (Nintendinho 8-bit)** e NÃO roda `.sfc`, `.smc`, `.bin`, `.cue`, `.chd` ou `.iso`.
- **NUNCA escreva um emulador do zero** em Java/JS nem entregue apenas leitor de cabeçalho/metadados fingindo que emula.
- Use **EmulatorJS** (baseado em cores libretro compilados para **WebAssembly**):
  - **SNES (`.sfc`, `.smc`):** `EJS_core = 'snes'` (core `snes9x` WASM).
  - **PS1 (`.bin`, `.cue`, `.chd`, `.iso`, `.pbp`):** `EJS_core = 'psx'` (core `pcsx_rearmed` WASM) + `EJS_biosUrl` opcional (ex.: se o usuário enviar/configurar `scph5501.bin`).

## Integração Padrão do EmulatorJS
1. Mantenha **tudo integrado na página principal (`index.html`)** — não crie páginas HTML paralelas duplicadas.
2. Tenha um container de palco dedicado sendo **OBRIGATORIAMENTE uma `<div>` com dimensões explícitas** (ex.: `<div id="game-stage" style="width: 100%; max-width: 640px; aspect-ratio: 4/3;"></div>` ou `height: 480px`).
   - **JAMAIS aponte `window.EJS_player` para um `<canvas>`!** O EmulatorJS injeta o próprio `<canvas>` WebGL e a UI dele **dentro** de `EJS_player`; no HTML5, filhos de `<canvas>` ficam invisíveis (fallback) — o sintoma clássico é **o áudio do jogo tocar normalmente com tela preta/sem vídeo** e zero erros no console.
3. Ao carregar uma ROM (via upload `<input type="file">` ou lista local `/api/roms/{name}`), configure as variáveis globais **antes** de injetar o `loader.js`:
```js
function mountEmulator(romUrl, core, biosUrl) {
  const stage = document.getElementById('game-stage');
  stage.innerHTML = '<div id="game"></div>';
  window.EJS_player = '#game';
  window.EJS_core = core; // 'snes' ou 'psx'
  window.EJS_gameUrl = romUrl; // Blob URL (URL.createObjectURL(file)) ou endpoint GET binário
  window.EJS_pathtodata = 'https://cdn.emulatorjs.org/stable/data/';
  window.EJS_startOnLoaded = true;
  if (biosUrl) window.EJS_biosUrl = biosUrl;
  const script = document.createElement('script');
  script.src = 'https://cdn.emulatorjs.org/stable/data/loader.js';
  document.body.appendChild(script);
}
```
4. **Dica de troca de ROM limpa:** para trocar de jogo sem vazar estado/áudio do emulador anterior, destrua a instância anterior ou use um `<iframe>` dedicado para o palco recarregado com a nova URL de ROM/core (ou `location.reload()` com query string `?rom=...&core=...`).
5. **Uploads grandes (PS1):** configure `spring.servlet.multipart.max-file-size` e `max-request-size` (ex.: `1024MB`) no `application.properties` e streaming binário na rota `GET` com `Content-Type: application/octet-stream`.

## Ponte para Controle Remoto / Teclado
- Mapeie comandos vindos do teclado/gamepad ou WebSocket (controle no celular) para eventos `KeyboardEvent('keydown' / 'keyup', { key, code, keyCode, bubbles: true })` direcionados ao `window` / `<canvas>` (ou `iframe.contentWindow`) correspondentes ao mapeamento padrão (`ArrowUp/Down/Left/Right`, `z`, `x`, `a`, `s`, `q`, `e`, `Enter`, `Shift`).

## Validação Real Obrigatória
- Use `inspect_web_page` na rota principal `/` com `actions`:
  1. `upload_file` no `<input type="file">` (ou `click` no botão de carregar ROM),
  2. `assert_text` confirmando feedback de carregamento,
  3. `check_canvas` (ou `wait_selector: "canvas"`) confirmando `<canvas>` visível e com dimensões > 0.
