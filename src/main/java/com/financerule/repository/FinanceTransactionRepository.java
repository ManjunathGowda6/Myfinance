package com.financerule.repository;

import com.financerule.entity.FinanceTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface FinanceTransactionRepository extends JpaRepository<FinanceTransaction, Long> {

    @Query("""
        SELECT t FROM FinanceTransaction t
        JOIN FETCH t.bucket b
        WHERE t.user.id = :userId
          AND (:fromDate IS NULL OR t.txDate >= :fromDate)
          AND (:toDate IS NULL OR t.txDate <= :toDate)
          AND (:bucketName IS NULL OR b.name = :bucketName)
        ORDER BY t.txDate DESC, t.id DESC
    """)
    List<FinanceTransaction> findFiltered(
            @Param("userId") Long userId,
            @Param("fromDate") LocalDate fromDate,
            @Param("toDate") LocalDate toDate,
            @Param("bucketName") String bucketName
    );

    @Query("""
        SELECT t FROM FinanceTransaction t
        JOIN FETCH t.bucket b
        WHERE t.user.id = :userId
          AND t.type = 'SPLIT_IN'
          AND t.splitGroupId IS NOT NULL
        ORDER BY t.txDate DESC, t.id DESC
    """)
    List<FinanceTransaction> findSplitTransactions(@Param("userId") Long userId);

    @Query("""
        SELECT t FROM FinanceTransaction t
        JOIN FETCH t.bucket b
        WHERE t.user.id = :userId
          AND t.splitGroupId = :splitGroupId
    """)
    List<FinanceTransaction> findByUserIdAndSplitGroupId(
            @Param("userId") Long userId,
            @Param("splitGroupId") String splitGroupId
    );
}
