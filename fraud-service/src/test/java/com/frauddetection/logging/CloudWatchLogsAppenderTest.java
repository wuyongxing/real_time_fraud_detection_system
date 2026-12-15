package com.frauddetection.logging;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.encoder.Encoder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient;
import software.amazon.awssdk.services.cloudwatchlogs.model.PutLogEventsRequest;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CloudWatchLogsAppenderTest {

    @Mock
    private CloudWatchLogsClient client;

    @Mock
    private Encoder<ILoggingEvent> encoder;

    private CloudWatchLogsAppender appender;

    @BeforeEach
    void setUp() {
        appender = new CloudWatchLogsAppender();
        appender.setContext(new LoggerContext());
        appender.setClient(client);
        appender.setLogGroup("test-log-group");
        appender.setLogStreamPrefix("test-prefix");
        appender.setFlushIntervalMillis(10);
        appender.setEncoder(encoder);
        when(encoder.encode(any(ILoggingEvent.class)))
                .thenReturn("{\"message\":\"shipped\"}".getBytes(StandardCharsets.UTF_8));
    }

    @AfterEach
    void tearDown() {
        appender.stop();
    }

    @Test
    void shipsEventsToACloudWatchStream() {
        ILoggingEvent event = org.mockito.Mockito.mock(ILoggingEvent.class);
        when(event.getTimeStamp()).thenReturn(1_768_472_151_000L);
        appender.start();

        appender.doAppend(event);

        ArgumentCaptor<PutLogEventsRequest> captor = ArgumentCaptor.forClass(PutLogEventsRequest.class);
        verify(client, org.mockito.Mockito.timeout(5_000)).putLogEvents(captor.capture());
        PutLogEventsRequest request = captor.getValue();
        assertThat(request.logGroupName()).isEqualTo("test-log-group");
        assertThat(request.logStreamName()).startsWith("test-prefix/");
        assertThat(request.logEvents()).hasSize(1);
        assertThat(request.logEvents().getFirst().message()).isEqualTo("{\"message\":\"shipped\"}");
        assertThat(request.logEvents().getFirst().timestamp()).isEqualTo(1_768_472_151_000L);
        verify(encoder).encode(event);
    }
}
