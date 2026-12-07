package dev.labs.commerce.order.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.utility.DockerImageName;

// 통합테스트 베이스. PostgreSQL/Kafka 컨테이너를 static으로 공유한다.
// TODO: 두 번째 서비스가 통합테스트를 추가하면 shared/common testFixtures로 이동.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("integration-test")
@Import(TestKafkaProducerConfig.class)
public abstract class AbstractIntegrationTest {

    protected static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("postgres:16-alpine"))
            .withInitScript("init-test-schema.sql")
            // getJdbcUrl()에 이미 쿼리 파라미터(loggerLevel)가 붙어 있으므로 문자열 연결 대신 URL 파라미터로 추가한다.
            .withUrlParam("currentSchema", "order")
            .withReuse(true);

    // Kafka는 재사용하지 않는다. 이전 실행의 토픽/컨슈머 그룹이 남은 브로커에서는
    // 랜덤 그룹 컨슈머(startOffset=latest)가 파티션 할당 전에 발행된 메시지를 놓칠 수 있다.
    protected static final ConfluentKafkaContainer KAFKA = new ConfluentKafkaContainer(
            DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

    // 싱글턴 컨테이너: JVM당 한 번만 시작하고 테스트 클래스마다 종료하지 않는다.
    // @Container로 관리하면 클래스 종료 시 컨테이너가 내려가 캐시된 Spring 컨텍스트가 이전 포트로 접속한다.
    static {
        POSTGRES.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.cloud.stream.kafka.binder.brokers", KAFKA::getBootstrapServers);
    }
}
