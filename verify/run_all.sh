#!/usr/bin/env bash
# =============================================================================
# 一键执行：建库 -> 建表 -> 初始数据 -> 加载验证框架 -> 12 个核心用例
#
# 用法：
#   bash verify/run_all.sh                 # 重置数据库后全量执行（默认）
#   bash verify/run_all.sh --no-reset      # 不删库，直接重建表与数据
#   DB_HOST=127.0.0.1 DB_PORT=3306 DB_USER=root DB_PASS=secret bash verify/run_all.sh
#
# 依赖：mysql 客户端（建议 MySQL 8.0，与 sql/ 目录中的 DDL 一致）
# =============================================================================
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-3306}"
DB_USER="${DB_USER:-root}"
DB_PASS="${DB_PASS:-}"
DB_NAME="cex_custody"

RESET=1
for arg in "$@"; do
    case "${arg}" in
        --no-reset) RESET=0 ;;
        -h|--help)
            sed -n '2,12p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        *)
            echo "未知参数: ${arg}" >&2
            exit 2
            ;;
    esac
done

if [[ -n "${DB_PASS}" ]]; then
    export MYSQL_PWD="${DB_PASS}"
fi

MYSQL=(mysql -h "${DB_HOST}" -P "${DB_PORT}" -u "${DB_USER}" --default-character-set=utf8mb4)
if ! command -v mysql >/dev/null 2>&1; then
    echo "未找到 mysql 客户端，请先安装 MySQL 8.0 客户端" >&2
    exit 2
fi

echo "=============================================================="
echo " CEX Custody 验证套件"
echo " 目标: ${DB_USER}@${DB_HOST}:${DB_PORT}  database=${DB_NAME}"
echo "=============================================================="

if [[ "${RESET}" -eq 1 ]]; then
    echo "[0/3] 重置数据库 ${DB_NAME}"
    "${MYSQL[@]}" -e "DROP DATABASE IF EXISTS \`${DB_NAME}\`;" || {
        echo "无法连接数据库或删除库失败" >&2
        exit 1
    }
else
    echo "[0/3] 跳过重置数据库"
fi

echo "[1/3] 执行 DDL 与初始数据"
for f in "${ROOT_DIR}"/sql/*.sql; do
    printf '  - %-34s' "$(basename "${f}")"
    if out=$("${MYSQL[@]}" < "${f}" 2>&1); then
        echo "OK"
    else
        echo "FAIL"
        echo "${out}" >&2
        exit 1
    fi
done

echo "[2/3] 加载验证框架"
if out=$("${MYSQL[@]}" < "${SCRIPT_DIR}/00_assert_framework.sql" 2>&1); then
    echo "  - 00_assert_framework.sql            OK"
else
    echo "  - 00_assert_framework.sql            FAIL"
    echo "${out}" >&2
    exit 1
fi

echo "[3/3] 执行核心业务验证用例"
PASS=0
FAIL=0
FAILED_CASES=()

for f in "${SCRIPT_DIR}"/[0-9][0-9]_v*.sql; do
    [[ -e "${f}" ]] || continue
    name="$(basename "${f}")"
    printf '  - %-34s' "${name}"
    if out=$("${MYSQL[@]}" < "${f}" 2>&1); then
        echo "PASS"
        PASS=$((PASS + 1))
    else
        echo "FAIL"
        FAIL=$((FAIL + 1))
        FAILED_CASES+=("${name}")
        echo "${out}" | grep -E "ERROR|45000" | head -3 | sed 's/^/      /' >&2
    fi
done

echo "--------------------------------------------------------------"
echo " 结果: PASS=${PASS}  FAIL=${FAIL}"
if [[ "${FAIL}" -gt 0 ]]; then
    printf ' 失败用例: %s\n' "${FAILED_CASES[*]}"
    exit 1
fi
echo " 全部核心业务验证通过"
exit 0