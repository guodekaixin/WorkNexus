package com.worknexus.eval;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 评测跑批：从 eval_dataset 取样本，用最新 data_record.payload 作为 candidate，
 * 计算保真度等六项指标并写入 eval_run；保真度低于基线容忍范围时阻断并回滚。
 */
@Service
public class EvalService {

    public static final double TOLERANCE = 0.02;

    private final JdbcTemplate jdbcTemplate;
    private final FidelityCalculator fidelityCalculator;

    public EvalService(JdbcTemplate jdbcTemplate, FidelityCalculator fidelityCalculator) {
        this.jdbcTemplate = jdbcTemplate;
        this.fidelityCalculator = fidelityCalculator;
    }

    @Transactional
    public EvalRun runEval(String promptVersion, String model, boolean holdoutOnly) {
        List<EvalSample> samples = loadSamples(holdoutOnly);
        if (samples.isEmpty()) {
            throw new IllegalArgumentException("评测样本数为 0");
        }

        int sampleCount = samples.size();
        int fidelitySampleCount = 0;
        double fidelitySum = 0.0;
        int classifyHits = 0;
        int reviewCount = 0;
        int agentClosedCount = 0;
        List<Double> costs = new ArrayList<>();
        List<Integer> durationsMs = new ArrayList<>();

        for (EvalSample sample : samples) {
            Candidate candidate = loadLatestCandidate(sample.docId());

            if (candidate != null && candidate.payload() != null) {
                double fidelity = fidelityCalculator.computeFidelity(
                        sample.goldPayload(), candidate.payload());
                fidelitySum += fidelity;
                fidelitySampleCount++;
            }

            if (candidate != null && sample.goldCategoryId() != null
                    && Objects.equals(sample.goldCategoryId(), candidate.categoryId())) {
                classifyHits++;
            }

            if (hasReviewRow(sample, candidate)) {
                reviewCount++;
            }

            if (hasSuccessAgentRun(sample.docId())) {
                agentClosedCount++;
            }

            collectAgentRunStats(sample.docId(), costs, durationsMs);
        }

        double fidelity = fidelitySampleCount == 0 ? 0.0 : fidelitySum / fidelitySampleCount;
        double classifyAccuracy = (double) classifyHits / sampleCount;
        double reviewRate = (double) reviewCount / sampleCount;
        double agentClosureRate = (double) agentClosedCount / sampleCount;
        double costPerDoc = costs.isEmpty()
                ? 0.0
                : costs.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        int p95Ms = percentile95(durationsMs);

        Baseline baseline = loadLatestBaseline();

        Long runId = insertEvalRun(promptVersion, model, sampleCount, fidelity, classifyAccuracy,
                reviewRate, agentClosureRate, costPerDoc, p95Ms,
                baseline == null ? null : baseline.id());

        if (baseline != null && baseline.fidelity() != null
                && fidelity < baseline.fidelity() - TOLERANCE) {
            throw new EvalRunException(String.format(
                    "回归阻断：本次保真度 %.4f 低于基线 %.4f（容差 %.2f）",
                    fidelity, baseline.fidelity(), TOLERANCE));
        }

        return new EvalRun(
                runId, promptVersion, model, sampleCount, fidelity, classifyAccuracy,
                reviewRate, agentClosureRate, costPerDoc, p95Ms,
                baseline == null ? null : baseline.id());
    }

    private List<EvalSample> loadSamples(boolean holdoutOnly) {
        String sql = "SELECT id, doc_id, gold_payload, gold_category_id FROM eval_dataset";
        if (holdoutOnly) {
            sql += " WHERE is_holdout = 1";
        } else {
            // 冻结保留集不参与常规调参跑批，仅在 holdoutOnly 评估中使用
            sql += " WHERE COALESCE(frozen, 0) = 0";
        }
        sql += " ORDER BY id";
        return jdbcTemplate.query(sql, (rs, rowNum) -> new EvalSample(
                rs.getObject("id", Long.class),
                rs.getObject("doc_id", Long.class),
                rs.getString("gold_payload"),
                rs.getObject("gold_category_id", Long.class)));
    }

