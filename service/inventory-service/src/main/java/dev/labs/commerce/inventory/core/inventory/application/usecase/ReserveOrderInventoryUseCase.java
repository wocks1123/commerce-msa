package dev.labs.commerce.inventory.core.inventory.application.usecase;

import dev.labs.commerce.inventory.core.inventory.application.event.StockEventPublisher;
import dev.labs.commerce.inventory.core.inventory.application.event.StockReservationFailedEvent;
import dev.labs.commerce.inventory.core.inventory.application.usecase.dto.ReserveOrderInventoryCommand;
import dev.labs.commerce.inventory.core.inventory.application.usecase.dto.ReserveOrderInventoryResult;
import dev.labs.commerce.inventory.core.inventory.domain.Actor;
import dev.labs.commerce.inventory.core.inventory.domain.Inventory;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryHistory;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryHistoryRepository;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryRepository;
import dev.labs.commerce.inventory.core.inventory.domain.OperationType;
import dev.labs.commerce.inventory.core.inventory.domain.error.InsufficientStockException;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryErrorCode;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
@Transactional
@RequiredArgsConstructor
@Slf4j
public class ReserveOrderInventoryUseCase {

    private final InventoryRepository inventoryRepository;
    private final InventoryHistoryRepository inventoryHistoryRepository;
    private final StockEventPublisher stockEventPublisher;

    public ReserveOrderInventoryResult execute(ReserveOrderInventoryCommand command) {
        log.info("Reserving inventory: orderId={}, items={}",
                command.orderId(),
                command.items().stream()
                        .map(i -> "productId=" + i.productId() + ",qty=" + i.quantity())
                        .toList());
        List<ReserveOrderInventoryResult.ItemResult> results = new ArrayList<>();

        // 다건 주문 간 데드락을 막기 위해 항상 productId 오름차순으로 행 락을 획득한다.
        List<ReserveOrderInventoryCommand.Item> sortedItems = command.items().stream()
                .sorted(Comparator.comparing(ReserveOrderInventoryCommand.Item::productId))
                .toList();

        for (ReserveOrderInventoryCommand.Item item : sortedItems) {
            // 행 락을 먼저 획득한 뒤 멱등성을 확인해야 동일 orderId 동시 요청이 직렬화된다.
            Optional<Inventory> inventoryOpt = inventoryRepository.findByIdWithLock(item.productId());

            if (inventoryOpt.isEmpty()) {
                stockEventPublisher.publishStockReservationFailed(new StockReservationFailedEvent(
                        item.productId(),
                        command.orderId(),
                        item.quantity(),
                        InventoryErrorCode.INVENTORY_NOT_FOUND.getCode()
                ));
                throw new InventoryNotFoundException(InventoryErrorCode.INVENTORY_NOT_FOUND);
            }

            Inventory inventory = inventoryOpt.get();

            if (inventoryHistoryRepository.existsByOrderIdAndProductIdAndOperationType(
                    command.orderId(), item.productId(), OperationType.RESERVE)) {
                log.warn("Duplicate RESERVE detected. orderId={}, productId={}", command.orderId(), item.productId());
                continue;
            }

            try {
                inventory.reserve(item.quantity());
                inventoryHistoryRepository.save(
                        InventoryHistory.reserve(command.orderId(), inventory, item.quantity(), Actor.ORDER_SERVICE)
                );
            } catch (InsufficientStockException e) {
                stockEventPublisher.publishStockReservationFailed(new StockReservationFailedEvent(
                        inventory.getProductId(),
                        command.orderId(),
                        item.quantity(),
                        e.getErrorCode().getCode()
                ));
                throw e;
            }

            results.add(new ReserveOrderInventoryResult.ItemResult(
                    inventory.getProductId(),
                    inventory.getTotalQuantity(),
                    inventory.getAvailableQuantity()
            ));
        }

        return new ReserveOrderInventoryResult(command.orderId(), results);
    }

}
