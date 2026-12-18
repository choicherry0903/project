package com.roofandwall.interior.draft;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;

@Service
public class WritingAssistant {
    private final RestClient client;

    public WritingAssistant(@Value("${ai.service.base-url}") String baseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(35));
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    private record Request(String kind, String source) {}
    private record Response(String answer) {}

    // 문서는 사용자가 확인한 가림 문안, 브리핑은 우선순위별 집계만 받는다.
    public String generate(String kind, String source) {
        if (source == null || source.isBlank() || source.length()>4000) return null;
        if (!"BRIEFING".equals(kind) && DraftKind.parse(kind)==null) return null;
        try {
            Response result = client.post().uri("/draft").contentType(MediaType.APPLICATION_JSON)
                    .body(new Request(kind,source)).retrieve().body(Response.class);
            if (result==null || result.answer()==null || result.answer().isBlank() || result.answer().length()>4000)
                return null;
            return result.answer().strip();
        } catch (RestClientException failure) {
            return null;
        }
    }
}
