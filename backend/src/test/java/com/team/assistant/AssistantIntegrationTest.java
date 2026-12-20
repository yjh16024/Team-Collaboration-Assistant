package com.team.assistant;

import com.fasterxml.jackson.databind.*;
import com.team.assistant.infrastructure.WriteGate;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties={"assistant.fixed-time=2026-12-16T10:00:00","assistant.model.enabled=false"})
@AutoConfigureMockMvc
class AssistantIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired WriteGate gate;

    private class Browser {
        MockHttpSession session;
        String csrf;
        final String conversation = UUID.randomUUID().toString();

        Browser(String id) throws Exception {
            var response = mvc.perform(get("/api/session")).andReturn();
            session = (MockHttpSession)response.getRequest().getSession();
            csrf = json.readTree(response.getResponse().getContentAsByteArray()).get("csrf").asText();
            assertThat(postJson("/api/demo/login", Map.of("id",id), 200).get("id").asText()).isEqualTo(id);
        }

        JsonNode send(MockHttpServletRequestBuilder request, int status) throws Exception {
            var response = mvc.perform(request.session(session)).andReturn().getResponse();
            assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
            return json.readTree(response.getContentAsByteArray());
        }

        JsonNode postJson(String path, Object body, int status) throws Exception {
            return send(post(path).contentType("application/json").content(json.writeValueAsBytes(body))
                    .header("X-CSRF-TOKEN", csrf), status);
        }

        JsonNode chat(String requestId, String text, int status) throws Exception {
            return postJson("/api/chat/turns", Map.of("conversationId",conversation,"requestId",requestId,"text",text), status);
        }

        JsonNode command(String intent, Map<String,String> slots, int status) throws Exception {
            return postJson("/api/commands", Map.of("conversationId",conversation, "requestId",UUID.randomUUID().toString(),
                    "intent",intent,"slots",slots), status);
        }

        JsonNode list(String path) throws Exception {
            return send(get("/api/" + path), 200).at("/data/items");
        }
    }

    @Test void conversationRetryPermissionsTimelineAndNotifications() throws Exception {
        var manager = new Browser("U003");
        String first = manager.conversation;
        var question = manager.chat(first, "给张三建一个任务，周五前完成", 200);
        assertThat(question.path("outcome").asText()).isEqualTo("CLARIFY");
        assertThat(manager.chat(first, "给张三建一个任务，周五前完成", 200)).isEqualTo(question);
        var task = manager.chat(first+"-2", "编写接口文档", 200);
        assertThat(task.at("/data/title").asText()).isEqualTo("编写接口文档");
        assertThat(task.at("/data/end_time").asText()).startsWith("2026-12-18T23:59");
        String id = task.at("/data/id").asText();
        assertThat(manager.chat(first+"-2", "编写接口文档", 200)).isEqualTo(task);
        manager.chat(first+"-2", "改个名字", 409);
        var owner = new Browser("U001");
        var other = new Browser("U002");
        assertThat(other.list("tasks?id="+id)).isEmpty();
        assertThat(other.list("audit?id="+id)).isEmpty();
        other.command("TASK_UPDATE", Map.of("id",id,"status","IN_PROGRESS"), 403);
        owner.command("TASK_UPDATE", Map.of("id",id,"status","DONE"), 422);
        owner.command("TASK_UPDATE", Map.of("id",id,"status","IN_PROGRESS","version","0"), 200);
        owner.command("TASK_UPDATE", Map.of("id",id,"status","DONE","version","0"), 409);
        owner.command("TASK_UPDATE", Map.of("id",id,"status","DONE","version","1"), 200);
        assertThat(owner.list("tasks?id="+id).at("/0/status").asText()).isEqualTo("DONE");
        assertThat(owner.list("notifications?id="+id)).hasSize(3);
        var timeline = manager.list("audit?id="+id);
        assertThat(timeline).hasSize(3);
        assertThat(timeline.at("/0/sourceText").asText()).contains("周五前完成","编写接口文档");
        assertThat(timeline.at("/2/toStatus").asText()).isEqualTo("DONE");
    }

    @Test void conflictNeedsExplicitConfirmationInSameConversation() throws Exception {
        var owner = new Browser("U001");
        var schedule = Map.of("title","冲突检查","start_time","2026-12-22T14:30","end_time","2026-12-22T15:00");
        var response = owner.command("SCHEDULE_CREATE", schedule, 200);
        assertThat(response.path("outcome").asText()).isEqualTo("CONFLICT");
        assertThat(response.at("/data/conflicts/0/start_time").asText()).isEqualTo("2026-12-22T14:30");
        new Browser("U002").command("CONFIRM", Map.of(), 422);
        var saved = owner.command("CONFIRM", Map.of(), 200);
        assertThat(saved.at("/data/conflict_flag").asBoolean()).isTrue();
        owner.command("CONFIRM", Map.of(), 422);
        assertThat(owner.list("events?id=S002")).hasSize(1);
    }

    @Test void expenseReviewRejectResubmitAndApprove() throws Exception {
        var applicant = new Browser("U002");
        var reviewer = new Browser("U004");
        var finance = new Browser("U005");
        var created = applicant.chat(applicant.conversation, "报销300元打车费", 200);
        String id = created.at("/data/id").asText();
        assertThat(id).isNotEmpty();
        applicant.command("APPROVAL_ACT", Map.of("id",id,"action","APPROVE"), 403);
        reviewer.command("APPROVAL_ACT", Map.of("id",id,"action","REVIEW"), 200);
        finance.command("APPROVAL_ACT", Map.of("id",id,"action","REJECT"), 422);
        finance.command("APPROVAL_ACT", Map.of("id",id,"action","REJECT","comment","请补齐票据"), 200);
        applicant.command("APPROVAL_ACT", Map.of("id",id,"action","SUBMIT"), 200);
        reviewer.command("APPROVAL_ACT", Map.of("id",id,"action","REVIEW"), 200);
        finance.command("APPROVAL_ACT", Map.of("id",id,"action","APPROVE"), 200);
        var audit = applicant.list("approvals/"+id+"/timeline");
        assertThat(audit.toString()).contains("请补齐票据","IN_REVIEW","REJECTED","APPROVED");
        assertThat(applicant.list("notifications?id="+id).toString()).contains("APPROVED");
    }

    @Test void readOnlyBlocksAllWritesButKeepsQueriesAvailable() throws Exception {
        var admin = new Browser("U007");
        var user = new Browser("U001");
        user.postJson("/api/admin/mode", Map.of("readOnly",true), 403);
        admin.postJson("/api/admin/mode", Map.of("readOnly",true), 200);
        try {
            var before = counts();
            user.command("TASK_CREATE",Map.of("title","不能创建","assignee","U001"),503);
            user.chat(user.conversation, "给自己建个任务，整理会议纪要", 503);
            user.chat(user.conversation+"-1", "我要请两天假", 503);
            assertThat(user.chat(user.conversation+"-2", "我这周有哪些任务", 200).path("outcome").asText()).isEqualTo("QUERIED");
            for (var path : List.of("tasks","events","approvals","audit","notifications","reminders"))
                assertThat(user.list(path).isArray()).isTrue();
            assertThat(counts()).isEqualTo(before);
        } finally {
            admin.postJson("/api/admin/mode", Map.of("readOnly",false), 200);
        }
        assertThat(gate.readOnly()).isFalse();
    }

    private List<Integer> counts() {
        return List.of("task","calendar_event","approval","audit_event","notification","reminder","pending_turn","command_receipt")
                .stream().map(table -> db.queryForObject("SELECT COUNT(*) FROM "+table, Integer.class)).toList();
    }

    @Test void stopAfterTwoQuestionsAndDropStaleContextOnQuery() throws Exception {
        var manager = new Browser("U003");
        var c = manager.conversation;
        assertThat(manager.chat(c+"1", "建个任务", 200).path("outcome").asText()).isEqualTo("CLARIFY");
        assertThat(manager.chat(c+"2", "建个任务", 200).path("outcome").asText()).isEqualTo("CLARIFY");
        assertThat(manager.chat(c+"3", "建个任务", 200).path("code").asText()).isEqualTo("INCOMPLETE");
        manager.chat(c+"4", "给张三建个任务", 200);
        assertThat(manager.chat(c+"5", "我这周有哪些任务", 200).at("/data/items")).isEmpty();
        manager.chat(c+"6", "编写接口文档", 422);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM pending_turn WHERE conversation_id=?", Integer.class, c)).isZero();
    }

    @Test void leaveThroughChatWithTwoClarifications() throws Exception {
        var user = new Browser("U006");
        var c = user.conversation;
        user.chat(c+"1", "我要请两天假", 200);
        user.chat(c+"2", "从周五开始", 200);
        var leave = user.chat(c+"3", "搬家", 200);
        assertThat(leave.at("/data/status").asText()).isEqualTo("SUBMITTED");
        assertThat(leave.at("/data/end_time").asText()).startsWith("2026-12-21");
        var reviewer = new Browser("U004");
        String id = leave.at("/data/id").asText();
        reviewer.chat(c+"4", "开始审批"+id, 200);
        reviewer.chat(c+"5", "通过"+id, 200);
        assertThat(user.list("approvals?id="+id).at("/0/status").asText()).isEqualTo("APPROVED");
    }

    @Test void sessionAndCsrfAreRequired() throws Exception {
        assertThat(mvc.perform(get("/api/tasks")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(post("/api/demo/login").contentType("application/json")
                .content("{\"id\":\"U003\"}")).andReturn().getResponse().getStatus()).isEqualTo(403);
    }
}
