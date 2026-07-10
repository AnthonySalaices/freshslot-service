package dev.freshslot.service;

import dev.freshslot.service.domain.BookingPolicyProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(BookingPolicyProperties.class)
public class FreshSlotApplication {

    public static void main(String[] args) {
        SpringApplication.run(FreshSlotApplication.class, args);
    }
}
