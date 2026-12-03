package com.financerule.controller;

import com.financerule.security.UserPrincipal;
import com.financerule.service.DocumentService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final DocumentService documentService;

    public DocumentController(DocumentService documentService) {
        this.documentService = documentService;
    }

    @GetMapping
    public ResponseEntity<List<DocumentService.DocumentDto>> list(@AuthenticationPrincipal UserPrincipal user) {
        return ResponseEntity.ok(documentService.listDocuments(user.userId()));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentService.DocumentDto> upload(
            @AuthenticationPrincipal UserPrincipal user,
            @RequestParam("file") MultipartFile file
    ) {
        return ResponseEntity.ok(documentService.uploadDocument(user.userId(), file));
    }

    @GetMapping("/{id}/view")
    public ResponseEntity<byte[]> view(
            @AuthenticationPrincipal UserPrincipal user,
            @PathVariable Long id
    ) {
        DocumentService.DocumentContent content = documentService.getDocumentContent(user.userId(), id);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(content.contentType()));
        headers.setContentDisposition(ContentDisposition.inline().filename(content.filename()).build());
        return ResponseEntity.ok().headers(headers).body(content.data());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, String>> delete(
            @AuthenticationPrincipal UserPrincipal user,
            @PathVariable Long id
    ) {
        documentService.deleteDocument(user.userId(), id);
        return ResponseEntity.ok(Map.of("message", "Document deleted."));
    }
}
