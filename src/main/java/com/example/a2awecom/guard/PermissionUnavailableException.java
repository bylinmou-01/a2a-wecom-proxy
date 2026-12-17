package com.example.a2awecom.guard;

/** The permission system could not be reached or returned something unusable. */
public class PermissionUnavailableException extends RuntimeException {

    public PermissionUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
