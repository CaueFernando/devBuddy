const state = {
    systemStatus: null,
    sessions: [],
    activeSessionId: null,
    eventSource: null,
    streamingAssistantNode: null,
    streamingAssistantText: "",
    streamingReasoningNode: null,
    streamingReasoningText: "",
    generationProgressNode: null,
    activeTypewriter: null,
    currentWorkspacePath: "",
    currentGitRemoteUrl: null,
    projectsRoot: "",
    githubStatus: { connected: false },
    activeGoalState: null,
    folderBrowserPath: "",
    folderBrowserParent: null,
    folderPickerMode: "workspace",
    returnToNewProjectAfterGithub: false,
    focusStartTime: null,
    focusTimerId: null,
    toolCardsById: new Map(),
    subagents: new Map()
};

const els = {
    llmStatusBadge: document.getElementById("llmStatusBadge"),
    llmStatusText: document.getElementById("llmStatusText"),
    refreshStatusBtn: document.getElementById("refreshStatusBtn"),
    githubConnectBtn: document.getElementById("githubConnectBtn"),
    githubStatusText: document.getElementById("githubStatusText"),
    plannerModelSelect: document.getElementById("plannerModelSelect"),
    modelSelect: document.getElementById("modelSelect"),
    newProjectBtn: document.getElementById("newProjectBtn"),
    chooseWorkspaceBtn: document.getElementById("chooseWorkspaceBtn"),
    workspaceDisplayBadge: document.getElementById("workspaceDisplayBadge"),
    workspaceDisplayName: document.getElementById("workspaceDisplayName"),
    workspaceGitHubLink: document.getElementById("workspaceGitHubLink"),
    pushGitHubBtn: document.getElementById("pushGitHubBtn"),
    modeSelect: document.getElementById("modeSelect"),
    autoApproveWrites: document.getElementById("autoApproveWrites"),
    autoApproveCommands: document.getElementById("autoApproveCommands"),
    webAccessEnabled: document.getElementById("webAccessEnabled"),
    tokenCountText: document.getElementById("tokenCountText"),
    tokenProgressBar: document.getElementById("tokenProgressBar"),
    newSessionBtn: document.getElementById("newSessionBtn"),
    sessionList: document.getElementById("sessionList"),
    sessionStatusPill: document.getElementById("sessionStatusPill"),
    planProgressBadge: document.getElementById("planProgressBadge"),
    planList: document.getElementById("planList"),
    resumeGoalBtn: document.getElementById("resumeGoalBtn"),
    subagentList: document.getElementById("subagentList"),
    timeline: document.getElementById("timeline"),
    promptInput: document.getElementById("promptInput"),
    compactBtn: document.getElementById("compactBtn"),
    stopBtn: document.getElementById("stopBtn"),
    sendBtn: document.getElementById("sendBtn"),
    liveFocusBar: document.getElementById("liveFocusBar"),
    focusCategoryBadge: document.getElementById("focusCategoryBadge"),
    focusDetailText: document.getElementById("focusDetailText"),
    focusIterationText: document.getElementById("focusIterationText"),
    focusElapsedText: document.getElementById("focusElapsedText"),
    folderModal: document.getElementById("folderModal"),
    closeFolderModalBtn: document.getElementById("closeFolderModalBtn"),
    cancelFolderBtn: document.getElementById("cancelFolderBtn"),
    confirmFolderBtn: document.getElementById("confirmFolderBtn"),
    folderRoots: document.getElementById("folderRoots"),
    folderUpBtn: document.getElementById("folderUpBtn"),
    folderCurrentPath: document.getElementById("folderCurrentPath"),
    folderList: document.getElementById("folderList"),
    newFolderNameInput: document.getElementById("newFolderNameInput"),
    createFolderBtn: document.getElementById("createFolderBtn"),
    folderModalError: document.getElementById("folderModalError"),
    newProjectModal: document.getElementById("newProjectModal"),
    closeNewProjectModalBtn: document.getElementById("closeNewProjectModalBtn"),
    cancelNewProjectBtn: document.getElementById("cancelNewProjectBtn"),
    confirmNewProjectBtn: document.getElementById("confirmNewProjectBtn"),
    projectNameInput: document.getElementById("projectNameInput"),
    projectParentInput: document.getElementById("projectParentInput"),
    browseProjectParentBtn: document.getElementById("browseProjectParentBtn"),
    projectFullPathPreview: document.getElementById("projectFullPathPreview"),
    projectDescInput: document.getElementById("projectDescInput"),
    projectInitGit: document.getElementById("projectInitGit"),
    projectGithubConnectedPanel: document.getElementById("projectGithubConnectedPanel"),
    projectGithubDisconnectedPanel: document.getElementById("projectGithubDisconnectedPanel"),
    projectCreateGithub: document.getElementById("projectCreateGithub"),
    projectGithubUser: document.getElementById("projectGithubUser"),
    projectGithubVisibility: document.getElementById("projectGithubVisibility"),
    connectGithubFromProjectBtn: document.getElementById("connectGithubFromProjectBtn"),
    newProjectError: document.getElementById("newProjectError"),
    githubModal: document.getElementById("githubModal"),
    closeGithubModalBtn: document.getElementById("closeGithubModalBtn"),
    cancelGithubBtn: document.getElementById("cancelGithubBtn"),
    confirmGithubConnectBtn: document.getElementById("confirmGithubConnectBtn"),
    githubConnectedView: document.getElementById("githubConnectedView"),
    githubDisconnectedView: document.getElementById("githubDisconnectedView"),
    githubConnectedName: document.getElementById("githubConnectedName"),
    githubConnectedLink: document.getElementById("githubConnectedLink"),
    githubMaskedToken: document.getElementById("githubMaskedToken"),
    githubTokenSourceHint: document.getElementById("githubTokenSourceHint"),
    disconnectGithubBtn: document.getElementById("disconnectGithubBtn"),
    githubTokenInput: document.getElementById("githubTokenInput"),
    githubModalError: document.getElementById("githubModalError"),
    welcomeNewProjectBtn: document.getElementById("welcomeNewProjectBtn"),
    welcomeOpenFolderBtn: document.getElementById("welcomeOpenFolderBtn"),
    welcomeGithubBtn: document.getElementById("welcomeGithubBtn")
};

async function api(url, options = {}) {
    const resp = await fetch(url, {
        headers: { "Content-Type": "application/json", ...(options.headers || {}) },
        ...options
    });
    const text = await resp.text();
    let json = null;
    try {
        json = text ? JSON.parse(text) : null;
    } catch {
        json = { message: text };
    }
    if (!resp.ok) {
        throw new Error(json?.message || `HTTP ${resp.status}`);
    }
    return json;
}

async function init() {
    bindEvents();
    await loadSystemStatus();
    await loadSessions();
    if (state.sessions.length === 0) {
        await createNewSession();
    } else {
        await selectSession(state.sessions[0].id);
    }
}

