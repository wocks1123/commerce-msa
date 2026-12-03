package dev.labs.commerce.inventory.core.inventory.application.usecase;

import dev.labs.commerce.inventory.core.inventory.application.usecase.dto.ConfirmOrderInventoryCommand;
import dev.labs.commerce.inventory.core.inventory.domain.*;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryErrorCode;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;

@Service
@Transactional
@RequiredArgsConstructor
@Slf4j
public class ConfirmOrderInventoryUseCase {

    private final InventoryRepository inventoryRepository;
    private final InventoryHistoryRepository inventoryHistoryRepository;

    public void execute(ConfirmOrderInventoryCommand command) {
        log.info("Confirming inventory: orderId={}, items={}",
                command.orderId(),
                command.items().stream()
                        .map(i -> "productId=" + i.productId() + ",qty=" + i.quantity())
                        .toList());
        // 다건 주문 간 데드락을 막기 위해 항상 productId 오름차순으로 행 락을 획득한다.
        List<ConfirmOrderInventoryCommand.Item> sortedItems = command.items().stream()
                .sorted(Comparator.comparing(ConfirmOrderInventoryCommand.Item::productId))
                .toList();

        for (ConfirmOrderInventoryCommand.Item item : sortedItems) {
            // 행 락을 먼저 획득한 뒤 멱등성을 확인해야 동일 orderId 동시 요청이 직렬화된다.
            Inventory inventory = inventoryRepository.findByIdWithLock(item.productId())
                    .orElseThrow(() -> new InventoryNotFoundException(InventoryErrorCode.INVENTORY_NOT_FOUND));

            if (inventoryHistoryRepository.existsByOrderIdAndProductIdAndOperationType(
                    command.orderId(), item.productId(), OperationType.CONFIRM)) {
                continue;
            }

            inventory.confirm(item.quantity());

            inventoryHistoryRepository.save(
                    InventoryHistory.confirm(command.orderId(), inventory, item.quantity(), Actor.ORDER_SERVICE)
            );
        }
    }
}
