package dev.labs.commerce.inventory.core.inventory.application.usecase.dto;

import dev.labs.commerce.common.error.ValidationException;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryErrorCode;

import java.util.List;

public record ReserveOrderInventoryCommand(
        String orderId,
        List<Item> items
) {
    public ReserveOrderInventoryCommand {
        // 예약 이력은 (orderId, productId) 단위로 멱등성을 판단하므로 요청 내 상품은 유일해야 한다.
        long distinctCount = items.stream().map(Item::productId).distinct().count();
        if (distinctCount != items.size()) {
            throw new ValidationException(InventoryErrorCode.DUPLICATE_PRODUCT_IN_REQUEST);
        }
    }

    public record Item(
            Long productId,
            int quantity
    ) {
        public Item {
            if (quantity <= 0) {
                throw new ValidationException(InventoryErrorCode.INVALID_QUANTITY);
            }
        }
    }
}
