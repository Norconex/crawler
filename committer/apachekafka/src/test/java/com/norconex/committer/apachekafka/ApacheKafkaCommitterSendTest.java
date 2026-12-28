/* Copyright 2026 Norconex Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.norconex.committer.apachekafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.norconex.committer.core.CommitterException;
import com.norconex.committer.core.CommitterRequest;
import com.norconex.committer.core.DeleteRequest;
import com.norconex.committer.core.UpsertRequest;
import com.norconex.commons.lang.map.Properties;

/** What happens with what is sent to Kafka, without a broker. */
@Timeout(30)
class ApacheKafkaCommitterSendTest {

    @Test
    void sendsUpsertsAndDeletions() throws CommitterException {
        var producer = producer();
        var committer = committer(producer);

        committer.commitBatch(batch());

        assertThat(producer.history())
                .extracting(ProducerRecord::key)
                .containsExactly("http://a", "http://b");
        assertThat(producer.history().get(1).value()).isNull();

        committer.closeBatchCommitter();
        assertThat(producer.closed()).isTrue();
    }

    @Test
    void refusedRecordFailsTheBatch() {
        var committer = committer(answering(CompletableFuture.failedFuture(
                new RecordTooLargeException("Too large."))));

        assertThatThrownBy(() -> committer.commitBatch(batch()))
                .isInstanceOf(CommitterException.class)
                .hasRootCauseInstanceOf(RecordTooLargeException.class);
    }

    @Test
    void interruptionFailsTheBatchAndIsKept() {
        // A future never completed: get() sees the interruption.
        var committer = committer(answering(new CompletableFuture<>()));
        Thread.currentThread().interrupt();

        assertThatThrownBy(() -> committer.commitBatch(batch()))
                .isInstanceOf(CommitterException.class)
                .hasMessageContaining("Interrupted");
        assertThat(Thread.interrupted()).isTrue();
    }

    @Test
    void producerErrorFailsTheBatch() {
        var producer = producer();
        producer.sendException = new IllegalStateException("Broken.");

        assertThatThrownBy(() -> committer(producer).commitBatch(batch()))
                .isInstanceOf(CommitterException.class)
                .hasMessageContaining("Kafka");
    }

    @Test
    void canBeClosedWithoutHavingSentAnything() {
        var committer = committer(producer());
        assertThatNoException().isThrownBy(committer::closeBatchCommitter);
    }

    private static ApacheKafkaCommitter committer(
            Producer<String, String> producer) {
        var committer = new ApacheKafkaCommitter() {
            @Override
            Producer<String, String> createProducer() {
                return producer;
            }
        };
        committer.getConfiguration().setTopicName("topic");
        return committer;
    }

    private static MockProducer<String, String> producer() {
        return new MockProducer<>(
                true, null, new StringSerializer(), new StringSerializer());
    }

    private static MockProducer<String, String> answering(
            Future<RecordMetadata> answer) {
        return new MockProducer<>(
                true, null, new StringSerializer(), new StringSerializer()) {
            @Override
            public synchronized Future<RecordMetadata> send(
                    ProducerRecord<String, String> rec) {
                return answer;
            }
        };
    }

    private static Iterator<CommitterRequest> batch() {
        return List.<CommitterRequest>of(
                new UpsertRequest(
                        "http://a", new Properties(),
                        new ByteArrayInputStream("text".getBytes())),
                new DeleteRequest("http://b", new Properties()))
                .iterator();
    }
}
