# Padrões de Qualidade Web UI

Ao criar ou melhorar interfaces Web (HTML/CSS/JS servidos em `src/main/resources/static`):

## Visual e Layout
- 100% offline: não dependa de CDNs externos, fontes remotas ou frameworks pesados desnecessários.
- Use variáveis CSS (`:root`) para paleta consistente (fundo, superfície elevada, borda, texto principal/secundário, cor de destaque, sucesso e erro).
- Construa layout responsivo (desktop e mobile) com espaçamento generoso, cantos suaves e boa legibilidade.
- Destaque estados interativos (`:hover`, `:focus`, `:active`, `:disabled`).

## Experiência e Robustez
- Trate explicitamente estados vazios, carregando e erro com mensagens claras em português.
- Suporte teclado onde fizer sentido (ex.: `Enter` para confirmar/calcular, `Escape` para fechar/limpar).
- Escape texto vindo de APIs ou usuários antes de inserir no DOM para evitar XSS (`textContent` sempre que possível).
- Separe claramente `index.html`, `styles.css` e `app.js` sem CSS/JS inline gigante.
