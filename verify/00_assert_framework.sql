-- =============================================================================
-- 验证框架（Verification Framework）
--
-- 用途：在 MySQL 中模拟应用层关键逻辑，对 DDL 中的唯一约束、条件更新、
--       账本平衡等不变式做可回归验证。所有用例在事务内执行后 ROLLBACK，
--       不污染初始数据；断言失败通过 SIGNAL SQLSTATE '45000' 中止脚本。
--
-- 注意：这些过程只用于验证，不属于生产代码。
-- =============================================================================

SET NAMES utf8mb4;
USE cex_custody;

DROP PROCEDURE IF EXISTS p_assert;
DROP PROCEDURE IF EXISTS p_assert_eq;
DROP PROCEDURE IF EXISTS p_try_exec;
DROP PROCEDURE IF EXISTS p_alloc_deposit_address;
DROP PROCEDURE IF EXISTS p_post_ledger_tx;
DROP PROCEDURE IF EXISTS p_post_entry;
DROP PROCEDURE IF EXISTS p_move_balance;
DROP PROCEDURE IF EXISTS p_check_sign_binding;
DROP PROCEDURE IF EXISTS p_use_authorization;

DELIMITER $$

-- 基础断言：条件为真则通过，否则抛错中止脚本
CREATE PROCEDURE p_assert(IN p_cond INT, IN p_msg VARCHAR(128))
BEGIN
    IF p_cond IS NULL OR p_cond = 0 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = p_msg;
    END IF;
END$$

-- 数值断言：实际值必须等于期望值
CREATE PROCEDURE p_assert_eq(IN p_actual DECIMAL(38, 0), IN p_expected DECIMAL(38, 0), IN p_msg VARCHAR(128))
BEGIN
    IF p_actual IS NULL OR p_expected IS NULL OR p_actual <> p_expected THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = p_msg;
    END IF;
END$$

-- 执行动态 SQL 并返回错误码（0=成功，1062=唯一键冲突，3819=CHECK 失败）
-- 用于验证“预期必须失败”的写入路径
CREATE PROCEDURE p_try_exec(IN p_sql TEXT, OUT p_code INT)
BEGIN
    DECLARE CONTINUE HANDLER FOR 1062 SET p_code = 1062;
    DECLARE CONTINUE HANDLER FOR 3819 SET p_code = 3819;
    SET p_code = 0;
    SET @p_try_exec_sql = p_sql;
    PREPARE p_stmt FROM @p_try_exec_sql;
    EXECUTE p_stmt;
    DEALLOCATE PREPARE p_stmt;
END$$

-- 模拟地址分配服务：同一用户同一链重复申请必须返回首次分配的地址（幂等）
CREATE PROCEDURE p_alloc_deposit_address(
    IN p_user_id BIGINT UNSIGNED,
    IN p_chain_code VARCHAR(32),
    IN p_address VARCHAR(256),
    IN p_address_index BIGINT,
    OUT p_address_out VARCHAR(256))
BEGIN
    DECLARE v_wallet_id BIGINT UNSIGNED;
    DECLARE CONTINUE HANDLER FOR 1062 BEGIN END;

    SELECT id INTO v_wallet_id
    FROM wallet
    WHERE chain_code = p_chain_code AND wallet_type = 'DEPOSIT'
    LIMIT 1;

    INSERT INTO wallet_address
    (wallet_id, user_id, chain_code, address, address_index, derivation_path,
     address_type, key_version, address_status)
    VALUES
    (v_wallet_id, p_user_id, p_chain_code, p_address, p_address_index,
     CONCAT('m/demo/', p_address_index), 'DEPOSIT', 1, 'ACTIVE');

    SELECT address INTO p_address_out
    FROM wallet_address
    WHERE user_id = p_user_id AND chain_code = p_chain_code AND address_type = 'DEPOSIT'
    LIMIT 1;
END$$

