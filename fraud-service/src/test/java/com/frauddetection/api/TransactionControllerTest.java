package com.frauddetection.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.frauddetection.domain.model.Transaction;
import com.frauddetection.ingestion.TransactionIngestionService;
import com.frauddetection.ingestion.TransactionPublishException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class TransactionControllerTest {

    private static final String VALID_BODY = """
            {
              "transactionId": "tx-1",
              "accountId": "acct-1",
              "amount": 100.25,
              "currency": "usd",
              "merchantId": "merchant-1",
              "merchantCategory": "retail",
              "countryCode": "us",
              "occurredAt": "2026-01-15T10:15:30Z"
            }
            """;

    @Mock
    private TransactionIngestionService ingestionService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();

        mockMvc = MockMvcBuilders.standaloneSetup(new TransactionController(ingestionService))
                .setControllerAdvice(new ApiExceptionHandler())
                .setValidator(validator)
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .addFilters(new CorrelationIdFilter())
                .build();
    }

    @Test
    void acceptsAValidTransactionAndReturnsTheCorrelationId() throws Exception {
        mockMvc.perform(post("/api/v1/transactions")
                        .header(CorrelationIdFilter.HEADER_NAME, "trace-123")
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isAccepted())
                .andExpect(header().string(CorrelationIdFilter.HEADER_NAME, "trace-123"))
                .andExpect(jsonPath("$.transactionId").value("tx-1"))
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.traceId").value("trace-123"));

        verify(ingestionService).ingest(any(Transaction.class), eq("trace-123"));
    }

    @Test
    void generatesACorrelationIdWhenTheHeaderIsMissing() throws Exception {
        mockMvc.perform(post("/api/v1/transactions")
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isAccepted())
                .andExpect(header().exists(CorrelationIdFilter.HEADER_NAME));
    }

    @Test
    void rejectsInvalidFieldsWithFieldSpecificErrors() throws Exception {
        String invalidBody = VALID_BODY
                .replace("100.25", "0.00")
                .replace("\"usd\"", "\"US\"");

        mockMvc.perform(post("/api/v1/transactions")
                        .contentType("application/json")
                        .content(invalidBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.amount").exists())
                .andExpect(jsonPath("$.fieldErrors.currency").exists());

        verifyNoInteractions(ingestionService);
    }

    @Test
    void rejectsMalformedJson() throws Exception {
        mockMvc.perform(post("/api/v1/transactions")
                        .contentType("application/json")
                        .content("{\"transactionId\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"));

        verifyNoInteractions(ingestionService);
    }

    @Test
    void returnsServiceUnavailableWhenTheQueueRejectsTheMessage() throws Exception {
        doThrow(new TransactionPublishException("queue unavailable", new RuntimeException("root")))
                .when(ingestionService).ingest(any(Transaction.class), any());

        mockMvc.perform(post("/api/v1/transactions")
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("QUEUE_UNAVAILABLE"));
    }

    @Test
    void returnsInternalServerErrorForUnexpectedFailures() throws Exception {
        doThrow(new IllegalStateException("boom"))
                .when(ingestionService).ingest(any(Transaction.class), any());

        mockMvc.perform(post("/api/v1/transactions")
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }
}
