package dev.throttlekit.limiter;

import org.springframework.boot.SpringApplication;

/** Runs the service against throwaway containers: `mvnw -pl apps/limiter-service spring-boot:test-run`. */
public class TestLimiterApplication {

    public static void main(String[] args) {
        SpringApplication.from(LimiterApplication::main)
                .with(TestcontainersConfiguration.class)
                .run(args);
    }
}