function bindEvents() {
    els.refreshStatusBtn.addEventListener("click", loadSystemStatus);
    els.newSessionBtn.addEventListener("click", createNewSession);
    els.sendBtn.addEventListener("click", sendPrompt);
    els.stopBtn.addEventListener("click", cancelActiveRun);
    els.compactBtn.addEventListener("click", compactActiveSession);
    els.resumeGoalBtn.addEventListener("click", resumeActiveGoal);

    els.promptInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter" && !e.shiftKey) {
            e.preventDefault();
            sendPrompt();
        }
    });

    const syncSessionConfig = () => patchActiveSession({
        model: els.modelSelect.value,
        plannerModel: els.plannerModelSelect.value,
        workspacePath: state.currentWorkspacePath,
        mode: els.modeSelect.value,
        autoApproveWrites: els.autoApproveWrites.checked,
        autoApproveCommands: els.autoApproveCommands.checked,
        webAccessEnabled: els.webAccessEnabled.checked
    });

    els.modelSelect.addEventListener("change", syncSessionConfig);
    els.plannerModelSelect.addEventListener("change", syncSessionConfig);
    els.modeSelect.addEventListener("change", syncSessionConfig);
    els.autoApproveWrites.addEventListener("change", syncSessionConfig);
    els.autoApproveCommands.addEventListener("change", syncSessionConfig);
    els.webAccessEnabled.addEventListener("change", syncSessionConfig);

    els.newProjectBtn.addEventListener("click", openNewProjectModal);
    els.pushGitHubBtn.addEventListener("click", pushActiveWorkspace);
    els.githubConnectBtn.addEventListener("click", () => openGitHubModal(false));

    if (els.welcomeNewProjectBtn) els.welcomeNewProjectBtn.addEventListener("click", openNewProjectModal);
    if (els.welcomeOpenFolderBtn) els.welcomeOpenFolderBtn.addEventListener("click", () => openFolderPicker("workspace"));
    if (els.welcomeGithubBtn) els.welcomeGithubBtn.addEventListener("click", () => openGitHubModal(false));

    els.chooseWorkspaceBtn.addEventListener("click", () => openFolderPicker("workspace"));
    els.closeFolderModalBtn.addEventListener("click", closeFolderPicker);
    els.cancelFolderBtn.addEventListener("click", closeFolderPicker);
    els.confirmFolderBtn.addEventListener("click", confirmSelectedFolder);
    els.folderUpBtn.addEventListener("click", () => {
        if (state.folderBrowserParent) {
            loadDirectoryList(state.folderBrowserParent);
        }
    });
    els.createFolderBtn.addEventListener("click", createNewFolder);
    els.newFolderNameInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            createNewFolder();
        }
    });
    els.folderModal.addEventListener("click", (e) => {
        if (e.target === els.folderModal) {
            closeFolderPicker();
        }
    });

    els.closeNewProjectModalBtn.addEventListener("click", closeNewProjectModal);
    els.cancelNewProjectBtn.addEventListener("click", closeNewProjectModal);
    els.confirmNewProjectBtn.addEventListener("click", submitNewProject);
    els.projectNameInput.addEventListener("input", updateProjectPathPreview);
    els.projectParentInput.addEventListener("input", updateProjectPathPreview);
    els.projectNameInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            submitNewProject();
        }
    });
    els.browseProjectParentBtn.addEventListener("click", () => openFolderPicker("project-parent"));
    els.connectGithubFromProjectBtn.addEventListener("click", () => {
        closeNewProjectModal();
        openGitHubModal(true);
    });
    els.newProjectModal.addEventListener("click", (e) => {
        if (e.target === els.newProjectModal) {
            closeNewProjectModal();
        }
    });

    els.closeGithubModalBtn.addEventListener("click", closeGitHubModal);
    els.cancelGithubBtn.addEventListener("click", closeGitHubModal);
    els.confirmGithubConnectBtn.addEventListener("click", connectGitHub);
    els.disconnectGithubBtn.addEventListener("click", disconnectGitHub);
    els.githubTokenInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            connectGitHub();
        }
    });
    els.githubModal.addEventListener("click", (e) => {
        if (e.target === els.githubModal) {
            closeGitHubModal();
        }
    });

    document.addEventListener("keydown", (e) => {
        if (e.key === "Escape") {
            if (!els.folderModal.classList.contains("hidden")) {
                closeFolderPicker();
            } else if (!els.githubModal.classList.contains("hidden")) {
                closeGitHubModal();
            } else if (!els.newProjectModal.classList.contains("hidden")) {
                closeNewProjectModal();
            }
        }
    });
}

async function loadSystemStatus() {
    try {
        const status = await api("/api/system/status");
        state.systemStatus = status;
        if (status.lmStudioOnline) {
            els.llmStatusBadge.classList.remove("offline");
            els.llmStatusBadge.classList.add("online");
            const count = (status.models || []).length;
            els.llmStatusText.textContent = `LM Studio Online (${count} modelo${count === 1 ? "" : "s"})`;
        } else {
            els.llmStatusBadge.classList.remove("online");
            els.llmStatusBadge.classList.add("offline");
            els.llmStatusText.textContent = "LM Studio Offline";
        }

        const currentSelection = els.modelSelect.value;
        const currentPlannerSelection = els.plannerModelSelect.value;
        els.modelSelect.innerHTML = `<option value="">(automático)</option>`;
        els.plannerModelSelect.innerHTML = `<option value="">(mesmo do Dev)</option>`;
        for (const m of status.models || []) {
            const opt = document.createElement("option");
            opt.value = m.id;
            opt.textContent = m.id;
            els.modelSelect.appendChild(opt);

            const pOpt = document.createElement("option");
            pOpt.value = m.id;
            pOpt.textContent = m.id;
            els.plannerModelSelect.appendChild(pOpt);
        }
        if (currentSelection) {
            ensureSelectOption(els.modelSelect, currentSelection);
            els.modelSelect.value = currentSelection;
        }
        if (currentPlannerSelection) {
            ensureSelectOption(els.plannerModelSelect, currentPlannerSelection);
            els.plannerModelSelect.value = currentPlannerSelection;
        }

        if (status.projectsRoot) {
            state.projectsRoot = status.projectsRoot;
        }
        if (status.github) {
            applyGitHubStatus(status.github);
        }
    } catch (err) {
        els.llmStatusBadge.classList.remove("online");
        els.llmStatusBadge.classList.add("offline");
        els.llmStatusText.textContent = "Erro ao verificar LLM";
    }
}

function ensureSelectOption(selectEl, value) {
    if (!value) return;
    const exists = Array.from(selectEl.options).some(o => o.value === value);
    if (!exists) {
        const opt = document.createElement("option");
        opt.value = value;
        opt.textContent = value;
        selectEl.appendChild(opt);
    }
}

function applyGitHubStatus(github) {
    state.githubStatus = github || { connected: false };
    const connected = !!state.githubStatus.connected;
    els.githubConnectBtn.classList.toggle("online", connected);
    els.githubConnectBtn.classList.toggle("offline", !connected);
    if (connected) {
        const label = state.githubStatus.username ? `@${state.githubStatus.username}` : "GitHub";
        els.githubStatusText.textContent = label;
        els.githubConnectBtn.title = `GitHub conectado como ${label}`;
    } else {
        els.githubStatusText.textContent = "GitHub";
        els.githubConnectBtn.title = "Vincular conta do GitHub";
    }
    syncNewProjectGithubPanel();
}

async function loadGitHubStatus() {
    try {
        const status = await api("/api/github/status");
        applyGitHubStatus(status);
    } catch {
        // Keep last known status.
    }
}

