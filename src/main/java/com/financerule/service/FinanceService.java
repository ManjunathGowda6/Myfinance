package com.financerule.service;

import com.financerule.entity.AppUser;
import com.financerule.entity.FinanceBucket;
import com.financerule.entity.FinanceTransaction;
import com.financerule.exception.ApiException;
import com.financerule.repository.AppUserRepository;
import com.financerule.repository.FinanceBucketRepository;
import com.financerule.repository.FinanceTransactionRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@Service
public class FinanceService {

    private static final ZoneId IST_ZONE = ZoneId.of("Asia/Kolkata");

    private final AppUserRepository userRepository;
    private final FinanceBucketRepository bucketRepository;
    private final FinanceTransactionRepository transactionRepository;
    private final DashboardCacheService cacheService;
    private final JdbcTemplate jdbcTemplate;

    public FinanceService(
            AppUserRepository userRepository,
            FinanceBucketRepository bucketRepository,
            FinanceTransactionRepository transactionRepository,
            DashboardCacheService cacheService,
            JdbcTemplate jdbcTemplate
    ) {
        this.userRepository = userRepository;
        this.bucketRepository = bucketRepository;
        this.transactionRepository = transactionRepository;
        this.cacheService = cacheService;
        this.jdbcTemplate = jdbcTemplate;
    }

    public record BucketDto(Long id, String name, BigDecimal balance) {}
    public record TransactionDto(Long id, String bucketName, String type, BigDecimal amount, LocalDate txDate, String description, String splitGroupId) {}
    public record SplitHistoryDto(String splitGroupId, LocalDate txDate, BigDecimal totalAmount, String description, Map<String, BigDecimal> shares) {}

    public Map<String, Object> getDashboard(Long userId) {
        List<BucketDto> rawBuckets = jdbcTemplate.query(
                "SELECT id, name, balance FROM finance_buckets WHERE user_id = ?",
                (rs, rowNum) -> new BucketDto(rs.getLong("id"), rs.getString("name"), rs.getBigDecimal("balance")),
                userId
        );
        Map<String, BucketDto> byName = HashMap.newHashMap(5);
        for (BucketDto b : rawBuckets) {
            byName.put(b.name(), b);
        }

        List<BucketDto> ordered = new ArrayList<>(5);
        BigDecimal netTotal = BigDecimal.ZERO;
        for (String name : BucketInitializer.BUCKET_NAMES) {
            BucketDto b = byName.get(name);
            if (b != null) {
                ordered.add(b);
                netTotal = netTotal.add(b.balance());
            }
        }
        return Map.of("buckets", ordered, "netTotal", netTotal);
    }

