package com.example.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Stand-in for the outside payment network (think NPCI/bank rails). Endpoints come in a later PR. */
@SpringBootApplication
public class MockGatewayApplication {
    public static void main(String[] args) {
        SpringApplication.run(MockGatewayApplication.class, args);
    }
}
