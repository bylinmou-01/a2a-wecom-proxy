package com.example.a2awecom;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class A2aWecomProxyApplication {

    public static void main(String[] args) {
        SpringApplication.run(A2aWecomProxyApplication.class, args);
    }
}
