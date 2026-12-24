package com.twiggy;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class TwiggyApplication {
    public static void main(String[] args) {
        SpringApplication.run(TwiggyApplication.class, args);
    }
}
