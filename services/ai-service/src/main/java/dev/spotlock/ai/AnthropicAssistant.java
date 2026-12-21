package dev.spotlock.ai;

import java.time.Duration;
import java.util.stream.Collectors;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.Model;
import dev.spotlock.ai.application.port.out.AssistantPort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spotlock.assistant.key")
class AnthropicAssistant {
    @Bean
    AnthropicClient anthropicClient(@Value("${spotlock.assistant.key}") String key) {
        return client(key, "https://api.anthropic.com");
    }

    static AnthropicClient client(String key, String base) {
        return AnthropicOkHttpClient.builder().apiKey(key).baseUrl(base)
                .timeout(Duration.ofSeconds(15)).maxRetries(0).build();
    }

    @Bean
    AssistantPort assistant(AnthropicClient client) {
        return (model, prompt) -> {
            var request = MessageCreateParams.builder().model(Model.of(model)).maxTokens(512L)
                    .system("Draft a message or explain provided booking statistics. Never claim to have taken action.")
                    .addUserMessage(prompt).build();
            try {
                var text = client.messages().create(request).content().stream()
                        .filter(block -> block.isText()).map(block -> block.asText().text())
                        .collect(Collectors.joining("\n"));
                if (!text.isBlank()) {
                    return text;
                }
            } catch (RuntimeException unavailable) {
                // Provider exceptions can include request headers or prompts.
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Assistant unavailable.");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Empty assistant response.");
        };
    }
}
