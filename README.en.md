# wms_warehouse-cloud · Open-Source WMS Microservices

**Spring Boot 3 + Spring Cloud + Nacos + RocketMQ + Vue · inventory you can prove is correct**

[中文](README.md) | [English](README.en.md)

> Keywords: WMS, warehouse management system, inventory management, multi-owner isolation, FEFO, batch & serial traceability, receiving & put-away, wave picking, stocktake difference approval, Java 21, Spring Boot 3, Spring Cloud Alibaba, Nacos, RocketMQ transactional messages, MyBatis-Plus, Vue, microservices

📌 [What it is](#what-it-is) · [Core loop & invariants](#core-loop--invariants) · [Functional Modules](#functional-modules) · [Highlights](#highlights) · [Quick Start](#quick-start) · [Architecture](#architecture) · [Quality gate](#quality-gate) · [Docs](#docs) · [Contributing](#contributing) · [Author & Contact](#author--contact) · [License](#license)

![Java](https://img.shields.io/badge/Java-21-orange.svg) ![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-green.svg) ![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2023.0.3-6db33f.svg) ![RocketMQ](https://img.shields.io/badge/RocketMQ-5.3.1-d77310.svg) ![e2e](https://img.shields.io/badge/e2e-8033%2F8033%20passing-brightgreen.svg) ![Gate](https://img.shields.io/badge/Gate-29%2F29%20VERIFY%20PASS-brightgreen.svg) ![UI](https://img.shields.io/badge/UI-65%2F65%20pages-brightgreen.svg) ![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)

---

> **For Java microservice teams that need production-grade inventory consistency.**
>
> Not another CRUD demo: a single inventory write entry, FEFO batch allocation, RocketMQ transactional messages, HMAC-signed internal APIs, SQL-level multi-owner isolation, PDA scanning checks, reverse logistics and QC closed loops, value-added services and consignment isolation, plus a configurable strategy engine — guarded by **8,033 end-to-end assertions and a 29-stage CI gate**.

**Why star it**: ① a single inventory write entry whose ledger identity is provable by `reconcile.mjs`; ② one-command startup for 8 services, dual databases and 83 Vue function pages with full documentation; ③ every release ships reproducible e2e assertions and real browser screenshots.

## What it is

Split from a monolith into **8 Spring Cloud services** with **162 master tables + 16 tables in a separate `wms_inventory` database**, versioned SQL migrations, and **83 Vue function pages** organized into **10 business domains**. It covers receiving and put-away, allocation/picking/shipping, stocktaking, inter-warehouse transfer, returns, QC sampling and master data, VAS/kitting, cross-docking, consignment VMI and production/MES issues.

<img src="docs/evidence/ui/首页工作台.png" width="85%" alt="Dashboard: inventory overview and workflow navigation">

## Core loop & invariants

| Invariant | Where it lives | How it is proven |
|---|---|---|
| **Single inventory write entry**: all stock changes go through `InventoryCoreService` and write `wms_inventory_txn` | `wms-inventory` | `qty_after - qty_before = qty_change` on every row; `node scripts/reconcile.mjs` reconciles business keys against ledger sums |
| **Idempotency before business checks**: replay `requestId` before status/quantity validation | `WmsIdempotentServiceImpl` + V5.5/V6.0 wrappers | Duplicate submits, callback redeliveries and offline sync replay the same result |
| **Compensable eventual consistency**: half message → local transaction → delivery, idempotent DLQ replay | RocketMQ TX messages + `V40OutboxService` | `bash scripts/backup-drill.sh`: break → detect → restore with 0 diff; 100/150 and 500 concurrency tests |
| **Fail-closed permissions + SQL-level owner isolation** | `PermissionChecker` / `V51~V60ApiPerms`, `OwnerScopeInterceptor` | Unauthorized reads 403, writes `40001`; `/internal/**` uses HMAC-SHA256 + nonce |
| **19-digit snowflake IDs stay strings** end-to-end | `LongIdJacksonConfig` + explicit `String.valueOf(id)` in Map responses | No precision loss in edit dialogs, master-detail saves or PDA task pool |

## Functional Modules

Sidebar navigation follows the warehouse business flow in **10 business domains / 83 function pages** (source of truth: `wms-web/src/router/menu-groups.js`, route paths unchanged; full per-page list in [WMS-功能清单-业务域版.md](docs/requirements/WMS-功能清单-业务域版.md)):

| Business domain | Main functions |
| --- | --- |
| Operations Overview | Dashboards, multi-owner view, KPI dictionary, reports, subscriptions, owner billing & traceability |
| Master Data | Warehouses, zones, locations, owners, SKUs, supplier/customer/carrier/team base, Excel import |
| Inbound | Dock appointments, inbound orders, receipt records, put-away tasks, tolerance / receipt diff / put-away override / receiving dashboard |
| Inventory & In-warehouse Operations | Stock query, ledger, locks, allocations, internal transfer, replenishment/de-shelving/cleaning, exceptions & adjustments, health scoring / replenishment advice / health dashboard |
| Outbound & Shipping | Outbound orders, order pool, waves, picking tasks, packing & loading, shipments, promise SLA / short-pick repick / fulfillment dashboard |
| Stocktaking & Transfer | Stocktake plans/orders/items, inter-warehouse transfers, in-transit stock, transfer discrepancies |
| QC & Value-added Services | QC orders/config, approvals, suggestions & compensation, VAS/kitting, cross-docking, consignment VMI |
| Reverse Logistics | RMA requests, return receiving & QC, disposal & traceability, return outbound |
| Integration & Devices | Open APIs & callbacks, printing, ERP/OMS/TMS/SRM adapters, notification channels, devices/hardware simulation, industry extensions, open API governance |
| Rules & Operations | Strategy config & decision logs, tiered billing, reconciliation & discrepancy tickets, alerts, task dispatch, tracing/slow SQL, DLQ replay, audit & configuration |

## Highlights

**Production core (V1.0 ~ V5.4, covered by the mainline gate)**

| Capability | Why it matters |
|---|---|
| **Single inventory write entry + FEFO** | All stock changes go through `InventoryCoreService` and write `wms_inventory_txn`; batches are allocated by expiry date (FIFO/FEFO switchable in V6.0) |
| **Transactional messages + incremental reconciliation** | No XA; local transactions and RocketMQ transactional messages keep stock consistent, with reconciliation and adjustment endpoints |
| **PDA four-way scan check** | SKU / location / batch / quantity must all match, otherwise zero writes; offline sync is idempotent |
| **Multi-owner SQL-level isolation** | Five-dimensional stock key plus MyBatis `OwnerScopeInterceptor`; unauthorized reads return 403 and writes `40001` |
| **Reverse logistics & QC closed loop** | Returns, disposal and QC sampling/freeze/concession approval keep stock conserved and traceable |
| **VAS, cross-docking & consignment** | Work-order completion gate, kitting/de-kitting, cross-dock virtual lane, `owner_type` SQL-level isolation and MES double idempotency |
| **A4 printing & name resolution** | Unified A4 print for all documents; foreign keys render business names instead of raw IDs |

**Scenario extensions (V5.5 ~ V8.2)**

| Version | Capability | Delivery scope |
|---|---|---|
| **V5.5 Integration & notifications** | Seven partner adapter families (ERP/OMS/TMS/SRM/ecommerce/store/SOAP), three-layer idempotency, PULL/ACK callback redelivery, simulated mail/SMS channels, supplier/customer returns | Demonstration scope (no real partners or gateways); 309/309 API + 49/49 UI assertions |
| **V5.6 Industry & hardware** | Device registry and simulated utilization, voice/PTL/RFID/scale/put-to-light simulation, cold-chain alerts, hazardous-material rules, 2D location map | Simulated scope; standalone verification 176/176 API + 63/63 UI, not in mainline gate |
| **V6.0 Rules & strategy engine** | 12 configurable rules with zero-DDL column-to-row layout, FIFO/FEFO switching, append-only decision log, tiered billing | Mainline gate; 328/328 API + 43/43 UI assertions |
| **V6.1 Reconciliation & difference closure** | Four-dimension invariant scan, clean baseline snapshots, five-state difference tickets, dual-person review and single-entry inventory core adjustment, append-only audit | Mainline gate; 357/357 API + 84/84 UI assertions; no new inventory write entry |
| **V6.2 Observability & operational resilience** | Trace tree and slow SQL TopN, idempotent dead-letter replay, alert state machine and silence windows, health score, append-only incident tickets | Mainline gate; 442/442 API + 74/74 UI assertions; zero inventory quantity writes |
| **V7.0 Analytics & open API governance** | 7 unified metrics from a single inventory caliber, idempotent snapshot recomputation and multidimensional dashboard, subscriptions, key rotation with grace period, zero-DDL rate policies, SLA | Mainline gate; 400/400 API + 69/69 UI assertions; read-only inventory caliber |
| **V7.1 Receiving tolerance · Outbound fulfillment · Inventory health** | Strictest-wins receiving tolerance rules and append-only decision logs, receipt diff closure and put-away override audit; promise SLA and breach logs, short-pick/repick state machine and stockout closure; health scoring, daily snapshots, replenishment advice and read-only CSV | Mainline gate; 424/424 API (162+144+118) + 53/53 UI assertions; 11 new tables, 10 pages, zero inventory quantity writes |
| **V8.0 Dimension closure** | Single-level multi-org with fail-closed org scope, 3-tier pack conversion (SKU-specific → SKU 0 → pack unit), SN rules with generate/allocate/verify | Mainline gate; 201/201 API assertions; 3 new tables, 3 pages; HMAC `/internal/org/scope`, zero inventory quantity writes |
| **V8.1 Document-level trace** | Read-only aggregation (5 inbound / 6 outbound nodes), time window and cap, empty-set semantics, optional `refOrderNo`/`txnType` txn filters | Mainline gate; 103/103 API assertions; zero DDL, 1 page; `readOnly=true`, zero inventory writes |
| **V8.2 Stocktake difference approval** | Reason-code dictionary, difference snapshot, submit/approve/reject state machine with built-in flow, `40821` unreviewed guard, post-unfreeze adjustment via `InventoryCoreService`, `dimension=REASON` report | Mainline gate; 127/127 API + 64/64 V8 UI assertions; 3 new tables, 2 pages; approval changes status only |

## Quick Start

> Prerequisites: **JDK 21 · Maven 3.9+ · MySQL 8 · Node 18+**  
> Nacos and RocketMQ are started by the script; set `MQ_ENABLED=false` to fall back to Feign.

```bash
git clone https://github.com/hustxia/wms_warehouse-cloud.git
cd wms_warehouse-cloud
bash scripts/db-init.sh
mvn package -DskipTests
(cd wms-web && npm ci)
bash scripts/cloud-up.sh --with-web          # http://127.0.0.1:9040
```

**Expected result**: Nacos `8848`, gateway `8100`, six business services `8141~8146`, frontend `9040`; open <http://127.0.0.1:9040> and log in with `admin / admin123` to see the dashboard.

> ⚠️ Run `cloud-up.sh --with-web` in the foreground of your own terminal. On multi-NIC machines add `--spring.cloud.nacos.discovery.ip=127.0.0.1`. Credentials are injected by the script or environment variables — never committed.

## Architecture

```mermaid
flowchart TB
  WEB[wms-web · Vue 2.7 · 9040] --> GW[wms-gateway · 8100]
  subgraph SRV["Spring Cloud services (Nacos)"]
    SYS[wms-system 8141] & MST[wms-master 8142] & INB[wms-inbound 8143]
    & OUT[wms-outbound 8144] & INV[wms-inventory 8145] & PDA[wms-pda 8146]
  end
  GW --> SRV
  INB & OUT & PDA -- "HMAC-signed Feign /internal/**" --> INV
  INB & OUT -. "RocketMQ TX messages" .-> MQ[(RocketMQ 5.3.1)]
  MQ -. "idempotent apply" .-> INV
  SRV --> DB[(MySQL 8 · wms_warehouse · 162 tables, V8.2)]
  INV --> INVDB[(MySQL 8 · wms_inventory · 16 tables)]
```

## Quality gate

| Check | Current result |
|---|---|
| `bash scripts/verify.sh --ci --skip-build --with-ui` | **VERIFY PASS**, 29 stages |
| API e2e assertions | **8,033/8,033** (V6.1 +357, V6.2 +442, V7.0 +400, V7.1 +424, V8.0 +201, V8.1 +103, V8.2 +127) |
| UI walkthrough | **65/65 pages, 70 screenshots, zero console errors**; dropdown/master-detail 34/34; V7.1 UI 53/53; V8 UI 64/64 |
| V5.6 standalone | **176/176 API + 63/63 UI** (simulated scope) |
| Backup drill / negative test | Break → detect → restore with **0 diff**; mutated assertion fails the gate |

## Docs

| Doc | Content |
|---|---|
| [CHANGELOG.md](docs/CHANGELOG.md) | Version history V1.0 → V8.2, implementation details and fixes |
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | Modules, topology, authentication and tech stack |
| [DESIGN.md](docs/DESIGN.md) | Consistency boundaries, idempotency and state machines |
| [VERIFICATION.md](docs/VERIFICATION.md) | e2e commands, assertion counts and verification evidence |
| [VERIFICATION-V8.md](docs/VERIFICATION-V8.md) | V8.0 / V8.1 / V8.2 verification report (431 API + 64 UI assertions and fixes) |
| [API.md](docs/API.md) | Internal APIs and core endpoints |
| [DEPLOYMENT.md](docs/DEPLOYMENT.md) | Startup, credentials, pitfalls and troubleshooting |

## Who it is for

**Good fit**: Java microservice teams needing reliable inventory accounting; technical evaluators studying WMS architecture; developers learning transactional messages and multi-tenant isolation.

**Not for**: readers looking for a minimal CRUD sample, or teams that do not want Nacos / RocketMQ / dual-database infrastructure.

## Contributing

Run `bash scripts/verify.sh --ci --skip-build --with-ui` before submitting a PR. See [CONTRIBUTING.md](.github/CONTRIBUTING.md) and [Issues](https://github.com/hustxia/wms_warehouse-cloud/issues).

## Author & Contact

- **Author**: Xiayuhong (GitHub [@hustxia](https://github.com/hustxia)), independent developer focused on open-source Java microservices and enterprise business systems;
- **GitHub**: <https://github.com/hustxia>;
- **Email**: <hustxiayuhong@126.com> — for bug reports, technical questions or collaboration. Please include the problem description, runtime environment (JDK / MySQL versions) and reproduction steps. Chinese email is preferred;
- **Issues / PRs**: <https://github.com/hustxia/wms_warehouse-cloud/issues>. Please run `bash scripts/verify.sh --ci --skip-build --with-ui` before submitting.

## Donation

This project is free and open source under Apache License 2.0 — no commercial edition, no feature held back. If it saved you time or helped you avoid a pitfall, you can support its maintenance via:

- **GitHub Sponsors**: <https://github.com/sponsors/hustxia> (monthly or one-time);
- **Free support matters just as much**: give it a ⭐ **Star**, report an **Issue**, send a **PR**, or share it with a colleague who needs it.

> Donations are entirely voluntary and come with no service commitment; they never affect how Issues or PRs are handled.

## License

[Apache License 2.0](./LICENSE)
