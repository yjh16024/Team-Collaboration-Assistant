package com.team.assistant.interpretation;

import com.team.assistant.Actor;
import com.team.assistant.BusinessException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CommandParserTest {
    private static final Map<String, Actor> actors = new HashMap<>();
    private static CommandParser parser;

    @BeforeAll
    static void init() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:parser;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__team.sql")).execute(db);
        var jdbc = new JdbcTemplate(db);
        jdbc.query("SELECT id, name, role_code FROM team_member", rs -> {
            Actor actor = new Actor(rs.getString(1), rs.getString(2), rs.getString(3));
            actors.put(actor.id(), actor);
        });
        parser = new CommandParser(Clock.fixed(Instant.parse("2026-12-16T04:00:00Z"), ZoneId.of("Asia/Shanghai")), jdbc);
    }

    private static Parsed parse(String actor, String text) {
        return parser.parse(actors.get(actor), text, null, Map.of());
    }

    private static Parsed continueTurn(String actor, Parsed previous, String text) {
        return parser.parse(actors.get(actor), text, previous.intent(), previous.slots());
    }

    @Test
    void labeledLocalReplay() throws IOException {
        String cases = new ClassPathResource("parser/cases.tsv").getContentAsString(StandardCharsets.UTF_8);
        int total = 0;
        var failures = new ArrayList<String>();
        for (String row : cases.lines().toList()) {
            if (row.isBlank() || row.startsWith("#")) continue;
            String[] fields = row.split("\t");
            var expectedSlots = new TreeMap<String,String>();
            if (fields.length > 3) {
                for (String entry : fields[3].split(";")) {
                    String[] pair = entry.split("=",2);
                    expectedSlots.put(pair[0],pair[1]);
                }
            }
            total++;
            String outcome;
            Map<String,String> actual = Map.of();
            try {
                var result = parse(fields[0], fields[1]);
                if (result.question() != null) {
                    outcome = "CLARIFY";
                    assertFalse(result.question().isBlank());
                } else {
                    outcome = result.intent();
                    actual = new TreeMap<>(result.slots());
                }
            } catch (BusinessException e) {
                outcome = e.code();
                assertFalse(e.getMessage().isBlank());
            }
            boolean correct = outcome.equals(fields[2]) && expectedSlots.equals(actual);
            String detail = "%02d %s [%s] %s   expected %s %s   actual %s %s".formatted(total,
                    correct ? "PASS" : "FAIL", fields[0], fields[1], fields[2], expectedSlots, outcome, actual);
            System.out.println(detail);
            if (!correct) failures.add(detail);
        }
        assertTrue(total >= 40);
        System.out.printf("Local parser: %d/%d (%.2f%%)%n", total-failures.size(), total, 100d*(total-failures.size())/total);
        assertTrue(failures.isEmpty(), String.join("\n",failures));
    }

    @Test
    void taskClarificationKeepsOwnerAndDeadline() {
        var turn = parse("U003", "给张三建一个任务，周五前完成");
        assertNotNull(turn.question());
        var result = continueTurn("U003", turn,"编写接口文档");
        assertNull(result.question());
        assertEquals(Map.of("title","编写接口文档", "assignee","U001", "end_time","2026-12-18T23:59"),result.slots());
    }

    @Test
    void scheduleClarificationKeepsDayAndTitle() {
        var turn = parse("U001", "帮我把下周二的评审会记到日程");
        assertNotNull(turn.question());
        var result = continueTurn("U001", turn, "下午两点半到三点半");
        assertNull(result.question());
        assertEquals(Map.of("title","评审会","start_time","2026-12-22T14:30","end_time","2026-12-22T15:30"),result.slots());
    }

    @Test
    void leaveClarificationKeepsDaysAcrossTwoTurns() {
        var first = parse("U001", "我要请两天假");
        var second = continueTurn("U001", first, "从明天开始");
        assertNotNull(second.question());
        var last = continueTurn("U001", second, "搬家");
        assertNull(last.question());
        assertEquals(Map.of("start_time","2026-12-17T09:00","end_time","2026-12-18T18:00","reason","搬家","days","2"),last.slots());
    }

    @Test
    void newIntentDoesNotReusePreviousFields() {
        var turn = parse("U003", "给张三建个任务");
        assertEquals(new Parsed("SCHEDULE_QUERY",Map.of("from","2026-12-17","to","2026-12-17"),null),
                continueTurn("U003", turn, "我明天有什么安排"));
    }

    @Test
    void datesAndTimesAreNotConfusedByAdjacentNumeralsOrRangeSeparators() {
        var schedule = parse("U003", "安排下周二10:00-11:00的需求评审会");
        assertEquals(Map.of("title","需求评审会","start_time","2026-12-22T10:00","end_time","2026-12-22T11:00"),
                schedule.slots());
        var candidate = parser.validate(actors.get("U003"),"SCHEDULE_CREATE",
                Map.of("title","评审会","start_time","下周二十点","end_time","十一点"));
        assertEquals("2026-12-22T10:00",candidate.slots().get("start_time"));
        assertEquals("2026-12-22T11:00",candidate.slots().get("end_time"));
    }

    @Test
    void generatedIdsAreNotTruncatedOrUsedAsTitles() {
        var id = "T" + "FA90".repeat(8);
        var result = parse("U002", "开始任务" + id);
        assertEquals(Map.of("id",id, "status","IN_PROGRESS"), result.slots());
    }

    @Test
    void ambiguousOrUnauthorizedWritesAreNotExecuted() {
        assertNotNull(parse("U003", "给小赵安排明天下午两点到三点的需求评审会").question());
        assertNotNull(parse("U003", "给张三建个任务然后申请报销300元交通费").question());
        assertThrows(BusinessException.class, () -> parse("U003", "通过李四的报销申请"));
        assertThrows(BusinessException.class, () -> parse("U002", "给张三安排明天下午两点到三点的例会"));
    }

    @Test
    void modelCandidateCannotOverrideExecutionFields() {
        var actor = actors.get("U003");
        var e = assertThrows(BusinessException.class, () -> parser.validate(actor,"SCHEDULE_CREATE",
                Map.of("title","评审会","start_time","明天14:30","end_time","15:30","confirm","true")));
        assertEquals("INVALID_OPERATION", e.code());
        var candidate = parser.validate(actor,"TASK_CREATE",Map.of("title","评审","assignee","张三","end_time","周五前"));
        assertEquals("U001",candidate.slots().get("assignee"));
        assertEquals("2026-12-18T23:59",candidate.slots().get("end_time"));
        assertThrows(BusinessException.class, () -> parser.validate(actor,"SCHEDULE_CREATE",
                Map.of("title","例会","start_time","明天25:30","end_time","15:30")));
    }
}
