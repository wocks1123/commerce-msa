# ADR-003: 재고 변경 동시성 제어를 위한 비관적 락과 productId 정렬 락 획득

- **Status**: Accepted
- **Date**: 2026-12-03

## 배경

`inventory-service`의 `Inventory` 엔티티는 `@Version`만 선언되어 있었고, 충돌 처리나 재시도, 비관적 락이 없었다. 재현 테스트(Testcontainers PostgreSQL, `ReserveOrderInventoryConcurrencyIntegrationTest`)에서 다음 문제가 확인되었다.

| 시나리오 | 결과 |
|---|---|
| 재고 10개 상품에 50건 동시 예약 | 8건만 성공, 42건 `ObjectOptimisticLockingFailureException`(HTTP 500). 재고가 충분한데도 실패해 2개가 판매되지 않고 남음 |
| `[P1, P2]` vs `[P2, P1]` 다건 예약 20쌍 동시 요청 | 40건 중 5건만 성공, 31건 낙관적 락 실패, 4건 PostgreSQL `deadlock detected`(`CannotAcquireLockException`) |
| 동일 `orderId` 동시 중복 예약 10건 | 데이터는 1회만 반영됐지만 9건이 유니크 인덱스 위반(`DataIntegrityViolationException`)으로 HTTP 500 |

원인은 다음과 같다.

- **락 부재**: 충돌한 트랜잭션이 커밋 시점에 그대로 실패했다. 재고 부족이 아니라 단지 경합에서 졌다는 이유로 주문이 거절됐다.
- **락 획득 순서 비결정**: `ReserveOrderInventoryUseCase` / `ConfirmOrderInventoryUseCase`가 요청 품목 순서대로 행을 변경해, 서로 역순으로 행을 잠그는 트랜잭션 사이에 데드락이 발생했다.
- **check-then-act 멱등성 체크**: 이력 존재 여부(`existsBy...`)를 락 없이 먼저 확인했기 때문에, 동일 `orderId` 동시 요청이 모두 체크를 통과한 뒤 유니크 인덱스에서 충돌했다.
- **요청 내 중복 `productId`**: 첫 항목의 이력이 저장된 뒤 두 번째 항목이 멱등성 체크에 걸려 오류 없이 누락됐다.

## 고려한 대안

1. **`@Version` 낙관적 락 + 재시도**
   - 경합이 낮을 때 락 대기가 없다는 장점이 있다.
   - 인기 상품처럼 경합이 집중되는 재고 예약에서는 재시도가 연쇄적으로 몰려 지연과 실패가 커진다.
   - UseCase가 클래스 레벨 `@Transactional`이라 재시도는 트랜잭션 바깥 계층에서 감싸야 하고, `spring-retry` 의존성 추가도 필요하다.
   - 동일 `orderId` 동시 요청의 check-then-act 문제는 별도로 해결해야 한다.
2. **원자적 조건부 UPDATE** (`UPDATE ... SET reserved = reserved + ? WHERE available >= ?`)
   - 락 대기 시간이 가장 짧다.
   - 도메인 모델(`Inventory.reserve()`)의 검증 로직이 SQL로 이동해 도메인 규칙이 분산되고, 변경 후 상태를 이력(`InventoryHistory`)에 기록하려면 재조회가 필요하다.
3. **비관적 쓰기 락(`PESSIMISTIC_WRITE`) + `productId` 정렬 (채택)**
   - `SELECT ... FOR UPDATE`로 행을 먼저 잠그고 도메인 메서드로 상태를 변경한다.

## 결정 및 근거

> **원칙**: 재고 행을 변경하는 모든 경로는 행 락을 먼저 획득하고, 여러 행을 잠글 때는 항상 `productId` 오름차순으로 획득한다.

