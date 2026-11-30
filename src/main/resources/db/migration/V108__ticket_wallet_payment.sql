ALTER TABLE tickets
    ADD COLUMN wallet_payment_key VARCHAR(36) NULL,
    ADD CONSTRAINT uk_tickets_customer_wallet_payment UNIQUE (customer_id, wallet_payment_key);

ALTER TABLE wallet_transactions
    MODIFY COLUMN type ENUM ('HOLD','REFUND','MOVE_TO_PENDING','RELEASE','COMMISSION',
        'FREEZE','UNFREEZE','WITHDRAWAL','DISPUTE_HOLD','REFUND_CREDIT','ADJUSTMENT','TICKET_PAYMENT') NOT NULL;
