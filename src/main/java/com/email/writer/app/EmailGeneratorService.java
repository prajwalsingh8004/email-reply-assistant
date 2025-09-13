package com.email.writer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class EmailGeneratorService {

    private final WebClient webClient;

    @Value("${gemini.api.url}")
    private String geminiApiUrl;

    @Value("${gemini.api.key}")
    private String geminiApiKey;

    public EmailGeneratorService(WebClient.Builder webClientBuilder) {
        this.webClient = webClientBuilder.build();
    }

    public String generateEmailReply(EmailRequest emailRequest){
        // Build a strict prompt that explicitly requests ONE concise reply only
        String prompt = buildPrompt(emailRequest);

        // Build request body for Gemini/Generative Language API:
        // include temperature:0.0 and candidateCount:1 to force a single deterministic reply
        // generation config must be inside "generationConfig"
        Map<String, Object> generationConfig = Map.of(
                "temperature", 0.3,
                "candidateCount", 1,
                "maxOutputTokens", 800
        );

        Map<String, Object> requestBody = Map.of(
                "generationConfig", generationConfig,
                "contents", List.of(
                        Map.of("parts", List.of(
                                Map.of("text", prompt)
                        ))
                )
        );

        String urlWithKey = geminiApiUrl + "?key=" + geminiApiKey;

        String rawResponse;
        try {
            rawResponse = webClient.post()
                    .uri(urlWithKey)
                    .header("Content-Type", "application/json")
                    .bodyValue(requestBody)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
        } catch (org.springframework.web.reactive.function.client.WebClientResponseException ex) {
            // Log Gemini error details for debugging
            System.err.println("Gemini returned status: " + ex.getStatusCode());
            System.err.println("Gemini error body: " + ex.getResponseBodyAsString());
            throw ex;
        }

        return extractResponseContent(rawResponse);
    }

    private String extractResponseContent(String response) {
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode rootNode = mapper.readTree(response);

            // Path for the text candidate (typical Gemini response shape)
            String text = rootNode.path("candidates")
                    .get(0)
                    .path("content")
                    .path("parts")
                    .get(0)
                    .path("text")
                    .asText();

            if (text == null) text = "";

            // 1) Trim
            String cleaned = text.trim();

            // 2) Remove common leading conversational preface lines like:
            // "Okay, here are a few options..." or "Sure — here you go:"
            cleaned = cleaned.replaceFirst("(?is)^\\s*(okay[,\\-]?|sure[,\\-]?|here (are|is) (a |some )?(.+?)\\:?)\\s*", "");

            // 3) If the model still returns multiple "Option 1 / Option 2" blocks, split and take the first block
            // This catches patterns like "Option 1:", "**Option 1 (Simple):**", "1. ...", etc.
            String splitRegex = "(?i)(?:\\*\\*?Option\\s*\\d+|^\\d+\\.|\\bOption\\s*\\d+\\b)";
            String[] parts = cleaned.split(splitRegex);
            if (parts.length > 1) {
                // pick first non-empty part after split
                for (String p : parts) {
                    String s = p.trim();
                    if (!s.isEmpty()) {
                        cleaned = s;
                        break;
                    }
                }
            }

            // 4) Remove leading numbering/labels like "1)" or "Option 1:" that might remain
            cleaned = cleaned.replaceFirst("(?i)^\\s*(Option\\s*\\d+[:\\-]?|\\d+\\)|\\d+\\.)\\s*", "");

            // 5) Final trim and return
            return cleaned.trim();

        } catch (Exception e) {
            // If parsing fails, return the raw response (truncated) for easier debugging
            return "Error processing model response: " + e.getMessage() + "\nRaw: " + (response == null ? "null" : (response.length() > 2000 ? response.substring(0, 2000) + "..." : response));
        }
    }

    private String buildPrompt(EmailRequest emailRequest) {
        StringBuilder prompt = new StringBuilder();
        // Strict instruction — first line must force single output and nothing else
        // Force a single reply and ask for slightly over-explained content
        prompt.append("Write ONE email reply only. Do NOT provide multiple options, lists, headings, or any commentary. ");
        prompt.append("Only output the email content (you may include a single 'Subject:' line at the top). ");
        prompt.append("Be slightly over-explained: include one sentence of context, one sentence briefly explaining the reasoning or why the suggestion is appropriate, ");
        prompt.append("and finish with a clear next step or call-to-action. ");
        prompt.append("Tone: ");
        prompt.append((emailRequest.getTone() == null || emailRequest.getTone().isEmpty()) ? "Neutral" : emailRequest.getTone());
        prompt.append(".\n");
        prompt.append("Original email:\n");
        prompt.append(emailRequest.getEmailContent() == null ? "" : emailRequest.getEmailContent());
        return prompt.toString();
    }
}