    private Candidate loadLatestCandidate(Long docId) {
        if (docId == null) {
            return null;
        }
        List<Candidate> candidates = jdbcTemplate.query(
                "SELECT id, payload, category_id FROM data_record "
                        + "WHERE document_id = ? ORDER BY id DESC LIMIT 1",
                (rs, rowNum) -> new Candidate(
                        rs.getObject("id", Long.class),
                        rs.getString("payload"),
                        rs.getObject("category_id", Long.class)),
                docId);
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private boolean hasReviewRow(EvalSample sample, Candidate candidate) {
        Integer count;
        if (candidate != null && candidate.id() != null) {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM review_queue "
                            + "WHERE document_id = ? OR data_record_id = ?",
                    Integer.class, sample.docId(), candidate.id());
        } else {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM review_queue WHERE document_id = ?",
                    Integer.class, sample.docId());
        }
        return count != null && count > 0;
    }

    private boolean hasSuccessAgentRun(Long docId) {
        if (docId == null) {
            return false;
        }
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent_run ar JOIN process_task pt ON ar.task_id = pt.id "
                        + "WHERE pt.document_id = ? AND ar.status = 'SUCCESS'",
                Integer.class, docId);
        return count != null && count > 0;
    }

    private void collectAgentRunStats(Long docId, List<Double> costs, List<Integer> durationsMs) {
        if (docId == null) {
            return;
        }
        jdbcTemplate.query(
                "SELECT ar.total_cost, ar.started_at, ar.finished_at "
                        + "FROM agent_run ar JOIN process_task pt ON ar.task_id = pt.id "
                        + "WHERE pt.document_id = ?",
                rs -> {
                    if (rs.getBigDecimal("total_cost") != null) {
                        costs.add(rs.getBigDecimal("total_cost").doubleValue());
                    }
                    Timestamp startedAt = rs.getTimestamp("started_at");
                    Timestamp finishedAt = rs.getTimestamp("finished_at");
                    if (startedAt != null && finishedAt != null) {
                        durationsMs.add((int) (finishedAt.getTime() - startedAt.getTime()));
                    }
                },
                docId);
    }

    private int percentile95(List<Integer> values) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Integer> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int index = (int) Math.ceil(0.95 * sorted.size()) - 1;
        if (index < 0) {
            index = 0;
        }
        if (index >= sorted.size()) {
            index = sorted.size() - 1;
        }
        return sorted.get(index);
    }

    private Baseline loadLatestBaseline() {
        List<Baseline> rows = jdbcTemplate.query(
                "SELECT id, fidelity FROM eval_run ORDER BY id DESC LIMIT 1",
                (rs, rowNum) -> new Baseline(
                        rs.getObject("id", Long.class),
                        rs.getBigDecimal("fidelity") == null
                                ? null
                                : rs.getBigDecimal("fidelity").doubleValue()));
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Long insertEvalRun(
            String promptVersion,
            String model,
            int datasetSize,
            double fidelity,
            double classifyAccuracy,
            double reviewRate,
            double agentClosureRate,
            double costPerDoc,
            int p95Ms,
            Long baselineRunId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO eval_run (prompt_version, model, dataset_size, fidelity, "
                            + "classify_accuracy, review_rate, agent_closure_rate, cost_per_doc, "
                            + "p95_ms, baseline_run_id, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, promptVersion);
            ps.setString(2, model);
            ps.setInt(3, datasetSize);
            ps.setDouble(4, fidelity);
            ps.setDouble(5, classifyAccuracy);
            ps.setDouble(6, reviewRate);
            ps.setDouble(7, agentClosureRate);
            ps.setDouble(8, costPerDoc);
            ps.setInt(9, p95Ms);
            if (baselineRunId == null) {
                ps.setNull(10, Types.BIGINT);
            } else {
                ps.setLong(10, baselineRunId);
            }
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? null : key.longValue();
    }

    public record EvalRun(
            Long id,
            String promptVersion,
            String model,
            int datasetSize,
            double fidelity,
            double classifyAccuracy,
            double reviewRate,
            double agentClosureRate,
            double costPerDoc,
            int p95Ms,
            Long baselineRunId) {
    }

    private record EvalSample(
            Long id, Long docId, String goldPayload, Long goldCategoryId) {
    }

    private record Candidate(Long id, String payload, Long categoryId) {
    }

    private record Baseline(Long id, Double fidelity) {
    }
}
