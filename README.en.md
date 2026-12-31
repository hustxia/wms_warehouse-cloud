# wms_warehouse-cloud

**Open-source WMS microservices · inventory you can prove is correct**

[中文](README.md) | [English](README.en.md)

📌 [Quick Start](#quick-start) · [Highlights](#highlights) · [Architecture](#architecture) · [Docs](#docs) · [Contributing](#contributing) · [Author & Donation](#author--contact) · [License](#license)

![Java](https://img.shields.io/badge/Java-21-orange.svg) ![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-green.svg) ![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2023.0.3-6db33f.svg) ![RocketMQ](https://img.shields.io/badge/RocketMQ-5.3.1-d77310.svg) ![e2e](https://img.shields.io/badge/e2e-5342%2F5342%20passing-brightgreen.svg) ![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)

---

> **For Java microservice teams that need production-grade inventory consistency.**
>
> Not another CRUD demo: a single inventory write entry, FEFO batch allocation, RocketMQ transactional messages, HMAC-signed internal APIs, PDA scanning checks, multi-owner isolation, reverse logistics and QC closed loops, value-added services and consignment isolation — guarded by **5,342 end-to-end assertions and a 19-stage CI gate**.

## What it is

Split from a monolith into **8 Spring Cloud services** with **99 master tables + a separate `wms_inventory` database**. It covers receiving and put-away, allocation/picking/shipping, stocktaking, inter-warehouse transfer, returns, QC sampling and master data, VAS/kitting, cross-docking, consignment VMI and production/MES issues.

<img src="docs/evidence/ui/首页工作台.png" width="70%" alt="Dashboard: inventory overview and workflow navigation">

<img src="docs/evidence/v3.1/PDA扫码作业.png" width="25%" alt="PDA scanning: four-way error prevention">

## Highlights

| Capability | Why it matters |
|---|---|
| **Single inventory write entry + FEFO** | All stock changes go through `InventoryCoreService` and write `wms_inventory_txn`; batches are allocated by expiry date |
| **Transactional messages + incremental reconciliation** | No XA; local transactions and RocketMQ transactional messages keep stock consistent, with reconciliation and adjustment endpoints |
| **PDA four-way scan check** | SKU / location / batch / quantity must all match, otherwise zero writes; offline sync is idempotent |
| **Multi-owner SQL-level isolation** | Five-dimensional stock key plus MyBatis `OwnerScopeInterceptor`; unauthorized reads return 403 and writes `40001` |
| **Reverse logistics & QC closed loop** | Returns, disposal and QC sampling/freeze/concession approval keep stock conserved and traceable |
| **One-command quality gate** | `scripts/verify.sh --ci` runs DB init, build, e2e, reconciliation, UI checks, backup drill and negative tests |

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

**Expected result**: gateway on `8100`, frontend on `9040`; open <http://127.0.0.1:9040> and log in with `admin / admin123` to see the dashboard.

> ⚠️ Run `cloud-up.sh` in the foreground of your own terminal. On multi-NIC machines add `--spring.cloud.nacos.discovery.ip=127.0.0.1`. Credentials are injected by the script or environment variables — never committed.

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
  SRV --> DB[(MySQL 8 · wms_warehouse)]
  INV --> INVDB[(MySQL 8 · wms_inventory)]
```

## Docs

| Doc | Content |
|---|---|
| [CHANGELOG.md](docs/CHANGELOG.md) | Version history V1.0 → V5.4, implementation details and fixes |
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | Modules, topology, authentication and tech stack |
| [DESIGN.md](docs/DESIGN.md) | Consistency boundaries, idempotency and state machines |
| [VERIFICATION.md](docs/VERIFICATION.md) | e2e commands, assertion counts and verification evidence |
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
