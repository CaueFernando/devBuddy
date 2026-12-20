# Padrões de Qualidade Web UI e Engenharia de Front-end

Ao criar ou melhorar interfaces Web (HTML/CSS/JS, Thymeleaf, React, Vue ou Vite):

## Bibliotecas e Engines Reais (Use o Ecossistema!)
- **Não reinvente a roda:** nunca tente reescrever do zero um motor complexo (emulador, player de vídeo, gráficos avançados, editor de código, motor 3D, etc.) em Java/JS básico.
- **Bibliotecas e CDNs oficiais são bem-vindos:** quando houver internet/npm disponível, pesquise (`web_search`/`web_fetch`) e integre soluções consolidadas e reais — por exemplo:
  - Estilo e ícones: **Tailwind CSS**, **Bootstrap 5**, **Lucide Icons**, **Bootstrap Icons**, **Google Fonts** (`Inter`, `Plus Jakarta Sans`, `JetBrains Mono`).
  - Visualização / Canvas / Mídia / Games: **Chart.js**, **Three.js**, **EmulatorJS / Nostalgist.js (Snes9x WASM)** para emuladores retrô, **CodeMirror / Monaco**.
- Entregue sempre a **funcionalidade real e utilizável**, nunca apenas um validador de cabeçalho, tela estática ou simulação fake.

## Layout, Centralização e Alinhamento
- **Centralize o conteúdo principal corretamente:** use container balanceado (`max-width: 1120px–1280px; margin: 0 auto; padding: 0 24px`) ou app-shell em grid/flex ocupando a tela inteira de forma simétrica — **nunca** deixe cards deslocados para um lado com metade da tela vazia.
- Mantenha respiro generoso (`padding` / `gap` consistentes), alinhamento vertical limpo entre inputs e botões e hierarquia visual clara (título, subtítulo, ação principal em destaque, ações secundárias discretas).
- Garanta responsividade em desktop (`1280x800`) e mobile (`390x844`) sem overflow horizontal (`overflow-x: hidden` só não basta — use `min-width: 0`, `flex-wrap`, `grid-template-columns: repeat(auto-fit, minmax(260px, 1fr))` e tabelas com wrapper `overflow-x: auto`).

## Presets de Design System (Escolha 1 no `uiSpec` e aplique os tokens `:root`!)

O Arquiteto deve indicar **explicitamente** qual preset combina melhor com o projeto (ou respeitar o estilo pedido pelo usuário), e o Dev deve copiar os tokens reais no `:root` do `styles.css`:

### 1. Dark SaaS Moderno (estilo Linear / Vercel)
Ideal para ferramentas dev, consoles técnicos, chats, gerenciadores e painéis noturnos.
```css
:root {
  --bg: #0B0D12;
  --surface: #121622;
  --surface-elevated: #1A2030;
  --border: #262F45;
  --text: #E6ECF8;
  --text-muted: #94A3B8;
  --accent: #5E8BFF;
  --accent-hover: #7AA2FF;
  --ok: #22C55E;
  --warn: #F59E0B;
  --danger: #EF4444;
  --radius: 12px;
  --shadow: 0 8px 24px rgba(0, 0, 0, 0.35);
}
```

### 2. Clean Light Editorial (estilo Stripe / Notion)
Ideal para apps corporativos, produtividade, formulários, cadastros e sistemas claros.
```css
:root {
  --bg: #F8FAFC;
  --surface: #FFFFFF;
  --surface-elevated: #F1F5F9;
  --border: #E2E8F0;
  --text: #0F172A;
  --text-muted: #475569;
  --accent: #4F46E5;
  --accent-hover: #4338CA;
  --ok: #16A34A;
  --warn: #D97706;
  --danger: #DC2626;
  --radius: 12px;
  --shadow: 0 1px 3px rgba(15, 23, 42, 0.08), 0 8px 20px rgba(15, 23, 42, 0.04);
}
```

