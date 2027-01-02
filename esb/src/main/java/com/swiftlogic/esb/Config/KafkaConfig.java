package com.swiftlogic.esb.Config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.swiftlogic.esb.Exceptions.IntegrationException;
import com.swiftlogic.esb.Exceptions.NonRetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.OrderInProgressException;
import com.swiftlogic.esb.Exceptions.ServiceOutageException;
import com.swiftlogic.esb.Models.CancelOrderRequest;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.OrderReadyEvent;
import com.swiftlogic.esb.Orchestrator.FailedOrderRecoverer;
import com.swiftlogic.esb.Orchestrator.HeldOrderRecoverer;
import com.swiftlogic.esb.Orchestrator.SagaCompensator;
import com.swiftlogic.esb.Orchestrator.SagaOrchestrator;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;

import java.util.HashMap;
import java.util.Map;

@Configuration
@EnableKafka
@Slf4j
public class KafkaConfig {

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    @Value("${esb.kafka.topics.new-order}")
    private String newOrderTopic;

    @Value("${esb.kafka.topics.order-ready}")
    private String orderReadyTopic;

    @Value("${esb.kafka.topics.order-status}")
    private String orderStatusTopic;

    @Value("${esb.kafka.topics.order-cancellations}")
    private String cancellationsTopic;

    @Value("${esb.kafka.topics.payment-events}")
    private String paymentEventsTopic;

    @Value("${esb.kafka.dead-letter-suffix}")
    private String deadLetterSuffix;

