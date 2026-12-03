package com.financerule.service;

import com.financerule.entity.AppUser;
import com.financerule.exception.ApiException;
import com.lowagie.text.*;
import com.lowagie.text.Font;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Service
public class ReportService {

    private final FinanceService financeService;
    private final BorrowService borrowService;

    private static final Color HEADER_BG = new Color(30, 41, 59);
    private static final Color ALT_ROW_BG = new Color(241, 245, 249);
    private static final Color BORDER_COLOR = new Color(203, 213, 225);

    public ReportService(FinanceService financeService, BorrowService borrowService) {
        this.financeService = financeService;
        this.borrowService = borrowService;
    }

    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public byte[] generatePdfReport(Long userId, LocalDate from, LocalDate to) {
        AppUser user = financeService.getUser(userId);
        Map<String, Object> dashboard = financeService.getDashboard(userId);
        List<FinanceService.BucketDto> buckets = (List<FinanceService.BucketDto>) dashboard.get("buckets");
        BigDecimal netTotal = (BigDecimal) dashboard.get("netTotal");
        List<FinanceService.TransactionDto> transactions = financeService.getTransactions(userId, from, to, null);
        List<BorrowService.BorrowDto> borrows = borrowService.getBorrows(userId);

        boolean hasDateFilter = (from != null || to != null);
        if (transactions.isEmpty() && (hasDateFilter || borrows.isEmpty())) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    hasDateFilter
                            ? "Empty data: no transactions found in the selected date range."
                            : "Empty data: no records available to download.");
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4, 36, 36, 40, 40);
        PdfWriter.getInstance(document, out);
        document.open();

        Font titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 18, new Color(15, 23, 42));
        Font subFont = FontFactory.getFont(FontFactory.HELVETICA, 10, new Color(71, 85, 105));
        Font sectionFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 13, new Color(15, 23, 42));
        Font thFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 9, Color.WHITE);
        Font tdFont = FontFactory.getFont(FontFactory.HELVETICA, 9, new Color(30, 41, 59));
        Font boldTdFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 9, new Color(15, 23, 42));

        Paragraph title = new Paragraph("25/15/50/10 Finance Rule Manager - Financial Report", titleFont);
        title.setSpacingAfter(4);
        document.add(title);

        String rangeLabel = (from != null ? from.toString() : "Beginning")
                + " to " + (to != null ? to.toString() : "Present");
        Paragraph meta = new Paragraph("Account: " + user.getUsername() + "   |   Date Range: " + rangeLabel, subFont);
        meta.setSpacingAfter(16);
        document.add(meta);

        // 1. Current Balance Summary
        document.add(sectionHeading("1. Current Bucket Balances & Net Total", sectionFont));
        PdfPTable bucketTable = new PdfPTable(new float[]{2f, 2f});
        bucketTable.setWidthPercentage(65);
        bucketTable.setHorizontalAlignment(Element.ALIGN_LEFT);
        bucketTable.setSpacingAfter(16);
        addHeaderRow(bucketTable, thFont, "Bucket", "Current Balance");

        for (int i = 0; i < buckets.size(); i++) {
            FinanceService.BucketDto b = buckets.get(i);
            Color bg = (i % 2 == 1) ? ALT_ROW_BG : Color.WHITE;
            addCell(bucketTable, b.name(), tdFont, bg, Element.ALIGN_LEFT);
            addCell(bucketTable, b.balance().toPlainString(), tdFont, bg, Element.ALIGN_RIGHT);
        }
        addCell(bucketTable, "Net Total", boldTdFont, ALT_ROW_BG, Element.ALIGN_LEFT);
        addCell(bucketTable, netTotal.toPlainString(), boldTdFont, ALT_ROW_BG, Element.ALIGN_RIGHT);
        document.add(bucketTable);

        // 2. Transaction History
        document.add(sectionHeading("2. Income & Expense Transaction History", sectionFont));
        if (transactions.isEmpty()) {
            Paragraph empty = new Paragraph("No transactions recorded in the selected date range.", subFont);
            empty.setSpacingAfter(14);
            document.add(empty);
        } else {
            PdfPTable txTable = new PdfPTable(new float[]{1.4f, 1.0f, 1.3f, 1.3f, 3.0f});
            txTable.setWidthPercentage(100);
            txTable.setSpacingAfter(16);
            addHeaderRow(txTable, thFont, "Date", "Bucket", "Type", "Amount", "Description");

            for (int i = 0; i < transactions.size(); i++) {
                FinanceService.TransactionDto tx = transactions.get(i);
                Color bg = (i % 2 == 1) ? ALT_ROW_BG : Color.WHITE;
                addCell(txTable, tx.txDate().toString(), tdFont, bg, Element.ALIGN_LEFT);
                addCell(txTable, tx.bucketName(), tdFont, bg, Element.ALIGN_LEFT);
                addCell(txTable, tx.type(), tdFont, bg, Element.ALIGN_LEFT);
                addCell(txTable, tx.amount().toPlainString(), tdFont, bg, Element.ALIGN_RIGHT);
                addCell(txTable, tx.description() != null ? tx.description() : "", tdFont, bg, Element.ALIGN_LEFT);
            }
            document.add(txTable);
        }

        // 3. Borrow & Refund History
        document.add(sectionHeading("3. Borrow & Pending Refunds History", sectionFont));
        if (borrows.isEmpty()) {
            Paragraph empty = new Paragraph("No borrow records found.", subFont);
            empty.setSpacingAfter(10);
            document.add(empty);
        } else {
            PdfPTable brTable = new PdfPTable(new float[]{1.3f, 1.4f, 1.2f, 1.2f, 1.1f, 2.5f});
            brTable.setWidthPercentage(100);
            addHeaderRow(brTable, thFont, "Date", "Borrower -> Lender", "Original", "Remaining", "Status", "Note");

            for (int i = 0; i < borrows.size(); i++) {
                BorrowService.BorrowDto br = borrows.get(i);
                Color bg = (i % 2 == 1) ? ALT_ROW_BG : Color.WHITE;
                addCell(brTable, br.borrowDate().toString(), tdFont, bg, Element.ALIGN_LEFT);
                addCell(brTable, br.borrowerBucket() + " -> " + br.lenderBucket(), tdFont, bg, Element.ALIGN_LEFT);
                addCell(brTable, br.originalAmount().toPlainString(), tdFont, bg, Element.ALIGN_RIGHT);
                addCell(brTable, br.remainingAmount().toPlainString(), boldTdFont, bg, Element.ALIGN_RIGHT);
                addCell(brTable, br.status(), tdFont, bg, Element.ALIGN_LEFT);
                addCell(brTable, br.note() != null ? br.note() : "", tdFont, bg, Element.ALIGN_LEFT);
            }
            document.add(brTable);
        }

        document.close();
        return out.toByteArray();
    }

    private Paragraph sectionHeading(String text, Font font) {
        Paragraph p = new Paragraph(text, font);
        p.setSpacingBefore(4);
        p.setSpacingAfter(8);
        return p;
    }

    private void addHeaderRow(PdfPTable table, Font font, String... headers) {
        for (String h : headers) {
            PdfPCell cell = new PdfPCell(new Phrase(h, font));
            cell.setBackgroundColor(HEADER_BG);
            cell.setBorderColor(BORDER_COLOR);
            cell.setPadding(6);
            table.addCell(cell);
        }
    }

    private void addCell(PdfPTable table, String text, Font font, Color bg, int align) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setBackgroundColor(bg);
        cell.setBorderColor(BORDER_COLOR);
        cell.setHorizontalAlignment(align);
        cell.setPadding(5);
        table.addCell(cell);
    }
}
