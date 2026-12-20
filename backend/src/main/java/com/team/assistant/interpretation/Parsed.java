package com.team.assistant.interpretation;

import java.util.Map;

/** A non-null question suspends execution and retains only the known fields. */
public record Parsed(String intent, Map<String,String> slots, String question) {
    public Parsed {
        slots = Map.copyOf(slots);
    }
}
