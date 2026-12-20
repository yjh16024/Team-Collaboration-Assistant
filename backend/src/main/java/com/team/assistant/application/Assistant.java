package com.team.assistant.application;

import com.team.assistant.*;
import com.team.assistant.activity.ActivityService;
import com.team.assistant.infrastructure.ModelInterpreter;
import com.team.assistant.infrastructure.TurnStore;
import com.team.assistant.infrastructure.TurnStore.Pending;
import com.team.assistant.infrastructure.WriteGate;
import com.team.assistant.interpretation.CommandParser;
import com.team.assistant.interpretation.Parsed;
import com.team.assistant.workflow.Workflows;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Service
public class Assistant {
    private static final Set<String> WORK_QUERIES = Set.of("TASK_QUERY", "SCHEDULE_QUERY", "APPROVAL_QUERY");
    private static final Set<String> ACTIVITY = Set.of("REMINDER_QUERY", "NOTIFICATION_QUERY", "AUDIT_QUERY");

    private final CommandParser parser;
    private final Optional<ModelInterpreter> model;
    private final Workflows workflows;
    private final ActivityService activity;
    private final TurnStore turns;
    private final WriteGate gate;
    private final TransactionTemplate transaction;
    private final Object[] locks = new Object[64];

    public Assistant(CommandParser parser, Optional<ModelInterpreter> model, Workflows workflows,
                     ActivityService activity, TurnStore turns, WriteGate gate, TransactionTemplate transaction) {
        this.parser = parser;
        this.model = model;
        this.workflows = workflows;
        this.activity = activity;
        this.turns = turns;
        this.gate = gate;
        this.transaction = transaction;
        Arrays.setAll(locks, i -> new Object());
    }

    public void switchMode(Actor actor, boolean readOnly) {
        if (!readOnly && "ADM".equals(actor.role()) && gate.readOnly()) {
            model.ifPresent(ModelInterpreter::probe);
        }
        gate.switchMode(actor, readOnly);
    }

    public Map<String,Object> query(Actor actor, String intent, Map<String,String> slots) {
        Map<String,Object> records;
        if (ACTIVITY.contains(intent)) records = activity.query(actor, intent, slots);
        else if (WORK_QUERIES.contains(intent)) records = workflows.execute(actor, intent, slots);
        else throw new BusinessException("OUT_OF_SCOPE", "不支持这一查询。");
        return result("QUERIED", intent, records);
    }

    private static Map<String,Object> result(String outcome, String intent, Map<String,Object> data) {
        return Map.of("outcome", outcome, "intent", intent, "data", data);
    }

    /** A fixed set of per-actor stripes serializes continuations and retries on this single instance. */
    public Map<String,Object> handle(Actor actor, String request, String conversation,
                                     String text, String intent, Map<String,String> slots) {
        synchronized (locks[Math.floorMod(actor.id().hashCode(), locks.length)]) {
            var body = turns.encode(List.of(conversation, text, intent, new TreeMap<>(slots)));
            if (body.length() > 12000) throw new BusinessException("INVALID_OPERATION", "操作内容过长。");
            if (!gate.readOnly()) {
                var cached = turns.replay(actor.id(), request, body);
                if (cached != null) return cached;
            }
            var previous = turns.pending(actor.id(), conversation);
            var turn = resolve(actor, text, intent, slots, previous);
            if (turn.intent().endsWith("_QUERY") && turn.question() == null) {
                var records = query(actor, turn.intent(), turn.slots());
                if (previous != null && !gate.readOnly()) {
                    gate.write(() -> {
                        turns.replace(actor.id(), conversation, null);
                        return null;
                    });
                }
                return records;
            }

            return gate.write(() -> transaction.execute(status -> {
                var response = perform(actor, conversation, text, turn, previous);
                turns.save(actor.id(), request, body, response);
                return response;
            }));
        }
    }

    private Parsed resolve(Actor actor, String text, String intent, Map<String,String> slots, Pending old) {
        if (slots.containsKey("confirm") || slots.containsKey("confirm_conflicts")) {
            throw new BusinessException("INVALID_OPERATION", "请在原对话里确认日程冲突。");
        }
        if (!intent.isBlank() && !intent.equals("CONFIRM") && !intent.equals("CANCEL")) {
            return new Parsed(intent, slots, null);
        }
        if (intent.equals("CANCEL") || text.matches("取消|放弃|算了|不用了")) {
            return new Parsed("CANCEL", Map.of(), null);
        }
        if (intent.equals("CONFIRM") || text.matches("确认|仍然创建|继续创建|确认创建")) {
            if (old == null || old.conflictKey() == null) {
                throw new BusinessException("INVALID_OPERATION", "当前没有待确认的冲突，请重新安排日程。");
            }
            var confirmed = new HashMap<>(old.slots());
            confirmed.put("confirm", "true");
            confirmed.put("confirm_conflicts", old.conflictKey());
            return new Parsed(old.intent(), confirmed, null);
        }

        boolean followUp = old != null && old.conflictKey() == null;
        if (model.isPresent() && !gate.readOnly() && !followUp) {
            try {
                return model.get().parse(actor, text);
            } catch (BusinessException error) {
                if (!error.code().equals("READ_ONLY")) throw error;
            }
        }
        return parser.parse(actor, text, followUp ? old.intent() : null, followUp ? old.slots() : Map.of());
    }

    private Map<String,Object> perform(Actor actor, String conversation, String text, Parsed turn, Pending old) {
        String intent = turn.intent();
        if ("CANCEL".equals(intent)) {
            turns.replace(actor.id(), conversation, null);
            return Map.of("outcome", "CANCELLED", "message", "已结束本次操作。");
        }
        boolean continuing = old != null && old.intent().equals(intent);
        String source = text.isBlank() ? intent : text;
        if (continuing) source = old.source() + "\n" + source;
        if (turn.question() != null) {
            int attempt = continuing ? old.attempts() + 1 : 1;
            if (attempt > 2) {
                turns.replace(actor.id(), conversation, null);
                return Map.of("outcome", "REJECTED", "code", "INCOMPLETE", "message", "信息仍不完整，已停止执行，请重新描述。");
            }
            turns.replace(actor.id(), conversation, new Pending(intent, turn.slots(), attempt, null, source));
            return Map.of("outcome", "CLARIFY", "intent", intent, "message", turn.question());
        }

        var data = new SourceText(source, turn.slots().get("comment"))
                .run(() -> workflows.execute(actor, intent, turn.slots()));
        if (data.containsKey("conflicts")) {
            var saved = new HashMap<>(turn.slots());
            saved.remove("confirm");
            saved.remove("confirm_conflicts");
            turns.replace(actor.id(), conversation, new Pending(intent, saved, 0, (String)data.get("conflictKey"), source));
            return result("CONFLICT", intent, Map.of("conflicts", data.get("conflicts")));
        }
        turns.replace(actor.id(), conversation, null);
        return result("EXECUTED", intent, data);
    }
}
