package dev.labs.commerce.order.api.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.labs.commerce.order.core.order.domain.OrderStatus;
import dev.labs.commerce.order.core.order.domain.SalesOrder;
import dev.labs.commerce.order.core.order.domain.SalesOrderRepository;
import dev.labs.commerce.order.core.order.domain.error.OrderPaymentMismatchException;
import dev.labs.commerce.order.core.order.domain.fixture.SalesOrderFixture;
import dev.labs.commerce.order.support.AbstractIntegrationTest;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cloud.stream.config.BindingServiceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

@Import(PaymentEventsConsumerIntegrationTest.TestKafkaProducerConfig.class)
class PaymentEventsConsumerIntegrationTest extends AbstractIntegrationTest {

    private static final long CUSTOMER_ID = 100L;
    private static final int QUANTITY = 2;
    private static final String CURRENCY = "KRW";

    @Autowired
    private SalesOrderRepository salesOrderRepository;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private BindingServiceProperties bindingServiceProperties;

    @Value("${spring.cloud.stream.kafka.binder.brokers}")
    private String bootstrapServers;

    @Nested
    @DisplayName("결제 초기화 이벤트 수신")
    class PaymentInitialized {

        @Test
        @DisplayName("주문이 CREATED 상태일 때 결제 초기화 이벤트가 도착하면 PENDING으로 전이된다")
        void paymentInitializedEvent_consumed_transitionsCreatedOrderToPending() {
            // given
            final SalesOrder order = saveCreatedOrder();
            final ObjectNode payload = objectMapper.createObjectNode()
                    .put("paymentId", "pay-" + UUID.randomUUID())
                    .put("orderId", order.getOrderId())
                    .put("requestedAt", Instant.now().toString());

            // when
            sendEnvelope("payment.initialized", "PaymentInitializedEvent", payload, order.getOrderId());

            // then
            awaitOrderStatus(order.getOrderId(), OrderStatus.PENDING);
        }
    }

    @Nested
    @DisplayName("결제 승인 이벤트 수신")
    class PaymentApproved {

        @Test
        @DisplayName("PENDING 주문에 결제 승인 이벤트가 도착하면 PAID로 전이되고 order.paid가 발행된다")
        void paymentApprovedEvent_consumed_transitionsToPaidAndPublishesOrderPaid() {
            // given
            final SalesOrder order = savePendingOrder();
            final ObjectNode payload = objectMapper.createObjectNode()
                    .put("orderId", order.getOrderId())
                    .put("customerId", CUSTOMER_ID)
                    .put("amount", order.getTotalPrice())
                    .put("currency", CURRENCY);

            try (Consumer<String, String> orderPaidConsumer = subscribingConsumer("order.paid")) {
                // when
                sendEnvelope("payment.approved", "PaymentApprovedEvent", payload, order.getOrderId());

                // then : DB 상태
                awaitOrderStatus(order.getOrderId(), OrderStatus.PAID);

                // then : outbound order.paid 발행
                final List<ConsumerRecord<String, String>> records = pollRecordsByKey(
                        orderPaidConsumer, order.getOrderId(), 1, Duration.ofSeconds(10), Duration.ZERO);
                assertThat(records).hasSize(1);

                final ConsumerRecord<String, String> record = records.get(0);
                assertThat(record.key()).isEqualTo(order.getOrderId());

                final JsonNode envelope = readJson(record.value());
                assertThat(envelope.path("meta").path("eventType").asText()).isEqualTo("OrderPaidEvent");
                assertThat(envelope.path("payload").path("orderId").asText()).isEqualTo(order.getOrderId());
                assertThat(envelope.path("payload").path("items")).hasSize(1);
                assertThat(envelope.path("payload").path("items").get(0).path("quantity").asInt()).isEqualTo(QUANTITY);
            }
        }

        @Test
        @DisplayName("금액이 다른 결제 승인 이벤트는 DLT로 라우팅되고 주문 상태는 PENDING으로 유지된다")
        void paymentApprovedEvent_withMismatchedAmount_routesToDltAndKeepsOrderPending() {
            // given
            final SalesOrder order = savePendingOrder();
            final ObjectNode payload = objectMapper.createObjectNode()
                    .put("orderId", order.getOrderId())
                    .put("customerId", CUSTOMER_ID)
                    .put("amount", order.getTotalPrice() + 1000L)
                    .put("currency", CURRENCY);

            try (Consumer<String, String> dltConsumer = subscribingConsumer("payment.approved.DLT")) {
                // when
                sendEnvelope("payment.approved", "PaymentApprovedEvent", payload, order.getOrderId());

                // then : DLT 토픽 라우팅 확인 (기본 재시도 소진 후 DLT로 전달)
                // 통합 테스트는 컨텍스트마다 random group으로 바인딩하므로, 캐시된 컨텍스트가 여러 개면
                // 각 컨텍스트가 같은 메시지를 DLT로 보낸다. 건수 대신 모든 DLT 레코드의 내용과 사유를 검증한다.
                final List<ConsumerRecord<String, String>> dltRecords = pollRecordsByKey(
                        dltConsumer, order.getOrderId(), 1, Duration.ofSeconds(15), Duration.ofSeconds(2));
                assertThat(dltRecords).isNotEmpty();
                assertThat(dltRecords).allSatisfy(dltRecord -> {
                    assertThat(dltRecord.key()).isEqualTo(order.getOrderId());
                    final JsonNode envelope = readJson(dltRecord.value());
                    assertThat(envelope.path("payload").path("orderId").asText()).isEqualTo(order.getOrderId());

                    // DLT 사유가 결제 불일치 예외인지 확인
                    assertThat(dltExceptionHeaders(dltRecord))
                            .as("DLT exception headers")
                            .contains(OrderPaymentMismatchException.class.getName());
                });

                // then : DB 주문 상태는 PENDING 유지
                final SalesOrder reloaded = salesOrderRepository.findById(order.getOrderId()).orElseThrow();
                assertThat(reloaded.getStatus()).isEqualTo(OrderStatus.PENDING);
            }
        }