async function loadSessions() {
    state.sessions = await api("/api/sessions");
    renderSessionList();
}

async function createNewSession() {
    const created = await api("/api/sessions", {
        method: "POST",
        body: JSON.stringify({
            workspacePath: state.currentWorkspacePath || state.systemStatus?.defaultWorkspace || "",
            model: els.modelSelect.value || "",
            plannerModel: els.plannerModelSelect.value || "",
            webAccessEnabled: els.webAccessEnabled.checked
        })
    });
    await loadSessions();
    await selectSession(created.id);
}

async function deleteSession(id, event) {
    event.stopPropagation();
    await api(`/api/sessions/${id}`, { method: "DELETE" });
    await loadSessions();
    if (state.activeSessionId === id) {
        if (state.sessions.length > 0) {
            await selectSession(state.sessions[0].id);
        } else {
            await createNewSession();
        }
    }
}

async function selectSession(id) {
    state.activeSessionId = id;
    resetStreamingBuffers();
    state.toolCardsById.clear();
    state.subagents.clear();
    renderSubagents();
    renderSessionList();

    const data = await api(`/api/sessions/${id}`);
    state.activeGoalState = data.goalState || data.session?.goalState || null;
    applySessionSummary(data.session);
    renderPlan(data.plan || []);
    updateResumeGoalButton(data.session?.status || "IDLE");

    els.timeline.innerHTML = "";
    const events = data.events || [];
    if (events.length === 0) {
        els.timeline.innerHTML = `
            <div class="welcome-card">
                <h2>Sessão pronta</h2>
                <p>Workspace: <code>${escapeHtml(data.session.workspacePath)}</code></p>
                <p>Envie uma instrução abaixo para iniciar o loop agêntico.</p>
                <div class="welcome-quick-actions">
                    <button type="button" class="btn btn-primary btn-sm" data-action="new-project">+ Criar Novo Projeto</button>
                    <button type="button" class="btn btn-secondary btn-sm" data-action="open-folder">📁 Abrir Pasta Existente</button>
                    <button type="button" class="btn btn-secondary btn-sm" data-action="connect-github">🔗 Vincular GitHub</button>
                </div>
            </div>`;
        els.timeline.querySelector("[data-action='new-project']")?.addEventListener("click", openNewProjectModal);
        els.timeline.querySelector("[data-action='open-folder']")?.addEventListener("click", () => openFolderPicker("workspace"));
        els.timeline.querySelector("[data-action='connect-github']")?.addEventListener("click", () => openGitHubModal(false));
    } else {
        for (const ev of events) {
            handleAgentEvent(ev, true);
        }
    }

    connectEventStream(id);
}

async function patchActiveSession(patch) {
    if (!state.activeSessionId) return;
    try {
        const updated = await api(`/api/sessions/${state.activeSessionId}`, {
            method: "PATCH",
            body: JSON.stringify(patch)
        });
        applySessionSummary(updated);
    } catch (err) {
        appendNotice("error", "Falha ao atualizar sessão: " + err.message);
    }
}

function applySessionSummary(s) {
    state.currentWorkspacePath = s.workspacePath || "";
    state.currentGitRemoteUrl = s.gitRemoteUrl || null;
    updateWorkspaceButtonLabel(state.currentWorkspacePath);
    updateGitHubWorkspaceButtons(state.currentGitRemoteUrl);
    if (s.model) {
        ensureSelectOption(els.modelSelect, s.model);
        els.modelSelect.value = s.model;
    } else {
        els.modelSelect.value = "";
    }
    if (s.plannerModel) {
        ensureSelectOption(els.plannerModelSelect, s.plannerModel);
        els.plannerModelSelect.value = s.plannerModel;
    } else {
        els.plannerModelSelect.value = "";
    }
    els.modeSelect.value = s.mode || "PLAN_AND_EXECUTE";
    els.autoApproveWrites.checked = !!s.autoApproveWrites;
    els.autoApproveCommands.checked = !!s.autoApproveCommands;
    els.webAccessEnabled.checked = s.webAccessEnabled !== false;

    updateStatusUI(s.status || "IDLE");
    updateTokenMeter(s.lastPromptTokens || 0, s.contextWindowTokens || 32768);
    if (s.goalState !== undefined) {
        state.activeGoalState = s.goalState;
    }
    updateResumeGoalButton(s.status || "IDLE");
}

function updateResumeGoalButton(status) {
    const normalized = String(status || "IDLE").toUpperCase();
    const g = state.activeGoalState;
    const canResume = !!g && !g.completed && Array.isArray(g.milestones) && g.milestones.length > 0
            && (normalized === "IDLE" || normalized === "ERROR");
    els.resumeGoalBtn.classList.toggle("hidden", !canResume);
}

async function resumeActiveGoal() {
    if (!state.activeSessionId) return;
    try {
        await api(`/api/sessions/${state.activeSessionId}/goal/resume`, { method: "POST" });
        els.resumeGoalBtn.classList.add("hidden");
    } catch (err) {
        appendNotice("error", "Erro ao retomar meta: " + err.message);
    }
}

function updateStatusUI(status) {
    const normalized = status.toUpperCase();
    els.sessionStatusPill.textContent = normalized;
    els.sessionStatusPill.className = "pill " + normalized.toLowerCase();

    const busy = normalized === "RUNNING" || normalized === "WAITING_APPROVAL";
    els.sendBtn.disabled = busy;
    els.stopBtn.disabled = !busy;
    els.compactBtn.disabled = busy;
}

function updateTokenMeter(promptTokens, contextWindow) {
    const maxCtx = Math.max(1, contextWindow);
    const pct = Math.min(100, Math.round((promptTokens / maxCtx) * 100));
    els.tokenCountText.textContent = `${promptTokens.toLocaleString("pt-BR")} / ${maxCtx.toLocaleString("pt-BR")}`;
    els.tokenProgressBar.style.width = `${pct}%`;
    els.tokenProgressBar.classList.remove("warn", "high");
    if (pct >= 80) {
        els.tokenProgressBar.classList.add("high");
    } else if (pct >= 60) {
        els.tokenProgressBar.classList.add("warn");
    }
}

function renderSessionList() {
    els.sessionList.innerHTML = "";
    for (const s of state.sessions) {
        const div = document.createElement("div");
        div.className = "session-item" + (s.id === state.activeSessionId ? " active" : "");
        div.addEventListener("click", () => selectSession(s.id));

        const title = document.createElement("div");
        title.className = "session-title";
        title.textContent = s.title || s.id;

        const delBtn = document.createElement("button");
        delBtn.className = "session-delete";
        delBtn.title = "Excluir sessão";
        delBtn.textContent = "×";
        delBtn.addEventListener("click", (e) => deleteSession(s.id, e));

        div.appendChild(title);
        div.appendChild(delBtn);
        els.sessionList.appendChild(div);
    }
}

