package com.financerule.service;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DashboardCacheService {

    private static final int MAX_ENTRIES = 50;
    private static final long TTL_MS = 10L * 60L * 1000L;

    public record UserSnapshot(
            List<FinanceService.BucketDto> buckets,
            BigDecimal netTotal,
            List<FinanceService.SplitHistoryDto> splits,
            List<BorrowService.BorrowDto> borrows,
            List<FinanceService.TransactionDto> transactions,
            List<DocumentService.DocumentDto> documents
    ) {}

    private record CacheEntry(UserSnapshot snapshot, long expiresAt) {}

    private final Map<Long, CacheEntry> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, CacheEntry> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    public synchronized UserSnapshot get(Long userId) {
        CacheEntry entry = cache.get(userId);
        if (entry == null) {
            return null;
        }
        if (System.currentTimeMillis() > entry.expiresAt()) {
            cache.remove(userId);
            return null;
        }
        return entry.snapshot();
    }

    public synchronized void put(Long userId, UserSnapshot snapshot) {
        cache.put(userId, new CacheEntry(snapshot, System.currentTimeMillis() + TTL_MS));
    }

    public synchronized void evict(Long userId) {
        if (userId != null) {
            cache.remove(userId);
        }
    }
}