        @Test
        @DisplayName("같은 결제 승인 이벤트를 2회 전송해도 PAID 전이와 order.paid 발행이 1회만 일어난다")
        void paymentApprovedEvent_duplicated_transitionsToPaidAndPublishesOrderPaidOnce() throws Exception {
            // given
            final SalesOrder order = savePendingOrder();
            final String orderId = order.getOrderId();
            final ObjectNode payload = objectMapper.createObjectNode()
                    .put("orderId", orderId)
                    .put("customerId", CUSTOMER_ID)
                    .put("amount", order.getTotalPrice())
                    .put("currency", CURRENCY);
            final String approval = serializeEnvelope("PaymentApprovedEvent", payload);
            final String approvalGroup = bindingServiceProperties.getGroup("onPaymentApproved-in-0");

            try (AdminClient admin = AdminClient.create(Map.of(
                    AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                    AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 3000,
                    AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 3000));
                 Consumer<String, String> outcomes = subscribingConsumer("order.paid", "payment.approved.DLT")) {
                // given : 첫 번째 승인 이벤트가 처리되어 order.paid가 발행된 상태
                kafkaTemplate.send("payment.approved", orderId, approval).get(10, SECONDS);
                final List<ConsumerRecord<String, String>> firstRecords = pollRecordsByKey(
                        outcomes, orderId, 1, Duration.ofSeconds(10), Duration.ZERO);
                assertThat(firstRecords).extracting(ConsumerRecord::topic).containsExactly("order.paid");

                // when : 같은 승인 이벤트를 재전송하고, 주문 컨슈머가 해당 offset을 커밋할 때까지 대기
                final RecordMetadata duplicate = kafkaTemplate.send("payment.approved", orderId, approval)
                        .get(10, SECONDS).getRecordMetadata();
                Awaitility.await("duplicate approval offset committed by the order consumer")
                        .atMost(Duration.ofSeconds(15))
                        .pollInterval(Duration.ofMillis(200))
                        .untilAsserted(() -> {
                            final OffsetAndMetadata committed = KafkaTestUtils.getCurrentOffset(
                                    admin, approvalGroup, duplicate.topic(), duplicate.partition());
                            assertThat(committed).isNotNull();
                            assertThat(committed.offset()).isGreaterThan(duplicate.offset());
                        });

                // then : PAID 전이는 1회만 일어남 (version +1)
                final SalesOrder reloaded = salesOrderRepository.findById(orderId).orElseThrow();
                assertThat(reloaded.getStatus()).isEqualTo(OrderStatus.PAID);
                assertThat(reloaded.getVersion()).isEqualTo(order.getVersion() + 1);

                // then : order.paid 추가 발행이나 DLT 라우팅이 없음
                assertThat(pollRecordsByKey(outcomes, orderId, 1, Duration.ofSeconds(3), Duration.ZERO))
                        .as("additional order.paid or payment.approved.DLT records")
                        .isEmpty();
            }
        }
    }

    @Nested
    @DisplayName("결제 실패 이벤트 수신")
    class PaymentFailed {