    @Transactional
    public Map<String, Object> splitIncome(Long userId, BigDecimal totalAmount, LocalDate txDate, String description) {
        if (totalAmount == null || totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Income amount must be greater than zero.");
        }

        BigDecimal normalized = totalAmount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal share25 = normalized.multiply(new BigDecimal("0.25")).setScale(2, RoundingMode.HALF_UP);
        BigDecimal share15 = normalized.multiply(new BigDecimal("0.15")).setScale(2, RoundingMode.HALF_UP);
        BigDecimal share50 = normalized.multiply(new BigDecimal("0.50")).setScale(2, RoundingMode.HALF_UP);
        // Exact remainder goes to 10% so sum === normalized with zero rounding discrepancy
        BigDecimal share10 = normalized.subtract(share25).subtract(share15).subtract(share50);

        Map<String, BigDecimal> splits = new LinkedHashMap<>();
        splits.put("25%", share25);
        splits.put("15%", share15);
        splits.put("50%", share50);
        splits.put("10%", share10);

        LocalDate effectiveDate = txDate != null ? txDate : LocalDate.now(IST_ZONE);
        String desc = (description != null && !description.isBlank())
                ? description.trim()
                : "Auto-split income (" + normalized + ")";
        String splitGroupId = UUID.randomUUID().toString();

        // 1 SQL round-trip: update all 4 buckets and return their ids & updated balances
        List<BucketDto> updatedBuckets = jdbcTemplate.query(
                """
                UPDATE finance_buckets
                SET balance = balance + CASE name
                    WHEN '25%' THEN ?
                    WHEN '15%' THEN ?
                    WHEN '50%' THEN ?
                    WHEN '10%' THEN ?
                    ELSE 0
                END
                WHERE user_id = ?
                RETURNING id, name, balance
                """,
                (rs, rowNum) -> new BucketDto(rs.getLong("id"), rs.getString("name"), rs.getBigDecimal("balance")),
                share25, share15, share50, share10, userId
        );

        Map<String, BucketDto> byName = HashMap.newHashMap(5);
        for (BucketDto b : updatedBuckets) {
            byName.put(b.name(), b);
        }
        for (String required : BucketInitializer.SPLIT_BUCKET_NAMES) {
            if (!byName.containsKey(required)) {
                throw new ApiException(HttpStatus.NOT_FOUND, "One or more finance buckets are missing.");
            }
        }

        // 1 SQL round-trip: multi-row insert all 4 SPLIT_IN rows and return generated ids
        Date sqlDate = Date.valueOf(effectiveDate);
        List<Long> insertedIds = jdbcTemplate.queryForList(
                """
                INSERT INTO finance_transactions (user_id, bucket_id, type, amount, tx_date, description, split_group_id)
                VALUES (?, ?, 'SPLIT_IN', ?, ?, ?, ?),
                       (?, ?, 'SPLIT_IN', ?, ?, ?, ?),
                       (?, ?, 'SPLIT_IN', ?, ?, ?, ?),
                       (?, ?, 'SPLIT_IN', ?, ?, ?, ?)
                RETURNING id
                """,
                Long.class,
                userId, byName.get("25%").id(), share25, sqlDate, desc, splitGroupId,
                userId, byName.get("15%").id(), share15, sqlDate, desc, splitGroupId,
                userId, byName.get("50%").id(), share50, sqlDate, desc, splitGroupId,
                userId, byName.get("10%").id(), share10, sqlDate, desc, splitGroupId
        );

        DashboardCacheService.UserSnapshot snap = cacheService.get(userId);
        if (snap != null) {
            List<BucketDto> orderedBuckets = new ArrayList<>(5);
            BigDecimal netTotal = BigDecimal.ZERO;
            for (String name : BucketInitializer.BUCKET_NAMES) {
                BucketDto b = byName.get(name);
                if (b != null) {
                    orderedBuckets.add(b);
                    netTotal = netTotal.add(b.balance());
                }
            }

            SplitHistoryDto addedSplit = new SplitHistoryDto(splitGroupId, effectiveDate, normalized, desc, splits);
            List<SplitHistoryDto> newSplits = insertSortedSplit(snap.splits(), addedSplit);

            List<TransactionDto> addedTxs = new ArrayList<>(4);
            int idx = 0;
            for (Map.Entry<String, BigDecimal> entry : splits.entrySet()) {
                Long txId = idx < insertedIds.size() ? insertedIds.get(idx) : 0L;
                addedTxs.add(new TransactionDto(txId, entry.getKey(), "SPLIT_IN", entry.getValue(), effectiveDate, desc, splitGroupId));
                idx++;
            }
            // Reverse within the 4 added rows so higher id comes first (matches txDate DESC, id DESC)
            Collections.reverse(addedTxs);
            List<TransactionDto> newTxs = insertSortedTransactions(snap.transactions(), addedTxs, effectiveDate);

            cacheService.put(userId, new DashboardCacheService.UserSnapshot(
                    orderedBuckets, netTotal, newSplits, snap.borrows(), newTxs, snap.documents()));
        }

        return Map.of(
                "message", "Income split across all 4 buckets.",
                "splitGroupId", splitGroupId,
                "splits", splits
        );
    }

    public List<SplitHistoryDto> getSplitHistory(Long userId) {
        return extractSplitHistoryFromDtos(jdbcTemplate.query(
                """
                SELECT t.id, b.name AS bucket_name, t.type, t.amount, t.tx_date, t.description, t.split_group_id
                FROM finance_transactions t
                JOIN finance_buckets b ON t.bucket_id = b.id
                WHERE t.user_id = ? AND t.type = 'SPLIT_IN' AND t.split_group_id IS NOT NULL
                ORDER BY t.tx_date DESC, t.id DESC
                """,
                (rs, rowNum) -> new TransactionDto(
                        rs.getLong("id"),
                        rs.getString("bucket_name"),
                        rs.getString("type"),
                        rs.getBigDecimal("amount"),
                        rs.getObject("tx_date", LocalDate.class),
                        rs.getString("description"),
                        rs.getString("split_group_id")
                ),
                userId
        ));
    }

