package com.worknexus.domain.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TaskStateMachineTest {

    /** 与开发文档 4.1 节逐条对照的期望迁移表（独立于生产代码）。 */
    private static final Map<TaskStatus, Set<TaskStatus>> EXPECTED_TRANSITIONS = new EnumMap<>(Map.ofEntries(
            Map.entry(TaskStatus.PENDING, EnumSet.of(TaskStatus.PARSING, TaskStatus.FAILED)),
            Map.entry(TaskStatus.PARSING,
                    EnumSet.of(TaskStatus.AGENT_RECONSTRUCTING, TaskStatus.CLASSIFYING, TaskStatus.FAILED)),
            Map.entry(TaskStatus.AGENT_RECONSTRUCTING,
                    EnumSet.of(TaskStatus.VALIDATING, TaskStatus.AGENT_HANDLING, TaskStatus.FAILED)),
            Map.entry(TaskStatus.VALIDATING,
                    EnumSet.of(TaskStatus.CLASSIFYING, TaskStatus.AGENT_RECONSTRUCTING, TaskStatus.MANUAL_REVIEW)),
            Map.entry(TaskStatus.CLASSIFYING, EnumSet.of(TaskStatus.ARCHIVED, TaskStatus.MANUAL_REVIEW)),
            Map.entry(TaskStatus.AGENT_HANDLING, EnumSet.of(TaskStatus.VALIDATING, TaskStatus.MANUAL_REVIEW)),
            Map.entry(TaskStatus.ARCHIVED, EnumSet.of(TaskStatus.DONE)),
            Map.entry(TaskStatus.MANUAL_REVIEW, EnumSet.of(TaskStatus.ARCHIVED, TaskStatus.FAILED)),
            Map.entry(TaskStatus.DONE, EnumSet.noneOf(TaskStatus.class)),
            Map.entry(TaskStatus.FAILED, EnumSet.noneOf(TaskStatus.class))
    ));

    private static final String OPERATOR = "u-1001";
    private static final long TASK_ID = 9001L;

    /** 记录每次审计调用的 fake。 */
    private static final class FakeAuditLogger implements TaskStateMachine.TransitionAuditLogger {
        record Entry(String operator, Long taskId, TaskStatus from, TaskStatus to) {
        }

        final List<Entry> entries = new ArrayList<>();

        @Override
        public void record(String operator, Long taskId, TaskStatus from, TaskStatus to) {
            entries.add(new Entry(operator, taskId, from, to));
        }
    }

    private static ProcessTask taskAt(TaskStatus status) {
        return new ProcessTask(TASK_ID, PipelineCode.FULL_PIPELINE, status);
    }

    private static boolean isExpectedLegal(TaskStatus from, TaskStatus to) {
        return EXPECTED_TRANSITIONS.get(from).contains(to);
    }

    static Stream<Arguments> legalTransitions() {
        return Stream.of(TaskStatus.values())
                .flatMap(from -> EXPECTED_TRANSITIONS.get(from).stream()
                        .sorted()
                        .map(to -> Arguments.of(from, to)));
    }

    static Stream<Arguments> illegalTransitions() {
        return Stream.of(TaskStatus.values())
                .flatMap(from -> Stream.of(TaskStatus.values())
                        .filter(to -> !isExpectedLegal(from, to))
                        .map(to -> Arguments.of(from, to)));
    }

    @Test
    void transitionTableHas10Statuses() {
        assertEquals(10, TaskStatus.values().length);
    }

    @Test
    void canTransitionToMatchesDocumentedTransitionTableForAllPairs() {
        for (TaskStatus from : TaskStatus.values()) {
            for (TaskStatus to : TaskStatus.values()) {
                boolean expected = EXPECTED_TRANSITIONS.get(from).contains(to);
                assertEquals(expected, from.canTransitionTo(to),
                        "canTransitionTo mismatch for " + from + " -> " + to);
            }
        }
    }

    @Test
    void canTransitionToNullIsFalse() {
        for (TaskStatus from : TaskStatus.values()) {
            assertFalse(from.canTransitionTo(null), "null target must not be allowed from " + from);
        }
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("legalTransitions")
    void legalTransitionUpdatesStatusWithoutAudit(TaskStatus from, TaskStatus to) {
        FakeAuditLogger audit = new FakeAuditLogger();
        TaskStateMachine machine = new TaskStateMachine(audit);
        ProcessTask task = taskAt(from);

        machine.transition(task, to, OPERATOR);

        assertEquals(to, task.getStatus());
        assertTrue(audit.entries.isEmpty(), "legal transition must not write illegal-transition audit");
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("illegalTransitions")
    void illegalTransitionThrowsKeepsStatusAndAuditsOnce(TaskStatus from, TaskStatus to) {
        FakeAuditLogger audit = new FakeAuditLogger();
        TaskStateMachine machine = new TaskStateMachine(audit);
        ProcessTask task = taskAt(from);

        IllegalTransitionException ex =
                assertThrows(IllegalTransitionException.class, () -> machine.transition(task, to, OPERATOR));

        assertSame(from, ex.getFrom());
        assertSame(to, ex.getTo());
        assertSame(from, task.getStatus(), "status must stay unchanged after illegal transition");
        assertEquals(1, audit.entries.size(), "illegal transition must be audited exactly once");
        assertEquals(new FakeAuditLogger.Entry(OPERATOR, TASK_ID, from, to), audit.entries.get(0));
    }

    @Test
    void pendingToDoneIsIllegal() {
        FakeAuditLogger audit = new FakeAuditLogger();
        TaskStateMachine machine = new TaskStateMachine(audit);
        ProcessTask task = taskAt(TaskStatus.PENDING);

        IllegalTransitionException ex = assertThrows(IllegalTransitionException.class,
                () -> machine.transition(task, TaskStatus.DONE, OPERATOR));

        assertEquals(TaskStatus.PENDING, ex.getFrom());
        assertEquals(TaskStatus.DONE, ex.getTo());
        assertEquals(TaskStatus.PENDING, task.getStatus());
        assertEquals(1, audit.entries.size());
        assertEquals(new FakeAuditLogger.Entry(OPERATOR, TASK_ID, TaskStatus.PENDING, TaskStatus.DONE),
                audit.entries.get(0));
    }

    @Test
    void doneIsTerminal() {
        assertTerminalState(TaskStatus.DONE);
    }

    @Test
    void failedIsTerminal() {
        assertTerminalState(TaskStatus.FAILED);
    }

    private void assertTerminalState(TaskStatus terminal) {
        assertTrue(EXPECTED_TRANSITIONS.get(terminal).isEmpty());
        for (TaskStatus target : TaskStatus.values()) {
            assertFalse(terminal.canTransitionTo(target),
                    terminal + " must not transition to " + target);

            FakeAuditLogger audit = new FakeAuditLogger();
            TaskStateMachine machine = new TaskStateMachine(audit);
            ProcessTask task = taskAt(terminal);

            IllegalTransitionException ex = assertThrows(IllegalTransitionException.class,
                    () -> machine.transition(task, target, OPERATOR));

            assertSame(terminal, ex.getFrom());
            assertSame(target, ex.getTo());
            assertSame(terminal, task.getStatus());
            assertEquals(1, audit.entries.size());
            assertEquals(new FakeAuditLogger.Entry(OPERATOR, TASK_ID, terminal, target),
                    audit.entries.get(0));
        }
    }

    @Test
    void nullTargetIsRejectedAuditedAndStatusUnchanged() {
        FakeAuditLogger audit = new FakeAuditLogger();
        TaskStateMachine machine = new TaskStateMachine(audit);
        ProcessTask task = taskAt(TaskStatus.PARSING);

        IllegalTransitionException ex = assertThrows(IllegalTransitionException.class,
                () -> machine.transition(task, null, OPERATOR));

        assertEquals(TaskStatus.PARSING, ex.getFrom());
        assertNull(ex.getTo());
        assertEquals(TaskStatus.PARSING, task.getStatus());
        assertEquals(1, audit.entries.size());
        assertEquals(new FakeAuditLogger.Entry(OPERATOR, TASK_ID, TaskStatus.PARSING, null),
                audit.entries.get(0));
    }

    @Test
    void defaultConstructorUsesNoOpAuditLoggerForLegalAndIllegalTransitions() {
        TaskStateMachine machine = new TaskStateMachine();
        ProcessTask task = taskAt(TaskStatus.PENDING);

        machine.transition(task, TaskStatus.PARSING, OPERATOR);
        assertEquals(TaskStatus.PARSING, task.getStatus());

        assertThrows(IllegalTransitionException.class,
                () -> machine.transition(task, TaskStatus.ARCHIVED, OPERATOR));
        assertEquals(TaskStatus.PARSING, task.getStatus());
    }

    @Test
    void nullAuditLoggerFallsBackToNoOp() {
        TaskStateMachine machine = new TaskStateMachine(null);
        ProcessTask task = taskAt(TaskStatus.ARCHIVED);

        machine.transition(task, TaskStatus.DONE, OPERATOR);

        assertEquals(TaskStatus.DONE, task.getStatus());
    }

    @Test
    void pipelineCodeHasExactlyTwoPipelines() {
        assertEquals(List.of(PipelineCode.CLASSIFY_ONLY, PipelineCode.FULL_PIPELINE),
                List.of(PipelineCode.values()));
        assertEquals(2, PipelineCode.values().length);
    }
}