- **비관적 쓰기 락 (`InventoryRepository.findByIdWithLock`)**
  - Querydsl `setLockMode(LockModeType.PESSIMISTIC_WRITE)`로 구현했다 (`InventoryCustomRepository` / `infra/persistence/InventoryRepositoryImpl`). order-service의 `SalesOrderRepository.findByIdWithLock`과 같은 패턴이다.
  - 예약(`Reserve`), 확정(`Confirm`), 해제(`Release`), 입고(`IncreaseInventoryQuantity`) 등 재고 행을 변경하는 모든 UseCase에 동일하게 적용했다. 한 경로라도 락 없이 변경하면 다른 경로의 락이 무의미해지기 때문이다.
  - 경합이 많은 재고 예약 특성상, 재시도보다 짧은 대기 후 순차 처리하는 편이 예측 가능하다.
  - `@Version`은 락을 거치지 않는 변경 경로가 추가될 경우를 대비한 안전장치로 유지한다.
- **`productId` 오름차순 락 획득**
  - 다건 처리 UseCase(`Reserve`, `Confirm`)는 품목을 `productId` 오름차순으로 정렬한 뒤 순회한다. 모든 트랜잭션이 같은 순서로 락을 잡으므로 순환 대기가 생기지 않는다.
  - 비관적 락은 순회 중 락을 하나씩 잡기 때문에 락 보유 구간이 길어진다. 따라서 정렬은 비관적 락 도입의 필수 전제다.
- **락 획득 후 멱등성 체크**
  - "행 락 획득 → 이력 확인 → 상태 변경" 순서로 바꿨다. 동일 `orderId` 요청은 같은 행 락에서 직렬화되고, 뒤따르는 요청은 READ COMMITTED에서 앞선 요청이 커밋한 이력을 보고 건너뛴다. 결과적으로 중복 요청도 오류 없이 성공(멱등) 응답을 받는다.
  - `Release`는 기존 동작(RESERVE 이력이 없으면 재고 행 존재 여부와 무관하게 건너뜀)을 유지하기 위해, 락 조회 결과가 비어 있어도 이력 확인 후에만 `InventoryNotFoundException`을 던진다.
- **요청 내 중복 `productId` 거부**
  - `ReserveOrderInventoryCommand` / `ConfirmOrderInventoryCommand` 생성 시 중복을 검증해 `ValidationException(DUPLICATE_PRODUCT_IN_REQUEST)`(HTTP 400)으로 거부한다.
  - 수량 합산도 검토했지만, 예약·확정 품목은 주문 원본에서 만들어 전달되므로 중복은 상위 데이터 이상 신호다. 조용히 합산하거나 멱등성 체크로 누락시키기보다 명시적으로 실패시키는 쪽을 택했다. 재고 이력의 유니크 키도 `(order_id, product_id, operation_type)` 단위라 상품당 1건이 자연스럽다.

## 결과 및 한계

- **긍정적 결과**: 같은 재현 테스트가 모두 통과한다.

  | 시나리오 | 수정 후 결과 |
  |---|---|
  | 재고 10개 상품에 50건 동시 예약 | 정확히 10건 성공, 40건 재고 부족(409), 예상치 못한 예외 0건 |
  | `[P1, P2]` vs `[P2, P1]` 20쌍 | 40건 모두 성공, 데드락 0건 |
  | 동일 `orderId` 동시 중복 예약 10건 | 10건 모두 성공, 예약은 1회만 반영 |

- **트레이드오프 및 한계**:
  - 같은 상품에 대한 요청은 직렬화되므로 단일 인기 상품의 처리량은 트랜잭션 길이에 반비례한다. 트랜잭션 안에 외부 I/O를 두지 않는 것으로 락 보유 시간을 짧게 유지해야 한다.
  - 락 대기 시간 제한(`lock_timeout`)이 설정되어 있지 않다. 락 대기 중에도 DB 커넥션을 점유하므로, 극단적 경합 시 커넥션 풀 고갈로 번질 수 있다. 락 타임아웃 설정과 타임아웃 예외의 HTTP 상태 매핑(503 등)은 후속 과제로 남긴다.
  - Kafka 컨슈머 경로(`Confirm`, `Release`)는 데드락이 사라졌지만, 예외 발생 시에는 여전히 바인더 재시도 후 DLQ로 이동한다.
  - 극단적인 핫 아이템 트래픽(초당 수천 건 이상)에는 Redis 기반 선차감이나 재고 버킷 분할 같은 별도 설계가 필요하다.

## 관련 Issue

- [Issue #64](https://github.com/wocks1123/commerce-msa/issues/64): 재고 예약 동시성 제어 및 다건 주문 데드락 방지
