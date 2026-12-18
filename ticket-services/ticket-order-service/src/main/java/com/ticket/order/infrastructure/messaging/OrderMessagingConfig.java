package com.ticket.order.infrastructure.messaging;

import io.micrometer.observation.ObservationRegistry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import java.util.HashMap;
import java.util.Map;

/**
 * 下单事件的 Kafka 装配。
 * <p>
 * 只做三件事：可靠生产（acks=all + 幂等生产者）、按记录提交位点（失败可重试且不跳消息）、
 * 重试耗尽后投递到 {@code <topic>.DLT} 由补偿监听器释放库存。
 * </p>
 * <p>消息体统一用 JSON 字符串，不依赖 Spring Kafka 的 JSON 序列化器版本差异，排查时也能直接 cat 出来。</p>
 */
@Configuration(proxyBeanMethods = false)
@EnableKafka
@ConditionalOnProperty(prefix = "ticket.order.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OrderMessagingConfig {

    /** Kafka 集群地址：生产与消费共用同一集群，注入一次即可，避免两个 Bean 重复声明默认值 */
    private final String bootstrapServers;

    public OrderMessagingConfig(
            @Value("${spring.kafka.bootstrap-servers:localhost:9092}") String bootstrapServers) {
        this.bootstrapServers = bootstrapServers;
    }

    @Bean
    public ProducerFactory<String, String> orderProducerFactory() {
        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        // 不丢消息优先：等所有 ISR 确认 + 幂等生产者（重试不会写出重复消息）
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        props.put(ProducerConfig.RETRIES_CONFIG, "3");
        // 幂等生产者允许最多 5 个在途请求，同时保持分区内顺序；单一在途会放大批量投递延迟。
        props.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, "5");
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "10000");
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "5000");
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, "3000");
        return new DefaultKafkaProducerFactory<>(props);
    }

    @Bean
    public KafkaTemplate<String, String> orderKafkaTemplate(ProducerFactory<String, String> orderProducerFactory,
                                                           ObservationRegistry observations) {
        KafkaTemplate<String, String> template = new KafkaTemplate<>(orderProducerFactory);
        template.setObservationEnabled(true);
        template.setObservationRegistry(observations);
        return template;
    }

    @Bean
    public ConsumerFactory<String, String> orderConsumerFactory(
            @Value("${ticket.order.async.consumer-group:ticket-order-create}") String consumerGroup) {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, consumerGroup);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        // 手工/按记录提交，消费失败不能把后面的消息位点一起提交掉
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "50");
        return new DefaultKafkaConsumerFactory<>(props);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory(
            ConsumerFactory<String, String> orderConsumerFactory,
            KafkaTemplate<String, String> orderKafkaTemplate,
            ObservationRegistry observations,
            @Value("${ticket.order.async.topic:order-create}") String topic,
            @Value("${ticket.order.async.consumer-concurrency:2}") int concurrency) {
        ConcurrentKafkaListenerContainerFactory<String, String> factory = new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(orderConsumerFactory);
        factory.setConcurrency(concurrency);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
        factory.getContainerProperties().setObservationEnabled(true);
        factory.getContainerProperties().setObservationRegistry(observations);
        // 重试 2 次（间隔 500ms）仍失败 → 投递到 <topic>.DLT，由 OrderCreateDeadLetterListener 释放库存
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(orderKafkaTemplate,
                (record, ex) -> new TopicPartition(topic + ".DLT", -1));
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, new FixedBackOff(500L, 2L));
        errorHandler.addNotRetryableExceptions(IllegalArgumentException.class);
        errorHandler.setCommitRecovered(true);
        factory.setCommonErrorHandler(errorHandler);
        return factory;
    }
}
