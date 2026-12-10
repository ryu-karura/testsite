package com.example.storagetest.report;

public record Result(String protocol, String step, Status status, long millis, String detail) {
    public enum Status { OK, NG, SKIP }
}
