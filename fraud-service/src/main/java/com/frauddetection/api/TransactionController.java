package com.frauddetection.api;

import com.frauddetection.ingestion.TransactionIngestionService;
import jakarta.validation.Valid;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/transactions")
@ConditionalOnProperty(prefix = "fraud.api", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TransactionController {

    private final TransactionIngestionService ingestionService;

    public TransactionController(TransactionIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @PostMapping
    public ResponseEntity<TransactionAcceptedResponse> accept(@Valid @RequestBody TransactionRequest request) {
        String traceId = MDC.get("traceId");
        ingestionService.ingest(request.toTransaction(), traceId);
        return ResponseEntity.accepted()
                .body(new TransactionAcceptedResponse(request.transactionId(), "ACCEPTED", traceId));
    }
}
