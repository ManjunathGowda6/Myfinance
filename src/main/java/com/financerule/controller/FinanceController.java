package com.financerule.controller;

import com.financerule.security.UserPrincipal;
import com.financerule.service.FinanceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class FinanceController {

    private final FinanceService financeService;

    public FinanceController(FinanceService financeService) {
        this.financeService = financeService;
    }

    public record SplitRequest(
            @NotNull BigDecimal amount,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            String description
    ) {}

    public record BucketTxRequest(
            @NotBlank String bucketName,
            @NotBlank String type,
            @NotNull BigDecimal amount,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            String description
    ) {}

    public record UpdateTxRequest(
            String type,
            @NotNull BigDecimal amount,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            String description
    ) {}

    @GetMapping("/buckets")
    public ResponseEntity<Map<String, Object>> getBuckets(@AuthenticationPrincipal UserPrincipal user) {
        return ResponseEntity.ok(financeService.getDashboard(user.userId()));
    }

    @PostMapping("/transactions/split")
    public ResponseEntity<Map<String, Object>> splitIncome(
            @AuthenticationPrincipal UserPrincipal user,
            @Valid @RequestBody SplitRequest req
    ) {
        return ResponseEntity.ok(financeService.splitIncome(user.userId(), req.amount(), req.date(), req.description()));
    }

    @GetMapping("/transactions/splits")
    public ResponseEntity<List<FinanceService.SplitHistoryDto>> getSplits(
            @AuthenticationPrincipal UserPrincipal user
    ) {
        return ResponseEntity.ok(financeService.getSplitHistory(user.userId()));
    }

    @DeleteMapping("/transactions/splits/{splitGroupId}")
    public ResponseEntity<Map<String, String>> deleteSplit(
            @AuthenticationPrincipal UserPrincipal user,
            @PathVariable String splitGroupId
    ) {
        return ResponseEntity.ok(financeService.deleteSplit(user.userId(), splitGroupId));
    }

    @PostMapping("/transactions/bucket")
    public ResponseEntity<FinanceService.TransactionDto> bucketTx(
            @AuthenticationPrincipal UserPrincipal user,
            @Valid @RequestBody BucketTxRequest req
    ) {
        return ResponseEntity.ok(financeService.bucketTransaction(
                user.userId(), req.bucketName(), req.type(), req.amount(), req.date(), req.description()));
    }

    @PutMapping("/transactions/{id}")
    public ResponseEntity<Map<String, Object>> updateTransaction(
            @AuthenticationPrincipal UserPrincipal user,
            @PathVariable Long id,
            @Valid @RequestBody UpdateTxRequest req
    ) {
        return ResponseEntity.ok(financeService.updateTransaction(
                user.userId(), id, req.type(), req.amount(), req.date(), req.description()));
    }

    @DeleteMapping("/transactions/{id}")
    public ResponseEntity<Map<String, Object>> deleteTransaction(
            @AuthenticationPrincipal UserPrincipal user,
            @PathVariable Long id
    ) {
        return ResponseEntity.ok(financeService.deleteTransaction(user.userId(), id));
    }

    @GetMapping("/transactions")
    public ResponseEntity<List<FinanceService.TransactionDto>> getTransactions(
            @AuthenticationPrincipal UserPrincipal user,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String bucket
    ) {
        return ResponseEntity.ok(financeService.getTransactions(user.userId(), from, to, bucket));
    }
}
