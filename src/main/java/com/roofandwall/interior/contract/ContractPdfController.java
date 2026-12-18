package com.roofandwall.interior.contract;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.billing.BillingLedger;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Controller
@RequestMapping("/customers/{projectId}/contract")
public class ContractPdfController {
    private final BillingLedger ledger;

    public ContractPdfController(BillingLedger ledger) {
        this.ledger = ledger;
    }

    @GetMapping("/pdf")
    public ResponseEntity<byte[]> original(@AuthenticationPrincipal StaffPrincipal staff,
                                           @PathVariable long projectId) throws IOException {
        var account = ledger.require(staff.getCompanyId(), projectId);
        return download(account, null);
    }

    @GetMapping("/changes/{changeId}/pdf")
    public ResponseEntity<byte[]> agreement(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                                            @PathVariable long changeId) throws IOException {
        var account = ledger.require(staff.getCompanyId(), projectId);
        var change = account.changes().stream().filter(item -> item.id() == changeId).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return download(account, change);
    }

    private ResponseEntity<byte[]> download(BillingLedger.Account account, BillingLedger.Change change) throws IOException {
        var contract = account.contract();
        if (!account.managed() || !account.reliable() || !StringUtils.hasText(contract.method())
                || !StringUtils.hasText(contract.scope()) || (change != null && !StringUtils.hasText(change.method()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "계약·수금 내역을 확인한 후 문서를 발행해 주세요.");
        }
        String filename = change == null ? "공사계약서-" + contract.id() + ".pdf"
                : "변경합의서-" + contract.id() + "-" + change.id() + ".pdf";
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(filename, StandardCharsets.UTF_8).build().toString())
                .body(ContractPdf.render(contract, change));
    }
}