function renderPlan(steps) {
    els.planList.innerHTML = "";
    if (!steps || steps.length === 0) {
        els.planProgressBadge.classList.add("hidden");
        els.planList.innerHTML = `<div class="empty-hint">Nenhuma etapa planejada ainda.</div>`;
        return;
    }
    const doneCount = steps.filter(s => s.status === "done").length;
    els.planProgressBadge.textContent = `${doneCount}/${steps.length}`;
    els.planProgressBadge.classList.remove("hidden");

    const icons = {
        pending: "⬜",
        in_progress: "⏳",
        reviewing: "🔎",
        done: "✅",
        failed: "❌",
        skipped: "⏭️"
    };
    for (const step of steps) {
        const status = step.status || "pending";
        const row = document.createElement("div");
        row.className = `plan-step ${status}`;
        const commitMatch = String(step.title || "").match(/^(.*)\s\[([a-f0-9]{6,12})\]$/i);
        if (commitMatch) {
            row.innerHTML = `<span>${icons[status] || "⬜"}</span><span>${escapeHtml(commitMatch[1])}<span class="plan-commit-chip">${escapeHtml(commitMatch[2])}</span></span>`;
        } else {
            row.innerHTML = `<span>${icons[status] || "⬜"}</span><span>${escapeHtml(step.title)}</span>`;
        }
        els.planList.appendChild(row);
    }
}

function renderSubagents() {
    els.subagentList.innerHTML = "";
    if (state.subagents.size === 0) {
        els.subagentList.innerHTML = `<div class="empty-hint">Nenhum subagente ativo.</div>`;
        return;
    }
    for (const [name, info] of state.subagents.entries()) {
        const div = document.createElement("div");
        div.className = "subagent-item" + (info.done ? " done" : "");
        div.innerHTML = `<strong>${escapeHtml(name)}</strong> (${escapeHtml(info.role)})<br><span>${escapeHtml(info.task)}</span>`;
        els.subagentList.appendChild(div);
    }
}

function connectEventStream(sessionId) {
    if (state.eventSource) {
        state.eventSource.close();
        state.eventSource = null;
    }
    const es = new EventSource(`/api/sessions/${sessionId}/events`);
    const eventTypes = [
        "user_message",
        "status_changed",
        "reasoning_delta",
        "reasoning_done",
        "operation_status",
        "generation_progress",
        "tool_streaming",
        "content_delta",
        "assistant_done",
        "tool_started",
        "tool_finished",
        "plan_updated",
        "goal_updated",
        "goal_rollback",
        "approval_required",
        "approval_resolved",
        "subagent_started",
        "subagent_finished",
        "token_usage",
        "context_compacted",
        "circuit_breaker",
        "run_cancelled",
        "run_error",
        "run_finished"
    ];
    for (const type of eventTypes) {
        es.addEventListener(type, (e) => {
            try {
                const payload = JSON.parse(e.data);
                handleAgentEvent(payload, false);
            } catch {
                // Ignore malformed SSE payload
            }
        });
    }
    es.onerror = async () => {
        if (es.readyState === EventSource.CLOSED) {
            es.close();
            if (state.eventSource === es) {
                state.eventSource = null;
            }
            if (state.activeSessionId === sessionId) {
                try {
                    await loadSessions();
                    const stillExists = state.sessions.some(s => s.id === sessionId);
                    if (!stillExists) {
                        if (state.sessions.length > 0) {
                            await selectSession(state.sessions[0].id);
                        } else {
                            await createNewSession();
                        }
                    }
                } catch {
                    // Server may still be restarting; ignore transient errors.
                }
            }
        }
    };
    state.eventSource = es;
}

async function sendPrompt() {
    const text = els.promptInput.value.trim();
    if (!text || !state.activeSessionId) return;

    els.promptInput.value = "";
    const welcome = els.timeline.querySelector(".welcome-card");
    if (welcome) welcome.remove();

    try {
        await api(`/api/sessions/${state.activeSessionId}/messages`, {
            method: "POST",
            body: JSON.stringify({ message: text })
        });
        await loadSessions();
    } catch (err) {
        appendNotice("error", "Erro ao enviar mensagem: " + err.message);
    }
}

async function cancelActiveRun() {
    if (!state.activeSessionId) return;
    await api(`/api/sessions/${state.activeSessionId}/cancel`, { method: "POST" });
}

async function compactActiveSession() {
    if (!state.activeSessionId) return;
    try {
        const res = await api(`/api/sessions/${state.activeSessionId}/compact`, { method: "POST" });
        if (!res.compacted) {
            appendNotice("info", "O histórico atual ainda é curto e não precisa de compactação.");
        }
    } catch (err) {
        appendNotice("error", "Erro ao compactar contexto: " + err.message);
    }
}

function handleAgentEvent(ev, isReplay) {
    const d = ev.data || {};
    const agentPrefix = ev.agentName && ev.agentName !== "main" ? `[${ev.agentName}] ` : "";

    switch (ev.type) {
        case "status_changed":
            if (!isReplay) {
                updateStatusUI(d.status || "IDLE");
                updateResumeGoalButton(d.status || "IDLE");
            }
            break;

        case "user_message":
            flushActiveTypewriter();
            appendMessageCard("user", "Você", d.content || "", false);
            break;

        case "reasoning_delta":
            appendReasoningDelta(agentPrefix, d.delta || "");
            break;

        case "reasoning_done":
            finalizeReasoning(agentPrefix, d.reasoning || "");
            break;

        case "operation_status":
            if (!isReplay) updateLiveFocusBar(agentPrefix, d);
            break;

        case "generation_progress":
            updateGenerationProgress(`${agentPrefix}⚡ ${d.status || "Gerando resposta..."} (${d.chars || 0} caracteres)`);
            break;

        case "tool_streaming":
            updateLiveFocusBar(agentPrefix, {
                category: "EXECUTING",
                categoryLabel: "Preparando",
                icon: "🛠️",
                detail: `Preparando chamada ${d.toolName || "tool"}...`
            });
            break;

        case "content_delta":
            appendAssistantDelta(agentPrefix, d.delta || "");
            break;

        case "assistant_done":
            clearGenerationProgress();
            finalizeAssistantMessage(agentPrefix, d.content || "", isReplay);
            break;

        case "tool_started":
            flushActiveTypewriter();
            clearGenerationProgress();
            createOrUpdateToolCard(ev.agentName, d.toolCallId, d.toolName, d.arguments, d, null);
            break;

        case "tool_finished":
            createOrUpdateToolCard(ev.agentName, d.toolCallId, d.toolName, null, null, d);
            break;

        case "plan_updated":
            renderPlan(d.steps || []);
            break;

        case "goal_updated":
            state.activeGoalState = d.goalState || null;
            updateResumeGoalButton(els.sessionStatusPill.textContent);
            break;

        case "goal_rollback":
            appendNotice("warn", `↩️ Rollback automático do marco "${d.milestoneTitle}" para o commit ${d.commitHash}: ${d.reason}`);
            break;

        case "approval_required":
            appendApprovalCard(d);
            break;

        case "approval_resolved":
            markApprovalResolved(d);
            break;

        case "subagent_started":
            state.subagents.set(ev.agentName, { role: d.role, task: d.task, done: false });
            renderSubagents();
            appendNotice("info", `Subagente ${ev.agentName} (${d.role}) iniciado: ${d.task}`);
            break;

        case "subagent_finished":
            if (state.subagents.has(ev.agentName)) {
                const entry = state.subagents.get(ev.agentName);
                entry.done = true;
                renderSubagents();
            }
            appendNotice("info", `Subagente ${ev.agentName} concluiu.`);
            break;

        case "token_usage":
            updateTokenMeter(d.promptTokens || 0, d.contextWindowTokens || 32768);
            break;

        case "context_compacted":
            appendNotice("info", `Contexto compactado: ${d.beforeTokens} → ${d.afterTokens} tokens (${d.removedMessages} mensagens resumidas).`);
            break;

        case "circuit_breaker":
            appendNotice("warn", `${agentPrefix}Circuit Breaker: ${d.message}`);
            break;

        case "run_cancelled":
            resetStreamingBuffers();
            hideLiveFocusBar();
            appendNotice("warn", d.message || "Execução cancelada.");
            break;

        case "run_error":
            resetStreamingBuffers();
            hideLiveFocusBar();
            appendNotice("error", "Erro na execução: " + (d.message || "desconhecido"));
            break;

        case "run_finished":
            resetStreamingBuffers();
            hideLiveFocusBar();
            if (!isReplay) loadSessions();
            break;
    }

    if (!isReplay) {
        scrollToBottom();
    }
}

