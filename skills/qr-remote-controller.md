# Skill: Controle Remoto no Celular via QR Code (Estilo Netflix Games / TV)

Use esta receita quando o projeto envolver **TV / desktop como host** e **celular conectado por QR Code** atuando como controle em tempo real.

## Arquitetura de Baixa Latência (WebSocket na LAN)
- **Use WebSocket** (`spring-boot-starter-websocket` com `TextWebSocketHandler` em Spring Boot, ou `ws` em Node) — **NUNCA** use polling REST (`setInterval` + `fetch`) para botões de jogo.
- **Servidor escuta em `0.0.0.0`** (nunca só `localhost`) em porta livre configurável diferente da porta do DevBuddy.
- **Descoberta do IP da LAN (NUNCA gere QR Code com `localhost`!):**
  - No backend Java, percorra `NetworkInterface.getNetworkInterfaces()`, ignorando interfaces `isLoopback()`, `!isUp()`, `isVirtual()` e endereços link-local (`169.254.*`), priorizando `Inet4Address` privados (`192.168.*`, `10.*`, `172.16–31.*`).
  - Exponha `GET /api/pairing` retornando `{ "roomId", "lanIp", "controllerUrl": "http://<LAN_IP>:<port>/controller?room=<roomId>" }`.
  - Gere o QR Code real (ex.: biblioteca `qrcode.js` / `qrcode-generator` no browser ou ZXing no backend) com **zona silenciosa branca** ao redor para fácil leitura pela câmera da TV.

## Protocolo de Pareamento e Inputs
- **TV (Host):** conecta em `ws://<host>:<port>/ws/controller?room=<roomId>&role=host`.
- **Celular (Controller):** conecta em `ws://<host>:<port>/ws/controller?room=<roomId>&role=controller`.
- **Mensagens JSON compactas:**
  - Conexão/status (server → host): `{ "type": "player_status", "player": 1, "connected": true }`
  - Input (controller → server → host): `{ "type": "input", "player": 1, "button": "A", "pressed": true }`
  - Botões padrão: `UP`, `DOWN`, `LEFT`, `RIGHT`, `A`, `B`, `X`, `Y`, `L`, `R`, `START`, `SELECT`.
- Suporte múltiplos jogadores (ex.: `player 1`, `player 2`) atribuindo automaticamente o primeiro slot livre da sala.

## UX da Tela do Celular (`/controller`)
- **Multi-touch real com `PointerEvent`:** rastreie cada dedo por `pointerId` (`Map<pointerId, buttonName>`) usando `pointerdown`, `pointermove`, `pointerup` e `pointercancel` — permite apertar **D-Pad + botão de pulo + correr ao mesmo tempo** sem travar!
- CSS obrigatório no controle: `touch-action: none; user-select: none; -webkit-user-select: none; overscroll-behavior: none;`.
- Feedback tátil discreto com `navigator.vibrate?.(12)` ao pressionar botão.
- Indicador claro de status (`Conectado · Jogador 1` / `Reconectando...`) e reconexão automática com backoff curto se a rede oscilar.

## UX da TV / Tela Principal (`/`)
- Tema escuro de alto contraste (Preset Retro / Gaming Console), navegação por teclado/D-Pad (`ArrowKeys` + `Enter` com `:focus-visible` bem nítido).
- Overlay/modal de QR Code grande e legível; ao conectar o Jogador 1, atualize o badge em tempo real e minimize/oculte o overlay automaticamente para liberar o palco do jogo.

## Validação Real
- Teste a API `GET /api/pairing` via `local_http_request` garantindo `controllerUrl` válido.
- Valide `/` e `/controller?room=TEST` via `inspect_web_page` (`include_mobile=true` no `/controller`) confirmando zero erros de console, zero overflow em `390x844` e QR Code renderizado.
