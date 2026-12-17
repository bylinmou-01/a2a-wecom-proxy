package com.example.a2awecom.guard;

/**
 * Adapter to an external permission system. Phase 1 ships {@link HttpPermissionProvider} (REST);
 * a gRPC adapter would implement the same interface. {@link AllowAllPermissionProvider} is the
 * default until the real endpoint exists.
 */
public interface PermissionProvider {

    /** @throws PermissionUnavailableException if no decision could be obtained */
    PermissionDecision check(PermissionCheckRequest request);
}
