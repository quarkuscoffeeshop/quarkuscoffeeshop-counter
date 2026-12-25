-- 工場連携 (droneshop.factory.enabled=true) で使う表。何度流してもよい。
-- 本番は Hibernate のスキーマ自動管理がオフなので、有効にする前に流す。
create table if not exists droneshop.factory_order (
    order_id varchar(255) primary key,
    stage varchar(32) not null,
    requested_at timestamp(6) not null,
    request_payload varchar(8000) not null,
    last_sent_at timestamp(6),
    replied boolean not null,
    shipped_at timestamp(6),
    estimated_due_at timestamp(6)
);
create table if not exists droneshop.factory_line (
    line_item_id varchar(255) primary key,
    order_id varchar(255) not null,
    item varchar(64) not null,
    assembly_line varchar(32) not null,
    state varchar(32) not null,
    attempt integer not null,
    work_order_id varchar(255),
    retired_work_orders varchar(2000),
    process varchar(32),
    planned_end_at timestamp(6),
    simulated boolean not null
);
create index if not exists factory_line_order on droneshop.factory_line (order_id);
create table if not exists droneshop.factory_event (
    event_id varchar(128) primary key,
    order_id varchar(255) not null,
    occurred_at timestamp(6) not null,
    type varchar(64) not null,
    detail varchar(2000)
);
create index if not exists factory_event_order on droneshop.factory_event (order_id);
create table if not exists droneshop.factory_outbox (
    id uuid primary key,
    seq bigint not null,
    topic varchar(255) not null,
    msg_key varchar(255) not null,
    format varchar(16) not null,
    payload varchar(8000) not null,
    sent boolean not null
);