    public List<SplitHistoryDto> extractSplitHistoryFromDtos(List<TransactionDto> txs) {
        // Single O(N) pass: build SplitHistoryDto groups directly while iterating
        Map<String, SplitHistoryDto> grouped = new LinkedHashMap<>();
        for (TransactionDto tx : txs) {
            if (!"SPLIT_IN".equals(tx.type()) || tx.splitGroupId() == null) {
                continue;
            }
            SplitHistoryDto existing = grouped.get(tx.splitGroupId());
            if (existing == null) {
                Map<String, BigDecimal> shares = LinkedHashMap.newLinkedHashMap(4);
                for (String name : BucketInitializer.SPLIT_BUCKET_NAMES) {
                    shares.put(name, BigDecimal.ZERO);
                }
                shares.put(tx.bucketName(), tx.amount());
                grouped.put(tx.splitGroupId(), new SplitHistoryDto(
                        tx.splitGroupId(), tx.txDate(), tx.amount(), tx.description(), shares));
            } else {
                existing.shares().put(tx.bucketName(), tx.amount());
                grouped.put(tx.splitGroupId(), new SplitHistoryDto(
                        existing.splitGroupId(),
                        existing.txDate(),
                        existing.totalAmount().add(tx.amount()),
                        existing.description(),
                        existing.shares()
                ));
            }
        }
        return new ArrayList<>(grouped.values());
    }

    private List<SplitHistoryDto> insertSortedSplit(List<SplitHistoryDto> existing, SplitHistoryDto added) {
        List<SplitHistoryDto> out = new ArrayList<>(existing.size() + 1);
        boolean inserted = false;
        for (SplitHistoryDto s : existing) {
            if (!inserted && !added.txDate().isBefore(s.txDate())) {
                out.add(added);
                inserted = true;
            }
            out.add(s);
        }
        if (!inserted) {
            out.add(added);
        }
        return out;
    }

    private List<TransactionDto> insertSortedTransactions(
            List<TransactionDto> existing,
            List<TransactionDto> addedDesc,
            LocalDate addedDate
    ) {
        List<TransactionDto> out = new ArrayList<>(existing.size() + addedDesc.size());
        boolean inserted = false;
        for (TransactionDto t : existing) {
            if (!inserted && !addedDate.isBefore(t.txDate())) {
                out.addAll(addedDesc);
                inserted = true;
            }
            out.add(t);
        }
        if (!inserted) {
            out.addAll(addedDesc);
        }
        return out;
    }

    @Transactional
    public Map<String, String> deleteSplit(Long userId, String splitGroupId) {
        record DeletedShare(long bucketId, BigDecimal amount) {}

        // 1 SQL round-trip: delete all SPLIT_IN rows for this splitGroupId and return bucket_id + amount
        List<DeletedShare> deleted = jdbcTemplate.query(
                """
                DELETE FROM finance_transactions
                WHERE user_id = ? AND split_group_id = ? AND type = 'SPLIT_IN'
                RETURNING bucket_id, amount
                """,
                (rs, rowNum) -> new DeletedShare(rs.getLong("bucket_id"), rs.getBigDecimal("amount")),
                userId, splitGroupId
        );

        if (deleted.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Auto-split transaction not found.");
        }

        // Aggregate per bucket_id and update all affected buckets in 1 SQL round-trip
        Map<Long, BigDecimal> deductByBucket = new LinkedHashMap<>();
        for (DeletedShare d : deleted) {
            deductByBucket.merge(d.bucketId(), d.amount(), BigDecimal::add);
        }

        StringBuilder caseSql = new StringBuilder("UPDATE finance_buckets SET balance = balance - CASE id ");
        List<Object> params = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> e : deductByBucket.entrySet()) {
            caseSql.append("WHEN ? THEN ? ");
            params.add(e.getKey());
            params.add(e.getValue());
        }
        caseSql.append("ELSE 0 END WHERE user_id = ? RETURNING id, name, balance");
        params.add(userId);

        List<BucketDto> updatedBuckets = jdbcTemplate.query(
                caseSql.toString(),
                (rs, rowNum) -> new BucketDto(rs.getLong("id"), rs.getString("name"), rs.getBigDecimal("balance")),
                params.toArray()
        );

