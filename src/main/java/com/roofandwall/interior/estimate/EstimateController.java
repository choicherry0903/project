package com.roofandwall.interior.estimate;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.billing.BillingSchema;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

@Controller
@RequestMapping("/customers/{projectId}/estimates")
public class EstimateController {
    private final EstimateBook book;
    private final CustomerQueryService customers;
    private final BillingLedger ledger;
    private final BillingSchema billing;

    public EstimateController(EstimateBook book, CustomerQueryService customers, BillingLedger ledger, BillingSchema billing) {
        this.book = book;
        this.customers = customers;
        this.ledger = ledger;
        this.billing = billing;
    }

    @ModelAttribute(value="project", binding=false)
    public CustomerItem project(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff) {
        return customers.requireProject(staff.getCompanyId(),projectId);
    }

    @GetMapping
    public String list(@PathVariable long projectId, @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        model.addAttribute("estimates",book.list(staff.getCompanyId(), projectId));
        return "estimate/list";
    }

    @GetMapping("/{id}")
    public String show(@ModelAttribute(value="project", binding=false) CustomerItem project, @PathVariable long id,
                       @AuthenticationPrincipal StaffPrincipal staff, Model model,
                       @RequestParam(required = false) Long compare) {
        var company = staff.getCompanyId();
        var doc = book.document(company,project,id);
        var h = doc.header();
        var others = book.list(company,project.getId()).stream().filter(e -> e.id() != id).toList();
        model.addAttribute("others",others);
        model.addAttribute("doc",doc);
        model.addAttribute("h",h);
        model.addAttribute("issue",doc.issue());
        model.addAttribute("channels", EstimateBook.CHANNELS);
        if (billing.ready() && h.contractEligible()) {
            model.addAttribute("canDraftNotice",h.until()==null || !h.until().isBefore(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"))));
            model.addAttribute("hasContract",ledger.exists(company,project.getId()));
        }
        var other = compare == null ? others.stream().filter(e -> e.revision() < h.revision()).findFirst().orElse(null)
                : others.stream().filter(e -> e.id() == compare).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (other != null) {
            var previous = book.document(company,project,other.id());
            model.addAttribute("previous",previous.header());
            model.addAttribute("differences", EstimateBook.differences(previous,doc));
            model.addAttribute("delta", (h.total() > other.total() ? "+" : "") + EstimateBook.money(h.total()-other.total()));
            model.addAttribute("termsChanged", !Objects.equals(h.scope(),other.scope())
                    || !Objects.equals(h.excluded(),other.excluded()) || !Objects.equals(h.until(),other.until())
                    || h.discount()!=other.discount() || h.rate().compareTo(other.rate())!=0);
        }
        return "estimate/detail";
    }

    @PostMapping("/{id}/events")
    public String event(@PathVariable long projectId, @PathVariable long id, @AuthenticationPrincipal StaffPrincipal staff,
                        @RequestParam long version, @RequestParam String action,
                        @RequestParam(defaultValue="") String channel, @RequestParam(defaultValue="") String note,
                        @RequestParam(defaultValue="") String issuer, RedirectAttributes flash) {
        try {
            book.record(staff.getCompanyId(),staff.getAccountId(),projectId,id,version,action,channel,note.strip(),issuer.strip());
            flash.addFlashAttribute("message","견적 이력에 ‘" + EstimateBook.label(action) + "’ 상태를 기록했습니다.");
        } catch (IllegalArgumentException e) {
            flash.addFlashAttribute("warning",e.getMessage());
            flash.addFlashAttribute("enteredNote",note);
            flash.addFlashAttribute("enteredIssuer",issuer);
            flash.addFlashAttribute("enteredChannel",channel);
            flash.addFlashAttribute("enteredAction",action);
        }
        return "redirect:/customers/" + projectId + "/estimates/" + id;
    }

    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@ModelAttribute(value="project", binding=false) CustomerItem project, @PathVariable long id,
                                      @AuthenticationPrincipal StaffPrincipal staff) throws IOException {
        var doc = book.document(staff.getCompanyId(),project,id);
        if (!doc.hasSnapshot() || doc.issue()!=null)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"견적을 먼저 확정해 주세요.");
        String filename = "견적서-" + project.getId() + "-" + doc.header().revision() + "차.pdf";
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                        .filename(filename, StandardCharsets.UTF_8).build().toString())
                .body(EstimatePdf.render(doc));
    }
}
