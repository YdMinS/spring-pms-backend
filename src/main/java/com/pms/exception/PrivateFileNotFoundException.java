package com.pms.exception;

/** The private bucket has no object under this key — for a stored copy, a person deleted it (FEATURE_2612_19 / D30). */
public class PrivateFileNotFoundException extends RuntimeException {

    public PrivateFileNotFoundException(String key, Throwable cause) {
        super("Private file not found: " + key, cause);
    }
}
