package com.cex.custody.core;

import java.util.List;
import java.util.Map;

/**
 * 业务状态机：把设计文档中的状态跃迁固化为代码，任何越级/回退一律拒绝。
 * 与 SQL 验证脚本（V04/V05/V07/V10）使用同一套迁移表。
 */
public final class StateMachines {

    public enum Kind { DEPOSIT, WITHDRAWAL, CONSOLIDATION }

    public static final String DETECTED = "DETECTED";
    public static final String CONFIRMING = "CONFIRMING";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String CREDITED = "CREDITED";
    public static final String ORPHANED = "ORPHANED";
    public static final String REJECTED = "REJECTED";

    public static final String CREATED = "CREATED";
    public static final String RISK_CHECKING = "RISK_CHECKING";
    public static final String FROZEN = "FROZEN";
    public static final String APPROVING = "APPROVING";
    public static final String APPROVED = "APPROVED";
    public static final String PROCESSING = "PROCESSING";
    public static final String COMPLETED = "COMPLETED";
    public static final String FAILED = "FAILED";
    public static final String CANCELED = "CANCELED";

    public static final String CHECKING_BALANCE = "CHECKING_BALANCE";
    public static final String CHECKING_FEE = "CHECKING_FEE";
    public static final String WAITING_GAS = "WAITING_GAS";
    public static final String READY_TO_SIGN = "READY_TO_SIGN";
    public static final String SIGNING = "SIGNING";
    public static final String BROADCASTING = "BROADCASTING";
    public static final String PENDING_CONFIRMATION = "PENDING_CONFIRMATION";
    public static final String SUCCESS = "SUCCESS";
    public static final String EXPIRED = "EXPIRED";
    public static final String NEEDS_RECONCILIATION = "NEEDS_RECONCILIATION";

    private static final Map<Kind, Map<String, List<String>>> TRANSITIONS = Map.of(
            Kind.DEPOSIT, Map.of(
                    DETECTED, List.of(CONFIRMING, ORPHANED, REJECTED),
                    CONFIRMING, List.of(CONFIRMED, ORPHANED, REJECTED),
                    CONFIRMED, List.of(CREDITED, ORPHANED, REJECTED),
                    CREDITED, List.of(NEEDS_RECONCILIATION),
                    ORPHANED, List.of(),
                    REJECTED, List.of()
            ),
            Kind.WITHDRAWAL, Map.of(
                    CREATED, List.of(RISK_CHECKING, REJECTED, CANCELED),
                    RISK_CHECKING, List.of(FROZEN, REJECTED, CANCELED),
                    FROZEN, List.of(APPROVING, REJECTED, CANCELED),
                    APPROVING, List.of(APPROVED, REJECTED, CANCELED),
                    APPROVED, List.of(PROCESSING, FAILED),
                    PROCESSING, List.of(COMPLETED, FAILED),
                    FAILED, List.of(),
                    COMPLETED, List.of(),
                    REJECTED, List.of(),
                    CANCELED, List.of()
            ),
            Kind.CONSOLIDATION, Map.ofEntries(
                    Map.entry(CREATED, List.of(CHECKING_BALANCE, REJECTED)),
                    Map.entry(CHECKING_BALANCE, List.of(CHECKING_FEE, REJECTED)),
                    Map.entry(CHECKING_FEE, List.of(WAITING_GAS, READY_TO_SIGN, REJECTED)),
                    Map.entry(WAITING_GAS, List.of(READY_TO_SIGN, EXPIRED)),
                    Map.entry(READY_TO_SIGN, List.of(SIGNING, FAILED)),
                    Map.entry(SIGNING, List.of(BROADCASTING, FAILED)),
                    Map.entry(BROADCASTING, List.of(PENDING_CONFIRMATION, FAILED)),
                    Map.entry(PENDING_CONFIRMATION, List.of(SUCCESS, FAILED, NEEDS_RECONCILIATION)),
                    Map.entry(SUCCESS, List.of()),
                    Map.entry(FAILED, List.of()),
                    Map.entry(REJECTED, List.of()),
                    Map.entry(EXPIRED, List.of()),
                    Map.entry(NEEDS_RECONCILIATION, List.of())
            )
    );

    private StateMachines() {
    }

    public static boolean canTransit(Kind kind, String from, String to) {
        return TRANSITIONS.getOrDefault(kind, Map.of())
                .getOrDefault(from, List.of())
                .contains(to);
    }

    public static void require(Kind kind, String from, String to) {
        if (!canTransit(kind, from, to)) {
            throw new CustodyException("STATE_INVALID",
                    "非法状态跃迁: " + kind + " " + from + " -> " + to);
        }
    }
}