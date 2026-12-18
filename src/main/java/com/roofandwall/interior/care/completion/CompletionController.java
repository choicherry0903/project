package com.roofandwall.interior.care.completion;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.operations.OperationsSite;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Controller
@RequestMapping("/customers/{projectId}/completion")
public class CompletionController {
    private static final Map<String,String> DOCUMENTS=Map.of("completion","공사 완료 확인서",
            "handover","인수인계 확인서","warranty","보증기간 안내서","photos","시공 전후 사진 보고서");
    private final OperationsSite sites;
    private final CompletionService service;

    public CompletionController(OperationsSite sites, CompletionService service) {
        this.sites=sites;
        this.service=service;
    }

    @GetMapping
    public String page(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId, Model model) {
        long company=staff.getCompanyId();
        var project=sites.require(company,projectId);
        var all=service.inspections(company,projectId);
        var item=all.isEmpty()?null:all.getFirst();
        model.addAttribute("project",project);
        model.addAttribute("available",!project.isOnHold() && !"CANCELLED".equals(project.getStatus()));
        model.addAttribute("inspections",all);
        model.addAttribute("item",item);
        model.addAttribute("checks",service.checks(company,projectId));
        model.addAttribute("now",service.now());
        model.addAttribute("key",UUID.randomUUID().toString());
        if (item!=null && (item.approved() || item.done())) {
            model.addAttribute("warranties",service.warranties(company,item.id()));
            if (item.done()) {
                model.addAttribute("gallery",service.gallery(company,projectId,item.completedAt()));
            }
        }
        return "completion/index";
    }

    @PostMapping("/{action:request|review|finish|warranty}")
    public String post(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                       @PathVariable String action, @ModelAttribute("input") CompletionForm input,
                       BindingResult errors, Model model, RedirectAttributes flash) {
        if (errors.hasErrors()) model.addAttribute("error","날짜와 입력 형식을 확인해 주세요.");
        else try {
            service.save(staff.getCompanyId(),projectId,staff.getAccountId(),action,input);
            flash.addFlashAttribute("message",switch(action) {
                case "request" -> "준공 점검을 요청했습니다.";
                case "review" -> "APPROVED".equals(input.decision())?"준공 점검을 승인했습니다.":"보완을 요청했습니다.";
                case "finish" -> "고객 확인과 인수인계를 기록하고 준공을 완료했습니다.";
                default -> "보증 내용을 저장했습니다.";
            });
            return "redirect:/customers/"+projectId+"/completion";
        } catch (DuplicateKeyException | OptimisticLockingFailureException conflict) {
            model.addAttribute("error","이미 처리했거나 현장 정보가 바뀌어 저장하지 않았습니다. 최신 내용을 확인해 주세요.");
        } catch (IllegalArgumentException invalid) {
            model.addAttribute("error",invalid.getMessage());
        } catch (DataAccessException failure) {
            model.addAttribute("error","내용을 저장하지 못했습니다. 입력 내용을 확인하고 다시 시도해 주세요.");
        }
        model.addAttribute("attempt",action);
        return page(staff,projectId,model);
    }

    @GetMapping("/pdf/{kind}")
    public ResponseEntity<byte[]> pdf(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                                     @PathVariable String kind, @RequestParam(required=false) List<Long> photoIds,
                                     @RequestParam(defaultValue="false") boolean selection) throws IOException {
        long company=staff.getCompanyId();
        sites.require(company,projectId);
        String title=DOCUMENTS.get(kind);
        if (title==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var item=service.inspections(company,projectId).stream().findFirst().orElseThrow(CompletionController::unavailable);
        if (!item.done() || !item.checked() || item.approvedAt()==null || item.completedAt()==null
                || item.customer()==null || item.phone()==null || item.site()==null || item.address()==null
                || item.issuer()==null || item.method()==null || item.handover()==null) throw unavailable();
        var warranties=service.warranties(company,item.id());
        if ("warranty".equals(kind) && warranties.isEmpty()) throw unavailable();
        if ("photos".equals(kind) && selection && (photoIds==null || photoIds.isEmpty()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"보고서에 넣을 사진을 선택해 주세요.");
        var photos="photos".equals(kind) ? service.selected(company,projectId,item.completedAt(),photoIds)
                : List.<CompletionService.Picture>of();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                        .filename(title+"-"+item.id()+".pdf",StandardCharsets.UTF_8).build().toString())
                .body(CompletionPdf.render(title,kind,item,warranties,photos));
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"준공과 보증 등록 내역을 확인해 주세요.");
    }
}
