package com.gc204.claimflow.adjudication;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AdjudicationApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdjudicationApplication.class, args);
    }
}
