package com.team.assistant;

import java.util.function.Supplier;

/** Scope the audit source to a synchronous command, including each retry. */
public record SourceText(String text, String opinion) {
    private static final ThreadLocal<SourceText> SOURCE = new ThreadLocal<>();

    public static String current() {
        return SOURCE.get() == null ? null : SOURCE.get().text();
    }

    public static String comment() {
        return SOURCE.get() == null ? null : SOURCE.get().opinion();
    }

    public <T> T run(Supplier<T> operation) {
        var previous = SOURCE.get();
        SOURCE.set(this);
        try {
            return operation.get();
        } finally {
            if (previous == null) SOURCE.remove();
            else SOURCE.set(previous);
        }
    }
}
