package dev.labs.commerce.inventory.core.inventory.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.labs.commerce.inventory.core.inventory.application.usecase.dto.ReserveOrderInventoryCommand;
import dev.labs.commerce.inventory.core.inventory.domain.Inventory;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryHistoryRepository;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryRepository;
import dev.labs.commerce.inventory.core.inventory.domain.OperationType;
import dev.labs.commerce.inventory.core.inventory.domain.error.InsufficientStockException;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryErrorCode;
import dev.labs.commerce.inventory.support.AbstractIntegrationTest;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(ReserveOrderInventoryRollbackIntegrationTest.TestKafkaConsumerConfig.class)
class ReserveOrderInventoryRollbackIntegrationTest extends AbstractIntegrationTest {

    private static final String TOPIC_STOCK_RESERVATION_FAILED = "stock.reservation.failed";

    @Autowired
    private ReserveOrderInventoryUseCase reserveOrderInventoryUseCase;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private InventoryHistoryRepository inventoryHistoryRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ConsumerFactory<String, String> testKafkaConsumerFactory;

    @Test
    @DisplayName("다건 예약 중 2번째 품목이 재고 부족이면 1번째 품목 차감이 롤백되고 stock.reservation.failed가 1건 발행된다")
    void reserve_whenSecondItemInsufficientStock_rollsBackFirstItemAndPublishesFailureEvent() {
        // given: productId 오름차순으로 처리되므로 P1 < P2로 생성해 1번째 품목 차감 후 2번째 품목에서 실패하도록 유도한다.
        final long baseProductId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE - 10);
        final long p1 = createInventory(baseProductId, 10);
        final long p2 = createInventory(baseProductId + 1, 2);
        final String orderId = UUID.randomUUID().toString();

        final ReserveOrderInventoryCommand command = new ReserveOrderInventoryCommand(
                orderId,
                List.of(
                        new ReserveOrderInventoryCommand.Item(p1, 3),
                        new ReserveOrderInventoryCommand.Item(p2, 5)
                )
        );

