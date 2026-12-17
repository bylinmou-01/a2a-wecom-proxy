package com.example.a2awecom.guard;

/** Placeholder provider (proxy.guard.provider=allow_all): every held reply is released. */
public class AllowAllPermissionProvider implements PermissionProvider {

    @Override
    public PermissionDecision check(PermissionCheckRequest request) {
        return PermissionDecision.allow();
    }
}