### 3. Bento Dashboard (Analytics / FinTech / Gestão)
Ideal para painéis de métricas, finanças, relatórios e administração.
- Use **CSS Grid de 12 colunas** (`gap: 16px`, colapsando para 1–2 colunas em telas menores).
- Cards KPI com número grande em destaque e **`font-variant-numeric: tabular-nums`**, rótulo discreto acima e indicador de variação semântico (`--ok` / `--warn` / `--danger`).
- Bordas finas de `1px solid var(--border)` com superfícies levemente contrastadas em vez de sombras pesadas.
- Gráficos reais com **Chart.js** respeitando as cores dos tokens.

### 4. Warm Craft / Consumer App
Ideal para receitas, restaurantes, bem-estar, e-commerce acolhedor e apps do dia a dia.
```css
:root {
  --bg: #FAF7F2;
  --surface: #FFFFFF;
  --surface-elevated: #F3EDE2;
  --border: #E6DDD0;
  --text: #292524;
  --text-muted: #78716C;
  --accent: #EA580C; /* ou #0D9488 para saúde/bem-estar */
  --accent-hover: #C2410C;
  --ok: #15803D;
  --warn: #B45309;
  --danger: #B91C1C;
  --radius: 16px;
  --shadow: 0 4px 16px rgba(41, 37, 36, 0.07);
}
```

### 5. Retro / Gaming / Media Console
Ideal para emuladores, players de áudio/vídeo, editores de mídia e jogos.
```css
:root {
  --bg: #090B10;
  --surface: #111520;
  --surface-elevated: #191F30;
  --border: #2B3450;
  --text: #F1F5F9;
  --text-muted: #94A3B8;
  --accent: #8B5CF6; /* ou #06B6D4 */
  --accent-hover: #A78BFA;
  --radius: 14px;
  --shadow: 0 12px 32px rgba(0, 0, 0, 0.55);
}
```
- Palco central com **`aspect-ratio: 4/3` ou `16/9`**, moldura escura limpa e controles táteis agrupados abaixo/ao lado.

## Escala de Tipografia, Espaçamento & Componentes
- **Espaçamento na grade de 4px/8px:** use `8px`, `12px`, `16px`, `24px`, `32px`, `48px`. Evite valores soltos aleatórios.
- **Tipografia responsiva:**
  - `h1`: `clamp(1.6rem, 2.5vw, 2.4rem)`, `font-weight: 700`, `line-height: 1.15`, `letter-spacing: -0.02em`.
  - `h2`: `1.25rem`, `font-weight: 650`.
  - Corpo: `14px–16px`, `line-height: 1.55`.
  - Números/tabelas/valores monetários: `font-variant-numeric: tabular-nums`.
- **Controles consistentes:** botões e inputs com altura padronizada (`38px–42px`), `border-radius` coerente com `--radius`, transição suave (`transition: all 150ms ease`), `:hover`, `:disabled` e `:focus-visible` com outline visível.

## Checklist Anti-Feiura (Auditado pelo Designer/UX)
- **Zero contraste extremo duro:** evite `#000000` puro com `#FFFFFF` puro em grandes áreas; use os tons suaves dos presets.
- **Zero padding apertado:** cards nunca devem ter texto colado na borda (mínimo `16px–20px` interno).
- **Zero inputs/selects nativos crus:** estilize todos os `<input>`, `<select>`, `<textarea>` e `<button>` seguindo os tokens do preset.
- **Zero ícones ou imagens quebradas:** use **Lucide Icons** / SVGs inline limpos; nunca deixe `<img src>` inválido ou caixas cinzas fingindo imagem.
- **Zero botões mortos** e zero texto placeholder fingindo que algo funciona.
- **Zero overflow horizontal em mobile (`390px`)** e modais/menus sempre acessíveis e fecháveis com `Escape`.

## Robustez e Experiência do Usuário
- Trate explicitamente estados **vazio**, **carregando** (spinner/skeleton/feedback) e **erro** com mensagens claras em português.
- Suporte teclado onde fizer sentido (`Enter` para confirmar, `Escape` para fechar modais).
- Escape texto vindo de APIs ou usuários antes de inserir no DOM para evitar XSS (`textContent` sempre que possível).
- Separe claramente marcação (`index.html`), estilos (`styles.css`) e lógica (`app.js`) em arquivos organizados.
