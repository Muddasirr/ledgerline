package io.github.muddasirr.ledgerline.projection;

import io.github.muddasirr.ledgerline.LedgerProperties;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
public class KafkaConfig {

    @Bean
    NewTopic ledgerTopic(LedgerProperties props) {
        return TopicBuilder.name(props.kafka().topic()).partitions(props.kafka().partitions()).replicas(1).build();
    }

    @Bean
    NewTopic ledgerDeadLetterTopic(LedgerProperties props) {
        return TopicBuilder.name(props.kafka().topic() + "-dlt").partitions(props.kafka().partitions()).replicas(1).build();
    }

    /** Retry with exponential backoff, then park the record on the -dlt topic instead of blocking the partition. */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new org.apache.kafka.common.TopicPartition(record.topic() + "-dlt", record.partition()));
        var backoff = new ExponentialBackOff(200, 2.0);
        backoff.setMaxElapsedTime(5_000);
        return new DefaultErrorHandler(recoverer, backoff);
    }
}