function resetStreamingBuffers() {
    flushActiveTypewriter();
    clearGenerationProgress();
    hideLiveFocusBar();
    state.streamingAssistantNode = null;
    state.streamingAssistantText = "";
    state.streamingReasoningNode = null;
    state.streamingReasoningText = "";
}

function flushActiveTypewriter() {
    if (!state.activeTypewriter) return;
    const { timerId, bodyEl, fullText } = state.activeTypewriter;
    clearInterval(timerId);
    state.activeTypewriter = null;
    bodyEl.innerHTML = renderMarkdown(fullText);
    wireCopyButtons(bodyEl);
}

function updateWorkspaceButtonLabel(path) {
    const clean = (path || "").replace(/[\\/]+$/, "");
    if (!clean) {
        els.workspaceDisplayName.textContent = "Nenhum";
        els.workspaceDisplayBadge.title = "Nenhum workspace selecionado";
        return;
    }
    const parts = clean.split(/[\\/]/).filter(Boolean);
    const shortName = parts.length > 0 ? parts[parts.length - 1] : clean;
    els.workspaceDisplayName.textContent = shortName;
    els.workspaceDisplayBadge.title = path;
}

function updateGitHubWorkspaceButtons(remoteUrl) {
    const hasRemote = !!remoteUrl;
    els.workspaceGitHubLink.classList.toggle("hidden", !hasRemote);
    els.pushGitHubBtn.classList.toggle("hidden", !hasRemote);
    if (hasRemote) {
        els.workspaceGitHubLink.href = remoteUrl;
        els.workspaceGitHubLink.title = `Abrir ${remoteUrl}`;
    }
}

function categoryCssClass(category) {
    return "cat-" + String(category || "executing").toLowerCase();
}

function updateLiveFocusBar(agentPrefix, d) {
    if (!state.focusStartTime) {
        state.focusStartTime = Date.now();
        if (state.focusTimerId) clearInterval(state.focusTimerId);
        state.focusTimerId = setInterval(refreshFocusElapsed, 1000);
    }

    const catClass = categoryCssClass(d.category);
    els.focusCategoryBadge.className = `tool-category-pill ${catClass}`;
    els.focusCategoryBadge.textContent = `${d.icon || "⚙️"} ${d.categoryLabel || d.category || "Operação"}`;
    els.focusDetailText.textContent = `${agentPrefix}${d.detail || "Processando..."}`;
    els.focusIterationText.textContent = `${d.iteration || 1}/${d.maxIterations || 25}`;
    refreshFocusElapsed();
    els.liveFocusBar.classList.remove("hidden");
}

function refreshFocusElapsed() {
    if (!state.focusStartTime) {
        els.focusElapsedText.textContent = "0s";
        return;
    }
    const secs = Math.max(0, Math.floor((Date.now() - state.focusStartTime) / 1000));
    els.focusElapsedText.textContent = secs >= 60
        ? `${Math.floor(secs / 60)}m ${secs % 60}s`
        : `${secs}s`;
}

function hideLiveFocusBar() {
    if (state.focusTimerId) {
        clearInterval(state.focusTimerId);
        state.focusTimerId = null;
    }
    state.focusStartTime = null;
    els.liveFocusBar.classList.add("hidden");
}

async function openFolderPicker(mode = "workspace") {
    state.folderPickerMode = mode;
    els.folderModalError.classList.add("hidden");
    els.newFolderNameInput.value = "";
    const startPath = mode === "project-parent"
        ? (els.projectParentInput.value.trim() || state.projectsRoot || "")
        : (state.currentWorkspacePath || "");
    els.folderModal.classList.remove("hidden");
    await loadDirectoryList(startPath);
}

function closeFolderPicker() {
    els.folderModal.classList.add("hidden");
}

async function loadDirectoryList(path) {
    els.folderModalError.classList.add("hidden");
    try {
        const query = path ? `?path=${encodeURIComponent(path)}` : "";
        const data = await api(`/api/system/fs/list${query}`);
        state.folderBrowserPath = data.currentPath || "";
        state.folderBrowserParent = data.parentPath || null;

        els.folderCurrentPath.textContent = state.folderBrowserPath;
        els.folderCurrentPath.title = state.folderBrowserPath;
        els.folderUpBtn.disabled = !state.folderBrowserParent;

        els.folderRoots.innerHTML = "";
        for (const root of data.roots || []) {
            const chip = document.createElement("button");
            chip.type = "button";
            chip.className = "folder-root-chip";
            chip.textContent = root;
            chip.addEventListener("click", () => loadDirectoryList(root));
            els.folderRoots.appendChild(chip);
        }

        els.folderList.innerHTML = "";
        const dirs = data.directories || [];
        if (dirs.length === 0) {
            els.folderList.innerHTML = `<div class="empty-hint" style="padding: 8px;">Nenhuma subpasta visível aqui.</div>`;
        } else {
            for (const dir of dirs) {
                const row = document.createElement("div");
                row.className = "folder-row";
                row.innerHTML = `<span>📁</span><span>${escapeHtml(dir.name)}</span>`;
                row.addEventListener("click", () => loadDirectoryList(dir.path));
                els.folderList.appendChild(row);
            }
        }
    } catch (err) {
        els.folderModalError.textContent = "Erro ao listar pastas: " + err.message;
        els.folderModalError.classList.remove("hidden");
    }
}

async function createNewFolder() {
    const name = els.newFolderNameInput.value.trim();
    if (!name || !state.folderBrowserPath) return;
    els.folderModalError.classList.add("hidden");
    try {
        const res = await api("/api/system/fs/mkdir", {
            method: "POST",
            body: JSON.stringify({ parentPath: state.folderBrowserPath, name })
        });
        els.newFolderNameInput.value = "";
        await loadDirectoryList(res.path);
    } catch (err) {
        els.folderModalError.textContent = err.message;
        els.folderModalError.classList.remove("hidden");
    }
}

async function confirmSelectedFolder() {
    if (!state.folderBrowserPath) return;
    const selected = state.folderBrowserPath;
    closeFolderPicker();
    if (state.folderPickerMode === "project-parent") {
        els.projectParentInput.value = selected;
        updateProjectPathPreview();
        return;
    }
    state.currentWorkspacePath = selected;
    updateWorkspaceButtonLabel(state.currentWorkspacePath);
    await patchActiveSession({ workspacePath: state.currentWorkspacePath });
}

