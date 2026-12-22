# DevBuddy — Orquestrador Agêntico Local

O **DevBuddy** é um engenheiro de software autônomo **100% local**, construído em **Java 25 + Spring Boot 4.2.1 + Maven** com interface Web integrada. Ele roda em **qualquer GPU compatível com o Ollama** (a partir de **8 GB de VRAM**), em **Apple Silicon (memória unificada)** ou até mesmo **somente em CPU** (mais lento) — mantendo **um único modelo carregado** para todos os ofícios, preservando o KV Cache e evitando trocas lentas de memória.

---

## Pré-requisitos & Instalação do Ambiente

Você precisa de apenas 4 ferramentas na máquina:

1. **JDK / JRE 25** (ex.: [Eclipse Temurin 25](https://adoptium.net/) ou Oracle JDK 25)
   ```powershell
   java -version
   ```
   *(Para compilar o código-fonte, tenha também o **Maven 3.9+** instalado.)*

2. **Git** instalado e disponível no `PATH`
   ```powershell
   git --version
   ```

3. **Node.js 20+ (LTS)** instalado e disponível no `PATH` (incluindo `npx`)
   ```powershell
   node -v
   npx -v
   ```
   *(Habilita a descoberta e instalação automática de skills da comunidade em [skills.sh](https://www.skills.sh/) via `npx skills`, além de projetos JS/TS/React/Vite.)*

4. **Ollama** instalado ([ollama.com](https://ollama.com/)) — **uma GPU dedicada ajuda bastante na velocidade, mas não é obrigatória.** Escolha o modelo e o contexto de acordo com o seu hardware:

   | Hardware disponível | Modelos sugeridos (Ollama) | `OLLAMA_CONTEXT_LENGTH` | Observação |
   | --- | --- | --- | --- |
   | **8 GB VRAM** *(ex.: RTX 3060 / 4060)* | `qwen2.5-coder:7b`, `qwen3:8b` | `32768` | Ótimo equilíbrio para tarefas rápidas |
   | **12–16 GB VRAM** *(ex.: RTX 3060 12GB / 4070 / 4080)* | `qwen2.5-coder:14b`, `qwen3:14b` | `65536` | Bom desempenho em projetos completos |
   | **24 GB+ VRAM / Apple Silicon 32 GB+** *(ex.: RTX 3090 / 4090 / M-series)* | `muse-glimmer-1.5:30b`, `qwen3.5:27b`, `qwen3.5:35b` | `131072` | Recomendado para máxima qualidade (`tools`, `vision`, `thinking`) |
   | **Sem GPU dedicada (CPU + 16–32 GB RAM)** | `qwen2.5-coder:7b` / `14b` | `16384`–`32768` | Funciona normalmente, porém bem mais lento |

   No **PowerShell (Windows)**, ajuste as variáveis de ambiente conforme sua VRAM/RAM (exemplo abaixo para **24 GB VRAM**):
   ```powershell
   setx OLLAMA_CONTEXT_LENGTH 131072
   setx OLLAMA_FLASH_ATTENTION 1
   setx OLLAMA_KV_CACHE_TYPE q4_0
   setx OLLAMA_MAX_LOADED_MODELS 1
   ```
   > **Importante:** feche e abra novamente o **Ollama** (e o terminal) depois de rodar `setx` para que as variáveis entrem em vigor. Em seguida, alinhe o modelo escolhido no seletor **`Modelo`** da interface (ou em `application.yml`) com o modelo baixado no Ollama.

   Exemplo com o modelo padrão (para 24 GB+ VRAM):
   ```powershell
   ollama pull muse-glimmer-1.5:30b
   ```
   *(Para placas menores ou CPU, troque pelo modelo da tabela acima — qualquer modelo do Ollama com suporte a tool calling funciona.)*

---

## Como Executar

### Modo compilado (recomendado)
```powershell
mvn package "-DskipTests"
java -jar target\devbuddy-0.1.0-SNAPSHOT.jar
```

### Modo desenvolvimento
```powershell
mvn spring-boot:run
```

O DevBuddy abre automaticamente no navegador em **http://localhost:8080** (controlado por `devbuddy.browser.auto-open`).

Para rodar os testes automatizados:
```powershell
mvn test
```

> **Dica:** após enviar a primeira mensagem, você pode validar se o modelo está 100% na GPU e com 128K rodando `ollama ps` (e `nvidia-smi` para ver a VRAM real ocupada).

---

## Principais Recursos

- **1 Modelo, Múltiplos Ofícios (Zero Swap de VRAM):**
  - Na interface há um **único seletor `Modelo`** que alimenta todos os papéis mantendo o modelo quente na GPU: **Triagem (Intent Router)**, **Product Owner**, **Arquiteto**, **Tech Lead**, **Dev (silencioso durante tool calls)**, **QA por Requisito**, **Revisão Global** e **Designer/UX**.
  - Contexto **contínuo por Requisito** (reseta apenas ao avançar para o próximo requisito) com auto-compactação inteligente (padrão `75%` da janela configurada).
  - Sem limite artificial de iterações e sem rollback destrutivo (`auto-rollback-on-failure: false`).

- **Contexto Automático por Workspace (`.devbuddy/project.md`):**
  - Injeta automaticamente em cada prompt a identidade do projeto, stack detectada (`pom.xml`, `package.json`, porta configurada), árvore compacta de arquivos, últimos 5 commits Git e `.devbuddy/project.md`.
  - Aba editável **📁 Projeto** (clicável direto no nome da pasta no topo) — notas fora dos marcadores `<!-- DEVBUDDY:AUTO-START -->` / `<!-- DEVBUDDY:AUTO-END -->` são sempre preservadas.

- **Especificação Rica & Documentação Persistente (`.devbuddy/spec/`):**
  - Modal **📐 Especificação do Projeto** com abas **Projeto / Produto / Arquitetura (Mermaid SVG) / Wireframe / Requisitos**, renderização GFM completa (tabelas, blockquotes, listas, código com botão Copiar).

- **Skills 100% Autônomas + Descoberta em `skills.sh` (Progressive Disclosure):**
  - Lê automaticamente guias locais em `skills/` (`*.md` e `<nome>/SKILL.md`) e pacotes externos configurados em `devbuddy.storage.extra-skills-dirs` (incluindo `~/.agents/skills` e `~/.claude/skills`).
  - Após a **Triagem (Intent Router)**, quando uma tecnologia ainda não está coberta pelo catálogo instalado, o DevBuddy pesquisa automaticamente em [The Agent Skills Directory (`skills.sh`)](https://www.skills.sh/) via `npx skills find` e abre um **modal interativo de aprovação** para você escolher quais skills instalar (`npx skills add <owner/repo> --skill <nome> -g -y`) antes de montar o plano de ação.
  - Você também pode instalar manualmente a qualquer momento com `npx skills add <owner/repo> -g`.
  - Catálogo leve no prompt + ferramenta nativa `read_skill(skill_id, file?)` para o próprio modelo carregar instruções sob demanda (sem checkboxes manuais). A sidebar exibe apenas o total e destaca automaticamente as skills **usadas** na sessão.

- **Human-in-the-Loop com Timeout Configurável:**
  - Clarificação pré-plano, aprovação de especificação (Plan Gate), bloqueios e auditoria visual exibem cards com opções, recomendação e contagem regressiva (padrão `30s`, ajustável na engrenagem **⚙**).

- **Inspeção Real Headless (`inspect_web_page`) & Git Checkpoints:**
  - Audita aplicações rodando via Chrome/Edge headless (console, rede, overflow desktop/mobile, `eval_js`, `check_canvas` e screenshots).
  - Blindagem nativa para nunca matar nem inspecionar a própria porta do DevBuddy (`8080`).
  - O botão **`+ Novo Projeto`** inicializa automaticamente a pasta com `.gitignore`, `README.md` e repositório Git local (`git init` + commit inicial), pronto para conectar a qualquer remoto depois (GitHub, GitLab, Azure DevOps, etc.).

---

## Configuração Avançada (`application.yml`)

O arquivo [application.yml](src/main/resources/application.yml) concentra todas as opções:

- `server.port`: porta do painel DevBuddy (padrão `8080`).
- `devbuddy.llm.*`: URL do Ollama (`http://localhost:11434/v1`), modelo padrão (`muse-glimmer-1.5:30b`), `context-window-tokens` (`131072`) e `max-output-tokens` (`16384`). *(Para setups multi-GPU, ainda é possível definir `planner-model`, `reviewer-model` e `worker-model` separados no YAML.)*
- `devbuddy.goal.enable-auto-skill-discovery`: ativa/desativa a busca automática em `skills.sh` após a triagem (`true` no YAML; também respeita o botão **Web** da barra superior).
- `devbuddy.storage.extra-skills-dirs`: lista de pastas extras contendo pacotes de skills no formato `<nome>/SKILL.md`.
- `devbuddy.browser.auto-open`: abre o navegador automaticamente ao iniciar o JAR (`true`/`false`).

Os dados locais ficam em `data/` (sessões em `data/sessions/`, preferências em `data/settings.json`) e os logs em `logs/devbuddy.log`.
