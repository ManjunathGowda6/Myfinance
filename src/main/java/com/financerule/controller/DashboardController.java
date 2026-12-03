package com.financerule.controller;

import com.financerule.security.UserPrincipal;
import com.financerule.service.BorrowService;
import com.financerule.service.DashboardCacheService;
import com.financerule.service.DocumentService;
import com.financerule.service.FinanceService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/dashboard")
public class DashboardController {

    private final FinanceService financeService;
    private final BorrowService borrowService;
    private final DocumentService documentService;
    private final DashboardCacheService cacheService;

    public DashboardController(
            FinanceService financeService,
            BorrowService borrowService,
            DocumentService documentService,
            DashboardCacheService cacheService
    ) {
        this.financeService = financeService;
        this.borrowService = borrowService;
        this.documentService = documentService;
        this.cacheService = cacheService;
    }

    @GetMapping
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> getDashboard(
            @AuthenticationPrincipal UserPrincipal user,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String bucket
    ) {
        Long userId = user.userId();
        DashboardCacheService.UserSnapshot snapshot = cacheService.get(userId);

        if (snapshot == null) {
            CompletableFuture<Map<String, Object>> bucketsFuture =
                    CompletableFuture.supplyAsync(() -> financeService.getDashboard(userId));
            CompletableFuture<List<BorrowService.BorrowDto>> borrowsFuture =
                    CompletableFuture.supplyAsync(() -> borrowService.getBorrows(userId));
            CompletableFuture<List<FinanceService.TransactionDto>> txFuture =
                    CompletableFuture.supplyAsync(() -> financeService.getAllTransactionDtos(userId));
            CompletableFuture<List<DocumentService.DocumentDto>> docsFuture =
                    CompletableFuture.supplyAsync(() -> documentService.listDocuments(userId));

            CompletableFuture.allOf(bucketsFuture, borrowsFuture, txFuture, docsFuture).join();

            Map<String, Object> bucketSummary = bucketsFuture.join();
            List<FinanceService.TransactionDto> txDtos = txFuture.join();
            List<FinanceService.SplitHistoryDto> splits = financeService.extractSplitHistoryFromDtos(txDtos);

            snapshot = new DashboardCacheService.UserSnapshot(
                    (List<FinanceService.BucketDto>) bucketSummary.get("buckets"),
                    (BigDecimal) bucketSummary.get("netTotal"),
                    splits,
                    borrowsFuture.join(),
                    txDtos,
                    docsFuture.join()
            );
            cacheService.put(userId, snapshot);
        }

        String filterBucket = (bucket != null && !bucket.isBlank() && !"ALL".equalsIgnoreCase(bucket))
                ? bucket.trim()
                : null;
        List<FinanceService.TransactionDto> filteredTx = snapshot.transactions().stream()
                .filter(t -> from == null || !t.txDate().isBefore(from))
                .filter(t -> to == null || !t.txDate().isAfter(to))
                .filter(t -> filterBucket == null || filterBucket.equals(t.bucketName()))
                .toList();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("buckets", snapshot.buckets());
        payload.put("netTotal", snapshot.netTotal());
        payload.put("splits", snapshot.splits());
        payload.put("borrows", snapshot.borrows());
        payload.put("transactions", filteredTx);
        payload.put("documents", snapshot.documents());
        return ResponseEntity.ok(payload);
    }
}