/* ---------- New Project Modal ---------- */

async function openNewProjectModal() {
    els.newProjectError.classList.add("hidden");
    els.projectNameInput.value = "";
    els.projectDescInput.value = "";
    els.projectInitGit.checked = true;

    try {
        const defaults = await api("/api/projects/defaults");
        if (defaults.projectsRoot) {
            state.projectsRoot = defaults.projectsRoot;
        }
        if (defaults.github) {
            applyGitHubStatus(defaults.github);
        }
        els.projectGithubVisibility.value = defaults.github?.defaultPrivate === false ? "public" : "private";
    } catch {
        // Fallback to cached state.
    }

    if (!els.projectParentInput.value.trim()) {
        els.projectParentInput.value = state.projectsRoot || "";
    }
    syncNewProjectGithubPanel();
    updateProjectPathPreview();
    els.newProjectModal.classList.remove("hidden");
    els.projectNameInput.focus();
}

function closeNewProjectModal() {
    els.newProjectModal.classList.add("hidden");
}

function syncNewProjectGithubPanel() {
    const connected = !!state.githubStatus?.connected;
    els.projectGithubConnectedPanel.classList.toggle("hidden", !connected);
    els.projectGithubDisconnectedPanel.classList.toggle("hidden", connected);
    if (connected) {
        els.projectGithubUser.textContent = state.githubStatus.username
            ? `@${state.githubStatus.username}`
            : "conta conectada";
    }
}

function updateProjectPathPreview() {
    const parent = els.projectParentInput.value.trim().replace(/[\\/]+$/, "");
    const name = els.projectNameInput.value.trim();
    if (!parent && !name) {
        els.projectFullPathPreview.textContent = "Caminho: —";
        return;
    }
    const sep = parent.includes("\\") ? "\\" : "/";
    els.projectFullPathPreview.textContent = name ? `Caminho: ${parent}${sep}${name}` : `Caminho: ${parent}${sep}<nome>`;
}

async function submitNewProject() {
    const name = els.projectNameInput.value.trim();
    const parentPath = els.projectParentInput.value.trim();
    const description = els.projectDescInput.value.trim();
    const initGit = els.projectInitGit.checked;
    const createGithubRepo = !!state.githubStatus?.connected && els.projectCreateGithub.checked;
    const privateRepo = els.projectGithubVisibility.value !== "public";

    els.newProjectError.classList.add("hidden");
    if (!name) {
        els.newProjectError.textContent = "Informe o nome do projeto.";
        els.newProjectError.classList.remove("hidden");
        return;
    }

    els.confirmNewProjectBtn.disabled = true;
    const originalText = els.confirmNewProjectBtn.textContent;
    els.confirmNewProjectBtn.textContent = createGithubRepo ? "Criando projeto + GitHub..." : "Criando projeto...";

    try {
        const res = await api("/api/projects", {
            method: "POST",
            body: JSON.stringify({
                name,
                parentPath,
                description,
                initGit,
                createGithubRepo,
                privateRepo,
                createSession: true,
                model: els.modelSelect.value || "",
                plannerModel: els.plannerModelSelect.value || "",
                mode: els.modeSelect.value || "PLAN_AND_EXECUTE"
            })
        });

        const project = res.project;
        state.projectsRoot = parentPath || state.projectsRoot;
        closeNewProjectModal();

        await loadSessions();
        if (res.session?.id) {
            await selectSession(res.session.id);
        }

        if (project.githubCreated && project.pushed) {
            appendNotice("info", `✅ Projeto "${project.name}" criado, Git iniciado e enviado para ${project.githubRepoUrl}`);
        } else if (project.githubCreated) {
            appendNotice("warn", `⚠️ ${project.warning || "Projeto criado e repositório criado no GitHub, mas o push falhou."}`);
        } else if (project.warning) {
            appendNotice("warn", `⚠️ ${project.warning}`);
        } else {
            appendNotice("info", `✅ Projeto "${project.name}" criado em ${project.workspacePath}${project.gitInitialized ? " (Git inicializado na branch main)." : "."}`);
        }
    } catch (err) {
        els.newProjectError.textContent = err.message;
        els.newProjectError.classList.remove("hidden");
    } finally {
        els.confirmNewProjectBtn.disabled = false;
        els.confirmNewProjectBtn.textContent = originalText;
    }
}

/* ---------- GitHub Account Modal ---------- */

async function openGitHubModal(returnToNewProject = false) {
    state.returnToNewProjectAfterGithub = returnToNewProject;
    els.githubModalError.classList.add("hidden");
    els.githubTokenInput.value = "";
    await loadGitHubStatus();
    renderGitHubModalState();
    els.githubModal.classList.remove("hidden");
    if (!state.githubStatus?.connected) {
        els.githubTokenInput.focus();
    }
}

function closeGitHubModal() {
    els.githubModal.classList.add("hidden");
    if (state.returnToNewProjectAfterGithub) {
        state.returnToNewProjectAfterGithub = false;
        els.newProjectModal.classList.remove("hidden");
        syncNewProjectGithubPanel();
    }
}

function renderGitHubModalState() {
    const connected = !!state.githubStatus?.connected;
    els.githubConnectedView.classList.toggle("hidden", !connected);
    els.githubDisconnectedView.classList.toggle("hidden", connected);
    els.confirmGithubConnectBtn.classList.toggle("hidden", connected);

    if (connected) {
        const user = state.githubStatus.username || "conta conectada";
        els.githubConnectedName.textContent = state.githubStatus.displayName || user;
        els.githubConnectedLink.textContent = state.githubStatus.username ? `@${user}` : "Perfil";
        els.githubConnectedLink.href = state.githubStatus.profileUrl || "https://github.com";
        els.githubMaskedToken.textContent = state.githubStatus.maskedToken || "****";
        els.githubTokenSourceHint.innerHTML = state.githubStatus.source === "env"
            ? "Usando variável de ambiente <code>GITHUB_TOKEN</code>."
            : "Armazenado localmente em <code>data/settings.json</code> (ignorado no Git).";
        els.disconnectGithubBtn.classList.toggle("hidden", state.githubStatus.source === "env");
    }
}

async function connectGitHub() {
    const token = els.githubTokenInput.value.trim();
    els.githubModalError.classList.add("hidden");
    if (!token) {
        els.githubModalError.textContent = "Cole seu Personal Access Token do GitHub.";
        els.githubModalError.classList.remove("hidden");
        return;
    }

    els.confirmGithubConnectBtn.disabled = true;
    els.confirmGithubConnectBtn.textContent = "Validando...";
    try {
        const status = await api("/api/github/connect", {
            method: "POST",
            body: JSON.stringify({ token })
        });
        applyGitHubStatus(status);
        els.githubTokenInput.value = "";
        renderGitHubModalState();
        if (state.returnToNewProjectAfterGithub) {
            closeGitHubModal();
        }
    } catch (err) {
        els.githubModalError.textContent = err.message;
        els.githubModalError.classList.remove("hidden");
    } finally {
        els.confirmGithubConnectBtn.disabled = false;
        els.confirmGithubConnectBtn.textContent = "Validar e Conectar";
    }
}