        try (Consumer<String, String> consumer = subscribingConsumer(TOPIC_STOCK_RESERVATION_FAILED)) {
            // when & then: 예외 발생
            assertThatThrownBy(() -> reserveOrderInventoryUseCase.execute(command))
                    .isInstanceOf(InsufficientStockException.class);

            // then: P1 차감 및 RESERVE 이력 롤백 확인
            final Inventory reloadedP1 = inventoryRepository.findById(p1).orElseThrow();
            assertThat(reloadedP1.getAvailableQuantity()).isEqualTo(10);
            assertThat(reloadedP1.getReservedQuantity()).isZero();

            final Inventory reloadedP2 = inventoryRepository.findById(p2).orElseThrow();
            assertThat(reloadedP2.getAvailableQuantity()).isEqualTo(2);
            assertThat(reloadedP2.getReservedQuantity()).isZero();

            assertThat(inventoryHistoryRepository.existsByOrderIdAndProductIdAndOperationType(
                    orderId, p1, OperationType.RESERVE)).isFalse();
            assertThat(inventoryHistoryRepository.existsByOrderIdAndProductIdAndOperationType(
                    orderId, p2, OperationType.RESERVE)).isFalse();
            assertThat(inventoryHistoryRepository.findOperationTypesByOrderIdAndProductId(orderId, p1)).isEmpty();
            assertThat(inventoryHistoryRepository.findOperationTypesByOrderIdAndProductId(orderId, p2)).isEmpty();

            // then: stock.reservation.failed 토픽에서 해당 orderId 레코드 1건 수신 확인
            final List<ConsumerRecord<String, String>> records = pollRecordsByKey(
                    consumer, orderId, 1, Duration.ofSeconds(10), Duration.ofSeconds(2));
            assertThat(records).hasSize(1);

            final ConsumerRecord<String, String> record = records.get(0);
            assertThat(record.key()).isEqualTo(orderId);

            final JsonNode envelope = readJson(record.value());
            assertThat(envelope.path("meta").path("eventType").asText()).isEqualTo("StockReservationFailedEvent");
            assertThat(envelope.path("payload").path("orderId").asText()).isEqualTo(orderId);
            assertThat(envelope.path("payload").path("productId").asLong()).isEqualTo(p2);
            assertThat(envelope.path("payload").path("quantity").asInt()).isEqualTo(5);
            assertThat(envelope.path("payload").path("errorCode").asText())
                    .isEqualTo(InventoryErrorCode.INSUFFICIENT_STOCK.getCode());
        }
    }

    @Test
    @DisplayName("재고가 충분한 정상 다건 예약에서는 stock.reservation.failed가 발행되지 않는다")
    void reserve_whenSufficientStock_doesNotPublishFailureEvent() {
        // given
        final long baseProductId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE - 10);
        final long p1 = createInventory(baseProductId, 10);
        final long p2 = createInventory(baseProductId + 1, 10);
        final String orderId = UUID.randomUUID().toString();

        final ReserveOrderInventoryCommand command = new ReserveOrderInventoryCommand(
                orderId,
                List.of(
                        new ReserveOrderInventoryCommand.Item(p1, 3),
                        new ReserveOrderInventoryCommand.Item(p2, 4)
                )
        );

        try (Consumer<String, String> consumer = subscribingConsumer(TOPIC_STOCK_RESERVATION_FAILED)) {
            // when
            reserveOrderInventoryUseCase.execute(command);

            // then: DB 예약 반영 확인
            assertThat(inventoryRepository.findById(p1).orElseThrow().getAvailableQuantity()).isEqualTo(7);
            assertThat(inventoryRepository.findById(p2).orElseThrow().getAvailableQuantity()).isEqualTo(6);
            assertThat(inventoryHistoryRepository.existsByOrderIdAndProductIdAndOperationType(
                    orderId, p1, OperationType.RESERVE)).isTrue();
            assertThat(inventoryHistoryRepository.existsByOrderIdAndProductIdAndOperationType(
                    orderId, p2, OperationType.RESERVE)).isTrue();

            // then: 실패 이벤트 미발행 확인
            final List<ConsumerRecord<String, String>> records = pollRecordsByKey(
                    consumer, orderId, 1, Duration.ofSeconds(2), Duration.ZERO);
            assertThat(records).isEmpty();
        }
    }

    private long createInventory(long productId, int quantity) {
        final Inventory inventory = Inventory.create(productId);
        inventory.increase(quantity);
        inventoryRepository.saveAndFlush(inventory);
        return productId;
    }

    private Consumer<String, String> subscribingConsumer(String topic) {
        final Consumer<String, String> consumer = testKafkaConsumerFactory.createConsumer(
                "test-listener-" + UUID.randomUUID(), "");
        consumer.subscribe(List.of(topic));
        consumer.poll(Duration.ofMillis(500));
        return consumer;
    }

    private List<ConsumerRecord<String, String>> pollRecordsByKey(
            Consumer<String, String> consumer,
            String expectedKey,
            int expectedCount,
            Duration timeout,
            Duration quietPeriod
    ) {
        final List<ConsumerRecord<String, String>> matched = new ArrayList<>();
        final long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline && matched.size() < expectedCount) {
            final ConsumerRecords<String, String> polled = consumer.poll(Duration.ofMillis(200));
            for (ConsumerRecord<String, String> record : polled) {
                if (expectedKey.equals(record.key())) {
                    matched.add(record);
                }
            }
        }
        if (!quietPeriod.isZero()) {
            final long quietDeadline = System.nanoTime() + quietPeriod.toNanos();
            while (System.nanoTime() < quietDeadline) {
                final ConsumerRecords<String, String> polled = consumer.poll(Duration.ofMillis(200));
                for (ConsumerRecord<String, String> record : polled) {
                    if (expectedKey.equals(record.key())) {
                        matched.add(record);
                    }
                }
            }
        }
        return matched;
    }

    private JsonNode readJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestKafkaConsumerConfig {

        @Bean
        ConsumerFactory<String, String> testKafkaConsumerFactory(
                @Value("${spring.cloud.stream.kafka.binder.brokers}") String bootstrapServers) {
            final Map<String, Object> props = new HashMap<>();
            props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
            props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            return new DefaultKafkaConsumerFactory<>(props, new StringDeserializer(), new StringDeserializer());
        }
    }
}
