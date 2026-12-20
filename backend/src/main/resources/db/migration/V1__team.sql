CREATE TABLE team_member (
    id VARCHAR(40) PRIMARY KEY,
    name VARCHAR(80) NOT NULL,
    role_code VARCHAR(16) NOT NULL
);
INSERT INTO team_member (id, name, role_code) VALUES
 ('U001','张三','RM'), ('U002','李四','RM'), ('U003','王五','PM'),
 ('U004','赵六','AM'), ('U005','钱七','FIN'), ('U006','孙八','RM'), ('U007','周九','ADM');

CREATE TABLE command_receipt (
    actor_id VARCHAR(40) NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    request_body TEXT NOT NULL,
    result_body TEXT NOT NULL,
    PRIMARY KEY(actor_id, request_id)
);

CREATE TABLE pending_turn (
    actor_id VARCHAR(40) NOT NULL,
    conversation_id VARCHAR(64) NOT NULL,
    state_body TEXT NOT NULL,
    expires_at DATETIME NOT NULL,
    PRIMARY KEY(actor_id, conversation_id)
);