async function disconnectGitHub() {
    els.githubModalError.classList.add("hidden");
    try {
        await api("/api/github/disconnect", { method: "DELETE" });
        await loadGitHubStatus();
        renderGitHubModalState();
    } catch (err) {
        els.githubModalError.textContent = err.message;
        els.githubModalError.classList.remove("hidden");
    }
}

async function pushActiveWorkspace() {
    if (!state.currentWorkspacePath) return;
    els.pushGitHubBtn.disabled = true;
    const prev = els.pushGitHubBtn.textContent;
    els.pushGitHubBtn.textContent = "Enviando...";
    try {
        const res = await api("/api/projects/push", {
            method: "POST",
            body: JSON.stringify({ workspacePath: state.currentWorkspacePath })
        });
        if (res.success) {
            appendNotice("info", `⬆ Push concluído em origin/${res.branch}: ${res.message}`);
        } else {
            appendNotice("error", `Falha no push: ${res.message}`);
        }
    } catch (err) {
        appendNotice("error", "Erro ao executar push: " + err.message);
    } finally {
        els.pushGitHubBtn.disabled = false;
        els.pushGitHubBtn.textContent = prev;
    }
}

function updateGenerationProgress(text) {
    if (!state.generationProgressNode) {
        const div = document.createElement("div");
        div.className = "generation-progress";
        els.timeline.appendChild(div);
        state.generationProgressNode = div;
    }
    state.generationProgressNode.textContent = text;
}

function clearGenerationProgress() {
    if (state.generationProgressNode) {
        state.generationProgressNode.remove();
        state.generationProgressNode = null;
    }
}

function appendMessageCard(kind, roleLabel, content, rawTextOnly) {
    const card = document.createElement("div");
    card.className = `msg-card msg-${kind}`;

    const roleEl = document.createElement("div");
    roleEl.className = "msg-role";
    roleEl.textContent = roleLabel;

    const bodyEl = document.createElement("div");
    bodyEl.className = "md-body";
    if (rawTextOnly) {
        bodyEl.textContent = content;
    } else {
        bodyEl.innerHTML = renderMarkdown(content);
        wireCopyButtons(bodyEl);
    }

    card.appendChild(roleEl);
    card.appendChild(bodyEl);
    els.timeline.appendChild(card);
    return bodyEl;
}

function appendReasoningDelta(prefix, delta) {
    if (!state.streamingReasoningNode) {
        const details = document.createElement("details");
        details.className = "card-details";
        details.open = true;
        details.innerHTML = `<summary><span>🧠 ${escapeHtml(prefix)}Raciocínio</span><span class="tool-badge running">pensando</span></summary><div class="card-body"><pre class="reasoning-text"></pre></div>`;
        els.timeline.appendChild(details);
        state.streamingReasoningNode = details;
        state.streamingReasoningText = "";
    }
    state.streamingReasoningText += delta;
    state.streamingReasoningNode.querySelector(".reasoning-text").textContent = state.streamingReasoningText;
}

function finalizeReasoning(prefix, fullReasoning) {
    if (state.streamingReasoningNode) {
        state.streamingReasoningNode.querySelector(".reasoning-text").textContent = fullReasoning || state.streamingReasoningText;
        const badge = state.streamingReasoningNode.querySelector(".tool-badge");
        badge.className = "tool-badge ok";
        badge.textContent = "concluído";
        state.streamingReasoningNode.open = false;
        state.streamingReasoningNode = null;
        state.streamingReasoningText = "";
    } else if (fullReasoning) {
        const details = document.createElement("details");
        details.className = "card-details";
        details.innerHTML = `<summary><span>🧠 ${escapeHtml(prefix)}Raciocínio</span><span class="tool-badge ok">concluído</span></summary><div class="card-body"><pre class="reasoning-text">${escapeHtml(fullReasoning)}</pre></div>`;
        els.timeline.appendChild(details);
    }
}

function appendAssistantDelta(prefix, delta) {
    if (!state.streamingAssistantNode) {
        state.streamingAssistantText = "";
        state.streamingAssistantNode = appendMessageCard("assistant", `${prefix}DevBuddy`, "", true);
    }
    state.streamingAssistantText += delta;
    state.streamingAssistantNode.textContent = state.streamingAssistantText;
}

function finalizeAssistantMessage(prefix, fullContent, isReplay) {
    flushActiveTypewriter();
    const text = fullContent || state.streamingAssistantText;
    if (state.streamingAssistantNode) {
        state.streamingAssistantNode.innerHTML = renderMarkdown(text);
        wireCopyButtons(state.streamingAssistantNode);
        state.streamingAssistantNode = null;
        state.streamingAssistantText = "";
        return;
    }
    if (!text) return;

    if (isReplay) {
        appendMessageCard("assistant", `${prefix}DevBuddy`, text, false);
        return;
    }

    const bodyEl = appendMessageCard("assistant", `${prefix}DevBuddy`, "", true);
    const step = Math.max(4, Math.ceil(text.length / 110));
    let pos = 0;

    const timerId = setInterval(() => {
        pos = Math.min(text.length, pos + step);
        if (pos >= text.length) {
            flushActiveTypewriter();
            scrollToBottom();
            return;
        }
        bodyEl.innerHTML = `${escapeHtml(text.slice(0, pos)).replace(/\n/g, "<br>")}<span class="typing-cursor">▍</span>`;
        scrollToBottom();
    }, 18);

    state.activeTypewriter = { timerId, bodyEl, fullText: text };
}

function formatDuration(ms) {
    if (ms === null || ms === undefined) return "";
    if (ms < 1000) return `${ms} ms`;
    return `${(ms / 1000).toFixed(1)} s`;
}

