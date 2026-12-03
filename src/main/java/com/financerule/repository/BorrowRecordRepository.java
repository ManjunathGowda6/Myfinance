package com.financerule.repository;

import com.financerule.entity.BorrowRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BorrowRecordRepository extends JpaRepository<BorrowRecord, Long> {

    @Query("""
        SELECT br FROM BorrowRecord br
        JOIN FETCH br.lenderBucket
        JOIN FETCH br.borrowerBucket
        WHERE br.user.id = :userId
        ORDER BY br.borrowDate DESC, br.id DESC
    """)
    List<BorrowRecord> findAllByUserIdWithBuckets(@Param("userId") Long userId);

    @Query("""
        SELECT br FROM BorrowRecord br
        JOIN FETCH br.lenderBucket
        JOIN FETCH br.borrowerBucket
        WHERE br.id = :id AND br.user.id = :userId
    """)
    Optional<BorrowRecord> findByIdAndUserIdWithBuckets(@Param("id") Long id, @Param("userId") Long userId);
}
