# Padrões de Qualidade Web UI e Engenharia de Front-end

Ao criar ou melhorar interfaces Web (HTML/CSS/JS, Thymeleaf, React, Vue ou Vite):

## Bibliotecas e Engines Reais (Use o Ecossistema!)
- **Não reinvente a roda:** nunca tente reescrever do zero um motor complexo (emulador, player de vídeo, gráficos avançados, editor de código, motor 3D, etc.) em Java/JS básico.
- **Bibliotecas e CDNs oficiais são bem-vindos:** quando houver internet/npm disponível, pesquise (`web_search`/`web_fetch`) e integre soluções consolidadas e reais — por exemplo:
  - Estilo e ícones: **Tailwind CSS**, **Bootstrap 5**, **Lucide Icons**, **Bootstrap Icons**, **Google Fonts** (`Inter`, `JetBrains Mono`).
  - Visualização / Canvas / Mídia / Games: **Chart.js**, **Three.js**, **EmulatorJS / Nostalgist.js (Snes9x WASM)** para emuladores retrô, **CodeMirror / Monaco**.
- Entregue sempre a **funcionalidade real e utilizável**, nunca apenas um validador de cabeçalho, tela estática ou simulação fake.

## Layout, Centralização e Alinhamento
- **Centralize o conteúdo principal corretamente:** use container balanceado (`max-width` + `margin: 0 auto`) ou grid/flex ocupando a tela inteira de forma simétrica — **nunca** deixe cards deslocados para um lado com metade da tela vazia.
- Mantenha respiro generoso (`padding` / `gap` consistentes), alinhamento vertical limpo entre inputs e botões e hierarquia visual clara (título, subtítulo, ação principal em destaque, ações secundárias discretas).
- Garanta responsividade em desktop e telas menores (media queries ou grid flexível).

## Design System Moderno
- Defina variáveis CSS (`:root`) para uma paleta coesa: fundo escuro profundo (ou tema claro limpo quando pedido), superfícies elevadas em camadas, bordas sutis, cor de destaque equilibrada e cores semânticas de sucesso/alerta/erro.
- Use cantos suaves (`10px`–`16px`), sombras discretas, tipografia legível e estados interativos polidos (`:hover`, `:focus-visible`, `:active`, `:disabled`).
- Evite visual de HTML cru / "FrontPage": cards com espaçamento interno adequado, badges limpos, botões com altura consistente e ícones discretos onde ajudarem na leitura.

## Robustez e Experiência do Usuário
- Zero botões mortos e zero texto placeholder fingindo que algo funciona.
- Trate explicitamente estados vazio, carregando (spinner/feedback) e erro com mensagens claras em português.
- Suporte teclado onde fizer sentido (`Enter` para confirmar, `Escape` para fechar modais).
- Escape texto vindo de APIs ou usuários antes de inserir no DOM para evitar XSS (`textContent` sempre que possível).
- Separe claramente marcação (`index.html`), estilos (`styles.css`) e lógica (`app.js`) em arquivos organizados.
