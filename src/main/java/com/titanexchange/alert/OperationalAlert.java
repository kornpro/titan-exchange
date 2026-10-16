package com.titanexchange.alert;

public record OperationalAlert(String id, String kind, String sourceId, int attemptCount) {}
