package dev.spotlock.booking.adapter.out.persistence;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WebhookSenderTest {
    @Test
    void signsExactBytesAndRequiresApprovedHttps() {
        var sender = new WebhookSender("x".repeat(32), "https://example.org/hook,http://example.org/");
        assertThat(sender.permits("https://example.org/hook")).isTrue();
        assertThat(sender.permits("http://example.org/")).isFalse();
        assertThat(sender.permits("https://example.org/other")).isFalse();
        assertThat(WebhookSender.signature("fixture", 123, "{}"))
                .isEqualTo("t=123,v1=f27febc8c11e96cc3cbcc3c27c1f96d1d91e618adb11b830e923b8898f7c7470");
    }
}
