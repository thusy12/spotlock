package dev.spotlock.ai;

import dev.spotlock.ai.model.SyntheticHistory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@SpringBootApplication
public class AiApplication {
    public static void main(String[] args) {
        if (args.length == 1 && "--demo-history".equals(args[0])) {
            SyntheticHistory.exportDemo(System.out);
            return;
        }
        SpringApplication.run(AiApplication.class, args);
    }

    @Bean
    DefaultErrorHandler retryProjection() {
        return new DefaultErrorHandler(new FixedBackOff(5000, FixedBackOff.UNLIMITED_ATTEMPTS));
    }
}
