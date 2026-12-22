---
name: github-workflow-pro
description: Professional GitHub workflow guide covering gh CLI automation, GitHub Actions CI/CD (Java/Maven, Node, Docker/GHCR, Releases), Conventional Commits, PR/Issue templates, branch protection, and secret hygiene. Use when configuring GitHub repositories, Actions pipelines, releases, or PR workflows.
---

# GitHub Workflow & Actions Pro

Use this guide when setting up or improving **GitHub** repositories, **CI/CD with GitHub Actions**, automated releases, or **`gh` CLI** automation.

## 1. Everyday `gh` CLI Automation
Verify authentication first (`gh auth status`):
```powershell
gh repo view
gh repo create my-app --private --source=. --remote=origin --push

# Pull Requests
gh pr create --title "feat: add export endpoint" --body-file pr_body.md
gh pr checks --watch
gh pr merge --squash --delete-branch

# Issues & Releases
gh issue list --state open
gh release create v1.0.0 target/app.jar --generate-notes

# Actions debugging
gh run list --limit 10
gh run view <RUN_ID> --log-failed
```

## 2. GitHub Actions CI (Java 25 + Maven Example)
Follow least-privilege **`permissions:`** and pin caching properly:
```yaml
name: CI
on:
  push:
    branches: [main]
  pull_request:
    branches: [main]

permissions:
  contents: read

concurrency:
  group: ci-${{ github.ref }}
  cancel-in-progress: true

jobs:
  build-and-test:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '25'
          cache: maven
      - run: mvn -B test
      - run: mvn -B package -DskipTests
      - uses: actions/upload-artifact@v4
        if: github.ref == 'refs/heads/main'
        with:
          name: app-jar
          path: target/*.jar
```
- **Node.js projects:** swap `setup-java` with `actions/setup-node@v4` (`cache: 'npm'`), then `npm ci`, `npm run lint`, `npm test`, `npm run build`.
- **Release on tag (`v*`):** trigger a separate workflow with `permissions: { contents: write }` using `gh release create` or `softprops/action-gh-release`.
- **Container image to GHCR:** authenticate with `GITHUB_TOKEN` (`permissions: { contents: read, packages: write }`) and tag with both `sha` and semver.

## 3. Repository Hygiene & Templates
- **Conventional Commits:** `feat:`, `fix:`, `docs:`, `refactor:`, `test:`, `chore:` — enables clean changelogs and `--generate-notes`.
- **`.github/pull_request_template.md`:** include short sections for *Resumo*, *Como testar*, *Checklist* (testes passam, sem segredos, sem arquivos temporários).
- **`.github/dependabot.yml`:** schedule weekly dependency updates (`maven`, `npm`, `github-actions`).
- **Branch protection on `main`:** require PR review + passing CI checks before merge; disallow force-push.
- **Secret hygiene:** never commit tokens, `.env`, `settings.json`, or keystores; use **Repository / Environment Secrets** (`${{ secrets.MY_SECRET }}`) and enable Secret Scanning + Push Protection.
