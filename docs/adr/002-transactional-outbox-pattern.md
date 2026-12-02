# ADR-002: 주문/결제 이벤트 발행을 위한 Polling 기반 Transactional Outbox 도입

- **Status**: Accepted
- **Date**: 2026-06-24

## 배경

`order-service`와 `payment-service`는 DB 상태 변경과 Kafka 이벤트 발행이 함께 일관성을 유지해야 한다.
기존 `TransactionSynchronization.afterCommit()` 기반 발행은 DB 커밋 직후 프로세스 크래시나 Kafka 브로커 장애가 발생하면 이벤트가 영구 유실되어 주문, 결제, 재고 상태가 불일치하는 Dual-write 문제가 있었다.

## 고려한 대안

1. **`TransactionSynchronization.afterCommit()` 유지**
   - 구현이 단순하지만 DB 커밋과 브로커 발행 사이의 장애 구간에서 이벤트 유실을 방지할 수 없다.
2. **CDC(Debezium + Kafka Connect) 기반 Outbox**
   - 폴링 부하와 발행 지연이 낮지만, Kafka Connect, Debezium, PostgreSQL Logical Replication 등 운영 인프라 복잡도가 크게 늘어난다.
3. **Polling 기반 Transactional Outbox (채택)**
   - 동일 DB 트랜잭션에 `outbox_message`를 적재하고, 애플리케이션 스케줄러가 주기적으로 조회해 Kafka로 발행한다.

## 결정 및 근거

> **원칙**: 금전과 재고 정합성에 직결되는 도메인 이벤트는 별도 CDC 인프라 대신 DB 트랜잭션과 결합된 Polling Outbox로 at-least-once 발행을 보장한다.

- **트랜잭션 경계 강제 (`OutboxAppender`)**: `@Transactional(propagation = Propagation.MANDATORY)`를 지정해 비즈니스 트랜잭션 없이 이벤트가 적재되는 실수를 방지하고, 도메인 상태 변경과 `outbox_message` INSERT의 원자성을 보장한다.
- **다중 인스턴스 안전 폴링 (`OutboxRelay`, `OutboxRelayScheduler`)**:
  - `WHERE status = 'PENDING'` 부분 인덱스(`idx_outbox_message_id`)를 두고 1초 주기로 `ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED` 쿼리를 실행해 다중 인스턴스 기동 시에도 동일 row 중복 점유를 피한다.
  - `@Transactional` 프록시 적용을 위해 스케줄러(`OutboxRelayScheduler`)와 릴레이(`OutboxRelay`)를 별도 빈으로 분리했다.
- **적용 범위 차등**:
  - 금전과 재고 정합성에 직결되는 `order-service`와 `payment-service`에 우선 적용했다.
  - `product-service`(`afterCommit`)와 `inventory-service`의 `stock.reservation.failed`(`afterCompletion(ROLLBACK)`)는 상대적 영향도와 주문 만료 스케줄러(10분) 우회 복구 경로를 고려해 현 단계에서는 제외했다.

## 결과 및 한계

- **긍정적 결과**: 별도 CDC 인프라 없이 주문 및 결제 이벤트의 at-least-once 발행 보장을 확보했다. 발행 재시도로 인한 중복 메시지는 각 컨슈머의 멱등 처리로 흡수한다.
- **트레이드오프 및 한계**:
  - 폴링 주기(최대 1초)만큼 이벤트 전파 지연이 발생한다.
  - 현재 `OutboxRelay`에는 최대 재시도 제한, 백오프, `FAILED` 상태 격리가 없어 독약 메시지(Poison Pill) 누적 시 Head-of-Line 블로킹 위험이 있으며, 단일 트랜잭션 내 배치 Kafka I/O, `PUBLISHED` 레코드 정리 정책, `payment-service` 스케줄러 스레드풀 분리가 후속 고도화 과제로 남아 있다.

## 관련 PR

- [PR #56](https://github.com/wocks1123/commerce-msa/pull/56): `order-service` Transactional Outbox 도입
- [PR #57](https://github.com/wocks1123/commerce-msa/pull/57): `payment-service` Transactional Outbox 도입
