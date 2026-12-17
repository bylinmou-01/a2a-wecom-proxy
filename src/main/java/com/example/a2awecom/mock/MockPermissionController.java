package com.example.a2awecom.mock;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Stand-in for the external permission system (profile "mock-agent"), implementing the draft
 * contract of HttpPermissionProvider. Rule, for tests only: user ids starting with "bob" are
 * denied, "carol" gets a redacted reply, everyone else is allowed.
 */
@RestController
@Profile("mock-agent")
public class MockPermissionController {

    @PostMapping("/mock-permission/check")
    public Map<String, Object> check(@RequestBody JsonNode req) {
        String user = req.path("user_id").asText("");
        Map<String, Object> out = new LinkedHashMap<>();
        if (user.startsWith("bob")) {
            out.put("allowed", false);
            out.put("redacted_content", null);
            out.put("reason", "mock: denied for " + user);
        } else if (user.startsWith("carol")) {
            out.put("allowed", true);
            out.put("redacted_content", req.path("content").asText("").replaceAll("[0-9]", "*"));
            out.put("reason", "mock: redacted");
        } else {
            out.put("allowed", true);
            out.put("redacted_content", null);
            out.put("reason", "mock: allowed");
        }
        return out;
    }
}