        @Test
        @DisplayName("PENDING 주문에 결제 실패 이벤트가 도착하면 ABORTED로 전이되고 order.aborted가 발행된다")
        void paymentFailedEvent_consumed_transitionsToAbortedAndPublishesOrderAborted() {
            // given
            final SalesOrder order = savePendingOrder();
            final ObjectNode payload = objectMapper.createObjectNode()
                    .put("orderId", order.getOrderId())
                    .put("failureCode", "PG_DECLINED");

            try (Consumer<String, String> orderAbortedConsumer = subscribingConsumer("order.aborted")) {
                // when
                sendEnvelope("payment.failed", "PaymentFailedEvent", payload, order.getOrderId());

                // then : DB 상태
                awaitOrderStatus(order.getOrderId(), OrderStatus.ABORTED);

                // then : outbound order.aborted 발행
                final List<ConsumerRecord<String, String>> records = pollRecordsByKey(
                        orderAbortedConsumer, order.getOrderId(), 1, Duration.ofSeconds(10), Duration.ofSeconds(2));
                assertThat(records).hasSize(1);

                final ConsumerRecord<String, String> record = records.get(0);
                assertThat(record.key()).isEqualTo(order.getOrderId());

                final JsonNode envelope = readJson(record.value());
                assertThat(envelope.path("meta").path("eventType").asText()).isEqualTo("OrderAbortedEvent");
                assertThat(envelope.path("payload").path("orderId").asText()).isEqualTo(order.getOrderId());
                assertThat(envelope.path("payload").path("items")).hasSize(1);
                assertThat(envelope.path("payload").path("items").get(0).path("quantity").asInt()).isEqualTo(QUANTITY);
            }
        }
    }

    @Nested
    @DisplayName("결제 만료 이벤트 수신")
    class PaymentExpired {

        @Test
        @DisplayName("PENDING 주문에 결제 만료 이벤트가 도착하면 EXPIRED로 전이되고 order.expired가 발행된다")
        void paymentExpiredEvent_consumed_transitionsToExpiredAndPublishesOrderExpired() {
            // given
            final SalesOrder order = savePendingOrder();
            final ObjectNode payload = objectMapper.createObjectNode().put("orderId", order.getOrderId());

            try (Consumer<String, String> orderExpiredConsumer = subscribingConsumer("order.expired")) {
                // when
                sendEnvelope("payment.expired", "PaymentExpiredEvent", payload, order.getOrderId());

                // then : DB 상태
                awaitOrderStatus(order.getOrderId(), OrderStatus.EXPIRED);

                // then : outbound order.expired 발행
                final List<ConsumerRecord<String, String>> records = pollRecordsByKey(
                        orderExpiredConsumer, order.getOrderId(), 1, Duration.ofSeconds(10), Duration.ofSeconds(2));
                assertThat(records).hasSize(1);

                final ConsumerRecord<String, String> record = records.get(0);
                assertThat(record.key()).isEqualTo(order.getOrderId());

                final JsonNode envelope = readJson(record.value());
                assertThat(envelope.path("meta").path("eventType").asText()).isEqualTo("OrderExpiredEvent");
                assertThat(envelope.path("payload").path("orderId").asText()).isEqualTo(order.getOrderId());
                assertThat(envelope.path("payload").path("items")).hasSize(1);
                assertThat(envelope.path("payload").path("items").get(0).path("quantity").asInt()).isEqualTo(QUANTITY);
            }
        }
    }

    // --- helpers ---

    private SalesOrder saveCreatedOrder() {
        return salesOrderRepository.saveAndFlush(
                SalesOrderFixture.builder().withSample().build());
    }

    private SalesOrder savePendingOrder() {
        return salesOrderRepository.saveAndFlush(
                SalesOrderFixture.builder()
                        .withSample()
                        .status(OrderStatus.PENDING)
                        .pendingAt(Instant.now())
                        .build());
    }

    private void sendEnvelope(String topic, String eventType, ObjectNode payload, String key) {
        kafkaTemplate.send(topic, key, serializeEnvelope(eventType, payload));
    }

    private String serializeEnvelope(String eventType, ObjectNode payload) {
        final ObjectNode envelope = objectMapper.createObjectNode();
        final ObjectNode meta = envelope.putObject("meta");
        meta.put("eventId", UUID.randomUUID().toString());
        meta.put("eventType", eventType);
        meta.put("occurredAt", Instant.now().toString());
        envelope.set("payload", payload);
        return envelope.toString();
    }

    private void awaitOrderStatus(String orderId, OrderStatus expected) {
        Awaitility.await()
                .atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofMillis(200))
                .untilAsserted(() -> {
                    final SalesOrder reloaded = salesOrderRepository.findById(orderId).orElseThrow();
                    assertThat(reloaded.getStatus()).isEqualTo(expected);
                });
    }

    private Consumer<String, String> subscribingConsumer(String... topics) {
        final Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-listener-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        final Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer();
        consumer.subscribe(List.of(topics));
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

    private String dltExceptionHeaders(ConsumerRecord<String, String> record) {
        final StringBuilder headers = new StringBuilder();
        for (Header header : record.headers()) {
            if (header.key().contains("exception") && header.value() != null) {
                headers.append(header.key()).append('=')
                        .append(new String(header.value(), StandardCharsets.UTF_8)).append('\n');
            }
        }
        return headers.toString();
    }

    private JsonNode readJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestKafkaProducerConfig {

        @Bean
        KafkaTemplate<String, String> testKafkaTemplate(
                @Value("${spring.cloud.stream.kafka.binder.brokers}") String bootstrapServers) {
            final Map<String, Object> config = new HashMap<>();
            config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
            config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            return new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(config));
        }
    }
}
