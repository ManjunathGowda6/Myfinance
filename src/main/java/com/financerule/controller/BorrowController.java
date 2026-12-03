package com.financerule.controller;

import com.financerule.security.UserPrincipal;
import com.financerule.service.BorrowService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/borrows")
public class BorrowController {

    private final BorrowService borrowService;

    public BorrowController(BorrowService borrowService) {
        this.borrowService = borrowService;
    }

    public record BorrowRequest(
            @NotBlank String lenderBucket,
            @NotBlank String borrowerBucket,
            @NotNull BigDecimal amount,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            String note
    ) {}

    public record RefundRequest(
            @NotNull BigDecimal amount,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {}

    @GetMapping
    public ResponseEntity<List<BorrowService.BorrowDto>> list(@AuthenticationPrincipal UserPrincipal user) {
        return ResponseEntity.ok(borrowService.getBorrows(user.userId()));
    }

    @PostMapping
    public ResponseEntity<BorrowService.BorrowDto> borrow(
            @AuthenticationPrincipal UserPrincipal user,
            @Valid @RequestBody BorrowRequest req
    ) {
        return ResponseEntity.ok(borrowService.borrowFunds(
                user.userId(), req.lenderBucket(), req.borrowerBucket(), req.amount(), req.date(), req.note()));
    }

    @PostMapping("/{id}/refund")
    public ResponseEntity<BorrowService.BorrowDto> refund(
            @AuthenticationPrincipal UserPrincipal user,
            @PathVariable Long id,
            @Valid @RequestBody RefundRequest req
    ) {
        return ResponseEntity.ok(borrowService.refundBorrow(user.userId(), id, req.amount(), req.date()));
    }
}
