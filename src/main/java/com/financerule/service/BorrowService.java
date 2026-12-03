package com.financerule.service;

import com.financerule.entity.AppUser;
import com.financerule.entity.BorrowRecord;
import com.financerule.entity.FinanceBucket;
import com.financerule.exception.ApiException;
import com.financerule.repository.BorrowRecordRepository;
import com.financerule.repository.FinanceBucketRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

@Service
public class BorrowService {

    private static final ZoneId IST_ZONE = ZoneId.of("Asia/Kolkata");

    private final BorrowRecordRepository borrowRepository;
    private final FinanceBucketRepository bucketRepository;
    private final FinanceService financeService;
    private final DashboardCacheService cacheService;
    private final JdbcTemplate jdbcTemplate;

    public BorrowService(
            BorrowRecordRepository borrowRepository,
            FinanceBucketRepository bucketRepository,
            FinanceService financeService,
            DashboardCacheService cacheService,
            JdbcTemplate jdbcTemplate
    ) {
        this.borrowRepository = borrowRepository;
        this.bucketRepository = bucketRepository;
        this.financeService = financeService;
        this.cacheService = cacheService;
        this.jdbcTemplate = jdbcTemplate;
    }

    public record BorrowDto(
            Long id,
            String lenderBucket,
            String borrowerBucket,
            BigDecimal originalAmount,
            BigDecimal remainingAmount,
            String status,
            LocalDate borrowDate,
            String note
    ) {}

    public List<BorrowDto> getBorrows(Long userId) {
        return jdbcTemplate.query(
                """
                SELECT br.id, lb.name AS lender_bucket, bb.name AS borrower_bucket,
                       br.original_amount, br.remaining_amount, br.status, br.borrow_date, br.note
                FROM borrow_records br
                JOIN finance_buckets lb ON br.lender_bucket_id = lb.id
                JOIN finance_buckets bb ON br.borrower_bucket_id = bb.id
                WHERE br.user_id = ?
                ORDER BY br.borrow_date DESC, br.id DESC
                """,
                (rs, rowNum) -> new BorrowDto(
                        rs.getLong("id"),
                        rs.getString("lender_bucket"),
                        rs.getString("borrower_bucket"),
                        rs.getBigDecimal("original_amount"),
                        rs.getBigDecimal("remaining_amount"),
                        rs.getString("status"),
                        rs.getObject("borrow_date", LocalDate.class),
                        rs.getString("note")
                ),
                userId
        );
    }

    @Transactional
    public BorrowDto borrowFunds(
            Long userId,
            String lenderBucketName,
            String borrowerBucketName,
            BigDecimal amount,
            LocalDate borrowDate,
            String note
    ) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Borrow amount must be greater than zero.");
        }
        if (lenderBucketName.equals(borrowerBucketName)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Lender and Borrower buckets must be different.");
        }

        AppUser user = financeService.getUserRef(userId);
        Map<String, FinanceBucket> bucketMap = financeService.getBucketMap(userId);
        FinanceBucket lender = bucketMap.get(lenderBucketName);
        FinanceBucket borrower = bucketMap.get(borrowerBucketName);
        if (lender == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Bucket not found: " + lenderBucketName);
        }
        if (borrower == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Bucket not found: " + borrowerBucketName);
        }

        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_UP);
        LocalDate effectiveDate = borrowDate != null ? borrowDate : LocalDate.now(IST_ZONE);
        String descNote = (note != null && !note.isBlank()) ? note.trim() : "Inter-bucket borrow";

        lender.setBalance(lender.getBalance().subtract(normalized));
        borrower.setBalance(borrower.getBalance().add(normalized));
        bucketRepository.saveAll(List.of(lender, borrower));

        financeService.saveTransactionsBatch(List.of(
                financeService.buildTransaction(user, lender, "BORROW_OUT", normalized, effectiveDate,
                        "Lent to " + borrower.getName() + ": " + descNote, null),
                financeService.buildTransaction(user, borrower, "BORROW_IN", normalized, effectiveDate,
                        "Borrowed from " + lender.getName() + ": " + descNote, null)
        ));

        BorrowRecord record = new BorrowRecord();
        record.setUser(user);
        record.setLenderBucket(lender);
        record.setBorrowerBucket(borrower);
        record.setOriginalAmount(normalized);
        record.setRemainingAmount(normalized);
        record.setStatus("PENDING");
        record.setBorrowDate(effectiveDate);
        record.setNote(descNote);
        record.setUpdatedAt(Instant.now());

        BorrowDto dto = toDto(borrowRepository.save(record));
        cacheService.evict(userId);
        return dto;
    }

    @Transactional
    public BorrowDto refundBorrow(Long userId, Long borrowId, BigDecimal amount, LocalDate refundDate) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Refund amount must be greater than zero.");
        }

        BorrowRecord record = borrowRepository.findByIdAndUserIdWithBuckets(borrowId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Borrow record not found."));

        if ("SETTLED".equals(record.getStatus())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "This borrow record is already settled.");
        }

        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_UP);
        if (normalized.compareTo(record.getRemainingAmount()) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Refund amount exceeds remaining balance (" + record.getRemainingAmount() + ").");
        }

        AppUser user = financeService.getUserRef(userId);
        FinanceBucket borrower = record.getBorrowerBucket();
        FinanceBucket lender = record.getLenderBucket();
        LocalDate effectiveDate = refundDate != null ? refundDate : LocalDate.now(IST_ZONE);

        borrower.setBalance(borrower.getBalance().subtract(normalized));
        lender.setBalance(lender.getBalance().add(normalized));
        bucketRepository.saveAll(List.of(borrower, lender));

        String noteSuffix = record.getNote() != null ? " (" + record.getNote() + ")" : "";
        financeService.saveTransactionsBatch(List.of(
                financeService.buildTransaction(user, borrower, "REFUND_OUT", normalized, effectiveDate,
                        "Refunded to " + lender.getName() + noteSuffix, null),
                financeService.buildTransaction(user, lender, "REFUND_IN", normalized, effectiveDate,
                        "Refund from " + borrower.getName() + noteSuffix, null)
        ));

        BigDecimal newRemaining = record.getRemainingAmount().subtract(normalized);
        record.setRemainingAmount(newRemaining);
        record.setStatus(newRemaining.compareTo(BigDecimal.ZERO) == 0 ? "SETTLED" : "PARTIAL");
        record.setUpdatedAt(Instant.now());

        BorrowDto dto = toDto(borrowRepository.save(record));
        cacheService.evict(userId);
        return dto;
    }

    private BorrowDto toDto(BorrowRecord br) {
        return new BorrowDto(
                br.getId(),
                br.getLenderBucket().getName(),
                br.getBorrowerBucket().getName(),
                br.getOriginalAmount(),
                br.getRemainingAmount(),
                br.getStatus(),
                br.getBorrowDate(),
                br.getNote()
        );
    }
}
