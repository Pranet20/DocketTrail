ALTER TABLE membership DROP CONSTRAINT membership_role_check,
    ADD CHECK (role IN ('ADMIN','ADVOCATE','CLERK','ACCOUNTANT','SUPPORT'));
ALTER TABLE money_order DROP CONSTRAINT money_order_kind_check, DROP CONSTRAINT money_order_check1,
    ADD CHECK (kind IN ('PAY','REFUND','WAIVER','TOPUP')),
    ADD CHECK ((kind IN ('REFUND','TOPUP'))=(component<>'TOTAL'));
CREATE UNIQUE INDEX initial_charge ON money_order(firm_id,invoice_id)
    WHERE kind IN ('PAY','WAIVER') AND state NOT IN ('DECLINED','FAILED');
DROP INDEX one_payment;
CREATE UNIQUE INDEX pending_topup ON money_order(firm_id,invoice_id,component)
    WHERE kind='TOPUP' AND state IN ('PENDING','UNKNOWN');
