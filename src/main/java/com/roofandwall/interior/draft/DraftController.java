package com.roofandwall.interior.draft;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.care.CareSchema;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.work.WorkDirectory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Controller
@RequestMapping("/drafts")
public class DraftController {
    private static final String VIEW = "draft/index";
    private final CareSchema schema;
    private final WorkDirectory directory;
    private final CustomerQueryService customers;
    private final DraftComposer composer;
    private final WritingAssistant assistant;

    public DraftController(CareSchema schema,WorkDirectory directory,CustomerQueryService customers,
                           DraftComposer composer,WritingAssistant assistant) {
        this.schema=schema;
        this.directory=directory;
        this.customers=customers;
        this.composer=composer;
        this.assistant=assistant;
    }

    @ModelAttribute
    void check(@AuthenticationPrincipal StaffPrincipal staff) {
        if (!schema.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (staff==null || !directory.active(staff.getCompanyId(),staff.getAccountId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private record Page(CustomerItem project,DraftKind kind,DraftComposer.Document doc,String basis) {}

    private Page prepare(long company,Long projectId,String kind,Long recordId,Model model) {
        DraftKind selected=DraftKind.parse(kind);
        if (selected==null || (projectId==null && recordId!=null)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        model.addAttribute("kinds",DraftKind.values());
        model.addAttribute("selected",selected);
        model.addAttribute("projects",customers.findAll(company));
        if (projectId==null) return null;
        var project=customers.requireProject(company,projectId);
        var doc=composer.compose(company,project,selected,recordId);
        String basis=digest(company+"|"+projectId+"|"+kind+"|"+doc.recordId()+"|"+doc.evidence()+"|"+doc.text());
        model.addAttribute("project",project);
        model.addAttribute("doc",doc);
        model.addAttribute("basis",basis);
        model.addAttribute("source",doc.text());
        return new Page(project,selected,doc,basis);
    }

    @GetMapping
    public String index(@AuthenticationPrincipal StaffPrincipal staff, @RequestParam(required=false) Long projectId,
                        @RequestParam(defaultValue="CONSULTATION") String kind, @RequestParam(required=false) Long recordId,
                        Model model) {
        prepare(staff.getCompanyId(),projectId,kind,recordId,model);
        return VIEW;
    }

    @PostMapping("/{action:preview|refine}")
    public String write(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable String action,
                        @RequestParam long projectId,@RequestParam String kind,@RequestParam(required=false) Long recordId,
                        @RequestParam(defaultValue="") String source,@RequestParam(defaultValue="") String basis,
                        @RequestParam(defaultValue="") String reviewed,Model model) {
        var page=prepare(staff.getCompanyId(),projectId,kind,recordId,model);
        String original=source.replace("\r\n","\n").replace('\r','\n');
        model.addAttribute("source",original);
        if (!page.doc.available() || !page.basis.equals(basis)) {
            model.addAttribute("stale",true);
            return warn(model,"현장 기록이 바뀌었습니다. 편집한 문안을 보관하고 현재 자료로 초안을 다시 불러오세요.");
        }
        if (original.isBlank() || original.length()>4000)
            return warn(model,"편집 문안을 1~4,000자로 입력해 주세요.");
        if (original.contains("[[")) return warn(model,"가림 기호와 구분되도록 연속된 여는 대괄호를 지워 주세요.");
        var mask=DraftMask.prepare(original.strip(),page.project,page.kind);
        if (mask.preview().length()>4000) return warn(model,"가림 처리 후 4,000자를 넘었습니다. 문안을 줄여 주세요.");
        // 현장 자료, 편집 원문, 실제 전송 예정 문안이 모두 같을 때만 확인한 미리보기를 사용한다.
        String review=digest(staff.getAccountId()+"|"+basis+"|"+original+"\u0000"+mask.preview());
        model.addAttribute("preview",mask.preview());
        if (mask.block()!=null) model.addAttribute("protectedMarker",mask.block().marker());
        model.addAttribute("review",review);
        if ("preview".equals(action)) return VIEW;
        if (!review.equals(reviewed)) return warn(model,"전송할 문안을 다시 확인한 뒤 AI 다듬기를 눌러 주세요.");
        var answer=assistant.generate(page.kind.name(),mask.preview());
        if (answer==null) return warn(model,"AI 응답을 받지 못했습니다. 편집 중인 문안은 그대로 사용할 수 있습니다.");
        String suggestion=mask.restore(answer);
        if (suggestion==null) return warn(model,"AI가 수치나 가림 기호를 바꿔 제안을 제외했습니다. 편집 문안은 유지했습니다.");
        model.addAttribute("suggestion",suggestion);
        return VIEW;
    }

    private static String warn(Model model,String message) {
        model.addAttribute("problem",message);
        return VIEW;
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
