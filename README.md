# DevBuddy v2 — Orquestrador Agêntico Local

O **DevBuddy** é um orquestrador de desenvolvimento assistido por IA **100% local**, desenvolvido em **Java 25 + Spring Boot 4.2.1 + Maven + Lombok + Log4j2** com interface Web integrada. Ele foi projetado para extrair o máximo de GPUs locais como a **RTX 3090 (24 GB VRAM)** rodando modelos via **LM Studio** (ou qualquer servidor compatível com a API OpenAI, como `llama-server` ou Ollama).

---

## Novidades da v2 (Autonomous Local Engine)

- **Modo `AUTONOMOUS_GOAL` (Loop Externo por Marcos):**
  - **Arquiteto:** inspeciona o workspace e decompõe o pedido em marcos sequenciais e verificáveis.
  - **Worker com contexto limpo por marco:** cada marco inicia com a janela de 32k tokens zerada na GPU (sem degradação por compactações repetidas), lendo apenas o diário `.devbuddy/progress.md` e as Skills ativas.
  - **Subagente Revisor (*Quality Gate*):** audita o `git diff` do marco contra critérios de aceitação e Skills antes de aprovar; se pedir mudanças (`CHANGES_REQUESTED`), dispara uma rodada focada de polimento.
  - **Execução por tempo indeterminado:** suporta pausar e retomar (`▶ Retomar Meta`) mesmo após reiniciar o DevBuddy.
- **Git Checkpoints & Rollback automático (somente no projeto alvo):**
  - O `GitCheckpointService` atua **exclusivamente dentro da pasta selecionada em Workspace** (e nunca altera o repositório do próprio DevBuddy, a menos que ele seja o workspace selecionado).
  - Cria commits locais ao concluir cada marco verde e reverte automaticamente (`git reset --hard` preservando `.devbuddy/progress.md`) se um marco falhar.
- **Criação de Projetos (estilo Antigravity) & GitHub:**
  - Botão **`+ Novo Projeto`** na barra superior: cria a pasta do projeto, `README.md`, `.gitignore`, inicializa o Git na branch `main` e faz o commit inicial.
  - Botão **`GitHub`**: permite vincular um *Personal Access Token* (escopo `repo`), salvo apenas localmente em `data/settings.json` (ignorado no `.gitignore`).
  - Quando vinculado, criar um novo projeto pode criar automaticamente o repositório no GitHub (privado por padrão) e fazer o *push* inicial sem gravar o token na URL do remote `.git/config`.
  - Quando o workspace possui remote `origin`, a barra superior exibe os botões **`GitHub ↗`** e **`⬆ Push`**.
- **Acesso à Web controlado (`web_search` e `web_fetch`):**
  - Permite pesquisar documentação, versões de bibliotecas e consultar URLs públicas `http/https` sem precisar de API key.
  - Converte HTML para texto limpo e trunca o retorno (padrão `8000` caracteres) para preservar a janela de contexto na GPU.
  - Proteção SSRF nativa (bloqueia `localhost`, endereços loopback/link-local/rede privada em todos os redirects) e toggle **`Acesso à Web`** por sessão no topo da interface.
- **Suporte a dois modelos (Orquestrador vs. Dev/Worker):**
  - No modo `AUTONOMOUS_GOAL`, o **Orquestrador** (Arquiteto + Revisor) pode usar um modelo diferente do **Dev/Worker**, tanto via seleção na interface quanto via `application.yml` (`planner-model`, `worker-model` e opcionalmente `planner-base-url` para servidores separados).
- **Persistência em disco:** sessões, plano, estado da meta e histórico recente ficam salvos em `data/sessions/*.json` (ignorado no `.gitignore`).
- **Skills Locais (`skills/*.md`):**
  - `skills/java-springboot-25.md`: padrões modernos JDK 25 + Spring Boot 4.2.1 + Lombok `1.18.48` + Jackson 3 + testes obrigatórios.
  - `skills/web-ui-quality.md`: padrões visuais e de UX offline para interfaces HTML/CSS/JS.
  - Você pode adicionar seus próprios arquivos `.md` em `skills/`!
- **`list_dir` otimizado:** profundidade padrão `4` e compactação de pastas com um único subdiretório (ex.: `src/main/java/com/example/jcalc/`).

---

## Configuração Recomendada no Ollama (RTX 3090 — 24 GB VRAM)

Trio configurado por padrão via API OpenAI-compatível do **Ollama** (`http://localhost:11434/v1`):

- **Orquestrador (Arquiteto / Revisão Final / Resgate / Replanejamento Visual):** `qwen3.5:35b` (`num_ctx 131072`).
- **Dev (Worker):** `qwen3-coder:30b` (`num_ctx 131072`, alinhado com `devbuddy.llm.context-window-tokens` no `application.yml`).
- **Design (Designer/UX multimodal):** `gemma4:26b` — acionado condicionalmente só no final quando existem screenshots (`inspect_web_page`), sem poluir o KV Cache durante o build. Se o modelo escolhido não suportar visão, o sistema avisa e mantém a validação visual com o usuário.
- **Human-in-the-Loop com timeout (padrão `30s`, customizável em ⚙):** o Orquestrador (clarificação pré-plano), bloqueios após esgotar tentativas e o Designer/UX (avaliação visual) mostram cards interativos com opções, recomendação e screenshots; o timer pausa ao digitar e, se expirar, aplica automaticamente a opção recomendada.
- **Blindagem de porta/PID:** `run_command` bloqueia comandos que tentem encerrar a porta configurada do DevBuddy (`server.port`), seu próprio PID ou processos Java em massa (`Stop-Process -Name java`, `taskkill /IM java.exe`, `pkill java`).
- **Variáveis de ambiente no Windows (User):**
  - `OLLAMA_FLASH_ATTENTION=1`
  - `OLLAMA_KV_CACHE_TYPE=q4_0`
  - `OLLAMA_MAX_LOADED_MODELS=1`
  - `OLLAMA_CONTEXT_LENGTH=131072`
- **Abertura automática do navegador:** controlada por `devbuddy.browser.auto-open: true` (abre `http://localhost:8080` automaticamente ao iniciar o JAR; nunca abre durante `mvn test`).

---

## Como Executar

Pré-requisitos: **JDK 25**, **Maven 3.9+** e **Git**.

```powershell
# Rodar os testes
mvn test

# Empacotar e iniciar
mvn package "-DskipTests"
java -jar target\devbuddy-0.1.0-SNAPSHOT.jar
```

Depois abra no navegador: **http://localhost:8080**

Todas as configurações ficam em `src/main/resources/application.yml` e os logs em `logs/devbuddy.log`.
