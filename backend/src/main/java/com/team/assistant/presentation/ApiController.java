package com.team.assistant.presentation;

import com.team.assistant.*;
import com.team.assistant.application.Assistant;
import com.team.assistant.infrastructure.WriteGate;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
public class ApiController {
    public record Login(@NotBlank String id) {}
    public record Mode(@NotNull Boolean readOnly) {}
    public record Turn(@NotBlank @Size(max=64) String requestId,
                       @NotBlank @Size(max=64) String conversationId,
                       @NotBlank @Size(max=1500) String text) {}
    public record Command(@NotBlank @Size(max=64) String requestId,
                          @NotBlank @Size(max=64) String conversationId,
                          @NotBlank @Pattern(regexp="[A-Z_]{1,40}") String intent,
                          @NotNull @Size(max=32) Map<@NotBlank @Size(max=64) String, @NotNull @Size(max=1500) String> slots) {}

    private static final Map<String,String> LISTS = Map.of(
            "tasks","TASK_QUERY", "events","SCHEDULE_QUERY", "approvals","APPROVAL_QUERY",
            "notifications","NOTIFICATION_QUERY", "reminders","REMINDER_QUERY", "audit","AUDIT_QUERY");
    private final JdbcTemplate db;
    private final Assistant assistant;
    private final HttpSessionSecurityContextRepository contexts;
    private final WriteGate gate;
    private final boolean demo;

    public ApiController(JdbcTemplate db, Assistant assistant, HttpSessionSecurityContextRepository contexts,
                         WriteGate gate, @Value("${assistant.demo}") boolean demo) {
        this.db = db;
        this.assistant = assistant;
        this.contexts = contexts;
        this.gate = gate;
        this.demo = demo;
    }

    private List<Actor> members() {
        return db.query("SELECT id,name,role_code FROM team_member ORDER BY id",
                (rs,i) -> new Actor(rs.getString(1), rs.getString(2), rs.getString(3)));
    }

    @GetMapping("/session")
    public Map<String,Object> session(@AuthenticationPrincipal Actor actor, CsrfToken csrf) {
        var state = new HashMap<String,Object>();
        state.put("csrf", csrf.getToken());
        state.put("actor", actor);
        state.put("members", demo ? members() : List.of());
        state.put("readOnly", gate.readOnly());
        return state;
    }

    @PostMapping("/demo/login")
    public Actor login(@RequestBody @Valid Login login, HttpServletRequest request, HttpServletResponse response) {
        if (!demo) throw new BusinessException("PERMISSION_DENIED", "未启用演示账号。");
        var actor = members().stream().filter(a -> a.id().equals(login.id())).findFirst()
                .orElseThrow(() -> new BusinessException("INVALID_OPERATION", "账号不存在。"));
        request.getSession();
        request.changeSessionId();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + actor.role()))));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        return actor;
    }

    @PostMapping("/admin/mode")
    public Mode mode(@AuthenticationPrincipal Actor actor, @RequestBody @Valid Mode mode) {
        assistant.switchMode(actor, mode.readOnly());
        return new Mode(gate.readOnly());
    }

    @GetMapping("/{list:tasks|events|approvals|notifications|reminders|audit}")
    public Map<String,Object> list(@AuthenticationPrincipal Actor actor, @PathVariable String list,
                                   @RequestParam Map<String,String> filters) {
        return assistant.query(actor, LISTS.get(list), filters);
    }

    @GetMapping("/approvals/{id}/timeline")
    public Map<String,Object> timeline(@AuthenticationPrincipal Actor actor, @PathVariable String id) {
        return assistant.query(actor, "AUDIT_QUERY", Map.of("kind","APPROVAL","id",id));
    }

    @PostMapping("/chat/turns")
    public Map<String,Object> chat(@AuthenticationPrincipal Actor actor, @Valid @RequestBody Turn turn) {
        return assistant.handle(actor, turn.requestId(), turn.conversationId(), turn.text().strip(), "", Map.of());
    }

    @PostMapping("/commands")
    public Map<String,Object> command(@AuthenticationPrincipal Actor actor, @Valid @RequestBody Command command) {
        return assistant.handle(actor, command.requestId(), command.conversationId(), "", command.intent(), command.slots());
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Map<String,String>> reject(BusinessException error) {
        int status = switch (error.code()) {
            case "PERMISSION_DENIED" -> 403;
            case "READ_ONLY" -> 503;
            case "NOT_FOUND" -> 404;
            case "DUPLICATE_REQUEST", "STALE_VERSION", "CONFLICT" -> 409;
            case "AMBIGUOUS" -> 200;
            default -> 422;
        };
        String outcome = status == 200 ? "CLARIFY" : status == 503 ? "READ_ONLY" : "REJECTED";
        return ResponseEntity.status(status).body(Map.of("outcome", outcome, "code", error.code(), "message", error.getMessage()));
    }
}
