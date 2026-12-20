package com.team.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.team.assistant.application.Assistant;
import com.team.assistant.infrastructure.WriteGate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {"assistant.model.enabled=true", "assistant.model.api-key=local-test",
        "assistant.fixed-time=2026-12-16T10:00:00",
        "spring.datasource.url=jdbc:h2:mem:stub;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa","spring.datasource.password="})
class ModelFallbackTest {
    static HttpServer stub;
    static final AtomicReference<String> output = new AtomicReference<>();
    static final ObjectMapper JSON = new ObjectMapper();

    @DynamicPropertySource
    static void model(DynamicPropertyRegistry properties) throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (output.get() == null) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                var message = Map.of("role","assistant","content",output.get());
                var choices = List.of(Map.of("index",0,"finish_reason","stop","message",message));
                var body = JSON.writeValueAsBytes(Map.of("id","local", "object","chat.completion",
                        "created", 1800000000, "model","test", "choices",choices));
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        stub.start();
        properties.add("assistant.model.base-url", () -> "http://127.0.0.1:" + stub.getAddress().getPort());
    }

    @AfterAll static void stop() {
        if (stub != null) stub.stop(0);
    }

    @Autowired Assistant assistant;
    @Autowired WriteGate gate;
    @Autowired JdbcTemplate db;
    final Actor manager = new Actor("U003","王五","PM");
    final Actor admin = new Actor("U007","周九","ADM");

    private Map<String,Object> turn(String text) {
        return assistant.handle(manager, UUID.randomUUID().toString(), "demo", text, "", Map.of());
    }

    @Test void modelCanSuggestButCannotExecuteOrRecoverOnItsOwn() {
        output.set("""
                {"intent":"TASK_CREATE","slots":{"assignee":"张三","end_time":"周五前"}}
                """);
        assertThat(turn("安排张三周五前做一项工作")).containsEntry("outcome","CLARIFY");
        assertThat(turn("编写接口文档")).containsEntry("outcome","EXECUTED");
        int count = db.queryForObject("SELECT COUNT(*) FROM task", Integer.class);
        output.set("""
                {"intent":"TASK_CREATE","slots":{"assignee":"张三","actor":"U001","title":"不允许的字段"}}
                """);
        assertThatThrownBy(() -> turn("不能覆盖身份")).isInstanceOf(BusinessException.class);
        assertThat(gate.readOnly()).isFalse();
        output.set(null);
        assertThat(turn("我这周有哪些任务")).containsEntry("outcome","QUERIED");
        assertThat(gate.readOnly()).isTrue();
        assertThatThrownBy(() -> assistant.handle(manager, "write", "demo", "", "TASK_CREATE",
                Map.of("assignee","U001","title","不可创建"))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> assistant.switchMode(admin, false)).isInstanceOf(BusinessException.class);
        assertThat(gate.readOnly()).isTrue();
        output.set("""
                {"intent":"TASK_QUERY","slots":{}}
                """);
        assistant.switchMode(admin, false);
        assertThat(gate.readOnly()).isFalse();
        output.set("格式错误");
        assertThatThrownBy(() -> turn("给张三创建一个编写文档的任务")).isInstanceOf(BusinessException.class);
        assertThat(gate.readOnly()).isTrue();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM task", Integer.class)).isEqualTo(count);
    }
}
