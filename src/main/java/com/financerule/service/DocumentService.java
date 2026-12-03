package com.financerule.service;

import com.financerule.entity.AppUser;
import com.financerule.entity.DocumentRecord;
import com.financerule.exception.ApiException;
import com.financerule.repository.DocumentRecordRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class DocumentService {

    private static final long MAX_FILE_SIZE = 20L * 1024 * 1024;

    private final DocumentRecordRepository documentRepository;
    private final FinanceService financeService;
    private final DashboardCacheService cacheService;
    private final JdbcTemplate jdbcTemplate;
    private final RestClient restClient;
    private final String supabaseUrl;
    private final String supabaseKey;
    private final String storageBucket;

    public DocumentService(
            DocumentRecordRepository documentRepository,
            FinanceService financeService,
            DashboardCacheService cacheService,
            JdbcTemplate jdbcTemplate,
            @Value("${app.supabase.url:}") String supabaseUrl,
            @Value("${app.supabase.secret-key:}") String supabaseKey,
            @Value("${app.supabase.storage-bucket:user-documents}") String storageBucket
    ) {
        this.documentRepository = documentRepository;
        this.financeService = financeService;
        this.cacheService = cacheService;
        this.jdbcTemplate = jdbcTemplate;
        this.restClient = RestClient.create();
        this.supabaseUrl = supabaseUrl == null ? "" : supabaseUrl.replaceAll("/+$", "");
        this.supabaseKey = supabaseKey == null ? "" : supabaseKey.trim();
        this.storageBucket = storageBucket == null ? "user-documents" : storageBucket.trim();
    }

    public record DocumentDto(
            Long id,
            String originalFilename,
            String contentType,
            long fileSize,
            Instant uploadedAt
    ) {}

    public record DocumentContent(byte[] data, String contentType, String filename) {}

    public List<DocumentDto> listDocuments(Long userId) {
        return jdbcTemplate.query(
                """
                SELECT id, original_filename, content_type, file_size, uploaded_at
                FROM documents
                WHERE user_id = ?
                ORDER BY uploaded_at DESC
                """,
                (rs, rowNum) -> new DocumentDto(
                        rs.getLong("id"),
                        rs.getString("original_filename"),
                        rs.getString("content_type"),
                        rs.getLong("file_size"),
                        rs.getTimestamp("uploaded_at").toInstant()
                ),
                userId
        );
    }

    @Transactional
    public DocumentDto uploadDocument(Long userId, MultipartFile file) {
        ensureSupabaseConfigured();
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Please select a non-empty file to upload.");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "File exceeds maximum 20MB limit.");
        }

        AppUser user = financeService.getUserRef(userId);
        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "document";
        String safeName = originalName.replaceAll("[^a-zA-Z0-9._-]", "_");
        String storagePath = "user_" + userId + "/" + UUID.randomUUID() + "_" + safeName;
        String contentType = StringUtils.hasText(file.getContentType())
                ? file.getContentType()
                : MediaType.APPLICATION_OCTET_STREAM_VALUE;

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Could not read uploaded file.");
        }

        try {
            restClient.post()
                    .uri(supabaseUrl + "/storage/v1/object/" + storageBucket + "/" + storagePath)
                    .header("apikey", supabaseKey)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + supabaseKey)
                    .header("x-upsert", "true")
                    .contentType(MediaType.parseMediaType(contentType))
                    .body(bytes)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Failed to upload file to Supabase Storage: " + ex.getMessage());
        }

        DocumentRecord doc = new DocumentRecord();
        doc.setUser(user);
        doc.setOriginalFilename(originalName);
        doc.setContentType(contentType);
        doc.setFileSize(file.getSize());
        doc.setStoragePath(storagePath);
        DocumentRecord saved = documentRepository.save(doc);
        cacheService.evict(userId);

        return new DocumentDto(saved.getId(), saved.getOriginalFilename(), saved.getContentType(),
                saved.getFileSize(), saved.getUploadedAt());
    }

    public DocumentContent getDocumentContent(Long userId, Long docId) {
        ensureSupabaseConfigured();
        DocumentRecord doc = documentRepository.findByIdAndUserId(docId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Document not found."));

        try {
            byte[] data = restClient.get()
                    .uri(supabaseUrl + "/storage/v1/object/" + storageBucket + "/" + doc.getStoragePath())
                    .header("apikey", supabaseKey)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + supabaseKey)
                    .retrieve()
                    .body(byte[].class);

            return new DocumentContent(data, doc.getContentType(), doc.getOriginalFilename());
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Failed to retrieve file from Supabase Storage.");
        }
    }

    @Transactional
    public void deleteDocument(Long userId, Long docId) {
        ensureSupabaseConfigured();
        DocumentRecord doc = documentRepository.findByIdAndUserId(docId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Document not found."));

        try {
            restClient.delete()
                    .uri(supabaseUrl + "/storage/v1/object/" + storageBucket + "/" + doc.getStoragePath())
                    .header("apikey", supabaseKey)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + supabaseKey)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Failed to delete file from Supabase Storage.");
        }

        documentRepository.delete(doc);
        cacheService.evict(userId);
    }

    private void ensureSupabaseConfigured() {
        if (!StringUtils.hasText(supabaseUrl) || !StringUtils.hasText(supabaseKey)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Supabase Storage is not configured (SUPABASE_URL / SUPABASE_SECRET_KEY missing).");
        }
    }
}
