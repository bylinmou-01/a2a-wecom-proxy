package com.example.a2awecom.guard;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.example.a2awecom.config.ProxyProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

@Configuration
public class GuardConfig {

    @Bean
    public PermissionProvider permissionProvider(ProxyProperties props, ObjectMapper mapper) {
        ProxyProperties.Guard g = props.getGuard();
        if ("http".equalsIgnoreCase(g.getProvider())) {
            return new HttpPermissionProvider(g, mapper);
        }
        return new AllowAllPermissionProvider();
    }

    @Bean
    public ResponsePermissionGuard responsePermissionGuard(ProxyProperties props, PermissionProvider provider) {
        return new ResponsePermissionGuard(props.getGuard(), new SensitiveContentDetector(props.getGuard()), provider);
    }
}