-- 记账：写入一条借贷平衡的账本事务头
CREATE PROCEDURE p_post_ledger_tx(
    IN p_tx_no VARCHAR(64),
    IN p_biz_type VARCHAR(32),
    IN p_biz_id VARCHAR(64),
    IN p_chain_code VARCHAR(32),
    IN p_asset_code VARCHAR(32),
    IN p_entry_count INT,
    IN p_amount DECIMAL(38, 0))
BEGIN
    INSERT INTO ledger_transaction
    (ledger_tx_no, biz_type, biz_id, chain_code, asset_id, entry_count,
     debit_total, credit_total, tx_status, posted_at)
    SELECT p_tx_no, p_biz_type, p_biz_id, p_chain_code, id, p_entry_count,
           p_amount, p_amount, 'POSTED', NOW(3)
    FROM asset
    WHERE asset_code = p_asset_code;
END$$

-- 记账：写入一条分录
CREATE PROCEDURE p_post_entry(
    IN p_tx_no VARCHAR(64),
    IN p_account_no VARCHAR(64),
    IN p_direction VARCHAR(16),
    IN p_amount DECIMAL(38, 0),
    IN p_remark VARCHAR(256))
BEGIN
    INSERT INTO ledger_entry
    (ledger_transaction_id, ledger_tx_no, account_id, account_no, direction, amount, remark)
    SELECT lt.id, lt.ledger_tx_no, la.id, la.account_no, p_direction, p_amount, p_remark
    FROM ledger_transaction lt
    JOIN ledger_account la ON la.account_no = p_account_no
    WHERE lt.ledger_tx_no = p_tx_no;
END$$

-- 余额变动：带“不得为负”保护的原子条件更新，返回影响行数
CREATE PROCEDURE p_move_balance(
    IN p_account_no VARCHAR(64),
    IN p_delta_total DECIMAL(38, 0),
    IN p_delta_frozen DECIMAL(38, 0),
    OUT p_rc INT)
BEGIN
    UPDATE account_balance b
    JOIN ledger_account a ON a.id = b.account_id
    SET b.total_amount  = b.total_amount + p_delta_total,
        b.frozen_amount = b.frozen_amount + p_delta_frozen,
        b.version       = b.version + 1
    WHERE a.account_no = p_account_no
      AND b.total_amount + p_delta_total >= 0
      AND b.frozen_amount + p_delta_frozen >= 0
      AND b.total_amount + p_delta_total >= b.frozen_amount + p_delta_frozen;

    SET p_rc = ROW_COUNT();
END$$

-- 签名绑定校验：授权必须同时满足 未使用 / 未过期 / 摘要一致 / 钱包一致 / 策略版本一致
CREATE PROCEDURE p_check_sign_binding(
    IN p_intent_id VARCHAR(64),
    IN p_authorization_id VARCHAR(64),
    OUT p_ok INT)
BEGIN
    SELECT COUNT(*) INTO p_ok
    FROM transaction_intent i
    JOIN signing_authorization a ON a.intent_id = i.intent_id
    WHERE i.intent_id = p_intent_id
      AND a.authorization_id = p_authorization_id
      AND a.authorization_status = 'ISSUED'
      AND a.transaction_digest = i.transaction_digest
      AND a.wallet_id = i.wallet_id
      AND a.policy_version = i.policy_version
      AND a.expires_at > NOW(3);
END$$

-- 一次性授权消费：ISSUED -> USED，返回影响行数（0 表示已用过或已过期）
CREATE PROCEDURE p_use_authorization(IN p_authorization_id VARCHAR(64), OUT p_rc INT)
BEGIN
    UPDATE signing_authorization
    SET authorization_status = 'USED', used_at = NOW(3)
    WHERE authorization_id = p_authorization_id
      AND authorization_status = 'ISSUED'
      AND expires_at > NOW(3);

    SET p_rc = ROW_COUNT();
END$$

DELIMITER ;