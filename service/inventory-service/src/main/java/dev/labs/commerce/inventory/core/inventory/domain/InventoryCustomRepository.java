package dev.labs.commerce.inventory.core.inventory.domain;

import java.util.Optional;

public interface InventoryCustomRepository {

    /**
     * 재고 행에 비관적 쓰기 락(SELECT ... FOR UPDATE)을 걸고 조회한다.
     * 재고 수량을 변경하는 모든 경로는 이 메서드로 조회해야 한다.
     * 여러 행을 잠글 때는 데드락 방지를 위해 반드시 productId 오름차순으로 호출한다.
     */
    Optional<Inventory> findByIdWithLock(Long productId);

}
