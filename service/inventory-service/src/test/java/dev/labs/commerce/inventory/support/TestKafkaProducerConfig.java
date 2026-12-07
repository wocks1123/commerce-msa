package dev.labs.commerce.inventory.support;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.HashMap;
import java.util.Map;

// 통합 테스트가 인바운드 토픽에 원시 JSON 메시지를 발행하기 위한 프로듀서.
// AbstractIntegrationTest에서 공통으로 @Import해 모든 통합 테스트가 같은 컨텍스트 캐시 키를 갖도록 한다.
@TestConfiguration(proxyBeanMethods = false)
public class TestKafkaProducerConfig {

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
