package dev.spotlock.ai;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

@WireMockTest
class AnthropicAssistantTest {
    @Test
    void sendsOnlyTheDraftRequestToTheStub(WireMockRuntimeInfo info) {
        stubFor(post("/v1/messages").withHeader("x-api-key", equalTo("local-fixture"))
                .withRequestBody(matchingJsonPath("$.messages[0].role", equalTo("user")))
                .willReturn(okJson("""
                        {"id":"msg_test","type":"message","role":"assistant","model":"test-model",
                         "content":[{"type":"text","text":"See you tomorrow."}],"stop_reason":"end_turn",
                         "stop_sequence":null,"usage":{"input_tokens":12,"output_tokens":4}}
                        """)));
        var client = AnthropicAssistant.client("local-fixture", info.getHttpBaseUrl());
        var port = new AnthropicAssistant().assistant(client);
        assertThat(port.draft("test-model", "Draft a reminder")).isEqualTo("See you tomorrow.");
        verify(1, postRequestedFor(urlEqualTo("/v1/messages")));
    }
}
