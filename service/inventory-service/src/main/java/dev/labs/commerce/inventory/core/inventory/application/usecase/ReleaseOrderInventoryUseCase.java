package dev.labs.commerce.inventory.core.inventory.application.usecase;

import dev.labs.commerce.inventory.core.inventory.application.usecase.dto.ReleaseOrderInventoryCommand;
import dev.labs.commerce.inventory.core.inventory.domain.Actor;
import dev.labs.commerce.inventory.core.inventory.domain.Inventory;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryHistory;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryHistoryRepository;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryRepository;
import dev.labs.commerce.inventory.core.inventory.domain.OperationType;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryErrorCode;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.Set;

@Service
@Transactional
@RequiredArgsConstructor
@Slf4j
public class ReleaseOrderInventoryUseCase {

    private final InventoryRepository inventoryRepository;
    private final InventoryHistoryRepository inventoryHistoryRepository;

    public void execute(ReleaseOrderInventoryCommand command) {
        log.info("Releasing inventory: orderId={}, productId={}, quantity={}",
                command.orderId(), command.productId(), command.quantity());

        // 행 락을 먼저 획득한 뒤 멱등성을 확인해야 동일 orderId 동시 요청이 직렬화된다.
        Optional<Inventory> inventoryOpt = inventoryRepository.findByIdWithLock(command.productId());

        Set<OperationType> ops = inventoryHistoryRepository.findOperationTypesByOrderIdAndProductId(
                command.orderId(), command.productId());

        if (ops.contains(OperationType.RELEASE)) {
            log.info("Already released, skipping: orderId={}, productId={}", command.orderId(), command.productId());
            return;
        }

        if (!ops.contains(OperationType.RESERVE)) {
            log.info("No RESERVE history found, skipping release: orderId={}, productId={}", command.orderId(), command.productId());
            return;
        }

        Inventory inventory = inventoryOpt
                .orElseThrow(() -> new InventoryNotFoundException(InventoryErrorCode.INVENTORY_NOT_FOUND));

        inventory.release(command.quantity());

        inventoryHistoryRepository.save(
                InventoryHistory.release(command.orderId(), inventory, command.quantity(), Actor.ORDER_SERVICE)
        );
    }
}
