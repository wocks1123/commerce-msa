package dev.labs.commerce.inventory.core.inventory.application.usecase;

import dev.labs.commerce.inventory.core.inventory.application.usecase.dto.ReserveOrderInventoryCommand;
import dev.labs.commerce.inventory.core.inventory.domain.Inventory;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryHistoryRepository;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryRepository;
import dev.labs.commerce.inventory.core.inventory.domain.OperationType;
import dev.labs.commerce.inventory.core.inventory.domain.error.InsufficientStockException;
import dev.labs.commerce.inventory.support.AbstractIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 재고 예약 동시성 검증 (Issue #64).
 * <p>
 * 실패는 두 종류로 분류한다.
 * <ul>
 *     <li>{@link InsufficientStockException}: 재고 부족으로 인한 정상 거절 (HTTP 409)</li>
 *     <li>그 외 예외: 락 충돌·데드락·제약 위반 등 처리되지 않은 예외 (HTTP 500)</li>
 * </ul>
 */
class ReserveOrderInventoryConcurrencyIntegrationTest extends AbstractIntegrationTest {

    private static final int TIMEOUT_SECONDS = 60;

    @Autowired
    private ReserveOrderInventoryUseCase reserveOrderInventoryUseCase;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private InventoryHistoryRepository inventoryHistoryRepository;

    @Test
    @DisplayName("재고 10개 상품에 50건 동시 예약 시 정확히 10건만 성공하고 나머지는 재고 부족으로 거절된다")
    void concurrentReserve_onSingleProduct_succeedsExactlyStockCount() throws Exception {
        // given
        final long productId = createInventory(10);
        final int requestCount = 50;
        final List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < requestCount; i++) {
            tasks.add(reserveTask(UUID.randomUUID().toString(), List.of(item(productId, 1))));
        }

        // when
        final List<Throwable> failures = runConcurrently(tasks);

        // then
        final List<Throwable> unexpected = unexpectedFailures(failures);
        assertThat(unexpected)
                .as("처리되지 않은 예외(500): %s", summarize(unexpected))
                .isEmpty();
        assertThat(requestCount - failures.size()).isEqualTo(10);
        final Inventory result = inventoryRepository.findById(productId).orElseThrow();
        assertThat(result.getReservedQuantity()).isEqualTo(10);
        assertThat(result.getAvailableQuantity()).isZero();
    }

    @Test
    @DisplayName("[P1, P2]와 [P2, P1] 순서의 다건 예약 20쌍을 동시에 요청해도 데드락 없이 모두 성공한다")
    void concurrentReserve_withReversedItemOrder_completesWithoutDeadlock() throws Exception {
        // given
        final long productId1 = createInventory(100);
        final long productId2 = createInventory(100);
        final int pairCount = 20;
        final List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < pairCount; i++) {
            tasks.add(reserveTask(UUID.randomUUID().toString(),
                    List.of(item(productId1, 1), item(productId2, 1))));
            tasks.add(reserveTask(UUID.randomUUID().toString(),
                    List.of(item(productId2, 1), item(productId1, 1))));
        }

        // when
        final List<Throwable> failures = runConcurrently(tasks);

        // then
        assertThat(failures)
                .as("실패한 요청: %s", summarize(failures))
                .isEmpty();
        assertThat(inventoryRepository.findById(productId1).orElseThrow().getReservedQuantity())
                .isEqualTo(pairCount * 2);
        assertThat(inventoryRepository.findById(productId2).orElseThrow().getReservedQuantity())
                .isEqualTo(pairCount * 2);
    }

    @Test
    @DisplayName("동일 orderId로 동시에 중복 예약해도 1회만 반영되고 모든 요청이 성공한다")
    void concurrentReserve_withSameOrderId_appliesOnlyOnce() throws Exception {
        // given
        final long productId = createInventory(100);
        final String orderId = UUID.randomUUID().toString();
        final int requestCount = 10;
        final List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < requestCount; i++) {
            tasks.add(reserveTask(orderId, List.of(item(productId, 3))));
        }

        // when
        final List<Throwable> failures = runConcurrently(tasks);

        // then
        assertThat(failures)
                .as("실패한 요청: %s", summarize(failures))
                .isEmpty();
        assertThat(inventoryRepository.findById(productId).orElseThrow().getReservedQuantity())
                .isEqualTo(3);
        assertThat(inventoryHistoryRepository.existsByOrderIdAndProductIdAndOperationType(
                orderId, productId, OperationType.RESERVE)).isTrue();
    }

    private long createInventory(int quantity) {
        final long productId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        final Inventory inventory = Inventory.create(productId);
        inventory.increase(quantity);
        inventoryRepository.saveAndFlush(inventory);
        return productId;
    }

    private ReserveOrderInventoryCommand.Item item(long productId, int quantity) {
        return new ReserveOrderInventoryCommand.Item(productId, quantity);
    }

    private Callable<Void> reserveTask(String orderId, List<ReserveOrderInventoryCommand.Item> items) {
        return () -> {
            reserveOrderInventoryUseCase.execute(new ReserveOrderInventoryCommand(orderId, items));
            return null;
        };
    }

    /**
     * 모든 작업을 동시에 출발시키고, 실패한 작업의 예외 목록을 반환한다.
     */
    private List<Throwable> runConcurrently(List<Callable<Void>> tasks) throws InterruptedException {
        final ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        final CountDownLatch ready = new CountDownLatch(tasks.size());
        final CountDownLatch start = new CountDownLatch(1);
        try {
            final List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> task : tasks) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return task.call();
                }));
            }
            ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            start.countDown();

            final List<Throwable> failures = new ArrayList<>();
            for (Future<Void> future : futures) {
                try {
                    future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    failures.add(e.getCause());
                } catch (java.util.concurrent.TimeoutException e) {
                    failures.add(e);
                }
            }
            return failures;
        } finally {
            executor.shutdownNow();
        }
    }

    private List<Throwable> unexpectedFailures(List<Throwable> failures) {
        return failures.stream()
                .filter(e -> !(e instanceof InsufficientStockException))
                .toList();
    }

    private Map<String, Long> summarize(List<Throwable> failures) {
        return failures.stream()
                .collect(Collectors.groupingBy(e -> e.getClass().getSimpleName(), Collectors.counting()));
    }
}
