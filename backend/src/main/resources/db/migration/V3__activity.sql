-- All three histories are append-only. Keep the business ID even after a soft delete.
CREATE TABLE audit_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    kind VARCHAR(24) NOT NULL,
    object_id VARCHAR(128) NOT NULL,
    actor_id VARCHAR(64) NOT NULL,
    action_code VARCHAR(64) NOT NULL,
    from_status VARCHAR(32),
    to_status VARCHAR(32),
    title TEXT NOT NULL,
    comment_text TEXT,
    source_text TEXT,
    occurred_at DATETIME(6) NOT NULL
);
CREATE INDEX audit_by_object ON audit_event(kind, object_id, id, occurred_at);
CREATE INDEX audit_by_actor ON audit_event(actor_id, occurred_at);

CREATE TABLE notification (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id BIGINT NOT NULL,
    receiver VARCHAR(64) NOT NULL,
    content TEXT NOT NULL,
    is_read BOOLEAN DEFAULT FALSE NOT NULL,
    CONSTRAINT notification_event FOREIGN KEY (event_id) REFERENCES audit_event(id),
    CONSTRAINT notification_once UNIQUE (receiver, event_id)
);

-- Seed reminders have no source event. Later plans reference their exact audit event.
CREATE TABLE reminder (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id BIGINT,
    kind VARCHAR(24) NOT NULL,
    object_id VARCHAR(128) NOT NULL,
    receiver VARCHAR(64) NOT NULL,
    reminder_type VARCHAR(32) NOT NULL,
    trigger_at DATETIME(6) NOT NULL,
    content TEXT NOT NULL,
    is_read BOOLEAN DEFAULT FALSE NOT NULL,
    CONSTRAINT reminder_event FOREIGN KEY (event_id) REFERENCES audit_event(id),
    CONSTRAINT reminder_once UNIQUE (event_id, receiver, reminder_type)
);
CREATE INDEX reminders_due ON reminder(receiver, trigger_at);

INSERT INTO reminder(kind, object_id, receiver, reminder_type, trigger_at, content)
SELECT 'TASK', t.id, t.assignee, p.code, TIMESTAMPADD(SECOND, p.delta_sec, t.due_at),
       CONCAT(t.title, p.suffix_text)
FROM task t CROSS JOIN (
    SELECT 'due_soon' AS code, -86400 AS delta_sec, ' 将于一天后截止' AS suffix_text
    UNION ALL SELECT 'due', 0, ' 已到截止时间'
    UNION ALL SELECT 'overdue', 1, ' 已逾期'
) p
WHERE t.status IN ('TODO', 'IN_PROGRESS') AND t.due_at IS NOT NULL AND t.deleted = FALSE;

INSERT INTO reminder(kind, object_id, receiver, reminder_type, trigger_at, content)
SELECT 'EVENT', e.id, ep.member_id, p.code, TIMESTAMPADD(SECOND, p.delta_sec, e.start_at),
       CONCAT(e.title, p.suffix_text)
FROM calendar_event e JOIN event_participant ep ON ep.event_id = e.id
CROSS JOIN (
    SELECT 'event_upcoming' AS code, -1800 AS delta_sec, ' 将于30分钟后开始' AS suffix_text
    UNION ALL SELECT 'event_start', 0, ' 已开始'
) p
WHERE e.deleted = FALSE;
