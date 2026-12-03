package com.financerule.repository;

import com.financerule.entity.DocumentRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DocumentRecordRepository extends JpaRepository<DocumentRecord, Long> {
    List<DocumentRecord> findByUserIdOrderByUploadedAtDesc(Long userId);
    Optional<DocumentRecord> findByIdAndUserId(Long id, Long userId);
}
