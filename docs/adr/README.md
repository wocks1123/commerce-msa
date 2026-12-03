# Architecture Decision Records (ADR)

프로젝트의 주요 아키텍처 및 설계 의사결정과 대안 검토 근거를 기록한다.

| 번호 | 제목 | 상태 | 날짜 |
|---|---|---|---|
| [ADR-001](001-hybrid-sync-async-order-flow.md) | 동기 REST 검증/예약과 비동기 Kafka 사후 처리 하이브리드 흐름 | Accepted | 2026-03-16 (개정: 2026-07-31) |
| [ADR-002](002-transactional-outbox-pattern.md) | 주문/결제 이벤트 발행을 위한 Polling 기반 Transactional Outbox 도입 | Accepted | 2026-06-24 |
| [ADR-003](003-inventory-concurrency-control.md) | 재고 변경 동시성 제어를 위한 비관적 락과 productId 정렬 락 획득 | Accepted | 2026-12-03 |
