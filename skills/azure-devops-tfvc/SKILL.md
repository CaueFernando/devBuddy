---
name: azure-devops-tfvc
description: Azure DevOps and TFVC (Team Foundation Version Control) guide covering tf.exe commands, Local vs Server workspaces, shelvesets, conflict resolution, azure-pipelines.yml CI/CD, az devops Work Items/PRs, and git-tfs migration. Use when working with TFVC, TFS, or Azure DevOps repositories and pipelines.
---

# Azure DevOps & TFVC Guide

Use this guide when maintaining repositories on **TFVC (Team Foundation Version Control)**, running **`tf.exe`** commands, writing **`azure-pipelines.yml`**, or automating **Azure DevOps** boards/PRs.

## 1. TFVC Core Commands (`tf.exe`)
Common daily workflow (run from inside a mapped workspace directory):
```powershell
# Inspect workspace mappings and server connection
tf workspaces
tf workfold

# Sync latest version from server
tf get
tf get /recursive
tf get /preview          # Dry-run: see what would change

# Pending changes (status / diff)
tf status
tf diff

# Edit, add, rename, delete
tf checkout path/to/File.java   # Needed in Server workspaces (makes file writable)
tf add path/to/NewFile.java
tf rename OldName.java NewName.java
tf delete path/to/Obsolete.java

# Undo local change safely (WARNING: discards edits on listed file!)
tf undo path/to/File.java

# Shelve work-in-progress (TFVC equivalent of git stash / draft patch)
tf shelve "feat-ajuste-x" /comment:"WIP before review"
tf shelvesets /owner:*
tf unshelve "feat-ajuste-x"

# Check-in (always review tf status first!)
tf checkin /comment:"fix: corrige validacao de pagamento"

# Resolve conflicts after tf get
tf resolve /auto:AcceptMerge
tf history path/to/File.java /stopafter:10
```

## 2. Local vs Server Workspaces (Crucial Pitfall!)
- **Local Workspace** (modern default): files are writable locally; TFVC auto-detects adds/edits/deletes offline.
- **Server Workspace** (common in large legacy TFS/Azure DevOps orgs): files stay **read-only** on disk until you run `tf checkout <file>`. Never blindly force-remove the read-only attribute to bypass `tf checkout` — pending changes may be missed during check-in!
- Keep generated artifacts (`target/`, `node_modules/`, `bin/`, `obj/`, `.devbuddy/`) excluded via **`.tfignore`** (works similarly to `.gitignore`).

## 3. Never Destructively Check In or Undo Without Confirmation
- Always run `tf status` before `tf checkin` or `tf undo`.
- Check for leftover temp files, local configs, or secrets before checking in.
- In shared teams, prefer **shelvesets** for WIP backups or code review drafts.

## 4. `azure-pipelines.yml` Essentials
Standard Maven + Java 25 (or Node) CI pipeline structure:
```yaml
trigger:
  branches:
    include: [ main ]

pool:
  vmImage: ubuntu-latest

steps:
  - task: Cache@2
    inputs:
      key: 'maven | "$(Agent.OS)" | **/pom.xml'
      restoreKeys: 'maven | "$(Agent.OS)"'
      path: $(Pipeline.Workspace)/.m2/repository

  - task: Maven@4
    inputs:
      mavenPomFile: 'pom.xml'
      goals: 'verify'
      options: '-B -Dmaven.repo.local=$(Pipeline.Workspace)/.m2/repository'
      javaHomeOption: 'JDKVersion'
      jdkVersionOption: '1.25'
      publishJUnitResults: true
      testResultsFiles: '**/surefire-reports/TEST-*.xml'
```
- Store secrets in **Azure DevOps Variable Groups** (linked to Azure Key Vault whenever possible) — never paste tokens into `azure-pipelines.yml`.
- For TFVC repos using Classic or YAML pipelines, pin clean workspace sync (`clean: true`) when builds behave inconsistently across agents.

## 5. Azure DevOps CLI (`az devops`) & Work Items
```powershell
az extension add --name azure-devops
az devops configure --defaults organization=https://dev.azure.com/<ORG> project=<PROJECT>

# Work items & PRs
az boards work-item show --id 12345
az repos pr list --status active
az repos pr create --title "feat: ..." --source-branch feat/x --target-branch main
```

## 6. Migrating TFVC → Git (`git-tfs`)
When planning a migration off TFVC while preserving history:
- Use **`git-tfs`** (`git tfs clone https://dev.azure.com/<ORG> $/Project/Main --branches=auto`).
- Migrate **one branch trunk first**, scrub oversized binaries/secrets, rewrite `.tfignore` → `.gitignore`, and validate build/tests before cutting over team permissions (leave TFVC read-only for audit).
