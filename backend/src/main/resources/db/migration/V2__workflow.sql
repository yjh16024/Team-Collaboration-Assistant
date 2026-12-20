CREATE TABLE task (
    id VARCHAR(40) PRIMARY KEY,
    title VARCHAR(200) NOT NULL,
    assignee VARCHAR(40) NOT NULL,
    creator VARCHAR(40) NOT NULL,
    due_at DATETIME,
    priority VARCHAR(8) NOT NULL DEFAULT '中',
    status VARCHAR(20) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT '2026-12-16 00:00:00',
    updated_at DATETIME NOT NULL DEFAULT '2026-12-16 00:00:00',
    version INT NOT NULL DEFAULT 0,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    FOREIGN KEY (assignee) REFERENCES team_member(id),
    FOREIGN KEY (creator) REFERENCES team_member(id)
);
CREATE INDEX idx_task_assignee ON task(assignee, status, due_at);

CREATE TABLE calendar_event (
    id VARCHAR(40) PRIMARY KEY,
    title VARCHAR(200) NOT NULL,
    start_at DATETIME NOT NULL,
    end_at DATETIME NOT NULL,
    creator VARCHAR(40) NOT NULL,
    location VARCHAR(200),
    created_at DATETIME NOT NULL DEFAULT '2026-12-16 00:00:00',
    conflict_flag BOOLEAN NOT NULL DEFAULT FALSE,
    version INT NOT NULL DEFAULT 0,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    FOREIGN KEY (creator) REFERENCES team_member(id),
    CHECK (start_at < end_at)
);
CREATE INDEX idx_calendar_time ON calendar_event(start_at, end_at);

CREATE TABLE event_participant (
    event_id VARCHAR(40) NOT NULL,
    member_id VARCHAR(40) NOT NULL,
    PRIMARY KEY (event_id, member_id),
    FOREIGN KEY (event_id) REFERENCES calendar_event(id),
    FOREIGN KEY (member_id) REFERENCES team_member(id)
);
CREATE INDEX idx_participant_member ON event_participant(member_id, event_id);

CREATE TABLE approval (
    id VARCHAR(40) PRIMARY KEY,
    approval_type VARCHAR(12) NOT NULL,
    applicant VARCHAR(40) NOT NULL,
    approver VARCHAR(40),
    reviewed_by VARCHAR(40),
    start_at DATETIME,
    end_at DATETIME,
    days DECIMAL(6,1),
    amount DECIMAL(12,2),
    reason VARCHAR(500),
    category VARCHAR(64),
    status VARCHAR(20) NOT NULL,
    comment_text VARCHAR(500),
    created_at DATETIME NOT NULL DEFAULT '2026-12-16 00:00:00',
    version INT NOT NULL DEFAULT 0,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    FOREIGN KEY (applicant) REFERENCES team_member(id),
    FOREIGN KEY (approver) REFERENCES team_member(id)
);
CREATE INDEX idx_approval_applicant ON approval(applicant, status);
CREATE INDEX idx_approval_approver ON approval(approver, status);

INSERT INTO task (id,title,assignee,creator,due_at,priority,status) VALUES
('T001','编写需求追踪表','U001','U003','2026-12-18 23:59:00','高','TODO'),
('T002','搭建状态机骨架','U002','U003','2026-12-17 23:59:00','高','IN_PROGRESS'),
('T003','整理会议纪要模板','U001','U003','2026-12-14 23:59:00','中','DONE'),
('T004','旧版数据迁移','U002','U003','2026-12-10 23:59:00','低','CANCELLED'),
('T005','编写单元测试','U002','U003','2026-12-22 23:59:00','中','TODO'),
('T006','设计评审材料准备','U006','U003','2026-12-19 23:59:00','中','IN_PROGRESS');

INSERT INTO calendar_event (id,title,start_at,end_at,creator,location,conflict_flag) VALUES
('S001','产品周会','2026-12-16 10:00:00','2026-12-16 11:00:00','U003','会议室A',FALSE),
('S002','需求评审会','2026-12-22 14:00:00','2026-12-22 15:30:00','U003','会议室B',TRUE),
('S003','设计评审','2026-12-22 14:30:00','2026-12-22 16:00:00','U003','会议室C',TRUE),
('S004','研发站会','2026-12-17 09:30:00','2026-12-17 09:45:00','U003','线上',FALSE),
('S005','月度总结','2026-12-31 16:00:00','2026-12-31 17:00:00','U003','会议室A',FALSE);
INSERT INTO event_participant(event_id,member_id) VALUES
('S001','U001'),('S001','U003'),('S002','U001'),('S002','U002'),('S002','U003'),
('S003','U006'),('S003','U003'),('S004','U002'),('S004','U003'),('S005','U003'),('S005','U004');

INSERT INTO approval (id,approval_type,applicant,approver,start_at,end_at,days,amount,category,status) VALUES
('A001','LEAVE','U001','U004','2026-12-18 09:00:00','2026-12-19 18:00:00',2,NULL,'事假','IN_REVIEW'),
('A002','EXPENSE','U002','U004',NULL,NULL,NULL,1280,'差旅','SUBMITTED'),
('A003','LEAVE','U006',NULL,'2026-12-23 09:00:00','2026-12-23 18:00:00',1,NULL,'年假','APPROVED'),
('A004','EXPENSE','U001',NULL,NULL,NULL,NULL,320,'办公用品','REJECTED'),
('A005','LEAVE','U002',NULL,'2026-12-17 09:00:00','2026-12-17 13:00:00',0.5,NULL,'病假','DRAFT');
UPDATE approval SET reason=category WHERE approval_type='LEAVE';
