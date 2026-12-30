package com.financerule.service;

import com.financerule.entity.AppUser;
import com.financerule.entity.FinanceBucket;
import com.financerule.repository.FinanceBucketRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class BucketInitializer {

    public static final List<String> SPLIT_BUCKET_NAMES = List.of("25%", "15%", "50%", "10%");
    public static final List<String> BUCKET_NAMES = List.of("25%", "15%", "50%", "10%", "Others");

    private final FinanceBucketRepository bucketRepository;

    public BucketInitializer(FinanceBucketRepository bucketRepository) {
        this.bucketRepository = bucketRepository;
    }

    @Transactional
    public void ensureBucketsExist(AppUser user) {
        Set<String> existing = bucketRepository.findByUserId(user.getId())
                .stream()
                .map(FinanceBucket::getName)
                .collect(Collectors.toSet());

        List<FinanceBucket> toCreate = new java.util.ArrayList<>();
        for (String name : BUCKET_NAMES) {
            if (!existing.contains(name)) {
                FinanceBucket bucket = new FinanceBucket();
                bucket.setUser(user);
                bucket.setName(name);
                bucket.setBalance(BigDecimal.ZERO);
                toCreate.add(bucket);
            }
        }
        if (!toCreate.isEmpty()) {
            bucketRepository.saveAll(toCreate);
        }
    }
}
