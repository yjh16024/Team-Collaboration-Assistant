package com.team.assistant;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import java.time.*;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class AssistantApplication {
    public static void main(String[] args) {
        SpringApplication.run(AssistantApplication.class, args);
    }

    @Bean
    Clock clock(@Value("${assistant.fixed-time:}") String fixed) {
        var zone = ZoneId.of("Asia/Shanghai");
        return fixed.isBlank() ? Clock.system(zone)
                : Clock.fixed(LocalDateTime.parse(fixed).atZone(zone).toInstant(), zone);
    }
}
