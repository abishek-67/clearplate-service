package com.clearplate.clearance;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ClearPlateApplication {

    public static void main(String[] args) {
        SpringApplication.run(ClearPlateApplication.class, args);
    }
}
