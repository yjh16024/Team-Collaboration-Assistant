package com.team.assistant.workflow;

import com.team.assistant.Actor;
import com.team.assistant.BusinessException;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

class WorkflowsTest {
    private static final Actor ZHANG = new Actor("U001", "张三", "RM");
    private static final Actor LI = new Actor("U002", "李四", "RM");
    private static final Actor PM = new Actor("U003", "王五", "PM");
    private static final Actor AM = new Actor("U004", "赵六", "AM");
    private static final Actor FIN = new Actor("U005", "钱七", "FIN");
    private Workflows workflows;
    private TransactionTemplate tx;
    private JdbcTemplate jdbc;

    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:w" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__team.sql"),
                new ClassPathResource("db/migration/V2__workflow.sql")).execute(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        jdbc = new JdbcTemplate(ds);
        workflows = new Workflows(jdbc, (actor,kind,id,action,before,after,title,receivers,when) -> {}, Clock.systemUTC());
    }

    @AfterEach void close() {
        jdbc.execute("SHUTDOWN");
    }

    private Map<String,Object> call(Actor actor, String intent, String... pairs) {
        var slots = new HashMap<String,String>();
        for (int i = 0; i < pairs.length; i += 2) slots.put(pairs[i], pairs[i+1]);
        return tx.execute(status -> workflows.execute(actor, intent, slots));
    }

    private List<?> list(Actor actor, String intent, String... pairs) {
        return (List<?>) call(actor, intent, pairs).get("items");
    }

    private void fails(String expected, Actor actor, String intent, String... pairs) {
        assertThatThrownBy(() -> call(actor, intent, pairs))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo(expected));
    }

    @Test void taskCrudPermissionsAndVisibility() {
        assertThat(list(ZHANG, "TASK_QUERY")).hasSize(2);
        assertThat(list(PM, "TASK_QUERY", "assignee","张三","from","2026-12-17","to","2026-12-18")).hasSize(1);
        fails("PERMISSION_DENIED", LI, "TASK_CREATE", "title","任务","assignee","张三");
        fails("PERMISSION_DENIED", PM, "TASK_CREATE", "title","任务","assignee","赵六");
        fails("AMBIGUOUS", PM, "TASK_CREATE", "title","任务","assignee","不存在");
        var task = call(PM, "TASK_CREATE", "title","任务","assignee","张三");
        var id = (String) task.get("id");
        assertThat(task).containsEntry("status","TODO").containsEntry("priority","中");
        fails("PERMISSION_DENIED", ZHANG, "TASK_EDIT", "id",id,"title","新名称");
        var edit = call(PM, "TASK_EDIT", "id",id,"title","新名称","assignee","李四","end_time","2026-12-18T09:00");
        assertThat(edit).containsEntry("assignee","U002").containsEntry("version",1);
        assertThat(list(ZHANG, "TASK_QUERY", "id",id)).isEmpty();
        fails("STALE_VERSION", PM, "TASK_DELETE", "id",id,"version","0");
        call(PM, "TASK_DELETE", "id",id,"version","1");
        assertThat(list(PM, "TASK_QUERY","id",id)).isEmpty();
        fails("INVALID_OPERATION", PM, "TASK_DELETE", "id",id);
    }

    @Test void taskTransitionsResolveOnlyAnUnambiguousOwnTitle() {
        fails("PERMISSION_DENIED", LI, "TASK_UPDATE", "id","T001","status","IN_PROGRESS");
        fails("INVALID_OPERATION", ZHANG, "TASK_UPDATE", "id","T001","status","DONE");
        call(ZHANG, "TASK_UPDATE", "title","编写需求追踪表","status","IN_PROGRESS");
        var task = call(ZHANG, "TASK_UPDATE", "id","T001","status","DONE");
        assertThat(task).containsEntry("status","DONE").containsEntry("version",2);
        fails("INVALID_OPERATION", ZHANG, "TASK_UPDATE", "id","T001","status","CANCELLED");
        fails("INVALID_OPERATION", PM, "TASK_DELETE", "id","T001");
        call(ZHANG, "TASK_CREATE", "title","编写需求追踪表","assignee","U001");
        fails("AMBIGUOUS", ZHANG, "TASK_UPDATE","title","编写需求追踪表","status","IN_PROGRESS");
    }

    @Test void halfOpenIntervalsAndConflictSetRecheck() {
        var created = call(PM,"SCHEDULE_CREATE","title","相邻","participants","张三,张三",
                "start_time","2026-12-16T11:00","end_time","2026-12-16T11:15");
        assertThat(created).containsEntry("participants", List.of("U001","U003"));
        assertThat(list(ZHANG,"SCHEDULE_QUERY","from","2026-12-16T11:00","to","2026-12-16T12:00")).hasSize(1);
        var conflict = call(PM, "SCHEDULE_CREATE", "title","有冲突","participants","张三",
                "start_time","2026-12-16T10:30","end_time","2026-12-16T11:05");
        assertThat((List<?>) conflict.get("conflicts")).hasSize(2);
        assertThat(conflict.get("conflicts").toString()).contains("10:30","11:00","11:05");
        String id = (String) created.get("id");
        fails("PERMISSION_DENIED", ZHANG,"SCHEDULE_DELETE","id",id);
        call(PM,"SCHEDULE_EDIT","id",id,"title","相邻会","location","线上");
        var stale = call(PM, "SCHEDULE_CREATE","title","有冲突","participants","张三",
                "start_time","2026-12-16T10:30","end_time","2026-12-16T11:05",
                "confirm","true","confirm_conflicts",(String) conflict.get("conflictKey"));
        assertThat(stale).containsKey("conflicts");
        var forced = call(PM,"SCHEDULE_CREATE","title","有冲突","participants","张三",
                "start_time","2026-12-16T10:30","end_time","2026-12-16T11:05",
                "confirm","true","confirm_conflicts",(String) stale.get("conflictKey"));
        assertThat(forced).containsEntry("conflict_flag",true);
        call(PM,"SCHEDULE_DELETE","id",id);
        assertThat(list(ZHANG,"SCHEDULE_QUERY","id",id)).isEmpty();
    }

    @Test void concurrentCalendarWritersDoNotBothTakeFreeTime() throws Exception {
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var barrier = new CyclicBarrier(2);
            Callable<Boolean> create = () -> {
                barrier.await();
                return call(ZHANG,"SCHEDULE_CREATE","title","并发",
                        "start_time","2026-12-29T12:00","end_time","2026-12-29T13:00").containsKey("id");
            };
            var result = threads.invokeAll(List.of(create,create));
            assertThat(result.get(0).get()).isNotEqualTo(result.get(1).get());
        }
    }

    @Test void invalidCalendarAndAccess() {
        fails("INVALID_OPERATION", ZHANG, "SCHEDULE_CREATE","title","会议","start_time","2026-12-22T15:30",
                "end_time","2026-12-22T15:30");
        fails("PERMISSION_DENIED", ZHANG, "SCHEDULE_CREATE","title","会议","participants","李四",
                "start_time","2026-12-22T15:30","end_time","2026-12-22T16:30");
        assertThat(list(ZHANG, "SCHEDULE_QUERY","id","S004")).isEmpty();
        assertThat(list(AM, "SCHEDULE_QUERY")).hasSize(1);
    }

    @Test void leaveSubmissionReviewAndTerminalDecision() {
        var leave = call(ZHANG, "APPROVAL_LEAVE","reason","回家","start_time","2026-12-22T09:00",
                "days","2","end_time","2026-12-23T18:00","leave_type","事假");
        var id = (String) leave.get("id");
        assertThat(leave).containsEntry("status","SUBMITTED").containsEntry("approver","U004");
        fails("PERMISSION_DENIED", PM, "APPROVAL_ACT","id",id,"action","REVIEW");
        fails("INVALID_OPERATION", AM, "APPROVAL_ACT","id",id,"action","APPROVE");
        call(AM,"APPROVAL_ACT","id",id,"action","REVIEW");
        fails("AMBIGUOUS", AM, "APPROVAL_ACT","applicant","张三","approval_type","LEAVE","action","APPROVE");
        var approved = call(AM,"APPROVAL_ACT","id",id,"action","APPROVE");
        assertThat(approved).containsEntry("status","APPROVED");
        fails("INVALID_OPERATION", AM, "APPROVAL_ACT","id",id,"action","REVIEW");
        assertThat(list(LI, "APPROVAL_QUERY","id",id)).isEmpty();
        assertThat(list(ZHANG, "APPROVAL_QUERY","id",id,"status","APPROVED")).hasSize(1);
    }

    @Test void documentsMayOnlyBeEditedByApplicantBeforeSubmissionOrAfterRejection() {
        var draft = call(ZHANG, "APPROVAL_EXPENSE","draft","true");
        var id = (String) draft.get("id");
        fails("INVALID_OPERATION", ZHANG, "APPROVAL_ACT","id",id,"action","SUBMIT");
        fails("PERMISSION_DENIED", LI, "APPROVAL_EDIT","id",id,"reason","代填");
        call(ZHANG,"APPROVAL_EDIT","id",id,"amount","220.25","expense_type","差旅");
        call(ZHANG,"APPROVAL_ACT","id",id,"action","SUBMIT");
        fails("INVALID_OPERATION", ZHANG, "APPROVAL_DELETE","id",id);
        var routed = call(AM,"APPROVAL_ACT","id",id,"action","REVIEW");
        assertThat(routed).containsEntry("approver","U005");
        fails("PERMISSION_DENIED", AM, "APPROVAL_ACT","id",id,"action","APPROVE");
        fails("INVALID_OPERATION", FIN, "APPROVAL_ACT","id",id,"action","REJECT");
        call(FIN,"APPROVAL_ACT","id",id,"action","REJECT","comment","发票不清晰");
        call(ZHANG,"APPROVAL_EDIT","id",id,"reason","已补充");
        call(ZHANG,"APPROVAL_ACT","id",id,"action","SUBMIT");
        assertThat(list(AM,"APPROVAL_QUERY","id",id,"status","SUBMITTED")).hasSize(1);
        call(LI,"APPROVAL_DELETE","id","A005");
        assertThat(list(LI,"APPROVAL_QUERY","id","A005")).isEmpty();
    }

    @Test void directCommandsValidateTheSameFieldsAsConversation() {
        var leave = call(ZHANG, "APPROVAL_LEAVE","reason","休假","start_time","2026-12-18T09:00","days","2");
        assertThat(leave.get("end_time").toString()).isEqualTo("2026-12-21T18:00");
        fails("INVALID_OPERATION", ZHANG, "APPROVAL_LEAVE","days","2","start_time","2026-12-18T09:00",
                "end_time","2026-12-19T18:00","reason","休假");
        fails("INVALID_OPERATION", ZHANG, "APPROVAL_LEAVE","start_time","2026-12-17T09:00");
        fails("INVALID_OPERATION", ZHANG, "APPROVAL_LEAVE","leave_type","未知");
        fails("INVALID_OPERATION", ZHANG, "APPROVAL_EXPENSE","expense_type","未知");
        fails("INVALID_OPERATION", ZHANG, "APPROVAL_EXPENSE","amount","-1");
        fails("INVALID_OPERATION", ZHANG, "TASK_DELETE","title","编写需求追踪表");
        fails("INVALID_OPERATION", ZHANG, "TASK_CREATE","title","架构","assignee","张三","end_time","明天");
        fails("INVALID_OPERATION", ZHANG, "TASK_QUERY","from","2026-02-31");
        fails("INVALID_OPERATION", ZHANG, "TASK_UPDATE","id","T001","status","BAD");
        fails("OUT_OF_SCOPE", ZHANG, "BAD_OPERATION");
    }
}
