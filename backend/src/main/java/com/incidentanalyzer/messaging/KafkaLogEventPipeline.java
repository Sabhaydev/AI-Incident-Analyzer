package com.incidentanalyzer.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.incidentanalyzer.detection.DetectionEngine;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.stereotype.Component;
import org.springframework.util.backoff.ExponentialBackOff;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Kafka-backed pipeline (enabled with {@code app.kafka.enabled=true}). Events are keyed by service id so a
 * service's events stay ordered within a partition. Failed records are retried with back-off and then
 * routed to the {@code dead-letter} topic.
 */
@Component
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class KafkaLogEventPipeline implements LogEventPipeline {

    public static final String TOPIC_NORMALIZED = "logs.normalized";
    public static final String TOPIC_DEAD_LETTER = "dead-letter";

    private static final Logger log = LoggerFactory.getLogger(KafkaLogEventPipeline.class);

    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper mapper;
    private final DetectionEngine detection;

    public KafkaLogEventPipeline(KafkaTemplate<String, String> kafka, ObjectMapper mapper, DetectionEngine detection) {
        this.kafka = kafka;
        this.mapper = mapper;
        this.detection = detection;
    }

    @Override
    public void publish(List<LogEventMessage> events) {
        for (LogEventMessage e : events) {
            try {
                kafka.send(TOPIC_NORMALIZED, e.serviceId().toString(), mapper.writeValueAsString(e));
            } catch (Exception ex) {
                // Broker unavailable: fall back to local detection so incidents are still raised (degraded mode).
                log.warn("Kafka publish failed, processing event locally: {}", ex.getMessage());
                detection.process(List.of(e));
            }
        }
    }

    @Override
    public String mode() {
        return "kafka";
    }

    @KafkaListener(topics = TOPIC_NORMALIZED, groupId = "detection", batch = "true")
    void consume(List<String> payloads) throws Exception {
        List<LogEventMessage> batch = new java.util.ArrayList<>(payloads.size());
        for (String p : payloads) batch.add(mapper.readValue(p, LogEventMessage.class));
        detection.process(batch);
    }

    @Configuration
    @EnableKafka
    @ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
    static class KafkaConfig {

        @Bean
        NewTopic logsRaw() { return TopicBuilder.name("logs.raw").partitions(3).replicas(1).build(); }

        @Bean
        NewTopic logsNormalized() { return TopicBuilder.name(TOPIC_NORMALIZED).partitions(3).replicas(1).build(); }

        @Bean
        NewTopic incidentsCreated() { return TopicBuilder.name("incidents.created").partitions(1).replicas(1).build(); }

        @Bean
        NewTopic deadLetter() { return TopicBuilder.name(TOPIC_DEAD_LETTER).partitions(1).replicas(1).build(); }

        @Bean
        KafkaTemplate<String, String> kafkaTemplate(KafkaProperties props) {
            Map<String, Object> cfg = new HashMap<>(props.buildProducerProperties(null));
            cfg.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            cfg.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            cfg.put(ProducerConfig.ACKS_CONFIG, "all");
            cfg.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
            cfg.put(ProducerConfig.LINGER_MS_CONFIG, 10);
            cfg.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5000);
            return new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(cfg));
        }

        @Bean
        ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory(
                KafkaProperties props, KafkaTemplate<String, String> template) {
            Map<String, Object> cfg = new HashMap<>(props.buildConsumerProperties(null));
            cfg.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            cfg.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            cfg.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            cfg.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 500);
            var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
            factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(cfg));
            factory.setBatchListener(true);
            ExponentialBackOff backOff = new ExponentialBackOff(500, 2.0);
            backOff.setMaxElapsedTime(10_000);
            factory.setCommonErrorHandler(new DefaultErrorHandler(
                    new DeadLetterPublishingRecoverer(template, (rec, ex) -> new org.apache.kafka.common.TopicPartition(TOPIC_DEAD_LETTER, 0)),
                    backOff));
            return factory;
        }
    }
}