function createOrUpdateToolCard(agentName, toolCallId, toolName, rawArgs, startedData, finishedData) {
    const key = `${agentName || "main"}:${toolCallId}`;
    let details = state.toolCardsById.get(key);
    const prefix = agentName && agentName !== "main" ? `[${agentName}] ` : "";
    const activeData = finishedData || startedData || {};

    if (!details) {
        details = document.createElement("details");
        details.className = "card-details";
        details.innerHTML = `
            <summary>
                <div class="tool-summary-wrap">
                    <span class="tool-category-pill cat-executing">⚙️ Execução</span>
                    <span class="tool-summary-text">${escapeHtml(prefix + (toolName || "tool"))}</span>
                    <span class="tool-name-subtle">${escapeHtml(toolName || "tool")}</span>
                </div>
                <div class="tool-right-meta">
                    <span class="tool-duration"></span>
                    <span class="tool-badge running">executando</span>
                </div>
            </summary>
            <div class="card-body">
                <div><strong>Argumentos:</strong></div>
                <pre class="mono-box tool-args"></pre>
                <div class="tool-result-area"></div>
            </div>`;
        els.timeline.appendChild(details);
        state.toolCardsById.set(key, details);
    }

    if (activeData.category) {
        const pill = details.querySelector(".tool-category-pill");
        pill.className = `tool-category-pill ${categoryCssClass(activeData.category)}`;
        pill.textContent = `${activeData.icon || "⚙️"} ${activeData.categoryLabel || activeData.category}`;
    }
    if (activeData.summary) {
        details.querySelector(".tool-summary-text").textContent = `${prefix}${activeData.summary}`;
    }

    if (rawArgs !== null && rawArgs !== undefined) {
        details.querySelector(".tool-args").textContent = prettyJson(rawArgs);
    }

    if (finishedData) {
        const badge = details.querySelector(".tool-badge");
        badge.className = "tool-badge " + (finishedData.success ? "ok" : "error");
        badge.textContent = finishedData.success ? "ok" : "erro";

        if (finishedData.durationMs !== undefined && finishedData.durationMs !== null) {
            details.querySelector(".tool-duration").textContent = formatDuration(finishedData.durationMs);
        }

        const resultArea = details.querySelector(".tool-result-area");
        resultArea.innerHTML = "";

        if (finishedData.output) {
            const label = document.createElement("div");
            label.innerHTML = "<strong>Saída:</strong>";
            const outPre = document.createElement("pre");
            outPre.className = "mono-box";
            outPre.textContent = finishedData.output;
            resultArea.appendChild(label);
            resultArea.appendChild(outPre);
        }

        if (finishedData.diff) {
            const diffLabel = document.createElement("div");
            diffLabel.innerHTML = "<strong>Diff:</strong>";
            const diffBox = document.createElement("div");
            diffBox.className = "diff-box";
            for (const line of finishedData.diff.split("\n")) {
                const lineDiv = document.createElement("div");
                lineDiv.className = "diff-line";
                if (line.startsWith("+") && !line.startsWith("+++")) lineDiv.classList.add("add");
                else if (line.startsWith("-") && !line.startsWith("---")) lineDiv.classList.add("del");
                else if (line.startsWith("@@")) lineDiv.classList.add("hunk");
                lineDiv.textContent = line;
                diffBox.appendChild(lineDiv);
            }
            resultArea.appendChild(diffLabel);
            resultArea.appendChild(diffBox);
            details.open = true;
        } else if (!finishedData.success) {
            details.open = true;
        }
    }
}

function appendApprovalCard(d) {
    const card = document.createElement("div");
    card.className = "approval-card";
    card.dataset.approvalId = d.approvalId;
    card.innerHTML = `
        <div class="approval-title">⚠️ Aprovação necessária: <code>${escapeHtml(d.toolName)}</code></div>
        <div>${escapeHtml(d.description || "")}</div>
        <pre class="mono-box">${escapeHtml(prettyJson(d.arguments || "{}"))}</pre>
        <div class="approval-actions">
            <button class="btn btn-success btn-approve">Aprovar</button>
            <button class="btn btn-danger btn-reject">Rejeitar</button>
            <input type="text" class="approval-reason" placeholder="Motivo opcional se rejeitar...">
        </div>`;

    const approveBtn = card.querySelector(".btn-approve");
    const rejectBtn = card.querySelector(".btn-reject");
    const reasonInput = card.querySelector(".approval-reason");

    const submitDecision = async (approved) => {
        approveBtn.disabled = true;
        rejectBtn.disabled = true;
        await api(`/api/sessions/${state.activeSessionId}/approvals/${d.approvalId}`, {
            method: "POST",
            body: JSON.stringify({ approved, reason: reasonInput.value })
        });
    };

    approveBtn.addEventListener("click", () => submitDecision(true));
    rejectBtn.addEventListener("click", () => submitDecision(false));
    els.timeline.appendChild(card);
}

function markApprovalResolved(d) {
    const card = els.timeline.querySelector(`.approval-card[data-approval-id="${d.approvalId}"]`);
    if (!card) return;
    const actions = card.querySelector(".approval-actions");
    if (actions) {
        actions.innerHTML = d.approved
            ? `<span class="tool-badge ok">Aprovado pelo usuário</span>`
            : `<span class="tool-badge error">Rejeitado${d.reason ? ": " + escapeHtml(d.reason) : ""}</span>`;
    }
}

function appendNotice(level, text) {
    const div = document.createElement("div");
    div.className = `notice-card ${level}`;
    div.textContent = text;
    els.timeline.appendChild(div);
}

function prettyJson(raw) {
    try {
        return JSON.stringify(JSON.parse(raw), null, 2);
    } catch {
        return raw || "";
    }
}

function scrollToBottom() {
    els.timeline.scrollTop = els.timeline.scrollHeight;
}

function escapeHtml(str) {
    return String(str ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;");
}

/**
 * Lightweight offline Markdown renderer with safe HTML escaping and copyable code blocks.
 */
function renderMarkdown(markdown) {
    const text = String(markdown ?? "");
    const parts = text.split(/```([a-zA-Z0-9_-]*)\n([\s\S]*?)```/g);
    let html = "";

    for (let i = 0; i < parts.length; i += 3) {
        const prose = parts[i];
        if (prose) {
            html += renderProse(prose);
        }
        if (i + 2 < parts.length) {
            const lang = escapeHtml(parts[i + 1] || "code");
            const code = escapeHtml(parts[i + 2]);
            html += `
                <div class="code-block-wrap">
                    <div class="code-block-head">
                        <span>${lang}</span>
                        <button type="button" class="code-copy-btn">Copiar</button>
                    </div>
                    <pre><code>${code}</code></pre>
                </div>`;
        }
    }
    return html;
}

function renderProse(prose) {
    const lines = prose.split("\n");
    let out = "";
    let inList = false;

    for (const rawLine of lines) {
        const escaped = escapeHtml(rawLine);
        if (/^###\s+/.test(escaped)) {
            if (inList) { out += "</ul>"; inList = false; }
            out += `<h3>${formatInline(escaped.replace(/^###\s+/, ""))}</h3>`;
        } else if (/^##\s+/.test(escaped)) {
            if (inList) { out += "</ul>"; inList = false; }
            out += `<h2>${formatInline(escaped.replace(/^##\s+/, ""))}</h2>`;
        } else if (/^#\s+/.test(escaped)) {
            if (inList) { out += "</ul>"; inList = false; }
            out += `<h1>${formatInline(escaped.replace(/^#\s+/, ""))}</h1>`;
        } else if (/^\s*[-*]\s+/.test(escaped)) {
            if (!inList) { out += "<ul>"; inList = true; }
            out += `<li>${formatInline(escaped.replace(/^\s*[-*]\s+/, ""))}</li>`;
        } else if (escaped.trim() === "") {
            if (inList) { out += "</ul>"; inList = false; }
        } else {
            if (inList) { out += "</ul>"; inList = false; }
            out += `<p>${formatInline(escaped)}</p>`;
        }
    }
    if (inList) out += "</ul>";
    return out;
}

function formatInline(line) {
    return line
        .replace(/`([^`]+)`/g, "<code>$1</code>")
        .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>")
        .replace(/\*([^*]+)\*/g, "<em>$1</em>");
}

function wireCopyButtons(container) {
    for (const btn of container.querySelectorAll(".code-copy-btn")) {
        btn.addEventListener("click", async () => {
            const code = btn.closest(".code-block-wrap")?.querySelector("code")?.textContent || "";
            try {
                await navigator.clipboard.writeText(code);
                btn.textContent = "Copiado!";
                setTimeout(() => { btn.textContent = "Copiar"; }, 1500);
            } catch {
                btn.textContent = "Erro";
            }
        });
    }
}

init();
