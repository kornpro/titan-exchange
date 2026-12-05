package dev.starterkit.sample.note;

import java.util.UUID;

public record WorkNote(UUID id, String title, String status) {}