    @Bean
    public ObjectMapper objectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        // Senders may add fields the ESB doesn't use
        mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        return mapper;
    }

    @Bean
    public NewTopic newOrderTopic() {
        return TopicBuilder.name(newOrderTopic).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic newOrderDeadLetterTopic() {
        return TopicBuilder.name(newOrderTopic + deadLetterSuffix).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic orderReadyTopic() {
        return TopicBuilder.name(orderReadyTopic).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic orderReadyDeadLetterTopic() {
        return TopicBuilder.name(orderReadyTopic + deadLetterSuffix).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic orderStatusTopic() {
        return TopicBuilder.name(orderStatusTopic).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic cancellationsTopic() {
        return TopicBuilder.name(cancellationsTopic).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic cancellationsDeadLetterTopic() {
        return TopicBuilder.name(cancellationsTopic + deadLetterSuffix).partitions(1).replicas(1).build();
    }

    @Bean
    public NewTopic paymentEventsTopic() {
        return TopicBuilder.name(paymentEventsTopic).partitions(1).replicas(1).build();
    }

    //producer config
    @Bean
    public ProducerFactory<String, Object> producerFactory(ObjectMapper objectMapper) {
        Map<String, Object> configProps = new HashMap<>();
        configProps.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        configProps.put(ProducerConfig.ACKS_CONFIG, "all");
        configProps.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        configProps.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5000); // fail fast if Kafka is down

        // Messages that couldn't be parsed are dead-lettered as their original bytes
        DelegatingByTypeSerializer valueSerializer = new DelegatingByTypeSerializer(Map.of(
                byte[].class, new ByteArraySerializer(),
                IntegrationMessage.class, new JsonSerializer<>(objectMapper)));
        return new DefaultKafkaProducerFactory<>(configProps, new StringSerializer(), valueSerializer);
    }

    @Bean
    public KafkaTemplate<String, Object> kafkaTemplate(ProducerFactory<String, Object> producerFactory) {
        return new KafkaTemplate<>(producerFactory);
    }

    //consumer config

    /** New orders: a few quick retries, then the order is rolled back and dead-lettered. */
    @Bean
    public DefaultErrorHandler newOrderErrorHandler(KafkaTemplate<String, Object> kafkaTemplate,
                                                    SagaOrchestrator sagaOrchestrator,
                                                    SagaCompensator sagaCompensator) {
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(
                new FailedOrderRecoverer(sagaOrchestrator, sagaCompensator, deadLetterPublisher(kafkaTemplate)),
                fewRetries());
        errorHandler.addNotRetryableExceptions(NonRetryableIntegrationException.class);
        return errorHandler;
    }

    /**
     * Packed orders: retried for as long as CMS or ROS is down, and never cancelled. Waiting here holds up
     * the orders behind, but they all need both too. Any other failure puts just that order on hold.
     */
    @Bean
    public DefaultErrorHandler orderReadyErrorHandler(KafkaTemplate<String, Object> kafkaTemplate,
                                                      SagaOrchestrator sagaOrchestrator) {
        BackOff fewRetries = fewRetries();
        BackOff untilOutageEnds = endlessRetries();
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(
                new HeldOrderRecoverer(sagaOrchestrator, deadLetterPublisher(kafkaTemplate)), fewRetries);
        errorHandler.setBackOffFunction((record, exception) ->
                IntegrationException.unwrap(exception) instanceof ServiceOutageException ? untilOutageEnds : fewRetries);
        errorHandler.addNotRetryableExceptions(NonRetryableIntegrationException.class);
        return errorHandler;
    }

    /** Cancellations: retried for as long as WMS is down or the order is still being placed, so none is lost. */
    @Bean
    public DefaultErrorHandler cancellationErrorHandler(KafkaTemplate<String, Object> kafkaTemplate) {
        BackOff fewRetries = fewRetries();
        BackOff endlessRetries = endlessRetries();
        DeadLetterPublishingRecoverer deadLetters = deadLetterPublisher(kafkaTemplate);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler((record, exception) -> {
            log.error("Giving up on cancellation {}. Someone needs to look at it", record.key(), exception);
            deadLetters.accept(record, exception);
        }, fewRetries);
        errorHandler.setBackOffFunction((record, exception) -> {
            Throwable cause = IntegrationException.unwrap(exception);
            return cause instanceof ServiceOutageException || cause instanceof OrderInProgressException
                    ? endlessRetries : fewRetries;
        });
        errorHandler.addNotRetryableExceptions(NonRetryableIntegrationException.class);
        return errorHandler;
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, IntegrationMessage<Order>> kafkaListenerContainerFactory(
            ObjectMapper objectMapper, @Qualifier("newOrderErrorHandler") DefaultErrorHandler errorHandler) {
        return listenerFactory(new TypeReference<>() {}, objectMapper, errorHandler);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, IntegrationMessage<OrderReadyEvent>> orderReadyListenerContainerFactory(
            ObjectMapper objectMapper, @Qualifier("orderReadyErrorHandler") DefaultErrorHandler errorHandler) {
        return listenerFactory(new TypeReference<>() {}, objectMapper, errorHandler);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, IntegrationMessage<CancelOrderRequest>> cancellationListenerContainerFactory(
            ObjectMapper objectMapper, @Qualifier("cancellationErrorHandler") DefaultErrorHandler errorHandler) {
        return listenerFactory(new TypeReference<>() {}, objectMapper, errorHandler);
    }

    private <T> ConcurrentKafkaListenerContainerFactory<String, T> listenerFactory(
            TypeReference<T> messageType, ObjectMapper objectMapper, DefaultErrorHandler errorHandler) {
        Map<String, Object> config = new HashMap<>();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);

        // false: always read as messageType, whatever type headers the sender set
        JsonDeserializer<T> json = new JsonDeserializer<>(messageType, objectMapper, false);

        ConcurrentKafkaListenerContainerFactory<String, T> factory = new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(
                config, new StringDeserializer(), new ErrorHandlingDeserializer<>(json)));
        factory.setCommonErrorHandler(errorHandler);
        // Commit each message once the listener returns, or once it has been dead-lettered
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
        return factory;
    }

    private DeadLetterPublishingRecoverer deadLetterPublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        // A partition of -1 lets Kafka choose one
        return new DeadLetterPublishingRecoverer(kafkaTemplate,
                (record, exception) -> new TopicPartition(record.topic() + deadLetterSuffix, -1));
    }

    // Waits longer each time, up to a minute. That is well below Kafka's 5-minute limit between polls.
    private static BackOff endlessRetries() {
        ExponentialBackOff backOff = new ExponentialBackOff(1000, 2);
        backOff.setMaxInterval(60_000);
        return backOff;
    }

    // Tries again after 1, 2 and 4 seconds
    private static BackOff fewRetries() {
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(1000);
        backOff.setMultiplier(2);
        return backOff;
    }
}