        DashboardCacheService.UserSnapshot snap = cacheService.get(userId);
        if (snap != null) {
            Map<String, BucketDto> byName = new HashMap<>();
            for (BucketDto b : updatedBuckets) {
                byName.put(b.name(), b);
            }
            List<BucketDto> orderedBuckets = new ArrayList<>(5);
            BigDecimal netTotal = BigDecimal.ZERO;
            for (String name : BucketInitializer.BUCKET_NAMES) {
                BucketDto b = byName.get(name);
                if (b != null) {
                    orderedBuckets.add(b);
                    netTotal = netTotal.add(b.balance());
                }
            }
            List<SplitHistoryDto> remainingSplits = snap.splits().stream()
                    .filter(s -> !splitGroupId.equals(s.splitGroupId()))
                    .toList();
            List<TransactionDto> remainingTxs = snap.transactions().stream()
                    .filter(t -> !splitGroupId.equals(t.splitGroupId()))
                    .toList();
            cacheService.put(userId, new DashboardCacheService.UserSnapshot(
                    orderedBuckets, netTotal, remainingSplits, snap.borrows(), remainingTxs, snap.documents()));
        }

        return Map.of("message", "Auto-split deleted and reversed from all 4 buckets.");
    }

    @Transactional
    public Map<String, Object> deleteTransaction(Long userId, Long txId) {
        record DeletedTx(long bucketId, String type, BigDecimal amount, String splitGroupId) {}

        List<DeletedTx> deleted = jdbcTemplate.query(
                """
                DELETE FROM finance_transactions
                WHERE id = ? AND user_id = ? AND type IN ('DIRECT_IN', 'OUT', 'SPLIT_IN')
                RETURNING bucket_id, type, amount, split_group_id
                """,
                (rs, rowNum) -> new DeletedTx(
                        rs.getLong("bucket_id"),
                        rs.getString("type"),
                        rs.getBigDecimal("amount"),
                        rs.getString("split_group_id")
                ),
                txId, userId
        );

        if (deleted.isEmpty()) {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM finance_transactions WHERE id = ? AND user_id = ?",
                    Integer.class, txId, userId
            );
            if (count != null && count > 0) {
                throw new ApiException(HttpStatus.BAD_REQUEST,
                        "Borrow and refund transactions must be managed in the Pending Refunds Tracker.");
            }
            throw new ApiException(HttpStatus.NOT_FOUND, "Transaction not found.");
        }

        DeletedTx tx = deleted.get(0);
        BigDecimal balanceDelta = "OUT".equals(tx.type()) ? tx.amount() : tx.amount().negate();

        List<BucketDto> updated = jdbcTemplate.query(
                """
                UPDATE finance_buckets
                SET balance = balance + ?
                WHERE id = ? AND user_id = ?
                RETURNING id, name, balance
                """,
                (rs, rowNum) -> new BucketDto(rs.getLong("id"), rs.getString("name"), rs.getBigDecimal("balance")),
                balanceDelta, tx.bucketId(), userId
        );

        if (updated.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Bucket not found.");
        }
        BucketDto updatedBucket = updated.get(0);

        DashboardCacheService.UserSnapshot snap = cacheService.get(userId);
        if (snap != null) {
            if ("SPLIT_IN".equals(tx.type()) && tx.splitGroupId() != null) {
                cacheService.evict(userId);
            } else {
                List<BucketDto> newBuckets = snap.buckets().stream()
                        .map(b -> b.id().equals(updatedBucket.id()) ? updatedBucket : b)
                        .toList();
                BigDecimal netTotal = newBuckets.stream()
                        .map(BucketDto::balance)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                List<TransactionDto> newTxs = snap.transactions().stream()
                        .filter(t -> !t.id().equals(txId))
                        .toList();
                cacheService.put(userId, new DashboardCacheService.UserSnapshot(
                        newBuckets, netTotal, snap.splits(), snap.borrows(), newTxs, snap.documents()));
            }
        }

        return Map.of(
                "message", "Transaction deleted and bucket balance updated.",
                "bucketName", updatedBucket.name(),
                "newBalance", updatedBucket.balance()
        );
    }

    @Transactional
    public Map<String, Object> updateTransaction(
            Long userId,
            Long txId,
            String requestedType,
            BigDecimal amount,
            LocalDate txDate,
            String description
    ) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Amount must be greater than zero.");
        }

        record ExistingTx(long bucketId, String bucketName, String type, BigDecimal amount, LocalDate txDate, String description, String splitGroupId) {}

        List<ExistingTx> found = jdbcTemplate.query(
                """
                SELECT t.bucket_id, b.name AS bucket_name, t.type, t.amount, t.tx_date, t.description, t.split_group_id
                FROM finance_transactions t
                JOIN finance_buckets b ON t.bucket_id = b.id
                WHERE t.id = ? AND t.user_id = ?
                FOR UPDATE OF t
                """,
                (rs, rowNum) -> new ExistingTx(
                        rs.getLong("bucket_id"),
                        rs.getString("bucket_name"),
                        rs.getString("type"),
                        rs.getBigDecimal("amount"),
                        rs.getObject("tx_date", LocalDate.class),
                        rs.getString("description"),
                        rs.getString("split_group_id")
                ),
                txId, userId
        );

        if (found.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Transaction not found.");
        }

        ExistingTx oldTx = found.get(0);
        if (!"DIRECT_IN".equals(oldTx.type()) && !"OUT".equals(oldTx.type()) && !"SPLIT_IN".equals(oldTx.type())) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Borrow and refund transactions must be managed in the Pending Refunds Tracker.");
        }

        String newType;
        if ("SPLIT_IN".equals(oldTx.type())) {
            newType = "SPLIT_IN";
        } else if (requestedType == null || requestedType.isBlank()) {
            newType = oldTx.type();
        } else if ("DIRECT_IN".equals(requestedType) || "OUT".equals(requestedType)) {
            newType = requestedType;
        } else {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Transaction type must be DIRECT_IN or OUT.");
        }

        BigDecimal newAmount = amount.setScale(2, RoundingMode.HALF_UP);
        LocalDate newDate = txDate != null ? txDate : oldTx.txDate();
        String newDesc = (description != null && !description.isBlank())
                ? description.trim()
                : ("OUT".equals(newType) ? "Bucket expense" : ("DIRECT_IN".equals(newType) ? "Direct top-up" : oldTx.description()));

        jdbcTemplate.update(
                """
                UPDATE finance_transactions
                SET type = ?, amount = ?, tx_date = ?, description = ?
                WHERE id = ? AND user_id = ?
                """,
                newType, newAmount, Date.valueOf(newDate), newDesc, txId, userId
        );

        BigDecimal oldSigned = "OUT".equals(oldTx.type()) ? oldTx.amount().negate() : oldTx.amount();
        BigDecimal newSigned = "OUT".equals(newType) ? newAmount.negate() : newAmount;
        BigDecimal balanceDelta = newSigned.subtract(oldSigned);

        BucketDto updatedBucket = null;
        if (balanceDelta.compareTo(BigDecimal.ZERO) != 0) {
            List<BucketDto> updated = jdbcTemplate.query(
                    """
                    UPDATE finance_buckets
                    SET balance = balance + ?
                    WHERE id = ? AND user_id = ?
                    RETURNING id, name, balance
                    """,
                    (rs, rowNum) -> new BucketDto(rs.getLong("id"), rs.getString("name"), rs.getBigDecimal("balance")),
                    balanceDelta, oldTx.bucketId(), userId
            );
            if (!updated.isEmpty()) {
                updatedBucket = updated.get(0);
            }
        }

        DashboardCacheService.UserSnapshot snap = cacheService.get(userId);
        if (snap != null) {
            final BucketDto bucketSnapshot = updatedBucket;
            List<BucketDto> newBuckets = bucketSnapshot == null
                    ? snap.buckets()
                    : snap.buckets().stream()
                        .map(b -> b.id().equals(bucketSnapshot.id()) ? bucketSnapshot : b)
                        .toList();
            BigDecimal netTotal = newBuckets.stream()
                    .map(BucketDto::balance)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            TransactionDto updatedTxDto = new TransactionDto(
                    txId, oldTx.bucketName(), newType, newAmount, newDate, newDesc, oldTx.splitGroupId());
            List<TransactionDto> newTxs = snap.transactions().stream()
                    .map(t -> t.id().equals(txId) ? updatedTxDto : t)
                    .sorted(Comparator.comparing(TransactionDto::txDate).thenComparing(TransactionDto::id).reversed())
                    .toList();

            List<SplitHistoryDto> newSplits = "SPLIT_IN".equals(newType)
                    ? extractSplitHistoryFromDtos(newTxs)
                    : snap.splits();

            cacheService.put(userId, new DashboardCacheService.UserSnapshot(
                    newBuckets, netTotal, newSplits, snap.borrows(), newTxs, snap.documents()));
        }

        return Map.of(
                "message", "Transaction updated and bucket balance adjusted.",
                "bucketName", oldTx.bucketName(),
                "newBalance", updatedBucket != null ? updatedBucket.balance() : BigDecimal.ZERO
        );
    }

    @Transactional
    public TransactionDto bucketTransaction(
            Long userId,
            String bucketName,
            String type,
            BigDecimal amount,
            LocalDate txDate,
            String description
    ) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Amount must be greater than zero.");
        }
        if (!"DIRECT_IN".equals(type) && !"OUT".equals(type)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Transaction type must be DIRECT_IN or OUT.");
        }

        AppUser user = getUserRef(userId);
        FinanceBucket bucket = getBucket(userId, bucketName);
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_UP);

        if ("DIRECT_IN".equals(type)) {
            bucket.setBalance(bucket.getBalance().add(normalized));
        } else {
            // Negative balances are explicitly allowed on OUT transactions
            bucket.setBalance(bucket.getBalance().subtract(normalized));
        }
        bucketRepository.save(bucket);

        LocalDate effectiveDate = txDate != null ? txDate : LocalDate.now(IST_ZONE);
        String desc = (description != null && !description.isBlank())
                ? description.trim()
                : ("DIRECT_IN".equals(type) ? "Direct top-up" : "Bucket expense");

        FinanceTransaction saved = logTransaction(user, bucket, type, normalized, effectiveDate, desc);
        cacheService.evict(userId);
        return toDto(saved);
    }

    public List<TransactionDto> getAllTransactionDtos(Long userId) {
        return jdbcTemplate.query(
                """
                SELECT t.id, b.name AS bucket_name, t.type, t.amount, t.tx_date, t.description, t.split_group_id
                FROM finance_transactions t
                JOIN finance_buckets b ON t.bucket_id = b.id
                WHERE t.user_id = ?
                ORDER BY t.tx_date DESC, t.id DESC
                """,
                (rs, rowNum) -> new TransactionDto(
                        rs.getLong("id"),
                        rs.getString("bucket_name"),
                        rs.getString("type"),
                        rs.getBigDecimal("amount"),
                        rs.getObject("tx_date", LocalDate.class),
                        rs.getString("description"),
                        rs.getString("split_group_id")
                ),
                userId
        );
    }

    public List<TransactionDto> getTransactions(Long userId, LocalDate from, LocalDate to, String bucketName) {
        String filterBucket = (bucketName != null && !bucketName.isBlank() && !"ALL".equalsIgnoreCase(bucketName))
                ? bucketName.trim()
                : null;
        return transactionRepository.findFiltered(userId, from, to, filterBucket)
                .stream()
                .map(this::toDto)
                .toList();
    }

    public FinanceTransaction logTransaction(
            AppUser user,
            FinanceBucket bucket,
            String type,
            BigDecimal amount,
            LocalDate txDate,
            String description
    ) {
        return logTransaction(user, bucket, type, amount, txDate, description, null);
    }

    public FinanceTransaction logTransaction(
            AppUser user,
            FinanceBucket bucket,
            String type,
            BigDecimal amount,
            LocalDate txDate,
            String description,
            String splitGroupId
    ) {
        return transactionRepository.save(buildTransaction(user, bucket, type, amount, txDate, description, splitGroupId));
    }

    public FinanceTransaction buildTransaction(
            AppUser user,
            FinanceBucket bucket,
            String type,
            BigDecimal amount,
            LocalDate txDate,
            String description,
            String splitGroupId
    ) {
        FinanceTransaction tx = new FinanceTransaction();
        tx.setUser(user);
        tx.setBucket(bucket);
        tx.setType(type);
        tx.setAmount(amount);
        tx.setTxDate(txDate);
        tx.setDescription(description);
        tx.setSplitGroupId(splitGroupId);
        return tx;
    }

    public void saveTransactionsBatch(List<FinanceTransaction> txs) {
        transactionRepository.saveAll(txs);
    }

    public Map<String, FinanceBucket> getBucketMap(Long userId) {
        Map<String, FinanceBucket> map = new HashMap<>();
        for (FinanceBucket b : bucketRepository.findByUserId(userId)) {
            map.put(b.getName(), b);
        }
        return map;
    }

    public FinanceBucket getBucket(Long userId, String bucketName) {
        return bucketRepository.findByUserIdAndName(userId, bucketName)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Bucket not found: " + bucketName));
    }

    public AppUser getUserRef(Long userId) {
        return userRepository.getReferenceById(userId);
    }

    public AppUser getUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found."));
    }

    public TransactionDto toDto(FinanceTransaction tx) {
        return new TransactionDto(
                tx.getId(),
                tx.getBucket().getName(),
                tx.getType(),
                tx.getAmount(),
                tx.getTxDate(),
                tx.getDescription(),
                tx.getSplitGroupId()
        );
    }
}
