# ADR-001: 동기 REST 검증/예약과 비동기 Kafka 사후 처리 하이브리드 흐름

- **Status**: Accepted
- **Date**: 2026-03-16 (개정: 2026-07-31)

## 배경

상품(`product`), 재고(`inventory`), 주문(`order`), 결제(`payment`)가 4개 독립 서비스로 분리된 환경에서 주문~결제 흐름의 서비스 간 통신 방식을 결정해야 했다.
초기 구조처럼 주문 생성 시 비동기 이벤트(`order.created`)로 재고를 예약하면, 클라이언트에게 결제창 진입 전 재고 확보 여부를 즉시 응답할 수 없고, 결제에 진입하지 않은 주문까지 재고를 점유해 가용 재고가 불필요하게 잠기는 문제가 있었다.

## 고려한 대안

1. **전 구간 비동기 Saga (Kafka Choreography)**
   - 서비스 간 결합도는 낮지만, 결제창 진입 전 품절이나 검증 실패를 동기 응답으로 돌려줄 수 없고, 클라이언트 폴링과 보상 흐름이 복잡해진다.
2. **주문 생성(`POST /orders`) 시점 동기 재고 예약**
   - 즉시 품절 응답은 가능하지만, 결제를 시도하지 않고 이탈한 주문까지 재고를 선점해 인기 상품의 재고 가용성이 떨어진다.
3. **하이브리드 흐름: 결제 초기화 시점 동기 검증/예약 + 사후 처리 비동기 Kafka (채택)**
   - 사용자에게 즉각적인 확정이 필요한 검증과 예약 구간은 동기 REST로 처리하고, 결제 이후 상태 전파와 재고 확정/해제는 Kafka 이벤트로 분리한다.

## 결정 및 근거

> **원칙**: 사용자 응답 전에 확정되어야 하는 검증과 예약은 동기 REST로, 이후 상태 전파와 재고 확정/해제는 비동기 Kafka로 분리한다.

- **주문 생성 (`CreateOrderUseCase`)**: `product-service`를 동기 조회해 상품 상태와 가격을 검증한 뒤 `CREATED` 상태로만 생성한다. 이 시점에는 재고를 점유하지 않는다.
- **결제 초기화 (`InitializePaymentUseCase`)**: `order-service`에서 주문 원본(`CREATED` 상태, 고객, 금액, 통화, 품목)을 동기 대조한 뒤, 클라이언트 요청값이 아닌 **주문 원본 품목**으로 `inventory-service`에 동기 재고 예약을 수행한다.
  - 주문 검증을 재고 예약보다 앞에 두어, 변조되거나 결제 불가한 요청이 재고를 점유하지 않도록 차단한다.
  - 재고 부족 시 클라이언트에게 즉시 실패 응답을 반환하고, `inventory-service`는 롤백 시 `stock.reservation.failed`를 발행해 주문을 `ABORTED`로 정리한다.
- **결제 이후 사후 처리**: `payment.initialized / approved / failed / expired` → `order-service` 상태 전이 → `order.paid / aborted / expired` → `inventory-service` 재고 확정(`confirm`) 및 해제(`release`)를 Kafka 비동기 이벤트로 처리해 PG 콜백 경로의 응답 지연과 서비스 결합도를 낮춘다.

## 결과 및 한계

- **긍정적 결과**: 결제창 진입 전 재고 확보를 보장하면서도 결제 미진입 주문의 불필요한 재고 점유를 제거했다. 또한 결제 요청 시 주문 원본 대조를 통해 금액과 품목 변조를 방지했다.
- **트레이드오프 및 한계**:
  - `payment-service`가 `order-service`와 `inventory-service`에 동기 의존하므로 하위 서비스 장애가 결제 초기화로 전파된다(어댑터에서 503/504 의존성 예외로 매핑).
  - 현재 `CreateOrderUseCase`와 `InitializePaymentUseCase`의 `@Transactional` 내부에 동기 HTTP 호출이 포함되어 있어, 하위 서비스 지연 시 DB 커넥션 점유 문제 해소와 재고 예약 후 저장 실패 시 고아 예약 보상 처리가 후속 과제로 남아 있다.

## 관련 PR

- [PR #16](https://github.com/wocks1123/commerce-msa/pull/16): 결제 초기화 시점 동기 재고 예약으로 흐름 전환
- [PR #34](https://github.com/wocks1123/commerce-msa/pull/34): 주문 `CREATED` / `PENDING` 상태 분리
- [PR #58](https://github.com/wocks1123/commerce-msa/pull/58): 결제 초기화 요청 시 주문 원본 대조 적용
