#!/usr/bin/env bash
# =============================================================================
# 代码侧一键验证：构建 -> 76 个用例 -> demo 全链路，不依赖数据库
#
# 用法：
#   bash verify/run_code_checks.sh
#   JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home bash verify/run_code_checks.sh
#
# 依赖：JDK 17、Maven 3.8+（首次执行需要联网下载依赖）
#
# 可选：设置 BTC_RPC_URL / ETH_RPC_URL / SOL_RPC_URL 后，会额外执行真实节点连通性用例
# =============================================================================
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

MVN="${MVN:-mvn}"
MVN_BIN="${MVN%% *}"
if ! command -v "${MVN_BIN}" >/dev/null 2>&1; then
    echo "未找到 mvn，请先安装 Maven 3.8+" >&2
    exit 2
fi

if [[ -z "${JAVA_HOME:-}" ]]; then
    for candidate in \
        "/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home" \
        "/usr/lib/jvm/java-17-openjdk-amd64"; do
        if [[ -x "${candidate}/bin/java" ]]; then
            export JAVA_HOME="${candidate}"
            break
        fi
    done
fi
export PATH="${JAVA_HOME:-}/bin:${PATH}"

echo "=============================================================="
echo " 代码侧验证套件（链编解码 / MPC / 后台进程）"
echo " JAVA_HOME=${JAVA_HOME:-<系统默认>}"
echo "=============================================================="

FAIL=0

echo "[1/3] 构建全部模块"
if (cd "${ROOT_DIR}" && ${MVN} -q -DskipTests install); then
    echo "  - install                              OK"
else
    echo "  - install                              FAIL" >&2
    exit 1
fi

echo "[2/3] 执行单元与集成用例"
TEST_LOG="$(mktemp)"
if (cd "${ROOT_DIR}" && ${MVN} test > "${TEST_LOG}" 2>&1); then
    echo "  - mvn test                             OK"
    grep -E "Tests run: .*Failures" "${TEST_LOG}" | sed 's/^/      /'
else
    echo "  - mvn test                             FAIL" >&2
    grep -E "ERROR\]|Tests run:" "${TEST_LOG}" | head -20 | sed 's/^/      /' >&2
    FAIL=1
fi

echo "[3/3] 运行 demo 全链路（充值 -> 归集 -> 提币）"
CP_FILE="$(mktemp)"
(cd "${ROOT_DIR}" && ${MVN} -q -pl custody-app dependency:build-classpath \
    -Dmdep.outputFile="${CP_FILE}") >/dev/null 2>&1

if [[ ! -s "${CP_FILE}" ]]; then
    echo "  - 生成运行时 classpath                FAIL" >&2
    exit 1
fi

DEMO_LOG="$(mktemp)"
(cd "${ROOT_DIR}" && "${JAVA_HOME}/bin/java" -cp "custody-app/target/classes:$(cat "${CP_FILE}")" \
    com.cex.custody.app.CustodyApplication > "${DEMO_LOG}" 2>&1)

check() {
    local label="$1"
    local pattern="$2"
    if grep -q "${pattern}" "${DEMO_LOG}"; then
        echo "  - ${label} OK"
    else
        echo "  - ${label} FAIL" >&2
        grep -E "RoleRunner" "${DEMO_LOG}" | tail -5 | sed 's/^/      /' >&2
        FAIL=1
    fi
}

check "充值入账 CREDITED" "充值.*CREDITED"
check "归集完成 SUCCESS"  "归集订单.*SUCCESS"
check "提币完成 COMPLETED" "提币订单.*COMPLETED"
check "Outbox 全部投递"   "已投递 2 条"

if [[ -n "${BTC_RPC_URL:-}${ETH_RPC_URL:-}${SOL_RPC_URL:-}" ]]; then
    echo "[附加] 真实节点连通性（已按环境变量启用，仅查询高度）"
    if (cd "${ROOT_DIR}" && ${MVN} -q -pl custody-chains test \
            -Dtest=RemoteNodeIntegrationTest > "${TEST_LOG}" 2>&1); then
        echo "  - RemoteNodeIntegrationTest           OK"
    else
        echo "  - RemoteNodeIntegrationTest           FAIL" >&2
        grep -E "Tests run:|ERROR\]" "${TEST_LOG}" | head -10 | sed 's/^/      /' >&2
        FAIL=1
    fi
fi

echo "--------------------------------------------------------------"
if [[ "${FAIL}" -gt 0 ]]; then
    echo " 结果: FAIL"
    echo " demo 日志: ${DEMO_LOG}"
    exit 1
fi
echo " 结果: PASS（用例 + demo 全链路均通过）"
rm -f "${TEST_LOG}" "${DEMO_LOG}" "${CP_FILE}"
exit 0