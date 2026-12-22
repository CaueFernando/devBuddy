---
name: azure-cloud-guide
description: Microsoft Azure engineering patterns covering az CLI, Managed Identity with DefaultAzureCredential, Key Vault secrets, App Service, Container Apps, Functions, Blob Storage, Service Bus, OpenTelemetry, and Bicep IaC. Use when designing, integrating, or deploying apps on Microsoft Azure.
---

# Microsoft Azure Engineering Guide

Use this guide when integrating services with **Microsoft Azure**, provisioning infrastructure, or deploying Spring Boot / Node.js / Python applications to Azure.

## 1. Zero-Secret Authentication (Golden Rule)
- **Never hardcode connection strings, storage keys, or client secrets** in code, `application.yml`, or Git.
- Always prefer **Microsoft Entra ID Managed Identity** in Azure paired with **`DefaultAzureCredential`** (works seamlessly with `az login` locally and Managed Identity in production!):
  - **Java / Spring Boot:** Spring Cloud Azure (`spring-cloud-azure-starter-*`) or Azure SDK (`com.azure:azure-identity` → `new DefaultAzureCredentialBuilder().build()`).
  - **Node.js / TS:** `@azure/identity` → `new DefaultAzureCredential()`.
  - **Python:** `azure-identity` → `DefaultAzureCredential()`.
- Local dev bootstrap:
  ```powershell
  az login
  az account show
  az account set --subscription "<SUBSCRIPTION_NAME_OR_ID>"
  ```

## 2. Picking the Right Compute Service
| Workload | Best Azure Service |
|---|---|
| Standard REST API / monolith (Java, Node, .NET) | **Azure App Service** (Linux container or runtime) |
| Microservices, workers, scale-to-zero HTTP/events | **Azure Container Apps** (KEDA built-in) |
| Lightweight event-driven triggers / cron jobs | **Azure Functions** |
| Static SPA (React/Vite/HTML) + optional API | **Azure Static Web Apps** |

## 3. Core Services & Patterns
- **Azure Key Vault:** store secrets/certs/keys; grant **`Key Vault Secrets User`** RBAC role to the app's Managed Identity (avoid legacy access policies on new vaults). Use Key Vault references in App Service / Container Apps settings.
- **Azure Blob Storage:** stream large files (`BlobClient.downloadStream` / `upload`) instead of loading into memory. For browser uploads/downloads, generate short-lived **User Delegation SAS** tokens signed via Managed Identity.
- **Azure Service Bus / Queue Storage:** use dead-letter queues (DLQ), explicit retry/backoff, idempotent message handlers, and peek-lock completion only after DB commit succeeds.
- **Azure SQL / PostgreSQL Flexible Server:** enforce TLS (`sslmode=require`), connection pooling (HikariCP tuned for container vCPUs), and prefer Entra ID token auth over static passwords when supported.
- **Observability:** instrument with **Application Insights / OpenTelemetry** (`applicationinsights-agent` for Java zero-code instrumentation or `@azure/monitor-opentelemetry` for Node), correlating trace IDs across HTTP and Service Bus.

## 4. Infrastructure as Code (Bicep)
Prefer concise **Bicep** templates (`infra/main.bicep`) over click-ops:
- Parameterize `environment` (`dev`, `prod`), `location`, and naming prefixes.
- Enable `httpsOnly: true`, `minTlsVersion: '1.2'`, `ftpsState: 'Disabled'`, and system-assigned `identity: { type: 'SystemAssigned' }`.
- Validate before deploying:
  ```powershell
  az bicep build --file infra/main.bicep
  az deployment group what-if --resource-group rg-app-dev --template-file infra/main.bicep
  ```

## 5. Security & Cost Checklist
- Verify `.gitignore` excludes `local.settings.json`, `.env`, and publish profiles.
- Tag resources (`env`, `owner`, `app`) for cost tracking and clean teardown.
- Confirm health check endpoints (`/actuator/health` or `/health`) return 200 without leaking secrets or stack traces.
