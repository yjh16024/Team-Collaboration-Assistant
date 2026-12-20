package com.team.assistant.infrastructure;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.team.assistant.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;

@Repository
public class TurnStore {
    public record Pending(String intent, Map<String,String> slots, int attempts, String conflictKey, String source) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;

    public TurnStore(JdbcTemplate db, ObjectMapper json, Clock clock) {
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    public Pending pending(String actor, String conversation) {
        return db.query("""
                SELECT state_body FROM pending_turn
                WHERE actor_id=? AND conversation_id=? AND expires_at>?
                """, rs -> rs.next() ? read(rs.getString(1), Pending.class) : null,
                actor, conversation, LocalDateTime.now(clock));
    }

    public void replace(String actor, String conversation, Pending next) {
        db.update("DELETE FROM pending_turn WHERE actor_id=? AND conversation_id=?", actor, conversation);
        if (next != null) {
            db.update("INSERT INTO pending_turn(actor_id,conversation_id,state_body,expires_at) VALUES (?,?,?,?)",
                    actor, conversation, encode(next), LocalDateTime.now(clock).plusMinutes(15));
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String,Object> replay(String actor, String request, String body) {
        return db.query("SELECT request_body,result_body FROM command_receipt WHERE actor_id=? AND request_id=?",
                rs -> {
                    if (!rs.next()) return null;
                    if (!body.equals(rs.getString(1))) {
                        throw new BusinessException("DUPLICATE_REQUEST", "同一请求编号不能用于不同操作。");
                    }
                    return read(rs.getString(2), Map.class);
                }, actor, request);
    }

    public void save(String actor, String request, String body, Map<String,Object> result) {
        db.update("INSERT INTO command_receipt(actor_id,request_id,request_body,result_body) VALUES (?,?,?,?)",
                actor, request, body, encode(result));
    }

    public String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private <T> T read(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
