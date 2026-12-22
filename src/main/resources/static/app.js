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
    githubAuthMode: "oauth",
    githubPollTimerId: null,
    githubDeviceCode: null,
    focusStartTime: null,
    focusTimerId: null,
    pendingImages: [],
    contextWindowTokens: 131072,
    compactThresholdRatio: 0.75,
    maxOutputTokens: 8192,
    maxIterationsPerMilestone: 0,
    maxAttemptsPerMilestone: 3,
    orchestratorCheckInInterval: 0,
    reviewOnlyAtEnd: true,
    userInteractionTimeoutSeconds: 30,
    interactionTimers: new Map(),
    activeSkillDiscovery: null,
    lastPromptTokens: 0,
    inferenceStats: {
        orchestratorInferences: 0,
        reviewerInferences: 0,
        coderInferences: 0,
        orchestratorTokens: 0,
        reviewerTokens: 0,
        coderTokens: 0
    },
    inferenceHistory: [],
    availableSkills: [],
    usedSkillIds: new Set(),
    toolCardsById: new Map(),
    subagents: new Map(),
    autoScrollPinned: true,
    hasUnreadBelow: false,
    lastTimelineScrollTop: 0
};

const els = {
    llmStatusBadge: document.getElementById("llmStatusBadge"),
    llmStatusText: document.getElementById("llmStatusText"),
    refreshStatusBtn: document.getElementById("refreshStatusBtn"),
    githubConnectBtn: document.getElementById("githubConnectBtn"),
    githubStatusText: document.getElementById("githubStatusText"),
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
    contextMeterBtn: document.getElementById("contextMeterBtn"),
    contextSettingsModal: document.getElementById("contextSettingsModal"),
    closeContextSettingsBtn: document.getElementById("closeContextSettingsBtn"),
    cancelContextSettingsBtn: document.getElementById("cancelContextSettingsBtn"),
    saveContextSettingsBtn: document.getElementById("saveContextSettingsBtn"),
    contextPresets: document.getElementById("contextPresets"),
    contextWindowInput: document.getElementById("contextWindowInput"),
    compactRatioSelect: document.getElementById("compactRatioSelect"),
    maxOutputTokensInput: document.getElementById("maxOutputTokensInput"),
    iterationPresets: document.getElementById("iterationPresets"),
    maxIterationsMilestoneInput: document.getElementById("maxIterationsMilestoneInput"),
    orchestratorCheckInSelect: document.getElementById("orchestratorCheckInSelect"),
    maxAttemptsMilestoneInput: document.getElementById("maxAttemptsMilestoneInput"),
    reviewScopeSelect: document.getElementById("reviewScopeSelect"),
    interactionTimeoutPresets: document.getElementById("interactionTimeoutPresets"),
    userInteractionTimeoutInput: document.getElementById("userInteractionTimeoutInput"),
    contextSettingsError: document.getElementById("contextSettingsError"),
    newSessionBtn: document.getElementById("newSessionBtn"),
    sidebarNewProjectBtn: document.getElementById("sidebarNewProjectBtn"),
    sessionList: document.getElementById("sessionList"),
    sessionStatusPill: document.getElementById("sessionStatusPill"),
    openSpecDocsBtn: document.getElementById("openSpecDocsBtn"),
    planProgressBadge: document.getElementById("planProgressBadge"),
    planList: document.getElementById("planList"),
    resumeGoalBtn: document.getElementById("resumeGoalBtn"),
    specDocsModal: document.getElementById("specDocsModal"),
    specTargetPortBadge: document.getElementById("specTargetPortBadge"),
    closeSpecDocsBtn: document.getElementById("closeSpecDocsBtn"),
    closeSpecDocsFooterBtn: document.getElementById("closeSpecDocsFooterBtn"),
    tabSpecProjectBtn: document.getElementById("tabSpecProjectBtn"),
    tabSpecProductBtn: document.getElementById("tabSpecProductBtn"),
    tabSpecArchBtn: document.getElementById("tabSpecArchBtn"),
    tabSpecWireframeBtn: document.getElementById("tabSpecWireframeBtn"),
    tabSpecRequirementsBtn: document.getElementById("tabSpecRequirementsBtn"),
    tabSpecProjectPanel: document.getElementById("tabSpecProjectPanel"),
    tabSpecProductPanel: document.getElementById("tabSpecProductPanel"),
    tabSpecArchPanel: document.getElementById("tabSpecArchPanel"),
    tabSpecWireframePanel: document.getElementById("tabSpecWireframePanel"),
    tabSpecRequirementsPanel: document.getElementById("tabSpecRequirementsPanel"),
    projectSnapshotPreview: document.getElementById("projectSnapshotPreview"),
    projectContextTextarea: document.getElementById("projectContextTextarea"),
    saveProjectContextBtn: document.getElementById("saveProjectContextBtn"),
    projectContextSaveStatus: document.getElementById("projectContextSaveStatus"),
    inferenceTotalBadge: document.getElementById("inferenceTotalBadge"),
    orchestratorInferenceCount: document.getElementById("orchestratorInferenceCount"),
    orchestratorInferenceMeta: document.getElementById("orchestratorInferenceMeta"),
    reviewerInferenceCount: document.getElementById("reviewerInferenceCount"),
    reviewerInferenceMeta: document.getElementById("reviewerInferenceMeta"),
    coderInferenceCount: document.getElementById("coderInferenceCount"),
    coderInferenceMeta: document.getElementById("coderInferenceMeta"),
    orchestratorRatioBar: document.getElementById("orchestratorRatioBar"),
    reviewerRatioBar: document.getElementById("reviewerRatioBar"),
    coderRatioBar: document.getElementById("coderRatioBar"),
    inferenceHistoryList: document.getElementById("inferenceHistoryList"),
    skillsList: document.getElementById("skillsList"),
    skillsCountBadge: document.getElementById("skillsCountBadge"),
    subagentList: document.getElementById("subagentList"),
    timeline: document.getElementById("timeline"),
    scrollBottomBtn: document.getElementById("scrollBottomBtn"),
    promptInput: document.getElementById("promptInput"),
    compactBtn: document.getElementById("compactBtn"),
    stopBtn: document.getElementById("stopBtn"),
    sendBtn: document.getElementById("sendBtn"),
    composerCard: document.getElementById("composerCard"),
    attachImageBtn: document.getElementById("attachImageBtn"),
    imageFileInput: document.getElementById("imageFileInput"),
    imagePreviewStrip: document.getElementById("imagePreviewStrip"),
    imageLightbox: document.getElementById("imageLightbox"),
    lightboxImg: document.getElementById("lightboxImg"),
    closeLightboxBtn: document.getElementById("closeLightboxBtn"),
    skillDiscoveryModal: document.getElementById("skillDiscoveryModal"),
    closeSkillDiscoveryModalBtn: document.getElementById("closeSkillDiscoveryModalBtn"),
    skillDiscoveryTimerWrap: document.getElementById("skillDiscoveryTimerWrap"),
    skillDiscoveryCountdown: document.getElementById("skillDiscoveryCountdown"),
    pauseSkillDiscoveryTimerBtn: document.getElementById("pauseSkillDiscoveryTimerBtn"),
    skillDiscoveryQueriesHint: document.getElementById("skillDiscoveryQueriesHint"),
    skillDiscoverySelectAllBtn: document.getElementById("skillDiscoverySelectAllBtn"),
    skillDiscoveryClearAllBtn: document.getElementById("skillDiscoveryClearAllBtn"),
    skillDiscoveryList: document.getElementById("skillDiscoveryList"),
    skipSkillDiscoveryBtn: document.getElementById("skipSkillDiscoveryBtn"),
    confirmSkillDiscoveryBtn: document.getElementById("confirmSkillDiscoveryBtn"),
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
    newProjectFooter: document.getElementById("newProjectFooter"),
    tabNewProjectBtn: document.getElementById("tabNewProjectBtn"),
    tabOpenFolderBtn: document.getElementById("tabOpenFolderBtn"),
    tabNewProjectPanel: document.getElementById("tabNewProjectPanel"),
    tabOpenFolderPanel: document.getElementById("tabOpenFolderPanel"),
    openFolderFromProjectModalBtn: document.getElementById("openFolderFromProjectModalBtn"),
    projectNameInput: document.getElementById("projectNameInput"),
    projectParentInput: document.getElementById("projectParentInput"),
    browseProjectParentBtn: document.getElementById("browseProjectParentBtn"),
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
    startGithubOauthBtn: document.getElementById("startGithubOauthBtn"),
    confirmGithubConnectBtn: document.getElementById("confirmGithubConnectBtn"),
    tabGithubOauthBtn: document.getElementById("tabGithubOauthBtn"),
    tabGithubTokenBtn: document.getElementById("tabGithubTokenBtn"),
    tabGithubOauthPanel: document.getElementById("tabGithubOauthPanel"),
    tabGithubTokenPanel: document.getElementById("tabGithubTokenPanel"),
    githubOauthClientIdInput: document.getElementById("githubOauthClientIdInput"),
    githubDeviceCodePanel: document.getElementById("githubDeviceCodePanel"),
    githubUserCode: document.getElementById("githubUserCode"),
    copyGithubUserCodeBtn: document.getElementById("copyGithubUserCodeBtn"),
    githubDeviceVerifyLink: document.getElementById("githubDeviceVerifyLink"),
    githubDeviceStatus: document.getElementById("githubDeviceStatus"),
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
    syncTogglePills();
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
    if (els.openSpecDocsBtn) els.openSpecDocsBtn.addEventListener("click", () => openSpecDocsModal());
    if (els.closeSpecDocsBtn) els.closeSpecDocsBtn.addEventListener("click", closeSpecDocsModal);
    if (els.closeSpecDocsFooterBtn) els.closeSpecDocsFooterBtn.addEventListener("click", closeSpecDocsModal);
    if (els.tabSpecProjectBtn) els.tabSpecProjectBtn.addEventListener("click", () => setSpecDocsTab("project"));
    if (els.tabSpecProductBtn) els.tabSpecProductBtn.addEventListener("click", () => setSpecDocsTab("product"));
    if (els.tabSpecArchBtn) els.tabSpecArchBtn.addEventListener("click", () => setSpecDocsTab("arch"));
    if (els.tabSpecWireframeBtn) els.tabSpecWireframeBtn.addEventListener("click", () => setSpecDocsTab("wireframe"));
    if (els.tabSpecRequirementsBtn) els.tabSpecRequirementsBtn.addEventListener("click", () => setSpecDocsTab("requirements"));
    if (els.saveProjectContextBtn) els.saveProjectContextBtn.addEventListener("click", saveProjectContext);
    if (els.workspaceDisplayBadge) {
        const openProjectCtx = () => {
            if (state.activeSessionId && state.currentWorkspacePath) {
                openSpecDocsModal("project");
            }
        };
        els.workspaceDisplayBadge.addEventListener("click", openProjectCtx);
        els.workspaceDisplayBadge.addEventListener("keydown", (e) => {
            if (e.key === "Enter" || e.key === " ") {
                e.preventDefault();
                openProjectCtx();
            }
        });
    }
    if (els.specDocsModal) {
        els.specDocsModal.addEventListener("click", (e) => {
            if (e.target === els.specDocsModal) closeSpecDocsModal();
        });
    }

    els.promptInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter" && !e.shiftKey) {
            e.preventDefault();
            sendPrompt();
        }
    });
    els.promptInput.addEventListener("input", autoResizePromptInput);
    els.promptInput.addEventListener("paste", handlePromptPaste);

    els.attachImageBtn.addEventListener("click", () => els.imageFileInput.click());
    els.imageFileInput.addEventListener("change", (e) => {
        if (e.target.files?.length) {
            addImageFiles(e.target.files);
        }
        e.target.value = "";
    });

    els.composerCard.addEventListener("dragover", (e) => {
        if (e.dataTransfer?.types?.includes("Files")) {
            e.preventDefault();
            els.composerCard.classList.add("drag-over");
        }
    });
    els.composerCard.addEventListener("dragleave", (e) => {
        if (!els.composerCard.contains(e.relatedTarget)) {
            els.composerCard.classList.remove("drag-over");
        }
    });
    els.composerCard.addEventListener("drop", (e) => {
        els.composerCard.classList.remove("drag-over");
        if (e.dataTransfer?.files?.length) {
            const imageFiles = Array.from(e.dataTransfer.files).filter(f => f.type.startsWith("image/"));
            if (imageFiles.length > 0) {
                e.preventDefault();
                addImageFiles(imageFiles);
            }
        }
    });

    els.closeLightboxBtn.addEventListener("click", closeLightbox);
    els.imageLightbox.addEventListener("click", (e) => {
        if (e.target === els.imageLightbox) {
            closeLightbox();
        }
    });

    const syncSessionConfig = () => {
        syncTogglePills();
        const selectedModel = els.modelSelect.value || "";
        patchActiveSession({
            model: selectedModel,
            plannerModel: selectedModel,
            reviewerModel: selectedModel,
            workspacePath: state.currentWorkspacePath,
            mode: els.modeSelect.value,
            autoApproveWrites: els.autoApproveWrites.checked,
            autoApproveCommands: els.autoApproveCommands.checked,
            webAccessEnabled: els.webAccessEnabled.checked
        });
    };

    els.modelSelect.addEventListener("change", syncSessionConfig);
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
    if (els.sidebarNewProjectBtn) els.sidebarNewProjectBtn.addEventListener("click", openNewProjectModal);

    els.timeline.addEventListener("wheel", (e) => {
        if (e.deltaY < 0) {
            state.autoScrollPinned = false;
            updateScrollBottomButton();
        }
    }, { passive: true });
    els.timeline.addEventListener("scroll", updateScrollBottomButton);
    els.scrollBottomBtn.addEventListener("click", () => {
        state.autoScrollPinned = true;
        state.hasUnreadBelow = false;
        els.scrollBottomBtn.classList.remove("has-unread");
        els.scrollBottomBtn.title = "Ir para o final";
        els.timeline.scrollTo({ top: els.timeline.scrollHeight, behavior: "smooth" });
        state.lastTimelineScrollTop = els.timeline.scrollHeight;
        updateScrollBottomButton();
    });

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

    els.tabNewProjectBtn.addEventListener("click", () => setProjectModalTab("new"));
    els.tabOpenFolderBtn.addEventListener("click", () => setProjectModalTab("open"));
    els.openFolderFromProjectModalBtn.addEventListener("click", () => {
        closeNewProjectModal();
        openFolderPicker("workspace");
    });
    els.closeNewProjectModalBtn.addEventListener("click", closeNewProjectModal);
    els.cancelNewProjectBtn.addEventListener("click", closeNewProjectModal);
    els.confirmNewProjectBtn.addEventListener("click", submitNewProject);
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

    els.tabGithubOauthBtn.addEventListener("click", () => setGithubAuthTab("oauth"));
    els.tabGithubTokenBtn.addEventListener("click", () => setGithubAuthTab("token"));
    els.startGithubOauthBtn.addEventListener("click", startGithubDeviceFlow);
    els.copyGithubUserCodeBtn.addEventListener("click", copyGithubUserCode);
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
    els.githubOauthClientIdInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            startGithubDeviceFlow();
        }
    });
    els.githubModal.addEventListener("click", (e) => {
        if (e.target === els.githubModal) {
            closeGitHubModal();
        }
    });

    els.contextMeterBtn.addEventListener("click", openContextSettingsModal);
    els.closeContextSettingsBtn.addEventListener("click", closeContextSettingsModal);
    els.cancelContextSettingsBtn.addEventListener("click", closeContextSettingsModal);
    els.saveContextSettingsBtn.addEventListener("click", saveContextSettings);
    els.contextWindowInput.addEventListener("input", syncContextPresetChips);
    els.contextPresets.querySelectorAll(".preset-chip").forEach((chip) => {
        chip.addEventListener("click", () => {
            els.contextWindowInput.value = chip.dataset.ctx;
            syncContextPresetChips();
        });
    });
    if (els.maxIterationsMilestoneInput && els.iterationPresets) {
        els.maxIterationsMilestoneInput.addEventListener("input", syncIterationPresetChips);
        els.iterationPresets.querySelectorAll(".preset-chip").forEach((chip) => {
            chip.addEventListener("click", () => {
                els.maxIterationsMilestoneInput.value = chip.dataset.iter;
                syncIterationPresetChips();
            });
        });
    }
    if (els.userInteractionTimeoutInput && els.interactionTimeoutPresets) {
        els.userInteractionTimeoutInput.addEventListener("input", syncInteractionTimeoutPresetChips);
        els.interactionTimeoutPresets.querySelectorAll(".preset-chip").forEach((chip) => {
            chip.addEventListener("click", () => {
                els.userInteractionTimeoutInput.value = chip.dataset.hitl;
                syncInteractionTimeoutPresetChips();
            });
        });
    }
    els.contextSettingsModal.addEventListener("click", (e) => {
        if (e.target === els.contextSettingsModal) {
            closeContextSettingsModal();
        }
    });

    if (els.closeSkillDiscoveryModalBtn) {
        els.closeSkillDiscoveryModalBtn.addEventListener("click", closeSkillDiscoveryModal);
    }
    if (els.skillDiscoveryModal) {
        els.skillDiscoveryModal.addEventListener("click", (e) => {
            if (e.target === els.skillDiscoveryModal) {
                closeSkillDiscoveryModal();
            }
        });
    }
    if (els.pauseSkillDiscoveryTimerBtn) {
        els.pauseSkillDiscoveryTimerBtn.addEventListener("click", () => {
            state.activeSkillDiscovery?.pauseTimerOnce?.();
        });
    }
    if (els.skillDiscoverySelectAllBtn) {
        els.skillDiscoverySelectAllBtn.addEventListener("click", () => {
            state.activeSkillDiscovery?.pauseTimerOnce?.();
            els.skillDiscoveryList?.querySelectorAll("input[type='checkbox']").forEach((cb) => {
                cb.checked = true;
                cb.closest(".skill-discovery-item")?.classList.add("checked");
            });
            updateSkillDiscoveryConfirmBtn();
        });
    }
    if (els.skillDiscoveryClearAllBtn) {
        els.skillDiscoveryClearAllBtn.addEventListener("click", () => {
            state.activeSkillDiscovery?.pauseTimerOnce?.();
            els.skillDiscoveryList?.querySelectorAll("input[type='checkbox']").forEach((cb) => {
                cb.checked = false;
                cb.closest(".skill-discovery-item")?.classList.remove("checked");
            });
            updateSkillDiscoveryConfirmBtn();
        });
    }
    if (els.skipSkillDiscoveryBtn) {
        els.skipSkillDiscoveryBtn.addEventListener("click", () => {
            const active = state.activeSkillDiscovery;
            if (!active) return;
            closeSkillDiscoveryModal();
            active.submit?.("skip", "");
        });
    }
    if (els.confirmSkillDiscoveryBtn) {
        els.confirmSkillDiscoveryBtn.addEventListener("click", () => {
            const active = state.activeSkillDiscovery;
            if (!active) return;
            const selected = getSelectedSkillDiscoverySources();
            closeSkillDiscoveryModal();
            if (selected.length === 0) {
                active.submit?.("skip", "");
            } else {
                active.submit?.("install", JSON.stringify(selected));
            }
        });
    }

    document.addEventListener("keydown", (e) => {
        if (e.key === "Escape") {
            if (!els.imageLightbox.classList.contains("hidden")) {
                closeLightbox();
            } else if (els.skillDiscoveryModal && !els.skillDiscoveryModal.classList.contains("hidden")) {
                closeSkillDiscoveryModal();
            } else if (els.specDocsModal && !els.specDocsModal.classList.contains("hidden")) {
                closeSpecDocsModal();
            } else if (!els.folderModal.classList.contains("hidden")) {
                closeFolderPicker();
            } else if (!els.contextSettingsModal.classList.contains("hidden")) {
                closeContextSettingsModal();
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
        const runtime = status.runtimeName || "Ollama";
        if (status.llmOnline ?? status.lmStudioOnline) {
            els.llmStatusBadge.classList.remove("offline");
            els.llmStatusBadge.classList.add("online");
            const count = (status.models || []).length;
            els.llmStatusText.textContent = `${runtime} Online (${count} modelo${count === 1 ? "" : "s"})`;
        } else {
            els.llmStatusBadge.classList.remove("online");
            els.llmStatusBadge.classList.add("offline");
            els.llmStatusText.textContent = `${runtime} Offline`;
        }

        const currentSelection = els.modelSelect.value;
        els.modelSelect.innerHTML = `<option value="">(automático)</option>`;
        for (const m of status.models || []) {
            const opt = document.createElement("option");
            opt.value = m.id;
            opt.textContent = m.id;
            els.modelSelect.appendChild(opt);
        }
        const preferredDefault = status.workerModel || status.defaultModel || status.plannerModel || "";
        if (currentSelection) {
            ensureSelectOption(els.modelSelect, currentSelection);
            els.modelSelect.value = currentSelection;
        } else if (preferredDefault) {
            const match = (status.models || []).some((m) => m.id === preferredDefault);
            if (match) {
                els.modelSelect.value = preferredDefault;
            }
        }
        await loadSkillsCatalog();

        if (status.projectsRoot) {
            state.projectsRoot = status.projectsRoot;
        }
        if (status.contextWindowTokens) {
            state.contextWindowTokens = status.contextWindowTokens;
        }
        if (status.compactThresholdRatio) {
            state.compactThresholdRatio = status.compactThresholdRatio;
        }
        if (status.maxOutputTokens) {
            state.maxOutputTokens = status.maxOutputTokens;
        }
        if (status.maxIterationsPerMilestone !== undefined) {
            state.maxIterationsPerMilestone = status.maxIterationsPerMilestone;
        }
        if (status.maxAttemptsPerMilestone !== undefined) {
            state.maxAttemptsPerMilestone = status.maxAttemptsPerMilestone;
        }
        if (status.orchestratorCheckInInterval !== undefined) {
            state.orchestratorCheckInInterval = status.orchestratorCheckInInterval;
        }
        if (status.reviewOnlyAtEnd !== undefined) {
            state.reviewOnlyAtEnd = !!status.reviewOnlyAtEnd;
        }
        if (status.userInteractionTimeoutSeconds !== undefined) {
            state.userInteractionTimeoutSeconds = status.userInteractionTimeoutSeconds;
        }
        updateTokenMeter(state.lastPromptTokens, state.contextWindowTokens);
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
    const selectedModel = els.modelSelect.value || "";
    const created = await api("/api/sessions", {
        method: "POST",
        body: JSON.stringify({
            workspacePath: state.currentWorkspacePath || state.systemStatus?.defaultWorkspace || "",
            model: selectedModel,
            plannerModel: selectedModel,
            reviewerModel: selectedModel,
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
    state.usedSkillIds.clear();
    state.inferenceHistory = [];
    renderSubagents();
    renderSkillsPanel();
    renderSessionList();

    const data = await api(`/api/sessions/${id}`);
    state.activeGoalState = data.goalState || data.session?.goalState || null;
    applySessionSummary(data.session);
    updateSpecDocsButton();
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
    state.autoScrollPinned = true;
    state.hasUnreadBelow = false;
    scrollToBottom(true);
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
    const sessionModel = s.model || s.plannerModel || "";
    if (sessionModel) {
        ensureSelectOption(els.modelSelect, sessionModel);
        els.modelSelect.value = sessionModel;
    } else {
        els.modelSelect.value = "";
    }
    els.modeSelect.value = s.mode === "DIRECT" ? "DIRECT" : "AUTONOMOUS_GOAL";
    els.autoApproveWrites.checked = !!s.autoApproveWrites;
    els.autoApproveCommands.checked = !!s.autoApproveCommands;
    els.webAccessEnabled.checked = s.webAccessEnabled !== false;
    syncTogglePills();

    updateStatusUI(s.status || "IDLE");
    updateTokenMeter(s.lastPromptTokens || 0, s.contextWindowTokens || 131072);
    state.inferenceStats = {
        orchestratorInferences: Math.max(0, s.orchestratorInferences || 0),
        reviewerInferences: Math.max(0, s.reviewerInferences || 0),
        coderInferences: Math.max(0, s.coderInferences || 0),
        orchestratorTokens: Math.max(0, s.orchestratorTokens || 0),
        reviewerTokens: Math.max(0, s.reviewerTokens || 0),
        coderTokens: Math.max(0, s.coderTokens || 0)
    };
    renderInferencePanel();
    if (s.goalState !== undefined) {
        state.activeGoalState = s.goalState;
    }
    updateSpecDocsButton();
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
    els.stopBtn.classList.toggle("hidden", !busy);
    els.sendBtn.classList.toggle("hidden", busy);
    els.compactBtn.disabled = busy;
}

function updateTokenMeter(promptTokens, contextWindow) {
    state.lastPromptTokens = Math.max(0, promptTokens || 0);
    const maxCtx = Math.max(1, contextWindow || state.contextWindowTokens || 131072);
    state.contextWindowTokens = maxCtx;
    const pct = Math.min(100, Math.round((state.lastPromptTokens / maxCtx) * 100));
    els.tokenCountText.textContent = `${state.lastPromptTokens.toLocaleString("pt-BR")} / ${maxCtx.toLocaleString("pt-BR")}`;
    els.tokenProgressBar.style.width = `${pct}%`;
    els.tokenProgressBar.classList.remove("warn", "high");
    if (pct >= 80) {
        els.tokenProgressBar.classList.add("high");
    } else if (pct >= 60) {
        els.tokenProgressBar.classList.add("warn");
    }
}

/* ---------- Context Settings Modal ---------- */

async function openContextSettingsModal() {
    els.contextSettingsError.classList.add("hidden");
    try {
        const cfg = await api("/api/system/settings");
        state.contextWindowTokens = cfg.contextWindowTokens || state.contextWindowTokens;
        state.compactThresholdRatio = cfg.compactThresholdRatio || state.compactThresholdRatio;
        state.maxOutputTokens = cfg.maxOutputTokens || state.maxOutputTokens;
        if (cfg.maxIterationsPerMilestone !== undefined) {
            state.maxIterationsPerMilestone = cfg.maxIterationsPerMilestone;
        }
        if (cfg.maxAttemptsPerMilestone !== undefined) {
            state.maxAttemptsPerMilestone = cfg.maxAttemptsPerMilestone;
        }
        if (cfg.orchestratorCheckInInterval !== undefined) {
            state.orchestratorCheckInInterval = cfg.orchestratorCheckInInterval;
        }
        if (cfg.reviewOnlyAtEnd !== undefined) {
            state.reviewOnlyAtEnd = !!cfg.reviewOnlyAtEnd;
        }
        if (cfg.userInteractionTimeoutSeconds !== undefined) {
            state.userInteractionTimeoutSeconds = cfg.userInteractionTimeoutSeconds;
        }
    } catch {
        // Fallback to cached values.
    }
    els.contextWindowInput.value = state.contextWindowTokens;
    els.compactRatioSelect.value = String(state.compactThresholdRatio);
    if (!els.compactRatioSelect.value) {
        els.compactRatioSelect.value = "0.75";
    }
    els.maxOutputTokensInput.value = state.maxOutputTokens;
    if (els.maxIterationsMilestoneInput) {
        els.maxIterationsMilestoneInput.value = state.maxIterationsPerMilestone ?? 0;
    }
    if (els.maxAttemptsMilestoneInput) {
        els.maxAttemptsMilestoneInput.value = state.maxAttemptsPerMilestone ?? 3;
    }
    if (els.orchestratorCheckInSelect) {
        els.orchestratorCheckInSelect.value = String(state.orchestratorCheckInInterval ?? 0);
        if (!els.orchestratorCheckInSelect.value) {
            els.orchestratorCheckInSelect.value = "0";
        }
    }
    if (els.reviewScopeSelect) {
        els.reviewScopeSelect.value = state.reviewOnlyAtEnd !== false ? "true" : "false";
    }
    if (els.userInteractionTimeoutInput) {
        els.userInteractionTimeoutInput.value = state.userInteractionTimeoutSeconds ?? 30;
    }
    syncContextPresetChips();
    syncIterationPresetChips();
    syncInteractionTimeoutPresetChips();
    els.contextSettingsModal.classList.remove("hidden");
}

function closeContextSettingsModal() {
    els.contextSettingsModal.classList.add("hidden");
}

function syncContextPresetChips() {
    const val = String(els.contextWindowInput.value || "").trim();
    els.contextPresets.querySelectorAll(".preset-chip").forEach((chip) => {
        chip.classList.toggle("active", chip.dataset.ctx === val);
    });
}

function syncIterationPresetChips() {
    if (!els.iterationPresets || !els.maxIterationsMilestoneInput) return;
    const val = String(els.maxIterationsMilestoneInput.value || "").trim();
    els.iterationPresets.querySelectorAll(".preset-chip").forEach((chip) => {
        chip.classList.toggle("active", chip.dataset.iter === val);
    });
}

function syncInteractionTimeoutPresetChips() {
    if (!els.interactionTimeoutPresets || !els.userInteractionTimeoutInput) return;
    const val = String(els.userInteractionTimeoutInput.value || "").trim();
    els.interactionTimeoutPresets.querySelectorAll(".preset-chip").forEach((chip) => {
        chip.classList.toggle("active", chip.dataset.hitl === val);
    });
}

async function saveContextSettings() {
    els.contextSettingsError.classList.add("hidden");
    const contextWindowTokens = parseInt(els.contextWindowInput.value, 10);
    const compactThresholdRatio = parseFloat(els.compactRatioSelect.value);
    const maxOutputTokens = parseInt(els.maxOutputTokensInput.value, 10);
    const maxIterationsPerMilestone = els.maxIterationsMilestoneInput
        ? parseInt(els.maxIterationsMilestoneInput.value, 10)
        : undefined;
    const maxAttemptsPerMilestone = els.maxAttemptsMilestoneInput
        ? parseInt(els.maxAttemptsMilestoneInput.value, 10)
        : undefined;
    const orchestratorCheckInInterval = els.orchestratorCheckInSelect
        ? parseInt(els.orchestratorCheckInSelect.value, 10)
        : undefined;
    const reviewOnlyAtEnd = els.reviewScopeSelect
        ? els.reviewScopeSelect.value === "true"
        : undefined;
    const userInteractionTimeoutSeconds = els.userInteractionTimeoutInput
        ? parseInt(els.userInteractionTimeoutInput.value, 10)
        : undefined;

    els.saveContextSettingsBtn.disabled = true;
    try {
        const updated = await api("/api/system/settings", {
            method: "PATCH",
            body: JSON.stringify({
                contextWindowTokens,
                compactThresholdRatio,
                maxOutputTokens,
                maxIterationsPerMilestone,
                maxAttemptsPerMilestone,
                orchestratorCheckInInterval,
                reviewOnlyAtEnd,
                userInteractionTimeoutSeconds
            })
        });
        state.contextWindowTokens = updated.contextWindowTokens;
        state.compactThresholdRatio = updated.compactThresholdRatio;
        state.maxOutputTokens = updated.maxOutputTokens;
        state.maxIterationsPerMilestone = updated.maxIterationsPerMilestone;
        state.maxAttemptsPerMilestone = updated.maxAttemptsPerMilestone;
        state.orchestratorCheckInInterval = updated.orchestratorCheckInInterval;
        state.reviewOnlyAtEnd = !!updated.reviewOnlyAtEnd;
        if (updated.userInteractionTimeoutSeconds !== undefined) {
            state.userInteractionTimeoutSeconds = updated.userInteractionTimeoutSeconds;
        }
        updateTokenMeter(state.lastPromptTokens, state.contextWindowTokens);
        closeContextSettingsModal();
        const checkInLabel = updated.orchestratorCheckInInterval <= 0
            ? "check-in desativado"
            : `check-in a cada ${updated.orchestratorCheckInInterval} it.`;
        appendNotice(
            "info",
            `Configurações salvas: ${updated.contextWindowTokens.toLocaleString("pt-BR")} tokens (${Math.round(updated.compactThresholdRatio * 100)}%), ${checkInLabel}.`
        );
    } catch (err) {
        els.contextSettingsError.textContent = err.message;
        els.contextSettingsError.classList.remove("hidden");
    } finally {
        els.saveContextSettingsBtn.disabled = false;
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
    const reqs = Array.isArray(state.activeGoalState?.requirements) ? state.activeGoalState.requirements : [];
    const goalTasks = Array.isArray(state.activeGoalState?.milestones) ? state.activeGoalState.milestones : [];

    const icons = {
        pending: "⬜",
        in_progress: "⏳",
        reviewing: "🔎",
        done: "✅",
        failed: "❌",
        skipped: "⏭️"
    };

    if (reqs.length > 0 && goalTasks.length > 0) {
        const doneCount = goalTasks.filter(t => t.status === "done").length;
        els.planProgressBadge.textContent = `${doneCount}/${goalTasks.length}`;
        els.planProgressBadge.classList.remove("hidden");
        for (const req of reqs) {
            const group = document.createElement("div");
            group.className = "plan-req-group";
            const reqStatus = req.status || "pending";
            const header = document.createElement("div");
            header.className = "plan-req-header";
            header.innerHTML = `<span>${icons[reqStatus] || "⬜"}</span><span class="plan-req-id">${escapeHtml(req.id || "REQ")}</span><span>${escapeHtml(req.title || "")}</span>`;
            group.appendChild(header);

            const tasksWrap = document.createElement("div");
            tasksWrap.className = "plan-req-tasks";
            const tasksForReq = goalTasks.filter(t => t.requirementId === req.id);
            for (const task of tasksForReq) {
                const tStatus = task.status || "pending";
                const row = document.createElement("div");
                row.className = `plan-task-item ${tStatus}`;
                const filesHint = Array.isArray(task.targetFiles) && task.targetFiles.length > 0
                    ? `Arquivos: ${task.targetFiles.join(", ")}`
                    : "";
                if (filesHint) row.title = filesHint;
                const commitChip = task.checkpointHash
                    ? `<span class="plan-commit-chip">${escapeHtml(task.checkpointHash)}</span>`
                    : "";
                row.innerHTML = `<span>${icons[tStatus] || "⬜"}</span><span class="plan-task-id">${escapeHtml(task.id || "")}</span><span>${escapeHtml(task.title || "")}${commitChip}</span>`;
                tasksWrap.appendChild(row);
            }
            group.appendChild(tasksWrap);
            els.planList.appendChild(group);
        }
        return;
    }

    if (!steps || steps.length === 0) {
        els.planProgressBadge.classList.add("hidden");
        els.planList.innerHTML = `<div class="empty-hint">Nenhuma etapa planejada ainda.</div>`;
        return;
    }
    const doneCount = steps.filter(s => s.status === "done").length;
    els.planProgressBadge.textContent = `${doneCount}/${steps.length}`;
    els.planProgressBadge.classList.remove("hidden");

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

function updateSpecDocsButton() {
    if (!els.openSpecDocsBtn) return;
    const g = state.activeGoalState;
    const hasSpec = !!g && (
        Boolean(g.productDoc)
        || Boolean(g.architectureDoc)
        || Boolean(g.wireframeDoc)
        || Boolean(g.requirementsDoc)
        || (Array.isArray(g.requirements) && g.requirements.length > 0)
    );
    const hasWorkspace = Boolean(state.currentWorkspacePath);
    els.openSpecDocsBtn.classList.toggle("hidden", !hasSpec && !hasWorkspace);
    els.openSpecDocsBtn.textContent = hasSpec ? "📄 Spec" : "📁 Projeto";
    els.openSpecDocsBtn.title = hasSpec
        ? "Ver Projeto, Arquitetura, Wireframes e Requisitos"
        : "Ver e editar o contexto do projeto (.devbuddy/project.md)";
}

function setSpecDocsTab(tab) {
    const isProj = tab === "project";
    const isProd = tab === "product";
    const isArch = tab === "arch";
    const isWf = tab === "wireframe";
    const isReq = tab === "requirements";
    if (els.tabSpecProjectBtn) {
        els.tabSpecProjectBtn.classList.toggle("active", isProj);
        els.tabSpecProjectBtn.setAttribute("aria-selected", String(isProj));
    }
    if (els.tabSpecProductBtn) {
        els.tabSpecProductBtn.classList.toggle("active", isProd);
        els.tabSpecProductBtn.setAttribute("aria-selected", String(isProd));
    }
    if (els.tabSpecArchBtn) {
        els.tabSpecArchBtn.classList.toggle("active", isArch);
        els.tabSpecArchBtn.setAttribute("aria-selected", String(isArch));
    }
    if (els.tabSpecWireframeBtn) {
        els.tabSpecWireframeBtn.classList.toggle("active", isWf);
        els.tabSpecWireframeBtn.setAttribute("aria-selected", String(isWf));
    }
    if (els.tabSpecRequirementsBtn) {
        els.tabSpecRequirementsBtn.classList.toggle("active", isReq);
        els.tabSpecRequirementsBtn.setAttribute("aria-selected", String(isReq));
    }
    if (els.tabSpecProjectPanel) els.tabSpecProjectPanel.classList.toggle("hidden", !isProj);
    if (els.tabSpecProductPanel) els.tabSpecProductPanel.classList.toggle("hidden", !isProd);
    if (els.tabSpecArchPanel) els.tabSpecArchPanel.classList.toggle("hidden", !isArch);
    if (els.tabSpecWireframePanel) els.tabSpecWireframePanel.classList.toggle("hidden", !isWf);
    if (els.tabSpecRequirementsPanel) els.tabSpecRequirementsPanel.classList.toggle("hidden", !isReq);
}

async function openSpecDocsModal(preferredTab) {
    if (!els.specDocsModal || !state.activeSessionId) return;
    let spec = state.activeGoalState || {};
    try {
        spec = await api(`/api/sessions/${state.activeSessionId}/spec`);
    } catch {
        // Fallback to cached activeGoalState.
    }
    renderSpecDocsModal(spec);
    if (els.projectContextSaveStatus) {
        els.projectContextSaveStatus.textContent = "";
    }
    const hasArchOrReq = Boolean(spec?.architectureDoc)
        || Boolean(spec?.architectureContract)
        || (Array.isArray(spec?.requirements) && spec.requirements.length > 0);
    setSpecDocsTab(preferredTab || (hasArchOrReq ? "arch" : "project"));
    els.specDocsModal.classList.remove("hidden");
}

async function saveProjectContext() {
    if (!state.activeSessionId || !els.projectContextTextarea) return;
    if (els.saveProjectContextBtn) els.saveProjectContextBtn.disabled = true;
    if (els.projectContextSaveStatus) {
        els.projectContextSaveStatus.textContent = "Salvando...";
    }
    try {
        const res = await api(`/api/sessions/${state.activeSessionId}/project-context`, {
            method: "PUT",
            body: JSON.stringify({ content: els.projectContextTextarea.value })
        });
        if (els.projectSnapshotPreview) {
            els.projectSnapshotPreview.textContent = res?.workspaceSnapshot || "(workspace sem contexto detectado)";
        }
        if (els.projectContextSaveStatus) {
            els.projectContextSaveStatus.textContent = "Salvo em .devbuddy/project.md ✓";
        }
    } catch (err) {
        if (els.projectContextSaveStatus) {
            els.projectContextSaveStatus.textContent = "Erro ao salvar: " + err.message;
        }
    } finally {
        if (els.saveProjectContextBtn) els.saveProjectContextBtn.disabled = false;
    }
}

function closeSpecDocsModal() {
    if (els.specDocsModal) els.specDocsModal.classList.add("hidden");
}

function renderSpecDocsModal(spec) {
    if (els.projectSnapshotPreview) {
        els.projectSnapshotPreview.textContent = spec?.workspaceSnapshot || "(workspace sem contexto detectado)";
    }
    if (els.projectContextTextarea) {
        els.projectContextTextarea.value = spec?.projectDoc || "";
    }
    if (els.specTargetPortBadge) {
        if (spec?.targetPort) {
            els.specTargetPortBadge.textContent = `Porta :${spec.targetPort}`;
            els.specTargetPortBadge.classList.remove("hidden");
        } else {
            els.specTargetPortBadge.classList.add("hidden");
        }
    }
    if (els.tabSpecProductPanel) {
        const prodMd = spec?.productDoc || "_Nenhum documento de produto gerado para esta sessão (usado em projetos novos)._";
        els.tabSpecProductPanel.innerHTML = renderMarkdown(prodMd);
        wireCopyButtons(els.tabSpecProductPanel);
    }
    if (els.tabSpecArchPanel) {
        const archMd = spec?.architectureDoc || spec?.architectureContract || "_Nenhuma documentação arquitetural gerada ainda._";
        els.tabSpecArchPanel.innerHTML = renderMarkdown(archMd);
        wireCopyButtons(els.tabSpecArchPanel);
        renderMermaidBlocks(els.tabSpecArchPanel);
    }
    if (els.tabSpecWireframePanel) {
        const wfMd = spec?.wireframeDoc || (spec?.uiSpec ? `# Direção Visual\n\n${spec.uiSpec}` : "_Nenhum wireframe gerado para esta sessão._");
        els.tabSpecWireframePanel.innerHTML = renderMarkdown(wfMd);
        wireCopyButtons(els.tabSpecWireframePanel);
    }
    if (els.tabSpecRequirementsPanel) {
        const reqs = Array.isArray(spec?.requirements) ? spec.requirements : [];
        const tasks = Array.isArray(spec?.milestones) ? spec.milestones : [];
        if (reqs.length === 0) {
            els.tabSpecRequirementsPanel.innerHTML = renderMarkdown(spec?.requirementsDoc || "_Nenhum requisito estruturado ainda._");
            wireCopyButtons(els.tabSpecRequirementsPanel);
            return;
        }
        const statusIcon = { pending: "⬜", in_progress: "⏳", reviewing: "🔎", done: "✅", failed: "❌", skipped: "⏭️" };
        const statusLabel = { pending: "Pendente", in_progress: "Em andamento", reviewing: "Revisão", done: "Concluído", failed: "Falhou", skipped: "Pulado" };
        const doneTasks = tasks.filter(t => t.status === "done").length;
        const doneReqs = reqs.filter(r => r.status === "done").length;
        const summaryHtml = `
            <div class="spec-req-summary-bar">
                <span><strong>${reqs.length}</strong> requisito(s) (${doneReqs} concluído(s))</span>
                <span>•</span>
                <span><strong>${doneTasks}/${tasks.length}</strong> atividade(s) concluída(s)</span>
            </div>`;
        const contractHtml = spec?.architectureContract
            ? `<details class="project-snapshot-details" style="margin-bottom: 12px;">
                    <summary>📄 Contrato Arquitetural</summary>
                    <pre class="project-snapshot-pre">${escapeHtml(spec.architectureContract)}</pre>
               </details>`
            : "";
        const reqCardsHtml = reqs.map((req) => {
            const reqStatus = req.status || "pending";
            const reqTasks = tasks.filter(t => t.requirementId === req.id);
            const tasksHtml = reqTasks.map((t) => {
                const tStatus = t.status || "pending";
                const files = Array.isArray(t.targetFiles) && t.targetFiles.length > 0
                    ? `<div class="spec-file-chips">${t.targetFiles.map(f => `<span class="spec-file-chip">${escapeHtml(f)}</span>`).join("")}</div>`
                    : "";
                const commitChip = t.checkpointHash
                    ? `<span class="plan-commit-chip">${escapeHtml(t.checkpointHash)}</span>`
                    : "";
                const techSpec = t.technicalSpec
                    ? `<div class="spec-task-detail">${renderMarkdown(t.technicalSpec)}</div>`
                    : "";
                const acceptance = t.acceptanceCriteria
                    ? `<div class="field-hint"><strong>Aceite:</strong> ${escapeHtml(t.acceptanceCriteria)}</div>`
                    : "";
                return `<div class="spec-task-row">
                    <div class="spec-task-header">
                        <strong>${statusIcon[tStatus] || "⬜"} ${escapeHtml(t.id || "")} — ${escapeHtml(t.title || "")} ${commitChip}</strong>
                        <span class="spec-status-pill ${escapeHtml(tStatus)}">${escapeHtml(statusLabel[tStatus] || tStatus)}</span>
                    </div>
                    ${t.objective ? `<div class="field-hint">${escapeHtml(t.objective)}</div>` : ""}
                    ${techSpec}
                    ${acceptance}
                    ${t.verificationCommand ? `<div class="field-hint">Verificação: <code>${escapeHtml(t.verificationCommand)}</code></div>` : ""}
                    ${files}
                </div>`;
            }).join("");
            const qaNotes = req.reviewNotes
                ? `<details class="spec-qa-details"><summary>🔎 Notas de QA</summary><div class="md-body">${renderMarkdown(req.reviewNotes)}</div></details>`
                : "";
            return `<div class="spec-req-card">
                <div class="spec-req-card-header">
                    <div><span class="plan-req-id">${escapeHtml(req.id || "REQ")}</span> <strong>${escapeHtml(req.title || "")}</strong></div>
                    <span class="spec-status-pill ${escapeHtml(reqStatus)}">${statusIcon[reqStatus] || "⬜"} ${escapeHtml(statusLabel[reqStatus] || reqStatus)}</span>
                </div>
                ${req.description ? `<p class="spec-req-desc">${escapeHtml(req.description)}</p>` : ""}
                ${req.acceptanceCriteria ? `<div class="field-hint" style="margin-bottom: 6px;"><strong>Aceite do requisito:</strong> ${escapeHtml(req.acceptanceCriteria)}</div>` : ""}
                ${tasksHtml}
                ${qaNotes}
            </div>`;
        }).join("");
        els.tabSpecRequirementsPanel.innerHTML = summaryHtml + contractHtml + reqCardsHtml;
        wireCopyButtons(els.tabSpecRequirementsPanel);
    }
}

async function renderMermaidBlocks(container) {
    if (!container || typeof window.mermaid === "undefined") return;
    try {
        window.mermaid.initialize({ startOnLoad: false, theme: "dark" });
        const codeBlocks = container.querySelectorAll("pre code.language-mermaid");
        let idx = 0;
        for (const codeEl of codeBlocks) {
            const target = codeEl.closest(".code-block-wrap") || codeEl.closest("pre");
            const source = codeEl.textContent || "";
            if (!target || !source.trim()) continue;
            const id = `devbuddy-mermaid-${Date.now()}-${idx++}`;
            const { svg } = await window.mermaid.render(id, source);
            const wrap = document.createElement("div");
            wrap.className = "mermaid-render";
            wrap.innerHTML = svg;
            target.replaceWith(wrap);
        }
    } catch {
        // Keep original code block if Mermaid CDN fails or diagram syntax is invalid.
    }
}

async function loadSkillsCatalog() {
    try {
        const list = await api("/api/system/skills");
        state.availableSkills = Array.isArray(list) ? list : [];
    } catch {
        state.availableSkills = [];
    }
    renderSkillsPanel();
}

function renderSkillsPanel() {
    if (!els.skillsList) return;
    els.skillsList.innerHTML = "";
    const skills = state.availableSkills || [];
    if (els.skillsCountBadge) {
        els.skillsCountBadge.textContent = String(skills.length);
    }

    if (skills.length === 0) {
        els.skillsList.innerHTML = `<div class="empty-hint">Nenhuma skill carregada.</div>`;
        return;
    }

    for (const skill of skills) {
        const idLower = String(skill.id || "").toLowerCase();
        const isUsed = state.usedSkillIds.has(idLower);

        const row = document.createElement("div");
        row.className = "skill-catalog-row" + (isUsed ? " is-used" : "");
        const tooltipParts = [skill.title || skill.id];
        if (skill.description) tooltipParts.push(skill.description);
        row.title = tooltipParts.join("\n");

        const head = document.createElement("div");
        head.className = "skill-catalog-head";

        const idEl = document.createElement("span");
        idEl.className = "skill-title-text";
        idEl.textContent = skill.id;
        head.appendChild(idEl);

        if (isUsed) {
            const usedBadge = document.createElement("span");
            usedBadge.className = "skill-used-badge";
            usedBadge.textContent = "usada";
            head.appendChild(usedBadge);
        } else if (skill.source && skill.source !== "local") {
            const srcBadge = document.createElement("span");
            srcBadge.className = "skill-source-tag";
            srcBadge.textContent = skill.source;
            head.appendChild(srcBadge);
        }

        row.appendChild(head);
        if (skill.title && skill.title !== skill.id) {
            const subEl = document.createElement("span");
            subEl.className = "skill-id-sub";
            subEl.textContent = skill.title;
            row.appendChild(subEl);
        }
        els.skillsList.appendChild(row);
    }
}

function renderSubagents() {
    if (!els.subagentList) return;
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
        "intent_routed",
        "spec_updated",
        "goal_updated",
        "goal_replanned",
        "goal_rollback",
        "approval_required",
        "approval_resolved",
        "interaction_required",
        "interaction_timer_paused",
        "interaction_resolved",
        "skills_updated",
        "subagent_started",
        "subagent_finished",
        "inference_metrics",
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
    const images = state.pendingImages.map(i => i.dataUrl);
    if ((!text && images.length === 0) || !state.activeSessionId) return;

    els.promptInput.value = "";
    autoResizePromptInput();
    state.pendingImages = [];
    renderImagePreviewStrip();

    const welcome = els.timeline.querySelector(".welcome-card");
    if (welcome) welcome.remove();

    try {
        await api(`/api/sessions/${state.activeSessionId}/messages`, {
            method: "POST",
            body: JSON.stringify({ message: text, images })
        });
        await loadSessions();
    } catch (err) {
        appendNotice("error", "Erro ao enviar mensagem: " + err.message);
    }
}

function syncTogglePills() {
    for (const input of [els.autoApproveWrites, els.autoApproveCommands, els.webAccessEnabled]) {
        const label = input?.closest(".toggle-pill");
        if (label) {
            label.classList.toggle("active", !!input.checked);
        }
    }
}

function autoResizePromptInput() {
    els.promptInput.style.height = "auto";
    els.promptInput.style.height = Math.min(180, Math.max(44, els.promptInput.scrollHeight)) + "px";
}

function handlePromptPaste(e) {
    const items = e.clipboardData?.items;
    if (!items) return;
    const imageFiles = [];
    for (const item of items) {
        if (item.kind === "file" && item.type.startsWith("image/")) {
            const file = item.getAsFile();
            if (file) imageFiles.push(file);
        }
    }
    if (imageFiles.length > 0) {
        e.preventDefault();
        addImageFiles(imageFiles);
    }
}

async function addImageFiles(fileList) {
    const maxImages = 4;
    const files = Array.from(fileList).filter(f => f.type.startsWith("image/"));
    for (const file of files) {
        if (state.pendingImages.length >= maxImages) {
            appendNotice("warn", `Limite de ${maxImages} imagens por mensagem atingido.`);
            break;
        }
        try {
            const dataUrl = await processImageFile(file);
            state.pendingImages.push({ name: file.name || "imagem", dataUrl });
        } catch (err) {
            appendNotice("error", `Não foi possível anexar imagem: ${err.message}`);
        }
    }
    renderImagePreviewStrip();
}

function processImageFile(file) {
    return new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onerror = () => reject(new Error("falha ao ler arquivo"));
        reader.onload = () => {
            const originalUrl = String(reader.result || "");
            const img = new Image();
            img.onerror = () => reject(new Error("formato de imagem inválido"));
            img.onload = () => {
                const maxDim = 1600;
                const scale = Math.min(1, maxDim / Math.max(img.width, img.height));
                if (scale === 1 && originalUrl.length <= 1_600_000) {
                    resolve(originalUrl);
                    return;
                }
                const canvas = document.createElement("canvas");
                canvas.width = Math.max(1, Math.round(img.width * scale));
                canvas.height = Math.max(1, Math.round(img.height * scale));
                const ctx = canvas.getContext("2d");
                ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
                const mime = file.type === "image/png" && originalUrl.length <= 1_600_000
                    ? "image/png"
                    : "image/jpeg";
                resolve(canvas.toDataURL(mime, 0.88));
            };
            img.src = originalUrl;
        };
        reader.readAsDataURL(file);
    });
}

function renderImagePreviewStrip() {
    els.imagePreviewStrip.innerHTML = "";
    if (state.pendingImages.length === 0) {
        els.imagePreviewStrip.classList.add("hidden");
        return;
    }
    els.imagePreviewStrip.classList.remove("hidden");
    state.pendingImages.forEach((item, idx) => {
        const chip = document.createElement("div");
        chip.className = "image-thumb-chip";
        const img = document.createElement("img");
        img.src = item.dataUrl;
        img.alt = item.name;
        img.addEventListener("click", () => openLightbox(item.dataUrl));

        const removeBtn = document.createElement("button");
        removeBtn.type = "button";
        removeBtn.className = "image-thumb-remove";
        removeBtn.title = "Remover imagem";
        removeBtn.textContent = "×";
        removeBtn.addEventListener("click", () => {
            state.pendingImages.splice(idx, 1);
            renderImagePreviewStrip();
        });

        chip.appendChild(img);
        chip.appendChild(removeBtn);
        els.imagePreviewStrip.appendChild(chip);
    });
}

function openLightbox(src) {
    if (!src) return;
    els.lightboxImg.src = src;
    els.imageLightbox.classList.remove("hidden");
}

function closeLightbox() {
    els.imageLightbox.classList.add("hidden");
    els.lightboxImg.src = "";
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
    let shouldScroll = false;
    let forceScroll = false;

    switch (ev.type) {
        case "status_changed":
            if (!isReplay) {
                updateStatusUI(d.status || "IDLE");
                updateResumeGoalButton(d.status || "IDLE");
            }
            break;

        case "user_message":
            flushActiveTypewriter();
            appendMessageCard("user", "Você", d.content || "", false, d.images || []);
            shouldScroll = true;
            forceScroll = true;
            break;

        case "reasoning_delta":
            appendReasoningDelta(resolveActorMeta(ev.agentName, d), d.delta || "");
            shouldScroll = true;
            break;

        case "reasoning_done":
            finalizeReasoning(resolveActorMeta(ev.agentName, d), d.reasoning || "");
            shouldScroll = true;
            break;

        case "operation_status":
            if (!isReplay) updateLiveFocusBar(agentPrefix, d);
            break;

        case "generation_progress":
            updateGenerationProgress(`${agentPrefix}⚡ ${d.status || "Gerando resposta..."} (${d.chars || 0} caracteres)`);
            shouldScroll = true;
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
            appendAssistantDelta(resolveActorMeta(ev.agentName, d), d.delta || "");
            shouldScroll = true;
            break;

        case "assistant_done":
            clearGenerationProgress();
            finalizeAssistantMessage(resolveActorMeta(ev.agentName, d), d.content || "", isReplay);
            shouldScroll = true;
            break;

        case "tool_started":
            flushActiveTypewriter();
            clearGenerationProgress();
            if (d.toolName === "read_skill" && d.arguments) {
                try {
                    const parsed = typeof d.arguments === "string" ? JSON.parse(d.arguments) : d.arguments;
                    const sid = String(parsed?.skill_id || "").trim().toLowerCase();
                    if (sid && !state.usedSkillIds.has(sid)) {
                        state.usedSkillIds.add(sid);
                        renderSkillsPanel();
                    }
                } catch {
                    // Ignore malformed tool args JSON.
                }
            }
            createOrUpdateToolCard(ev.agentName, d.toolCallId, d.toolName, d.arguments, d, null);
            shouldScroll = true;
            break;

        case "tool_finished":
            createOrUpdateToolCard(ev.agentName, d.toolCallId, d.toolName, null, null, d);
            shouldScroll = true;
            break;

        case "plan_updated":
            renderPlan(d.steps || []);
            break;

        case "intent_routed": {
            const labels = {
                QUESTION: "Dúvida direta",
                CORRECTION: "Correção de rota",
                QUICK_TASK: "Tarefa rápida",
                NEW_PROJECT: "Projeto Novo (PO + Spec)",
                FEATURE_OR_BUGFIX: "Feature / Correção",
                PROJECT_OR_FEATURE: "Projeto / Feature"
            };
            const label = labels[d.intent] || d.intent || "Triagem";
            appendNotice("info", `🧭 Triagem [${label}]: ${d.reason || "roteamento concluído"}`);
            shouldScroll = true;
            break;
        }

        case "spec_updated":
            state.activeGoalState = {
                ...(state.activeGoalState || {}),
                ...d
            };
            updateSpecDocsButton();
            renderPlan(state.activeGoalState.milestones || []);
            break;

        case "goal_updated":
            state.activeGoalState = d.goalState || null;
            updateSpecDocsButton();
            if (Array.isArray(state.activeGoalState?.requirements) && state.activeGoalState.requirements.length > 0) {
                renderPlan(state.activeGoalState.milestones || []);
            }
            updateResumeGoalButton(els.sessionStatusPill.textContent);
            break;

        case "goal_replanned": {
            const reason = d.reason || "Ajuste arquitetural";
            const rem = Number(d.remainingCount);
            const suffix = Number.isFinite(rem) ? ` (${rem} marco(s) pendente(s))` : "";
            const currentNote = d.updatedCurrent ? " (marco atual atualizado)" : "";
            appendNotice("info", `🧭 Orquestrador ajustou o plano${currentNote}: ${reason}${suffix}`);
            shouldScroll = true;
            break;
        }

        case "goal_rollback":
            appendNotice("warn", `↩️ Rollback automático do marco "${d.milestoneTitle}" para o commit ${d.commitHash}: ${d.reason}`);
            shouldScroll = true;
            break;

        case "approval_required":
            appendApprovalCard(d);
            shouldScroll = true;
            break;

        case "approval_resolved":
            markApprovalResolved(d);
            break;

        case "interaction_required":
            appendInteractionCard(d, isReplay);
            shouldScroll = true;
            break;

        case "interaction_timer_paused":
            markInteractionTimerPaused(d);
            break;

        case "interaction_resolved":
            markInteractionResolved(d);
            break;

        case "skills_updated": {
            if (!isReplay) {
                loadSkillsCatalog();
            }
            const installed = Array.isArray(d.installed) ? d.installed : [];
            const failed = Array.isArray(d.failed) ? d.failed : [];
            if (installed.length > 0) {
                appendNotice("info", `🧩 Skill(s) instalada(s) de skills.sh: ${installed.join(", ")} (total no catálogo: ${d.totalSkills ?? "—"}).`);
                shouldScroll = true;
            }
            if (failed.length > 0) {
                appendNotice("warn", `⚠️ Falha ao instalar skill(s): ${failed.join("; ")}`);
                shouldScroll = true;
            }
            break;
        }

        case "subagent_started":
            state.subagents.set(ev.agentName, { role: d.role, task: d.task, done: false });
            renderSubagents();
            appendNotice("info", `Subagente ${ev.agentName} (${d.role}) iniciado: ${d.task}`);
            shouldScroll = true;
            break;

        case "subagent_finished":
            if (state.subagents.has(ev.agentName)) {
                const entry = state.subagents.get(ev.agentName);
                entry.done = true;
                renderSubagents();
            }
            appendNotice("info", `Subagente ${ev.agentName} concluiu.`);
            shouldScroll = true;
            break;

        case "inference_metrics":
            recordInferenceEvent(ev, d, isReplay);
            break;

        case "token_usage":
            updateTokenMeter(d.promptTokens || 0, d.contextWindowTokens || 131072);
            break;

        case "context_compacted":
            appendNotice("info", `Contexto compactado: ${d.beforeTokens} → ${d.afterTokens} tokens (${d.removedMessages} mensagens resumidas).`);
            shouldScroll = true;
            break;

        case "circuit_breaker":
            appendNotice("warn", `${agentPrefix}Circuit Breaker: ${d.message}`);
            shouldScroll = true;
            break;

        case "run_cancelled":
            resetStreamingBuffers();
            hideLiveFocusBar();
            appendNotice("warn", d.message || "Execução cancelada.");
            shouldScroll = true;
            break;

        case "run_error":
            resetStreamingBuffers();
            hideLiveFocusBar();
            appendNotice("error", "Erro na execução: " + (d.message || "desconhecido"));
            shouldScroll = true;
            break;

        case "run_finished":
            resetStreamingBuffers();
            hideLiveFocusBar();
            if (!isReplay) loadSessions();
            break;
    }

    if (!isReplay && shouldScroll) {
        if (forceScroll) {
            state.autoScrollPinned = true;
        }
        scrollToBottom(forceScroll);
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
    bodyEl.innerHTML = renderAssistantContent(fullText);
    enhanceRenderedContent(bodyEl);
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
    const maxIter = Number(d.maxIterations);
    els.focusIterationText.textContent = (!maxIter || maxIter <= 0)
        ? `${d.iteration || 1}/∞`
        : `${d.iteration || 1}/${maxIter}`;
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

function updateScrollBottomButton() {
    const currentTop = els.timeline.scrollTop;
    const distanceFromBottom = els.timeline.scrollHeight - currentTop - els.timeline.clientHeight;
    if (distanceFromBottom <= 48) {
        state.autoScrollPinned = true;
        state.hasUnreadBelow = false;
    } else if (currentTop < state.lastTimelineScrollTop - 2) {
        state.autoScrollPinned = false;
    }
    state.lastTimelineScrollTop = currentTop;

    const showBtn = !state.autoScrollPinned || distanceFromBottom >= 120;
    els.scrollBottomBtn.classList.toggle("hidden", !showBtn);
    const hasUnread = !state.autoScrollPinned && state.hasUnreadBelow;
    els.scrollBottomBtn.classList.toggle("has-unread", hasUnread);
    els.scrollBottomBtn.title = hasUnread ? "Novas atualizações — ir para o final" : "Ir para o final";
}

async function confirmSelectedFolder() {
    if (!state.folderBrowserPath) return;
    const selected = state.folderBrowserPath;
    closeFolderPicker();
    if (state.folderPickerMode === "project-parent") {
        els.projectParentInput.value = selected;
        return;
    }
    state.currentWorkspacePath = selected;
    updateWorkspaceButtonLabel(state.currentWorkspacePath);
    await patchActiveSession({ workspacePath: state.currentWorkspacePath });
}

/* ---------- New Project Modal (Compact Antigravity-style) ---------- */

function setProjectModalTab(tab) {
    const isNew = tab === "new";
    els.tabNewProjectBtn.classList.toggle("active", isNew);
    els.tabNewProjectBtn.setAttribute("aria-selected", String(isNew));
    els.tabOpenFolderBtn.classList.toggle("active", !isNew);
    els.tabOpenFolderBtn.setAttribute("aria-selected", String(!isNew));
    els.tabNewProjectPanel.classList.toggle("hidden", !isNew);
    els.tabOpenFolderPanel.classList.toggle("hidden", isNew);
    els.newProjectFooter.classList.toggle("hidden", !isNew);
    els.newProjectError.classList.add("hidden");
}

async function openNewProjectModal() {
    els.newProjectError.classList.add("hidden");
    els.projectNameInput.value = "";
    setProjectModalTab("new");

    try {
        const defaults = await api("/api/projects/defaults");
        if (defaults.projectsRoot) {
            state.projectsRoot = defaults.projectsRoot;
            els.projectParentInput.value = defaults.projectsRoot;
        }
        if (defaults.github) {
            applyGitHubStatus(defaults.github);
        }
        els.projectGithubVisibility.value = defaults.github?.defaultPrivate === false ? "public" : "private";
    } catch {
        if (!els.projectParentInput.value.trim()) {
            els.projectParentInput.value = state.projectsRoot || "";
        }
    }

    syncNewProjectGithubPanel();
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

async function submitNewProject() {
    const name = els.projectNameInput.value.trim();
    const parentPath = els.projectParentInput.value.trim();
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
    els.confirmNewProjectBtn.textContent = createGithubRepo ? "Criando..." : "Criando...";

    try {
        const res = await api("/api/projects", {
            method: "POST",
            body: JSON.stringify({
                name,
                parentPath,
                initGit: true,
                createGithubRepo,
                privateRepo,
                createSession: true,
                model: els.modelSelect.value || "",
                plannerModel: els.modelSelect.value || "",
                mode: els.modeSelect.value || "AUTONOMOUS_GOAL"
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
            appendNotice("info", `✅ Projeto "${project.name}" criado e enviado para ${project.githubRepoUrl}`);
        } else if (project.githubCreated) {
            appendNotice("warn", `⚠️ ${project.warning || "Repositório criado no GitHub, mas o push falhou."}`);
        } else if (project.warning) {
            appendNotice("warn", `⚠️ ${project.warning}`);
        } else {
            appendNotice("info", `✅ Projeto "${project.name}" criado em ${project.workspacePath}.`);
        }
    } catch (err) {
        els.newProjectError.textContent = err.message;
        els.newProjectError.classList.remove("hidden");
    } finally {
        els.confirmNewProjectBtn.disabled = false;
        els.confirmNewProjectBtn.textContent = originalText;
    }
}

/* ---------- GitHub Account Modal (OAuth Device Flow + PAT) ---------- */

function stopGithubPolling() {
    if (state.githubPollTimerId) {
        clearTimeout(state.githubPollTimerId);
        state.githubPollTimerId = null;
    }
    state.githubDeviceCode = null;
}

function setGithubAuthTab(mode) {
    state.githubAuthMode = mode;
    const isOauth = mode === "oauth";
    els.tabGithubOauthBtn.classList.toggle("active", isOauth);
    els.tabGithubOauthBtn.setAttribute("aria-selected", String(isOauth));
    els.tabGithubTokenBtn.classList.toggle("active", !isOauth);
    els.tabGithubTokenBtn.setAttribute("aria-selected", String(!isOauth));
    els.tabGithubOauthPanel.classList.toggle("hidden", !isOauth);
    els.tabGithubTokenPanel.classList.toggle("hidden", isOauth);
    els.githubModalError.classList.add("hidden");

    const connected = !!state.githubStatus?.connected;
    els.startGithubOauthBtn.classList.toggle("hidden", connected || !isOauth);
    els.confirmGithubConnectBtn.classList.toggle("hidden", connected || isOauth);
}

async function openGitHubModal(returnToNewProject = false) {
    stopGithubPolling();
    state.returnToNewProjectAfterGithub = returnToNewProject;
    els.githubModalError.classList.add("hidden");
    els.githubTokenInput.value = "";
    els.githubDeviceCodePanel.classList.add("hidden");

    await loadGitHubStatus();
    try {
        const cfg = await api("/api/github/config");
        if (cfg.oauthClientId) {
            els.githubOauthClientIdInput.value = cfg.oauthClientId;
        }
    } catch {
        // Non-critical config lookup.
    }

    renderGitHubModalState();
    els.githubModal.classList.remove("hidden");
}

function closeGitHubModal() {
    stopGithubPolling();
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

    if (connected) {
        els.startGithubOauthBtn.classList.add("hidden");
        els.confirmGithubConnectBtn.classList.add("hidden");
        const user = state.githubStatus.username || "conta conectada";
        els.githubConnectedName.textContent = state.githubStatus.displayName || user;
        els.githubConnectedLink.textContent = state.githubStatus.username ? `@${user}` : "Perfil";
        els.githubConnectedLink.href = state.githubStatus.profileUrl || "https://github.com";
        els.githubMaskedToken.textContent = state.githubStatus.maskedToken || "****";
        els.githubTokenSourceHint.innerHTML = state.githubStatus.source === "env"
            ? "Usando variável de ambiente <code>GITHUB_TOKEN</code>."
            : "Salvo localmente em <code>data/settings.json</code>.";
        els.disconnectGithubBtn.classList.toggle("hidden", state.githubStatus.source === "env");
    } else {
        setGithubAuthTab(state.githubAuthMode || "oauth");
    }
}

async function startGithubDeviceFlow() {
    stopGithubPolling();
    els.githubModalError.classList.add("hidden");
    const clientId = els.githubOauthClientIdInput.value.trim();

    els.startGithubOauthBtn.disabled = true;
    const prevText = els.startGithubOauthBtn.textContent;
    els.startGithubOauthBtn.textContent = "Iniciando...";
    try {
        const start = await api("/api/github/oauth/device/start", {
            method: "POST",
            body: JSON.stringify({ clientId })
        });
        state.githubDeviceCode = start.deviceCode;
        els.githubUserCode.textContent = start.userCode;
        els.githubDeviceVerifyLink.href = start.verificationUri || "https://github.com/login/device";
        els.githubDeviceStatus.textContent = "Aguardando autorização no navegador...";
        els.githubDeviceCodePanel.classList.remove("hidden");
        window.open(start.verificationUri || "https://github.com/login/device", "_blank", "noopener");

        scheduleGithubPoll(start.deviceCode, clientId, Math.max(3, start.interval || 5));
    } catch (err) {
        els.githubModalError.textContent = err.message;
        els.githubModalError.classList.remove("hidden");
    } finally {
        els.startGithubOauthBtn.disabled = false;
        els.startGithubOauthBtn.textContent = prevText;
    }
}

function scheduleGithubPoll(deviceCode, clientId, intervalSeconds) {
    state.githubPollTimerId = setTimeout(async () => {
        if (state.githubDeviceCode !== deviceCode) return;
        try {
            const res = await api("/api/github/oauth/device/poll", {
                method: "POST",
                body: JSON.stringify({ deviceCode, clientId })
            });
            if (res.status === "connected" && res.account) {
                stopGithubPolling();
                applyGitHubStatus(res.account);
                els.githubDeviceCodePanel.classList.add("hidden");
                renderGitHubModalState();
                if (state.returnToNewProjectAfterGithub) {
                    closeGitHubModal();
                }
                return;
            }
            if (res.status === "pending") {
                els.githubDeviceStatus.textContent = res.message || "Aguardando autorização...";
                scheduleGithubPoll(deviceCode, clientId, intervalSeconds);
                return;
            }
            if (res.status === "slow_down") {
                els.githubDeviceStatus.textContent = res.message || "Aguardando autorização...";
                scheduleGithubPoll(deviceCode, clientId, intervalSeconds + 5);
                return;
            }
            stopGithubPolling();
            els.githubDeviceStatus.textContent = "";
            els.githubModalError.textContent = res.message || "Autorização não concluída.";
            els.githubModalError.classList.remove("hidden");
        } catch (err) {
            stopGithubPolling();
            els.githubModalError.textContent = err.message;
            els.githubModalError.classList.remove("hidden");
        }
    }, intervalSeconds * 1000);
}

async function copyGithubUserCode() {
    const code = els.githubUserCode.textContent.trim();
    if (!code) return;
    try {
        await navigator.clipboard.writeText(code);
        els.copyGithubUserCodeBtn.textContent = "Copiado!";
        setTimeout(() => { els.copyGithubUserCodeBtn.textContent = "Copiar"; }, 1400);
    } catch {
        els.copyGithubUserCodeBtn.textContent = "Erro";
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
        els.confirmGithubConnectBtn.textContent = "Conectar";
    }
}

async function disconnectGitHub() {
    stopGithubPolling();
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

function shortModelName(model) {
    if (!model) return "";
    return String(model).replace(/:latest$/i, "");
}

function formatCompactTokens(tokens) {
    const n = Math.max(0, Number(tokens) || 0);
    if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)}M tok`;
    if (n >= 1_000) return `${(n / 1_000).toFixed(1)}k tok`;
    return `${n} tok`;
}

function resolveActorMeta(agentName, data) {
    const rawName = String(agentName || "main").trim();
    const lower = rawName.toLowerCase();
    const explicitRole = data?.role ? String(data.role).toUpperCase() : "";

    let role = explicitRole;
    if (!role) {
        if (lower === "router"
                || lower.startsWith("router-")
                || lower === "product-owner"
                || lower.startsWith("product-owner-")
                || lower === "tech-lead-planner"
                || lower.startsWith("tech-lead-")
                || lower === "reviewer-final"
                || lower.startsWith("reviewer-final-")
                || lower.startsWith("reviewer-req-")
                || lower === "architect"
                || lower.startsWith("architect-")
                || lower === "planner"
                || lower.startsWith("planner-")
                || lower === "orchestrator"
                || lower === "orchestrator-course-correction"
                || lower.startsWith("orchestrator-checkin-")
                || lower.startsWith("orchestrator-rescue-")) {
            role = "ORCHESTRATOR";
        } else if (lower === "reviewer"
                || lower.startsWith("reviewer-")
                || lower === "qa"
                || lower.startsWith("qa-")
                || lower === "designer"
                || lower.startsWith("designer-")) {
            role = "REVIEWER";
        } else if (lower.startsWith("orchestrator-")) {
            role = "ORCHESTRATOR";
        } else {
            role = "CODER";
        }
    }

    const roleLabel = role === "ORCHESTRATOR"
        ? "Orquestrador"
        : role === "REVIEWER"
            ? "Designer/UX"
            : "Coder";
    const roleClass = role === "ORCHESTRATOR"
        ? "role-orchestrator"
        : role === "REVIEWER"
            ? "role-reviewer"
            : "role-coder";

    let agentLabel = "";
    if (lower === "router" || lower.startsWith("router-")) {
        agentLabel = "Triagem";
    } else if (lower === "product-owner" || lower.startsWith("product-owner-")) {
        agentLabel = "PO · Produto";
    } else if (lower === "architect-design") {
        agentLabel = "Arquiteto · Design";
    } else if (lower === "tech-lead-planner" || lower.startsWith("tech-lead-")) {
        agentLabel = "Tech Lead · Plano";
    } else if (lower === "orchestrator-course-correction") {
        agentLabel = "Tech Lead · Correção";
    } else if (lower === "architect-visual") {
        agentLabel = "Arquiteto · Visual";
    } else if (lower === "architect" || lower.startsWith("architect-")) {
        agentLabel = "Arquiteto";
    } else if (lower.startsWith("reviewer-req-")) {
        agentLabel = `QA · ${rawName.slice("reviewer-req-".length).toUpperCase()}`;
    } else if (lower.startsWith("polish-req-")) {
        agentLabel = `Ajuste · ${rawName.slice("polish-req-".length).toUpperCase()}`;
    } else if (lower.startsWith("worker-t-")) {
        agentLabel = `Dev · ${rawName.slice("worker-".length).toUpperCase()}`;
    } else if (lower === "designer-ux" || lower === "designer" || lower.startsWith("designer-")) {
        agentLabel = "Designer/UX";
    } else if (lower.startsWith("qa-rescue-m")) {
        agentLabel = `Resgate · m${rawName.slice("qa-rescue-m".length)}`;
    } else if (lower.startsWith("orchestrator-rescue-m")) {
        agentLabel = `Resgate · m${rawName.slice("orchestrator-rescue-m".length)}`;
    } else if (lower.startsWith("orchestrator-checkin-")) {
        const target = rawName.slice("orchestrator-checkin-".length).replace(/^worker-/i, "");
        agentLabel = `Check-in · ${target}`;
    } else if (lower === "reviewer-final" || lower.startsWith("reviewer-final-")) {
        agentLabel = "Avaliação · Final";
    } else if (lower.startsWith("reviewer-")) {
        const revPart = rawName.slice("reviewer-".length);
        const match = revPart.match(/^(.+)-r(\d+)$/i);
        agentLabel = match ? `QA · ${match[1]} (r${match[2]})` : `QA · ${revPart}`;
    } else if (lower === "reviewer" || lower === "qa") {
        agentLabel = "QA";
    } else if (lower.startsWith("worker-m")) {
        agentLabel = `Marco ${rawName.slice("worker-m".length)}`;
    } else if (lower === "polish-final") {
        agentLabel = "Polimento · Final";
    } else if (lower.startsWith("polish-m")) {
        const polPart = rawName.slice("polish-m".length);
        const match = polPart.match(/^(.+)-r(\d+)$/i);
        agentLabel = match ? `Polimento · m${match[1]} (r${match[2]})` : `Polimento · m${polPart}`;
    } else if (lower !== "main") {
        agentLabel = rawName;
    }

    const model = data?.model ? String(data.model) : "";
    return {
        agentName: rawName,
        role,
        roleLabel,
        roleClass,
        agentLabel,
        model,
        modelShort: shortModelName(model)
    };
}

function recordInferenceEvent(ev, d, isReplay) {
    const actor = resolveActorMeta(ev.agentName, d);
    const orchInf = Number(d.orchestratorInferences) || 0;
    const revInf = Number(d.reviewerInferences) || 0;
    const coderInf = Number(d.coderInferences) || 0;
    const orchTok = Number(d.orchestratorTokens) || 0;
    const revTok = Number(d.reviewerTokens) || 0;
    const coderTok = Number(d.coderTokens) || 0;

    if (isReplay) {
        state.inferenceStats.orchestratorInferences = Math.max(state.inferenceStats.orchestratorInferences, orchInf);
        state.inferenceStats.reviewerInferences = Math.max(state.inferenceStats.reviewerInferences, revInf);
        state.inferenceStats.coderInferences = Math.max(state.inferenceStats.coderInferences, coderInf);
        state.inferenceStats.orchestratorTokens = Math.max(state.inferenceStats.orchestratorTokens, orchTok);
        state.inferenceStats.reviewerTokens = Math.max(state.inferenceStats.reviewerTokens, revTok);
        state.inferenceStats.coderTokens = Math.max(state.inferenceStats.coderTokens, coderTok);
    } else {
        state.inferenceStats = {
            orchestratorInferences: orchInf,
            reviewerInferences: revInf,
            coderInferences: coderInf,
            orchestratorTokens: orchTok,
            reviewerTokens: revTok,
            coderTokens: coderTok
        };
    }

    const seq = state.inferenceHistory.length + 1;
    state.inferenceHistory.push({
        seq,
        role: actor.role,
        roleLabel: actor.roleLabel,
        roleClass: actor.roleClass,
        agentLabel: actor.agentLabel || actor.roleLabel,
        model: actor.model,
        durationMs: d.durationMs,
        totalTokens: Number(d.totalTokens) || 0,
        status: d.status || "ok"
    });
    if (state.inferenceHistory.length > 30) {
        state.inferenceHistory.shift();
    }
    renderInferencePanel();
}

function renderInferencePanel() {
    if (!els.inferenceTotalBadge) return;
    const orch = state.inferenceStats.orchestratorInferences || 0;
    const rev = state.inferenceStats.reviewerInferences || 0;
    const coder = state.inferenceStats.coderInferences || 0;
    const total = orch + rev + coder;

    els.inferenceTotalBadge.textContent = String(total);
    els.orchestratorInferenceCount.textContent = String(orch);
    if (els.reviewerInferenceCount) els.reviewerInferenceCount.textContent = String(rev);
    els.coderInferenceCount.textContent = String(coder);
    els.orchestratorInferenceMeta.textContent = formatCompactTokens(state.inferenceStats.orchestratorTokens);
    if (els.reviewerInferenceMeta) els.reviewerInferenceMeta.textContent = formatCompactTokens(state.inferenceStats.reviewerTokens);
    els.coderInferenceMeta.textContent = formatCompactTokens(state.inferenceStats.coderTokens);

    const orchPct = total > 0 ? (orch / total) * 100 : 0;
    const revPct = total > 0 ? (rev / total) * 100 : 0;
    const coderPct = total > 0 ? (coder / total) * 100 : 0;
    els.orchestratorRatioBar.style.width = `${orchPct}%`;
    if (els.reviewerRatioBar) els.reviewerRatioBar.style.width = `${revPct}%`;
    els.coderRatioBar.style.width = `${coderPct}%`;

    els.inferenceHistoryList.innerHTML = "";
    if (state.inferenceHistory.length === 0) {
        els.inferenceHistoryList.innerHTML = `<div class="empty-hint">Nenhuma inferência registrada.</div>`;
        return;
    }

    const items = [...state.inferenceHistory].reverse();
    for (const item of items) {
        const row = document.createElement("div");
        row.className = "inference-history-row" + (item.status === "error" ? " status-error" : "");
        const titleParts = [item.roleLabel, item.agentLabel];
        if (item.model) titleParts.push(item.model);
        row.title = titleParts.filter(Boolean).join(" · ");
        row.innerHTML = `
            <span class="inference-row-left ${escapeHtml(item.roleClass)}">
                <span class="inference-row-seq">#${item.seq}</span>
                <span class="inference-dot"></span>
                <span class="inference-row-agent">${escapeHtml(item.agentLabel)}</span>
            </span>
            <span class="inference-row-right">
                <span>${escapeHtml(formatDuration(item.durationMs))}</span>
                <span>${escapeHtml(item.status === "error" ? "erro" : formatCompactTokens(item.totalTokens))}</span>
            </span>
        `;
        els.inferenceHistoryList.appendChild(row);
    }
}

function buildActorHeaderHtml(actor) {
    if (!actor || typeof actor === "string") {
        return `<span class="actor-tag role-user">${escapeHtml(actor || "Você")}</span>`;
    }
    const parts = [`<span class="actor-tag ${escapeHtml(actor.roleClass)}">${escapeHtml(actor.roleLabel)}</span>`];
    if (actor.agentLabel) {
        parts.push(`<span class="actor-agent-chip">${escapeHtml(actor.agentLabel)}</span>`);
    }
    if (actor.modelShort) {
        parts.push(`<span class="actor-model-chip" title="${escapeHtml(actor.model)}">${escapeHtml(actor.modelShort)}</span>`);
    }
    return parts.join("");
}

function appendMessageCard(kind, roleOrActor, content, rawTextOnly, images = []) {
    const card = document.createElement("div");
    let extraClass = "";
    if (kind === "assistant" && roleOrActor && typeof roleOrActor === "object") {
        extraClass = roleOrActor.role === "ORCHESTRATOR"
            ? " from-orchestrator"
            : roleOrActor.role === "REVIEWER"
                ? " from-reviewer"
                : " from-coder";
    }
    card.className = `msg-card msg-${kind}${extraClass}`;

    const roleEl = document.createElement("div");
    roleEl.className = "msg-role";
    if (kind === "user") {
        roleEl.textContent = typeof roleOrActor === "string" ? roleOrActor : "Você";
    } else {
        roleEl.innerHTML = buildActorHeaderHtml(roleOrActor);
    }

    const bodyEl = document.createElement("div");
    bodyEl.className = "md-body";
    if (rawTextOnly) {
        bodyEl.textContent = content;
    } else if (kind === "assistant") {
        bodyEl.innerHTML = renderAssistantContent(content);
        enhanceRenderedContent(bodyEl);
    } else {
        bodyEl.innerHTML = renderMarkdown(content);
        enhanceRenderedContent(bodyEl);
    }

    card.appendChild(roleEl);
    card.appendChild(bodyEl);

    if (Array.isArray(images) && images.length > 0) {
        const grid = document.createElement("div");
        grid.className = "msg-images-grid";
        for (const src of images) {
            const img = document.createElement("img");
            img.className = "msg-image-thumb";
            img.src = src;
            img.alt = "Imagem anexada";
            img.loading = "lazy";
            img.addEventListener("click", () => openLightbox(src));
            grid.appendChild(img);
        }
        card.appendChild(grid);
    }

    els.timeline.appendChild(card);
    return bodyEl;
}

function appendReasoningDelta(actor, delta) {
    if (!state.streamingReasoningNode) {
        const details = document.createElement("details");
        details.className = "card-details";
        details.open = true;
        const label = actor?.agentLabel ? `${actor.agentLabel} · Raciocínio` : "Raciocínio";
        details.innerHTML = `<summary><span class="tool-summary-wrap"><span class="tool-actor-tag ${escapeHtml(actor.roleClass)}">${escapeHtml(actor.roleLabel)}</span><span>🧠 ${escapeHtml(label)}</span></span><span class="tool-badge running">pensando</span></summary><div class="card-body"><pre class="reasoning-text"></pre></div>`;
        els.timeline.appendChild(details);
        state.streamingReasoningNode = details;
        state.streamingReasoningText = "";
    }
    state.streamingReasoningText += delta;
    state.streamingReasoningNode.querySelector(".reasoning-text").textContent = state.streamingReasoningText;
}

function finalizeReasoning(actor, fullReasoning) {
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
        const label = actor?.agentLabel ? `${actor.agentLabel} · Raciocínio` : "Raciocínio";
        details.innerHTML = `<summary><span class="tool-summary-wrap"><span class="tool-actor-tag ${escapeHtml(actor.roleClass)}">${escapeHtml(actor.roleLabel)}</span><span>🧠 ${escapeHtml(label)}</span></span><span class="tool-badge ok">concluído</span></summary><div class="card-body"><pre class="reasoning-text">${escapeHtml(fullReasoning)}</pre></div>`;
        els.timeline.appendChild(details);
    }
}

function appendAssistantDelta(actor, delta) {
    if (!state.streamingAssistantNode) {
        state.streamingAssistantText = "";
        state.streamingAssistantNode = appendMessageCard("assistant", actor, "", true);
    }
    state.streamingAssistantText += delta;
    state.streamingAssistantNode.textContent = state.streamingAssistantText;
}

function finalizeAssistantMessage(actor, fullContent, isReplay) {
    flushActiveTypewriter();
    const text = fullContent || state.streamingAssistantText;
    if (state.streamingAssistantNode) {
        state.streamingAssistantNode.innerHTML = renderAssistantContent(text);
        enhanceRenderedContent(state.streamingAssistantNode);
        state.streamingAssistantNode = null;
        state.streamingAssistantText = "";
        return;
    }
    if (!text) return;

    if (isReplay || isStructuredJsonMessage(text)) {
        appendMessageCard("assistant", actor, text, false);
        return;
    }

    const bodyEl = appendMessageCard("assistant", actor, "", true);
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
    const activeData = finishedData || startedData || {};
    const actor = resolveActorMeta(agentName, activeData);
    const prefix = actor.agentLabel ? `[${actor.agentLabel}] ` : "";

    if (!details) {
        details = document.createElement("details");
        details.className = "card-details";
        details.innerHTML = `
            <summary>
                <div class="tool-summary-wrap">
                    <span class="tool-actor-tag ${escapeHtml(actor.roleClass)}" title="${escapeHtml(actor.model || actor.roleLabel)}">${escapeHtml(actor.role === "ORCHESTRATOR" ? "Orq" : actor.role === "REVIEWER" ? "QA" : "Coder")}</span>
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

        if (Array.isArray(finishedData.images) && finishedData.images.length > 0) {
            const shotLabel = document.createElement("div");
            shotLabel.innerHTML = "<strong>Capturas visuais:</strong>";
            const grid = document.createElement("div");
            grid.className = "msg-images-grid tool-screenshots-grid";
            for (const src of finishedData.images) {
                const img = document.createElement("img");
                img.className = "msg-image-thumb";
                img.src = src;
                img.alt = "Captura de inspeção visual";
                img.loading = "lazy";
                img.addEventListener("click", () => openLightbox(src));
                grid.appendChild(img);
            }
            resultArea.appendChild(shotLabel);
            resultArea.appendChild(grid);
            details.open = true;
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

function appendInteractionCard(d, isReplay) {
    const id = d.interactionId;
    if (!id) return;
    const existing = els.timeline.querySelector(`.interaction-card[data-interaction-id="${id}"]`);
    if (existing) return;

    const card = document.createElement("div");
    card.className = "interaction-card";
    card.dataset.interactionId = id;

    const stageLabel = d.stage === "visual_review"
        ? "🎨 Avaliação Visual"
        : d.stage === "spec_approval"
            ? "📐 Aprovação da Especificação"
            : d.stage === "skill_discovery"
                ? "🧩 Descoberta de Skills (skills.sh)"
                : d.stage === "escalation"
                    ? "⚠️ Intervenção Necessária"
                    : "💬 Esclarecimento";
    const isSkillDiscovery = d.stage === "skill_discovery"
        && Array.isArray(d.metadata?.candidates)
        && d.metadata.candidates.length > 0;
    const openSpecBtnHtml = d.stage === "spec_approval"
        ? `<div class="interaction-open-spec-row"><button type="button" class="btn btn-secondary btn-sm interaction-open-spec-btn">📄 Abrir Docs &amp; Wireframe</button></div>`
        : isSkillDiscovery
            ? `<div class="interaction-open-spec-row"><button type="button" class="btn btn-secondary btn-sm interaction-open-skills-btn">🧩 Abrir seleção de skills (${d.metadata.candidates.length})</button></div>`
            : "";

    const thumbsHtml = Array.isArray(d.images) && d.images.length > 0
        ? `<div class="interaction-thumbs">${d.images.map((src, i) =>
            `<img src="${escapeHtml(src)}" alt="Screenshot ${i + 1}" class="interaction-thumb" data-thumb-idx="${i}">`
        ).join("")}</div>`
        : "";

    const options = Array.isArray(d.options) ? d.options : [];
    const optionsHtml = options.map((opt) => {
        const isRec = !!opt.recommended || opt.id === d.defaultOptionId;
        const impactHtml = opt.impact ? `<span class="interaction-opt-impact">${escapeHtml(opt.impact)}</span>` : "";
        const recBadge = isRec ? `<span class="interaction-rec-badge">Recomendada</span>` : "";
        return `<button type="button" class="interaction-option-btn${isRec ? " recommended" : ""}" data-option-id="${escapeHtml(opt.id)}">
            <span class="interaction-opt-top"><span>${escapeHtml(opt.label)}</span>${recBadge}</span>
            ${impactHtml}
        </button>`;
    }).join("");

    const hasTimer = Number(d.timeoutSeconds) > 0 && Number(d.expiresAtEpochMs) > 0 && !isReplay;
    const timerHtml = hasTimer
        ? `<div class="interaction-timer-row">
            <span class="interaction-timer-label">⏱ Auto-selecionando recomendada em <strong class="interaction-countdown-num">--s</strong></span>
            <button type="button" class="btn btn-ghost btn-sm interaction-pause-btn">⏸ Pausar timer</button>
            <div class="interaction-countdown-track"><div class="interaction-countdown-fill" style="width: 100%"></div></div>
        </div>`
        : "";

    card.innerHTML = `
        <div class="interaction-header">
            <span class="interaction-stage-badge">${stageLabel}</span>
            <span class="interaction-title">${escapeHtml(d.title || "Decisão necessária")}</span>
        </div>
        ${d.context ? `<div class="interaction-context">${escapeHtml(d.context)}</div>` : ""}
        ${openSpecBtnHtml}
        ${thumbsHtml}
        ${d.question ? `<div class="interaction-question">${escapeHtml(d.question)}</div>` : ""}
        ${d.recommendationReason ? `<div class="interaction-reason-hint">💡 ${escapeHtml(d.recommendationReason)}</div>` : ""}
        <div class="interaction-actions">
            ${timerHtml}
            <div class="interaction-options">${optionsHtml}</div>
            <div class="interaction-custom-row">
                <input type="text" class="interaction-custom-input" placeholder="Ou escreva uma resposta/instrução personalizada...">
                <button type="button" class="btn btn-primary btn-sm interaction-custom-send">Enviar</button>
            </div>
        </div>`;

    card.querySelectorAll(".interaction-thumb").forEach((img) => {
        img.addEventListener("click", () => openLightbox(img.src));
    });
    const openSpecBtn = card.querySelector(".interaction-open-spec-btn");
    if (openSpecBtn) {
        openSpecBtn.addEventListener("click", () => {
            pauseTimerOnce();
            openSpecDocsModal();
        });
    }
    const openSkillsBtn = card.querySelector(".interaction-open-skills-btn");
    if (openSkillsBtn) {
        openSkillsBtn.addEventListener("click", () => {
            openSkillDiscoveryModal(d, pauseTimerOnce, submit, hasTimer);
        });
    }

    let timerPaused = false;
    const pauseTimerOnce = async () => {
        if (timerPaused || !hasTimer) return;
        timerPaused = true;
        clearInteractionTimer(id);
        updateTimerPausedUi(card);
        try {
            await api(`/api/sessions/${state.activeSessionId}/interactions/${id}/pause`, {
                method: "POST"
            });
        } catch {
            // Non-critical if already resolved.
        }
    };

    const submit = async (selectedOptionId, customText) => {
        clearInteractionTimer(id);
        card.querySelectorAll("button, input").forEach((el) => { el.disabled = true; });
        try {
            await api(`/api/sessions/${state.activeSessionId}/interactions/${id}`, {
                method: "POST",
                body: JSON.stringify({ selectedOptionId, customText })
            });
        } catch (err) {
            card.querySelectorAll("button, input").forEach((el) => { el.disabled = false; });
            appendNotice("error", "Falha ao enviar resposta: " + err.message);
        }
    };

    card.querySelectorAll(".interaction-option-btn").forEach((btn) => {
        btn.addEventListener("click", () => {
            const customVal = card.querySelector(".interaction-custom-input")?.value || "";
            submit(btn.dataset.optionId, customVal);
        });
    });

    const customInput = card.querySelector(".interaction-custom-input");
    const customSend = card.querySelector(".interaction-custom-send");
    if (customInput) {
        customInput.addEventListener("focus", pauseTimerOnce);
        customInput.addEventListener("input", pauseTimerOnce);
        customInput.addEventListener("keydown", (e) => {
            if (e.key === "Enter" && !e.shiftKey) {
                e.preventDefault();
                if (customInput.value.trim()) {
                    submit("", customInput.value.trim());
                }
            }
        });
    }
    if (customSend) {
        customSend.addEventListener("click", () => {
            const text = customInput ? customInput.value.trim() : "";
            if (text) {
                submit("", text);
            } else {
                submit(d.defaultOptionId || "", "");
            }
        });
    }

    const pauseBtn = card.querySelector(".interaction-pause-btn");
    if (pauseBtn) {
        pauseBtn.addEventListener("click", pauseTimerOnce);
    }

    els.timeline.appendChild(card);

    if (hasTimer) {
        const totalMs = Math.max(1000, Number(d.timeoutSeconds) * 1000);
        const expiresAt = Number(d.expiresAtEpochMs);
        const numEl = card.querySelector(".interaction-countdown-num");
        const fillEl = card.querySelector(".interaction-countdown-fill");
        const tick = () => {
            const remMs = Math.max(0, expiresAt - Date.now());
            const remSec = Math.ceil(remMs / 1000);
            if (numEl) numEl.textContent = `${remSec}s`;
            if (fillEl) fillEl.style.width = `${Math.round((remMs / totalMs) * 100)}%`;
            if (state.activeSkillDiscovery?.interactionId === id && !state.activeSkillDiscovery.timerPaused && els.skillDiscoveryCountdown) {
                els.skillDiscoveryCountdown.textContent = `${remSec}s`;
            }
            if (remMs <= 0) {
                clearInteractionTimer(id);
            }
        };
        tick();
        const intervalId = setInterval(tick, 250);
        state.interactionTimers.set(id, intervalId);
    }

    if (isSkillDiscovery && !isReplay) {
        openSkillDiscoveryModal(d, pauseTimerOnce, submit, hasTimer);
    }
}

function getSelectedSkillDiscoverySources() {
    if (!els.skillDiscoveryList) return [];
    const selected = [];
    els.skillDiscoveryList.querySelectorAll("input[type='checkbox']:checked").forEach((cb) => {
        if (cb.value) selected.push(cb.value);
    });
    return selected;
}

function updateSkillDiscoveryConfirmBtn() {
    if (!els.confirmSkillDiscoveryBtn) return;
    const count = getSelectedSkillDiscoverySources().length;
    els.confirmSkillDiscoveryBtn.textContent = count > 0
        ? `Instalar selecionadas (${count}) e continuar`
        : "Continuar sem instalar";
}

function openSkillDiscoveryModal(d, pauseTimerOnce, submit, hasTimer) {
    if (!els.skillDiscoveryModal || !els.skillDiscoveryList) return;
    const candidates = Array.isArray(d.metadata?.candidates) ? d.metadata.candidates : [];
    const queries = Array.isArray(d.metadata?.queries) ? d.metadata.queries : [];

    state.activeSkillDiscovery = {
        interactionId: d.interactionId,
        pauseTimerOnce,
        submit,
        timerPaused: false
    };

    if (els.skillDiscoveryQueriesHint) {
        els.skillDiscoveryQueriesHint.textContent = queries.length > 0
            ? `Consultas: ${queries.join(", ")}`
            : `${candidates.length} skill(s) sugerida(s)`;
    }

    if (els.skillDiscoveryTimerWrap) {
        const showTimer = !!hasTimer && state.interactionTimers.has(d.interactionId);
        els.skillDiscoveryTimerWrap.classList.toggle("hidden", !showTimer);
        if (showTimer && els.skillDiscoveryCountdown && d.expiresAtEpochMs) {
            const remSec = Math.max(0, Math.ceil((Number(d.expiresAtEpochMs) - Date.now()) / 1000));
            els.skillDiscoveryCountdown.textContent = `${remSec}s`;
        }
        if (els.pauseSkillDiscoveryTimerBtn) {
            els.pauseSkillDiscoveryTimerBtn.classList.toggle("hidden", !showTimer);
        }
    }

    els.skillDiscoveryList.innerHTML = "";
    candidates.forEach((cand) => {
        const row = document.createElement("label");
        row.className = "skill-discovery-item" + (cand.recommended ? " checked" : "");

        const cb = document.createElement("input");
        cb.type = "checkbox";
        cb.value = cand.source || "";
        cb.checked = !!cand.recommended;
        cb.addEventListener("change", () => {
            pauseTimerOnce?.();
            row.classList.toggle("checked", cb.checked);
            updateSkillDiscoveryConfirmBtn();
        });

        const info = document.createElement("div");
        info.className = "skill-discovery-info";

        const top = document.createElement("div");
        top.className = "skill-discovery-top";
        const nameEl = document.createElement("span");
        nameEl.className = "skill-discovery-name";
        nameEl.textContent = cand.skillName || cand.source || "skill";
        top.appendChild(nameEl);

        if (cand.recommended) {
            const rec = document.createElement("span");
            rec.className = "interaction-rec-badge";
            rec.textContent = "Recomendada";
            top.appendChild(rec);
        }

        if (cand.installsLabel) {
            const badge = document.createElement("span");
            badge.className = "skill-installs-badge";
            badge.textContent = cand.installsLabel;
            top.appendChild(badge);
        }

        const meta = document.createElement("div");
        meta.className = "skill-discovery-meta";
        const repoEl = document.createElement("code");
        repoEl.textContent = cand.repo || "";
        meta.appendChild(repoEl);

        if (cand.url && /^https:\/\/skills\.sh\//i.test(cand.url)) {
            const link = document.createElement("a");
            link.className = "skill-discovery-link";
            link.href = cand.url;
            link.target = "_blank";
            link.rel = "noopener noreferrer";
            link.textContent = "skills.sh ↗";
            link.addEventListener("click", (e) => {
                e.stopPropagation();
                pauseTimerOnce?.();
            });
            meta.appendChild(link);
        }

        info.appendChild(top);
        info.appendChild(meta);
        row.appendChild(cb);
        row.appendChild(info);
        els.skillDiscoveryList.appendChild(row);
    });

    updateSkillDiscoveryConfirmBtn();
    els.skillDiscoveryModal.classList.remove("hidden");
}

function closeSkillDiscoveryModal() {
    if (!els.skillDiscoveryModal) return;
    els.skillDiscoveryModal.classList.add("hidden");
}

function clearInteractionTimer(interactionId) {
    const intervalId = state.interactionTimers.get(interactionId);
    if (intervalId) {
        clearInterval(intervalId);
        state.interactionTimers.delete(interactionId);
    }
}

function updateTimerPausedUi(card) {
    const row = card.querySelector(".interaction-timer-row");
    if (row) {
        row.innerHTML = `<span class="interaction-timer-label">⏸ Timer pausado — aguardando sua resposta</span>`;
    }
}

function markInteractionTimerPaused(d) {
    if (!d?.interactionId) return;
    clearInteractionTimer(d.interactionId);
    if (state.activeSkillDiscovery?.interactionId === d.interactionId) {
        state.activeSkillDiscovery.timerPaused = true;
        if (els.skillDiscoveryCountdown) {
            els.skillDiscoveryCountdown.textContent = "Pausado";
        }
        if (els.pauseSkillDiscoveryTimerBtn) {
            els.pauseSkillDiscoveryTimerBtn.classList.add("hidden");
        }
    }
    const card = els.timeline.querySelector(`.interaction-card[data-interaction-id="${d.interactionId}"]`);
    if (card) {
        updateTimerPausedUi(card);
    }
}

function markInteractionResolved(d) {
    if (!d?.interactionId) return;
    clearInteractionTimer(d.interactionId);
    if (state.activeSkillDiscovery?.interactionId === d.interactionId) {
        closeSkillDiscoveryModal();
        state.activeSkillDiscovery = null;
    }
    const card = els.timeline.querySelector(`.interaction-card[data-interaction-id="${d.interactionId}"]`);
    if (!card) return;
    const actions = card.querySelector(".interaction-actions");
    if (actions) {
        const label = d.selectedLabel || d.selectedOptionId || "Concluído";
        const badgeClass = d.cancelled ? "error" : "ok";
        const prefix = d.cancelled
            ? "Cancelado"
            : d.timedOut
                ? "⏱ Timeout — aplicada recomendada: "
                : "Decisão do usuário: ";
        let formattedCustom = d.customText || "";
        if (formattedCustom.trim().startsWith("[")) {
            try {
                const parsed = JSON.parse(formattedCustom);
                if (Array.isArray(parsed)) {
                    formattedCustom = `${parsed.length} skill(s): ${parsed.join(", ")}`;
                }
            } catch {
                // Keep raw text if not JSON array.
            }
        }
        const customSuffix = formattedCustom ? ` — "${escapeHtml(formattedCustom)}"` : "";
        actions.innerHTML = `<span class="tool-badge ${badgeClass}">${prefix}${escapeHtml(label)}${customSuffix}</span>`;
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

function scrollToBottom(force = false) {
    if (!force && !state.autoScrollPinned) {
        state.hasUnreadBelow = true;
        updateScrollBottomButton();
        return;
    }
    els.timeline.scrollTop = els.timeline.scrollHeight;
    state.lastTimelineScrollTop = els.timeline.scrollTop;
    state.hasUnreadBelow = false;
    updateScrollBottomButton();
}

function escapeHtml(str) {
    return String(str ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;");
}

/**
 * Lightweight offline GFM-style Markdown renderer with safe HTML escaping,
 * tables, blockquotes, horizontal rules, ordered/unordered lists, and copyable code blocks.
 */
function renderMarkdown(markdown) {
    const text = String(markdown ?? "").replace(/\r\n/g, "\n").replace(/\r/g, "\n");
    const parts = text.split(/```([a-zA-Z0-9_+-]*)[ \t]*\n([\s\S]*?)```/g);
    let html = "";

    for (let i = 0; i < parts.length; i += 3) {
        const prose = parts[i];
        if (prose) {
            html += renderProse(prose);
        }
        if (i + 2 < parts.length) {
            const rawLang = (parts[i + 1] || "").trim().toLowerCase();
            const langLabel = escapeHtml(rawLang || "code");
            const langClass = rawLang ? ` class="language-${escapeHtml(rawLang)}"` : "";
            const code = escapeHtml(parts[i + 2].replace(/\n$/, ""));
            html += `
                <div class="code-block-wrap">
                    <div class="code-block-head">
                        <span>${langLabel}</span>
                        <button type="button" class="code-copy-btn">Copiar</button>
                    </div>
                    <pre><code${langClass}>${code}</code></pre>
                </div>`;
        }
    }
    return html;
}

function isTableSeparatorLine(line) {
    const trimmed = String(line ?? "").trim();
    if (!trimmed.includes("-")) return false;
    return /^\|?(\s*:?-{2,}:?\s*\|)+\s*:?-{2,}:?\s*\|?$/.test(trimmed);
}

function splitTableCells(line) {
    let trimmed = String(line ?? "").trim();
    if (trimmed.startsWith("|")) trimmed = trimmed.slice(1);
    if (trimmed.endsWith("|")) trimmed = trimmed.slice(0, -1);
    return trimmed.split("|").map(cell => cell.trim());
}

function renderProse(prose) {
    const lines = prose.split("\n");
    let out = "";
    let listTag = null; // "ul" | "ol" | null

    const closeList = () => {
        if (listTag) {
            out += `</${listTag}>`;
            listTag = null;
        }
    };

    for (let i = 0; i < lines.length; i++) {
        const rawLine = lines[i];
        const trimmed = rawLine.trim();

        // Markdown table: header row with "|" followed by separator row
        if (trimmed.includes("|") && i + 1 < lines.length && isTableSeparatorLine(lines[i + 1])) {
            closeList();
            const headers = splitTableCells(rawLine);
            let rowsHtml = "";
            i += 2; // Skip separator row
            while (i < lines.length && lines[i].trim().includes("|") && lines[i].trim() !== "") {
                const cells = splitTableCells(lines[i]);
                rowsHtml += "<tr>" + headers.map((_, idx) =>
                    `<td>${formatInline(escapeHtml(cells[idx] ?? ""))}</td>`
                ).join("") + "</tr>";
                i++;
            }
            i--; // Loop will increment
            out += `<div class="md-table-wrap"><table class="md-table"><thead><tr>${
                headers.map(h => `<th>${formatInline(escapeHtml(h))}</th>`).join("")
            }</tr></thead><tbody>${rowsHtml}</tbody></table></div>`;
            continue;
        }

        // Horizontal rule
        if (/^(\s*[-*_]\s*){3,}$/.test(rawLine) && !/^\s*[-*]\s+\S/.test(rawLine)) {
            closeList();
            out += `<hr class="md-hr">`;
            continue;
        }

        // Blockquote (group consecutive ">" lines)
        if (/^\s*>\s?/.test(rawLine)) {
            closeList();
            const quoteLines = [];
            while (i < lines.length && /^\s*>\s?/.test(lines[i])) {
                quoteLines.push(lines[i].replace(/^\s*>\s?/, ""));
                i++;
            }
            i--;
            const quoteHtml = quoteLines
                .map(ql => ql.trim() === "" ? "</p><p>" : formatInline(escapeHtml(ql)))
                .join("<br>")
                .replace(/<br><\/p><p><br>/g, "</p><p>");
            out += `<blockquote class="md-quote"><p>${quoteHtml}</p></blockquote>`;
            continue;
        }

        const escaped = escapeHtml(rawLine);
        if (/^####\s+/.test(escaped)) {
            closeList();
            out += `<h4>${formatInline(escaped.replace(/^####\s+/, ""))}</h4>`;
        } else if (/^###\s+/.test(escaped)) {
            closeList();
            out += `<h3>${formatInline(escaped.replace(/^###\s+/, ""))}</h3>`;
        } else if (/^##\s+/.test(escaped)) {
            closeList();
            out += `<h2>${formatInline(escaped.replace(/^##\s+/, ""))}</h2>`;
        } else if (/^#\s+/.test(escaped)) {
            closeList();
            out += `<h1>${formatInline(escaped.replace(/^#\s+/, ""))}</h1>`;
        } else if (/^\s*[-*]\s+/.test(escaped)) {
            if (listTag !== "ul") { closeList(); out += "<ul>"; listTag = "ul"; }
            out += `<li>${formatInline(escaped.replace(/^\s*[-*]\s+/, ""))}</li>`;
        } else if (/^\s*\d+\.\s+/.test(escaped)) {
            if (listTag !== "ol") { closeList(); out += "<ol>"; listTag = "ol"; }
            out += `<li>${formatInline(escaped.replace(/^\s*\d+\.\s+/, ""))}</li>`;
        } else if (trimmed === "") {
            closeList();
        } else {
            closeList();
            out += `<p>${formatInline(escaped)}</p>`;
        }
    }
    closeList();
    return out;
}

function formatInline(line) {
    // Protect inline code spans from bold/italic transformations.
    const codeSpans = [];
    const withPlaceholders = line.replace(/`([^`]+)`/g, (_, code) => {
        const idx = codeSpans.length;
        codeSpans.push(`<code>${code}</code>`);
        return `\u0000CODE${idx}\u0000`;
    });
    const formatted = withPlaceholders
        .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>")
        .replace(/~~([^~]+)~~/g, "<del>$1</del>")
        .replace(/(^|[\s(])\*([^*\n]+)\*(?=[\s).,;:!?]|$)/g, "$1<em>$2</em>");
    return formatted.replace(/\u0000CODE(\d+)\u0000/g, (_, idx) => codeSpans[Number(idx)] || "");
}

function extractStructuredJsonPayload(text) {
    if (!text || typeof text !== "string") return null;
    const trimmed = text.trim();
    if (!trimmed) return null;

    // 1) Pure raw JSON object or array
    if ((trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
        try {
            const parsed = JSON.parse(trimmed);
            if (parsed && typeof parsed === "object") {
                return { before: "", parsed, rawJson: trimmed, after: "" };
            }
        } catch {
            // Fall through to fenced check or Markdown.
        }
    }

    // 2) Fenced ```json { ... } ``` (with optional prose before/after)
    const fenceRegex = /```(?:json)?\s*([\s\S]*?)```/i;
    const match = trimmed.match(fenceRegex);
    if (match && match.index !== undefined) {
        const inner = match[1].trim();
        if ((inner.startsWith("{") && inner.endsWith("}")) || (inner.startsWith("[") && inner.endsWith("]"))) {
            try {
                const parsed = JSON.parse(inner);
                if (parsed && typeof parsed === "object") {
                    const before = trimmed.slice(0, match.index).trim();
                    const after = trimmed.slice(match.index + match[0].length).trim();
                    return { before, parsed, rawJson: inner, after };
                }
            } catch {
                // Invalid JSON inside fence; render as normal Markdown.
            }
        }
    }

    return null;
}

function isStructuredJsonMessage(text) {
    return extractStructuredJsonPayload(text) !== null;
}

function renderRawJsonDetails(obj, openByDefault = false) {
    const pretty = JSON.stringify(obj, null, 2);
    const codeHtml = `<div class="code-block-wrap"><div class="code-block-header"><span class="code-lang-label">json</span><button type="button" class="code-copy-btn">Copiar</button></div><pre><code class="language-json">${escapeHtml(pretty)}</code></pre></div>`;
    return `<details class="chat-raw-json-details"${openByDefault ? " open" : ""}><summary>Ver JSON bruto</summary>${codeHtml}</details>`;
}

function renderMilestoneItemHtml(m, idx) {
    const title = m?.title || m?.id || `Marco ${idx + 1}`;
    const obj = m?.objective || m?.description || "";
    const files = Array.isArray(m?.targetFiles) ? m.targetFiles.filter(Boolean) : [];
    const cmd = m?.verificationCommand ? String(m.verificationCommand).trim() : "";
    const criteria = m?.acceptanceCriteria ? String(m.acceptanceCriteria).trim() : "";
    const techSpec = m?.technicalSpec ? String(m.technicalSpec).trim() : "";

    const filesHtml = files.length > 0
        ? `<div class="spec-file-chips">${files.map(f => `<span class="spec-file-chip">${escapeHtml(String(f))}</span>`).join("")}</div>`
        : "";
    const cmdHtml = cmd
        ? `<div class="chat-milestone-meta"><span class="chat-milestone-cmd" title="Comando de verificação">🧪 <code>${escapeHtml(cmd)}</code></span></div>`
        : "";
    const detailsBody = [];
    if (criteria) {
        detailsBody.push(`<div><strong>Critério de aceite:</strong> ${formatInline(escapeHtml(criteria))}</div>`);
    }
    if (techSpec) {
        detailsBody.push(`<div><strong>Detalhes técnicos:</strong> ${formatInline(escapeHtml(techSpec))}</div>`);
    }
    const detailsHtml = detailsBody.length > 0
        ? `<details class="chat-milestone-details"><summary>Critérios e detalhes</summary><div class="chat-milestone-details-body">${detailsBody.join("")}</div></details>`
        : "";

    return `<div class="chat-milestone-item">
        <div class="chat-milestone-top">
            <span class="chat-milestone-idx">#${idx + 1}</span>
            <span class="chat-milestone-title">${formatInline(escapeHtml(String(title)))}</span>
        </div>
        ${obj ? `<div class="chat-milestone-obj">${formatInline(escapeHtml(String(obj)))}</div>` : ""}
        ${filesHtml}
        ${cmdHtml}
        ${detailsHtml}
    </div>`;
}

function renderStructuredJsonCard(obj) {
    if (!obj || typeof obj !== "object") return "";

    if (Array.isArray(obj)) {
        const lineCount = JSON.stringify(obj, null, 2).split("\n").length;
        return renderRawJsonDetails(obj, lineCount <= 18);
    }

    const hasPort = obj.targetPort && Number(obj.targetPort) > 0;
    const portPill = hasPort ? `<span class="spec-port-badge">Porta :${escapeHtml(String(obj.targetPort))}</span>` : "";

    // A) Replan / Visual Architect / Course Correction
    if (obj.replanReason || Array.isArray(obj.newMilestones) || Array.isArray(obj.remainingMilestones)
            || obj.updatedMilestone || obj.guidance) {
        const heading = obj.guidance && !Array.isArray(obj.newMilestones)
            ? "🧭 Correção de Rota"
            : "🧭 Ajuste de Plano";
        const milestones = Array.isArray(obj.newMilestones)
            ? obj.newMilestones
            : Array.isArray(obj.remainingMilestones)
                ? obj.remainingMilestones
                : obj.updatedMilestone && typeof obj.updatedMilestone === "object"
                    ? [obj.updatedMilestone]
                    : [];
        const milestonesHtml = milestones.length > 0
            ? `<div class="chat-milestone-list">${milestones.map((m, i) => renderMilestoneItemHtml(m, i)).join("")}</div>`
            : "";
        const reasonHtml = obj.replanReason
            ? `<div class="chat-struct-reason">${formatInline(escapeHtml(String(obj.replanReason)))}</div>`
            : "";
        const guidanceHtml = obj.guidance
            ? `<div class="chat-struct-callout"><strong>🎯 Orientação prioritária:</strong> ${formatInline(escapeHtml(String(obj.guidance)))}</div>`
            : "";
        const archUpdateHtml = obj.architectureUpdate
            ? `<div class="chat-struct-callout arch"><strong>📐 Atualização arquitetural:</strong> ${formatInline(escapeHtml(String(obj.architectureUpdate)))}</div>`
            : "";

        return `<div class="chat-struct-card">
            <div class="chat-struct-header">
                <span class="chat-struct-title">${heading}</span>
                ${milestones.length > 0 ? `<span class="plan-count">${milestones.length} marco${milestones.length === 1 ? "" : "s"}</span>` : ""}
                ${portPill}
            </div>
            ${reasonHtml}
            ${guidanceHtml}
            ${archUpdateHtml}
            ${milestonesHtml}
            ${renderRawJsonDetails(obj, false)}
        </div>`;
    }

    // B) Tech Lead / Architecture Plan
    if (Array.isArray(obj.requirements) || Array.isArray(obj.milestones)) {
        const reqs = Array.isArray(obj.requirements) ? obj.requirements : [];
        const ms = Array.isArray(obj.milestones) ? obj.milestones : [];
        let totalTasks = ms.length;
        let itemsHtml = "";

        if (reqs.length > 0) {
            totalTasks = reqs.reduce((sum, r) => sum + (Array.isArray(r?.tasks) ? r.tasks.length : 0), 0);
            itemsHtml = `<div class="chat-milestone-list">${reqs.map((r, i) => {
                const tasks = Array.isArray(r?.tasks) ? r.tasks : [];
                const tasksHtml = tasks.length > 0
                    ? `<div class="chat-req-tasks">${tasks.map(t => {
                        const tf = Array.isArray(t?.targetFiles) ? t.targetFiles.filter(Boolean) : [];
                        return `<div class="chat-req-task-line">• <code>${escapeHtml(String(t?.id || "T"))}</code> ${formatInline(escapeHtml(String(t?.title || "")))}${tf.length > 0 ? ` <span class="spec-file-chips" style="display:inline-flex;margin-left:4px;">${tf.map(f => `<span class="spec-file-chip">${escapeHtml(String(f))}</span>`).join("")}</span>` : ""}</div>`;
                    }).join("")}</div>`
                    : "";
                return `<div class="chat-milestone-item">
                    <div class="chat-milestone-top">
                        <span class="chat-milestone-idx">${escapeHtml(String(r?.id || `REQ-${i + 1}`))}</span>
                        <span class="chat-milestone-title">${formatInline(escapeHtml(String(r?.title || "")))}</span>
                    </div>
                    ${r?.description ? `<div class="chat-milestone-obj">${formatInline(escapeHtml(String(r.description)))}</div>` : ""}
                    ${tasksHtml}
                </div>`;
            }).join("")}</div>`;
        } else {
            itemsHtml = `<div class="chat-milestone-list">${ms.map((m, i) => renderMilestoneItemHtml(m, i)).join("")}</div>`;
        }

        const summaryBadge = reqs.length > 0
            ? `<span class="plan-count">${reqs.length} req · ${totalTasks} tarefa${totalTasks === 1 ? "" : "s"}</span>`
            : `<span class="plan-count">${ms.length} marco${ms.length === 1 ? "" : "s"}</span>`;

        return `<div class="chat-struct-card">
            <div class="chat-struct-header">
                <span class="chat-struct-title">📋 Plano de Ação Estruturado</span>
                ${summaryBadge}
                ${portPill}
                <button type="button" class="btn btn-secondary btn-sm chat-open-spec-btn">📐 Abrir Especificação</button>
            </div>
            ${itemsHtml}
            ${renderRawJsonDetails(obj, false)}
        </div>`;
    }

    // C) Intent Router
    if (typeof obj.intent === "string" && obj.intent.trim()) {
        const intentLabels = {
            QUESTION: "Dúvida direta",
            CORRECTION: "Correção de rota",
            QUICK_TASK: "Tarefa rápida",
            NEW_PROJECT: "Projeto Novo",
            FEATURE_OR_BUGFIX: "Feature / Correção",
            PROJECT_OR_FEATURE: "Projeto / Feature"
        };
        const rawIntent = obj.intent.trim().toUpperCase();
        const label = intentLabels[rawIntent] || rawIntent;
        const queries = Array.isArray(obj.missingSkillQueries) ? obj.missingSkillQueries.filter(Boolean) : [];
        const queriesHtml = queries.length > 0
            ? `<div class="spec-file-chips"><span class="field-hint">Skills a buscar:</span>${queries.map(q => `<span class="spec-file-chip">${escapeHtml(String(q))}</span>`).join("")}</div>`
            : "";
        const answerHtml = obj.directAnswer && String(obj.directAnswer).trim()
            ? `<div class="chat-struct-answer md-body">${renderMarkdown(String(obj.directAnswer))}</div>`
            : "";

        return `<div class="chat-struct-card chat-struct-compact">
            <div class="chat-struct-header">
                <span class="chat-struct-title">🧭 Triagem</span>
                <span class="plan-count">${escapeHtml(label)}</span>
            </div>
            ${obj.reason ? `<div class="chat-struct-reason">${formatInline(escapeHtml(String(obj.reason)))}</div>` : ""}
            ${queriesHtml}
            ${answerHtml}
            ${renderRawJsonDetails(obj, false)}
        </div>`;
    }

    // D) Clarification JSON
    if (obj.question && (Array.isArray(obj.options) || obj.needsClarification !== undefined)) {
        const opts = Array.isArray(obj.options) ? obj.options : [];
        const optsHtml = opts.length > 0
            ? `<ul class="chat-clarify-opts">${opts.map(o => `<li>${formatInline(escapeHtml(String(o?.label || o || "")))}${o?.recommended ? ` <span class="interaction-rec-badge">Recomendada</span>` : ""}</li>`).join("")}</ul>`
            : "";
        return `<div class="chat-struct-card chat-struct-compact">
            <div class="chat-struct-header">
                <span class="chat-struct-title">💬 Esclarecimento</span>
                ${obj.title ? `<span class="plan-count">${escapeHtml(String(obj.title))}</span>` : ""}
            </div>
            <div class="chat-struct-reason">${formatInline(escapeHtml(String(obj.question)))}</div>
            ${optsHtml}
            ${renderRawJsonDetails(obj, false)}
        </div>`;
    }

    // E) Generic JSON fallback — clean code block instead of double-spaced Markdown lines
    const lineCount = JSON.stringify(obj, null, 2).split("\n").length;
    return renderRawJsonDetails(obj, lineCount <= 18);
}

function renderAssistantContent(text) {
    if (!text) return "";

    const extracted = extractStructuredJsonPayload(text);
    if (extracted) {
        const parts = [];
        if (extracted.before) {
            parts.push(renderMarkdown(extracted.before));
        }
        parts.push(renderStructuredJsonCard(extracted.parsed));
        if (extracted.after) {
            parts.push(renderMarkdown(extracted.after));
        }
        return parts.join("");
    }

    let cleaned = String(text).replace(/(^|\n)\s*===WIREFRAME===\s*(?=\n|$)/gi, "$1\n## 🎨 Wireframe & Direção Visual\n");
    let verdictBadge = "";
    const verdictMatch = cleaned.match(/^\s*VERDICT:\s*(APPROVED|CHANGES_REQUESTED|REJECTED|PASS|FAIL)\b[^\n]*/i);
    if (verdictMatch) {
        const v = verdictMatch[1].toUpperCase();
        const isOk = v === "APPROVED" || v === "PASS";
        const label = isOk ? "✅ APROVADO" : "⚠️ AJUSTES SOLICITADOS";
        verdictBadge = `<div class="chat-verdict-row"><span class="chat-verdict-pill ${isOk ? "ok" : "warn"}">${label}</span></div>`;
        cleaned = cleaned.slice(verdictMatch[0].length).trim();
    }
    return verdictBadge + (cleaned ? renderMarkdown(cleaned) : "");
}

function enhanceRenderedContent(container) {
    wireCopyButtons(container);
    container.querySelectorAll(".chat-open-spec-btn").forEach((btn) => {
        btn.addEventListener("click", () => openSpecDocsModal());
    });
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
