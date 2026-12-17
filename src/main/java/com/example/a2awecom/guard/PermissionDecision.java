package com.example.a2awecom.guard;

/**
 * Answer from the permission system.
 *
 * @param allowed         false = do not show the reply
 * @param redactedContent optional; when allowed and non-null, shown instead of the original
 * @param reason          optional, for logs/audit only (never shown to the user)
 */
public record PermissionDecision(boolean allowed, String redactedContent, String reason) {

    public static PermissionDecision allow() {
        return new PermissionDecision(true, null, "allow_all");
    }
}
