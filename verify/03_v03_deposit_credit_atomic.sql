-- =============================================================================
-- V03 充值入账原子性 + 借贷平衡 + Outbox
-- 验证点：
--   1. 充值订单、账本事务、分录、余额、Outbox 在同一事务内提交。
--   2. 账本事务借贷平衡，科目余额等于该科目分录净额。
--   3. 同一充值重复记账被 (biz_type, biz_id) 唯一键拦截。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

-- 1) 写入已达确认数的充值订单
SET @dep_sql := 'INSERT INTO deposit_order
(deposit_no, user_id, chain_code, asset_id, tx_hash, event_index, from_address, to_address, amount,
 block_height, block_hash, confirmations, required_confirmations, risk_status, deposit_status, version, created_at, updated_at)
SELECT ''DPT-V03-001'', 1001, ''BTC'', id, ''tx-v03-001'', 0, ''ext-v03-addr'', ''dep-btc-1001'', 400000,
       900, ''bh-v03-900'', 6, 6, ''PASS'', ''CONFIRMED'', 0, NOW(3), NOW(3)
FROM asset WHERE asset_code = ''BTC''';
CALL p_try_exec(@dep_sql, @code);
CALL p_assert(@code = 0, 'V03 充值订单写入失败');

-- 2) 记账：借方平台钱包资产，贷方用户可用
CALL p_post_ledger_tx('LT-V03-001', 'DEPOSIT', 'DPT-V03-001', 'BTC', 'BTC', 2, 400000);
CALL p_post_entry('LT-V03-001', 'P:WALLET:BTC:BTC', 'DEBIT', 400000, '充值入账-平台资产');
CALL p_post_entry('LT-V03-001', '1001:BTC:BTC:AVA', 'CREDIT', 400000, '充值入账-用户可用');

CALL p_move_balance('1001:BTC:BTC:AVA', 400000, 0, @rc);
CALL p_assert(@rc = 1, 'V03 用户余额增加失败');

UPDATE deposit_order
SET deposit_status = 'CREDITED', credited_at = NOW(3), ledger_tx_no = 'LT-V03-001', version = version + 1
WHERE deposit_no = 'DPT-V03-001' AND deposit_status = 'CONFIRMED';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V03 充值订单入账状态更新失败');

INSERT INTO outbox_event (event_id, aggregate_type, aggregate_id, event_type, topic, payload, publish_status, created_at)
VALUES ('EVT-V03-001', 'DEPOSIT', 'DPT-V03-001', 'DepositCredited', 'cex.deposit.credited',
        '{"depositNo": "DPT-V03-001"}', 'NEW', NOW(3));

-- 3) 断言：借贷平衡
SELECT debit_total, credit_total INTO @debit, @credit
FROM ledger_transaction WHERE ledger_tx_no = 'LT-V03-001';
CALL p_assert(@debit = @credit, 'V03 账本借贷不平衡');
CALL p_assert_eq(@debit, 400000, 'V03 账本金额错误');

-- 4) 断言：科目余额 = 分录净额（100000000 期初 + 400000 入账）
SELECT total_amount INTO @balance
FROM account_balance b JOIN ledger_account a ON a.id = b.account_id
WHERE a.account_no = '1001:BTC:BTC:AVA';
SELECT SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE -amount END) INTO @net
FROM ledger_entry e JOIN ledger_account a ON a.id = e.account_id
WHERE a.account_no = '1001:BTC:BTC:AVA';
CALL p_assert_eq(@balance, @net, 'V03 科目余额与分录净额不一致');
CALL p_assert_eq(@balance, 100400000, 'V03 充值入账金额错误');

-- 5) 断言：重复记账被拦截
CALL p_try_exec('INSERT INTO ledger_transaction
(ledger_tx_no, biz_type, biz_id, chain_code, asset_id, entry_count, debit_total, credit_total, tx_status, posted_at)
SELECT ''LT-V03-001-DUP'', ''DEPOSIT'', ''DPT-V03-001'', ''BTC'', id, 2, 400000, 400000, ''POSTED'', NOW(3)
FROM asset WHERE asset_code = ''BTC''', @code);
CALL p_assert(@code = 1062, 'V03 同一充值重复记账未被拦截');

-- 6) 断言：Outbox 与业务同事务存在
SELECT COUNT(*) INTO @outbox_cnt FROM outbox_event WHERE event_id = 'EVT-V03-001';
CALL p_assert(@outbox_cnt = 1, 'V03 Outbox 事件缺失');

ROLLBACK;

SELECT 'V03 PASS 充值入账原子性与借贷平衡' AS result;