package com.team.assistant;

import java.time.LocalDateTime;
import java.util.List;

public interface ChangeLog {
    void record(Actor actor, String kind, String id, String action, String before,
                String after, String title, List<String> receivers, LocalDateTime when);
}
