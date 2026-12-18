package com.roofandwall.interior.aicounsult;

import java.time.Duration;
import java.util.List;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.service.CustomerQueryService;
import com.roofandwall.interior.history.ProjectHistoryService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Controller
public class AICounsultController {

    private static final String VIEW = "ai-counsult/ai-counsult";

    private final CustomerQueryService customerQueryService;
    private final ProjectHistoryService historyService;
    private final RestClient aiClient;

    public AICounsultController(CustomerQueryService customerQueryService,
                               ProjectHistoryService historyService,
                               @Value("${ai.service.base-url}") String baseUrl) {
        this.customerQueryService = customerQueryService;
        this.historyService = historyService;
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(45));
        aiClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }

    @GetMapping("/aicounsult")
    public String index(@RequestParam(required = false) Long projectId,
                        @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        preparePage(projectId, false, staff, model);
        return VIEW;
    }

    @PostMapping("/aicounsult/chat")
    public String chat(@RequestParam(defaultValue = "") String message,
                       @RequestParam(required = false) Long projectId,
                       @RequestParam(defaultValue = "false") boolean includeCommon,
                       @AuthenticationPrincipal StaffPrincipal staff, Model model) {
        ProjectContext project = preparePage(projectId, includeCommon, staff, model);
        String question = message.strip();
        model.addAttribute("chatQuestion", question);
        if (question.isEmpty() || question.length() > 1000) {
            model.addAttribute("chatError", "질문을 1~1,000자로 입력해 주세요.");
            return VIEW;
        }

        try {
            ChatResponse response = aiClient.post().uri("/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ChatRequest(question, project))
                    .retrieve().body(ChatResponse.class);
            if (response == null || response.answer() == null || response.answer().isBlank()) {
                model.addAttribute("chatError", "AI 서비스에서 응답을 받지 못했습니다.");
            } else {
                model.addAttribute("chatAnswer", response.answer());
            }
        } catch (RestClientResponseException exception) {
            String errorMessage = switch (exception.getStatusCode().value()) {
                case 429 -> "AI 사용 한도에 도달했습니다. API 크레딧과 사용량을 확인한 뒤 다시 시도해 주세요.";
                case 502 -> "AI 요청을 처리하지 못했습니다. API 키와 모델 설정을 확인해 주세요.";
                case 503 -> "AI 서비스 설정이 필요합니다. 서버의 API 키 설정을 확인해 주세요.";
                case 504 -> "AI 응답 시간이 초과되었습니다. 잠시 후 다시 질문해 주세요.";
                default -> "AI 서비스에서 요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.";
            };
            model.addAttribute("chatError", errorMessage);
        } catch (RestClientException exception) {
            model.addAttribute("chatError", "AI 서비스에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }
        return VIEW;
    }

    private ProjectContext preparePage(Long projectId, boolean includeCommon, StaffPrincipal staff, Model model) {
        long companyId = staff.getCompanyId();
        model.addAttribute("projects", customerQueryService.findAll(companyId));
        model.addAttribute("includeCommon", projectId != null && includeCommon);
        if (projectId == null) return null;

        var project = customerQueryService.requireDetail(companyId, projectId);
        var records = historyService.timeline(companyId, projectId).stream()
                .filter(entry -> entry.isConsultation())
                .toList();
        model.addAttribute("selectedProject", project);
        model.addAttribute("projectConsultations", records);

        // 화면과 동일한 상담의 정정 후 항목만 전송한다. 작성자·고객 메모·변경 이력은 제외한다.
        var items = records.stream().flatMap(entry -> entry.items().stream())
                .map(ConsultationContext::from).toList();
        return new ProjectContext(project.getId(), project.getProjectName(), project.statusLabel(), items,
                includeCommon ? project.getConsultationItems().stream().map(ConsultationContext::from).toList() : List.of());
    }

    private record ChatRequest(String message, ProjectContext project) {}

    // 기존 Python API의 consultations는 계속 현장 미지정 고객 공통 상담만 뜻한다.
    private record ProjectContext(long id, String name, String status,
                                  List<ConsultationContext> projectConsultations,
                                  List<ConsultationContext> consultations) {}

    private record ConsultationContext(String category, String customCategory, String content) {
        static ConsultationContext from(CustomerItem.ConsultationItem item) {
            return new ConsultationContext(item.getCategory(), item.getCustomCategory(), item.getContent());
        }
    }

    private record ChatResponse(String answer) {}
}
