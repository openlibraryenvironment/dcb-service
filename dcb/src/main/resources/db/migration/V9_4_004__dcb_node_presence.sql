CREATE TABLE dcb_node_presence (
    node_id uuid PRIMARY KEY,
    name text NOT NULL,
    node_start text NOT NULL,
    scheduled_tasks boolean NOT NULL,
    last_heartbeat_at timestamptz,
    expires_at timestamptz NOT NULL
);

CREATE INDEX dcb_node_presence_expires_at_idx ON dcb_node_presence (expires_at);
