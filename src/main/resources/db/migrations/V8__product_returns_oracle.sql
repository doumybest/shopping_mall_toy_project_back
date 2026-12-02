WHENEVER SQLERROR EXIT SQL.SQLCODE
CREATE TABLE mall_returns (
 order_item_id NUMBER(19) PRIMARY KEY REFERENCES mall_order_items(id),
 status VARCHAR2(16 CHAR) NOT NULL CHECK (status IN ('REQUESTED','APPROVED','REJECTED')),
 reason VARCHAR2(500 CHAR) NOT NULL,
 requested_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
 resolved_at TIMESTAMP,
 balance_after NUMBER(19),
 refund_amount NUMBER(19) DEFAULT 0 NOT NULL CHECK (refund_amount >= 0),
 restored_points NUMBER(19) DEFAULT 0 NOT NULL CHECK (restored_points >= 0),
 revoked_points NUMBER(19) DEFAULT 0 NOT NULL CHECK (revoked_points >= 0)
);
CREATE INDEX ix_order_items_product ON mall_order_items(product_id,order_id);
CREATE INDEX ix_orders_created ON mall_orders(created_at);
CREATE INDEX ix_returns_requested ON mall_returns(status,requested_at);
COMMIT;
