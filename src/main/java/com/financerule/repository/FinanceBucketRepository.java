package com.financerule.repository;

import com.financerule.entity.FinanceBucket;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FinanceBucketRepository extends JpaRepository<FinanceBucket, Long> {
    List<FinanceBucket> findByUserId(Long userId);
    Optional<FinanceBucket> findByUserIdAndName(Long userId, String name);
}
