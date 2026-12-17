package com.ledge;

import org.springframework.boot.SpringApplication;

/** Runs the app against a throwaway Testcontainers Postgres: ./mvnw spring-boot:test-run */
public class TestLedgeApplication {
    public static void main(String[] args) {
        SpringApplication.from(LedgeApplication::main).with(TestcontainersConfiguration.class).run(args);
    }
}
