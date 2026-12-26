package com.worknexus.api.assistant;

import com.worknexus.api.auth.RbacService;
import com.worknexus.common.TraceContext;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.rbac.DeptNode;
import com.worknexus.domain.rbac.OrgTree;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.infra.storage.StorageService;
import com.worknexus.infra.vector.VectorStoreService;
import com.worknexus.pipeline.AuditService;
import com.worknexus.pipeline.PipelineOrchestrator;
import com.worknexus.pipeline.ReviewService;
import com.worknexus.pipeline.agent.AgentTool;
import com.worknexus.pipeline.agent.ModelGateway;
import com.worknexus.pipeline.agent.ToolRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 智能体助手服务：会话、资料检索（带权限过滤）、提交处理、结果确认与轨迹查询。
 */
@Service
public class AssistantService {

    private static final String DEFAULT_TITLE = "新会话";
    private static final int TITLE_MAX_LENGTH = 120;
    private static final int TITLE_FROM_QUESTION_LENGTH = 24;
    private static final int TITLE_FROM_FILE_LENGTH = 20;
    private static final int MESSAGE_MAX_LENGTH = 2000;
    private static final int TEXT_MAX_LENGTH = 10000;
    private static final int SUBMIT_EXCERPT_LENGTH = 60;
    private static final int FILE_NAME_MAX_LENGTH = 256;
    private static final int MAX_CITATIONS = 5;
    private static final int VECTOR_LIMIT = 8;
    private static final int LEXICAL_LIMIT = 20;
    private static final int PENDING_LIMIT = 20;
    private static final String ROLE_USER = "USER";
    private static final String ROLE_ASSISTANT = "ASSISTANT";
    private static final String KIND_TEXT = "TEXT";
    private static final String KIND_FILE = "FILE";
    private static final String KIND_RESULT = "RESULT";
    private static final String STATUS_PENDING_CONFIRM = "PENDING_CONFIRM";
    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final String STATUS_REVISED = "REVISED";
    private static final String STATUS_REJECTED = "REJECTED";
    private static final String STATUS_FAILED = "FAILED";
    private static final String TASK_DONE = "DONE";
    private static final String TASK_MANUAL_REVIEW = "MANUAL_REVIEW";
    private static final String REVIEW_PENDING = "PENDING";
    private static final String REVIEW_APPROVED = "APPROVED";
    private static final String AUDIT_TARGET_TYPE = "ASSISTANT_RESULT";
    private static final String AUDIT_SCOPE_SELF = "SELF";
    private static final String NO_RESULT_REPLY =
            "暂时没有找到你有权限查看的相关资料。你可以直接上传文件或粘贴数据让我处理，或换一个关键词再问。";
    private static final String RESULT_COLUMNS =
            "id, session_id, task_id, document_id, data_record_id, trace_id, file_name, status, "
                    + "task_status, category_id, category_name, confidence, summary, review_id, "
                    + "final_category_id, eval_dataset_id, created_at";
    private static final String MESSAGE_COLUMNS =
            "m.id, m.role, m.kind, m.content, m.result_id, m.trace_id, m.citations, m.created_at";

    private final JdbcTemplate jdbcTemplate;
    private final ImportService importService;
    private final PipelineOrchestrator pipelineOrchestrator;
    private final ReviewService reviewService;
    private final VectorStoreService vectorStoreService;
    private final StorageService storageService;
    private final ToolRegistry toolRegistry;
    private final RbacService rbacService;
    private final ModelGateway modelGateway;
    private final AuditService auditService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AssistantService(
            JdbcTemplate jdbcTemplate,
            ImportService importService,
            PipelineOrchestrator pipelineOrchestrator,
            ReviewService reviewService,
            VectorStoreService vectorStoreService,
            StorageService storageService,
            ToolRegistry toolRegistry,
            RbacService rbacService,
            ModelGateway modelGateway,
            AuditService auditService) {
        this.jdbcTemplate = jdbcTemplate;
        this.importService = importService;
        this.pipelineOrchestrator = pipelineOrchestrator;
        this.reviewService = reviewService;
        this.vectorStoreService = vectorStoreService;
        this.storageService = storageService;
        this.toolRegistry = toolRegistry;
        this.rbacService = rbacService;
        this.modelGateway = modelGateway;
        this.auditService = auditService;
    }

    // ---------------------------------------------------------------- sessions

    public CreatedSession createSession(Long userId, CreateSessionRequest request) {
        String rawTitle = request == null ? null : request.title();
        String title = normalizeSessionTitle(rawTitle);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO assistant_session (user_id, title, trace_id, "
                            + "created_at, updated_at) VALUES (?, ?, NULL, NOW(), NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setString(2, title);
            return ps;
        }, keyHolder);
        Long id = requireKey(keyHolder);
        List<LocalDateTime> created = jdbcTemplate.query(
                "SELECT created_at FROM assistant_session WHERE id = ? AND user_id = ?",
                (rs, rowNum) -> toLocalDateTime(rs.getTimestamp("created_at")),
                id, userId);
        return new CreatedSession(id, title, created.isEmpty() ? null : created.get(0));
    }

    public List<SessionSummary> listSessions(Long userId) {
        return jdbcTemplate.query(
                "SELECT s.id, s.title, s.created_at, s.updated_at, "
                        + "(SELECT COUNT(*) FROM assistant_message m "
                        + "WHERE m.session_id = s.id) AS message_count "
                        + "FROM assistant_session s WHERE s.user_id = ? "
                        + "ORDER BY s.id DESC",
                (rs, rowNum) -> new SessionSummary(
                        rs.getLong("id"),
                        rs.getString("title"),
                        toLocalDateTime(rs.getTimestamp("created_at")),
                        toLocalDateTime(rs.getTimestamp("updated_at")),
                        rs.getLong("message_count")),
                userId);
    }

    public SessionDetail getSession(Long userId, Long sessionId) {
        SessionRow session = requireOwnedSession(userId, sessionId);
        List<MessageItem> messages = jdbcTemplate.query(
                "SELECT " + MESSAGE_COLUMNS
                        + " FROM assistant_message m "
                        + "JOIN assistant_session s ON s.id = m.session_id "
                        + "WHERE m.session_id = ? AND s.user_id = ? ORDER BY m.id ASC",
                (rs, rowNum) -> mapMessage(rs),
                sessionId, userId);
        List<ResultItem> results = jdbcTemplate.query(
                "SELECT " + RESULT_COLUMNS + " FROM assistant_result "
                        + "WHERE session_id = ? AND user_id = ? ORDER BY id ASC",
                (rs, rowNum) -> mapResult(rs),
                sessionId, userId);
        return new SessionDetail(
                session.id(),
                session.title(),
                session.createdAt(),
                session.updatedAt(),
                messages,
                results);
    }

    // ------------------------------------------------------------------- ask

    @Transactional
    public AskResponse ask(Long userId, Long sessionId, String content) {
        SessionRow session = requireOwnedSession(userId, sessionId);
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("提问内容不能为空");
        }
        if (content.length() > MESSAGE_MAX_LENGTH) {
            throw new IllegalArgumentException("提问内容长度不能超过 2000 个字符");
        }
        String query = content.trim();
        RetrievalResult retrieval = retrieve(userId, query);
        String traceId = session.traceId() == null || session.traceId().isBlank()
                ? newTraceId()
                : session.traceId();
        String title = DEFAULT_TITLE.equals(session.title())
                ? truncate(content, TITLE_FROM_QUESTION_LENGTH)
                : session.title();
        jdbcTemplate.update(
                "UPDATE assistant_session SET title = ?, trace_id = ?, "
                        + "updated_at = NOW() WHERE id = ? AND user_id = ?",
                title, traceId, sessionId, userId);
        Long userMessageId = insertMessage(
                sessionId, ROLE_USER, KIND_TEXT, content, null, traceId, null);
        String citationsJson = objectMapper.writeValueAsString(retrieval.citations());
        Long replyMessageId = insertMessage(
                sessionId, ROLE_ASSISTANT, KIND_TEXT, retrieval.reply(), null, traceId, citationsJson);
        List<MessageItem> messages = loadMessagesByIds(userId, sessionId, userMessageId, replyMessageId);
        return new AskResponse(messages, retrieval.citations(), retrieval.filteredOut());
    }

    // ------------------------------------------------------------------- rag

    public RagResponse ragAsk(Long userId, String question) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("提问内容不能为空");
        }
        String query = question.trim();
        if (query.length() > MESSAGE_MAX_LENGTH) {
            throw new IllegalArgumentException("提问内容长度不能超过 2000 个字符");
        }
        RetrievalResult retrieval = retrieve(userId, query);
        List<String> contexts = new ArrayList<>();
        for (Citation citation : retrieval.citations()) {
            contexts.add("《" + (citation.title() == null ? "" : citation.title())
                    + "》（类型：" + (citation.docType() == null ? "" : citation.docType())
                    + "，来源：" + (citation.source() == null ? "" : citation.source()) + "）");
        }
        ModelGateway.RagAnswer ragAnswer =
                modelGateway.answerWithCitations(query, contexts);
        String answer = ragAnswer == null || ragAnswer.answer() == null
                || ragAnswer.answer().isBlank()
                ? retrieval.reply()
                : ragAnswer.answer();
        String traceId = TraceContext.current();
        if (traceId == null || traceId.isBlank()) {
            traceId = newTraceId();
        }
        auditService.record(
                userId,
                "ASSISTANT_RAG_ASK",
                "ASSISTANT_RAG",
                userId,
                AUDIT_SCOPE_SELF,
                truncate(query, 120),
                null);
        return new RagResponse(answer, retrieval.citations(), retrieval.filteredOut(), traceId);
    }

    private RetrievalResult retrieve(Long userId, String query) {
        Map<Long, Candidate> merged = new LinkedHashMap<>();
        for (VectorStoreService.Match match : vectorStoreService.search(query, VECTOR_LIMIT)) {
            Object rawId = match.payload() == null ? null : match.payload().get("documentId");
            Long documentId = toLong(rawId);
            if (documentId == null) {
                continue;
            }
            Candidate existing = merged.get(documentId);
            if (existing == null || match.score() > existing.score()) {
                merged.put(documentId, new Candidate(documentId, match.score(), "VECTOR"));
            }
        }
        List<LexicalRow> lexicalRows = jdbcTemplate.query(
                "SELECT id, title, doc_type FROM document "
                        + "WHERE title LIKE CONCAT('%',?,'%') OR doc_type LIKE CONCAT('%',?,'%') "
                        + "OR CAST(id AS CHAR) = ? ORDER BY id DESC LIMIT " + LEXICAL_LIMIT,
                (rs, rowNum) -> new LexicalRow(
                        rs.getLong("id"), rs.getString("title"), rs.getString("doc_type")),
                query, query, query);
        for (LexicalRow row : lexicalRows) {
            Candidate existing = merged.get(row.id());
            if (existing == null || 0.5d > existing.score()) {
                merged.put(row.id(), new Candidate(row.id(), 0.5d, "LEXICAL"));
            }
        }
        List<Candidate> ordered = new ArrayList<>(merged.values());
        ordered.sort((left, right) -> Double.compare(right.score(), left.score()));

        ViewerInfo viewer = loadViewer(userId);
        List<Citation> citations = new ArrayList<>();
        int filteredOut = 0;
        for (Candidate candidate : ordered) {
            if (citations.size() >= MAX_CITATIONS) {
                break;
            }
            DocMeta meta = findDocMeta(candidate.documentId());
            if (meta == null || !canView(viewer, meta)) {
                filteredOut++;
                continue;
            }
            citations.add(new Citation(
                    meta.id(), meta.title(), meta.docType(), candidate.score(), candidate.source()));
        }
        return new RetrievalResult(buildReply(citations), citations, filteredOut);
    }

    private ViewerInfo loadViewer(Long userId) {
        boolean top = false;
        RbacService.UserAccess access = rbacService.loadAccess(userId);
        if (access != null) {
            top = RbacService.TIER_TOP.equals(access.tier());
        }
        List<Long> deptRows = jdbcTemplate.query(
                "SELECT dept_id FROM `user` WHERE id = ?",
                (rs, rowNum) -> rs.getObject("dept_id", Long.class),
                userId);
        Long deptId = deptRows.isEmpty() ? null : deptRows.get(0);
        List<DeptNode> nodes = jdbcTemplate.query(
                "SELECT id, parent_id, name FROM dept",
                (rs, rowNum) -> new DeptNode(
                        rs.getObject("id", Long.class),
                        rs.getObject("parent_id", Long.class),
                        rs.getString("name")));
        Set<Long> subtree = new OrgTree(nodes).subtreeIds(deptId);
        return new ViewerInfo(userId, top, deptId, subtree);
    }

    private DocMeta findDocMeta(Long documentId) {
        List<DocMeta> rows = jdbcTemplate.query(
                "SELECT d.id, d.title, d.doc_type, d.biz_dept_id, fa.uploader_id "
                        + "FROM document d LEFT JOIN file_asset fa ON fa.id = d.file_asset_id "
                        + "WHERE d.id = ?",
                (rs, rowNum) -> new DocMeta(
                        rs.getLong("id"),
                        rs.getString("title"),
                        rs.getString("doc_type"),
                        rs.getObject("biz_dept_id", Long.class),
                        rs.getObject("uploader_id", Long.class)),
                documentId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean canView(ViewerInfo viewer, DocMeta meta) {
        if (viewer.top()) {
            return true;
        }
        if (meta.uploaderId() != null && meta.uploaderId().equals(viewer.userId())) {
            return true;
        }
        Integer aclCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document_acl WHERE document_id = ? AND user_id = ? "
                        + "AND status = 'ACTIVE' AND (expires_at IS NULL OR expires_at > NOW())",
                Integer.class,
                meta.id(), viewer.userId());
        if (aclCount != null && aclCount > 0) {
            return true;
        }
        return viewer.deptId() != null
                && meta.bizDeptId() != null
                && viewer.subtree().contains(meta.bizDeptId());
    }

    private static String buildReply(List<Citation> citations) {
        if (citations.isEmpty()) {
            return NO_RESULT_REPLY;
        }
        StringBuilder reply = new StringBuilder();
        reply.append("为你找到 ").append(citations.size()).append(" 条你有权限查看的相关资料：");
        for (int i = 0; i < citations.size(); i++) {
            Citation citation = citations.get(i);
            reply.append('\n').append(i + 1).append(". 《").append(citation.title())
                    .append("》（类型：").append(citation.docType() == null ? "" : citation.docType())
                    .append("）");
        }
        return reply.toString();
    }

    // ---------------------------------------------------------------- submit

    public Map<String, Object> submit(Long userId, Long sessionId, SubmitRequest request) {
        SessionRow session = requireOwnedSession(userId, sessionId);
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        boolean useFile = request.fileAssetId() != null;
        String rawText = request.text();
        if (!useFile) {
            if (rawText == null || rawText.isBlank()) {
                throw new IllegalArgumentException("fileAssetId 与 text 至少提供一个");
            }
            if (rawText.length() > TEXT_MAX_LENGTH) {
                throw new IllegalArgumentException("text 长度不能超过 10000 个字符");
            }
        }
        String traceId = session.traceId() == null || session.traceId().isBlank()
                ? newTraceId()
                : session.traceId();
        String requestedFileName = request.fileName() == null || request.fileName().isBlank()
                ? null
                : request.fileName().trim();

        ImportRequest importRequest = new ImportRequest();
        String fileName;
        if (useFile) {
            FileAssetRow asset = requireOwnedFileAsset(userId, request.fileAssetId());
            fileName = requestedFileName != null ? requestedFileName : asset.fileName();
            String payloadJson = request.payloadJson() != null && !request.payloadJson().isBlank()
                    ? request.payloadJson()
                    : defaultFilePayload(asset.fileName());
            importRequest.setFileAssetId(asset.id());
            importRequest.setWorkspaceId(asset.workspaceId() == null ? 1L : asset.workspaceId());
            importRequest.setOperatorId(userId);
            importRequest.setFileName(requestedFileName);
            importRequest.setSourceType(SourceType.UPLOAD_DOC);
            importRequest.setImportMode(PipelineCode.FULL_PIPELINE);
            importRequest.setPayloadJson(payloadJson);
            importRequest.setTraceId(traceId);
        } else {
            byte[] bytes = rawText.getBytes(StandardCharsets.UTF_8);
            String objectKey = "assistant/" + userId + "/"
                    + UUID.randomUUID().toString().replace("-", "") + ".txt";
            String generatedName = "assistant-note-"
                    + System.currentTimeMillis() + ".txt";
            storageService.put(objectKey, bytes, "text/plain");
            Long fileAssetId = insertTextFileAsset(userId, generatedName, bytes.length, objectKey);
            fileName = requestedFileName != null ? requestedFileName : generatedName;
            String payloadJson = request.payloadJson() != null && !request.payloadJson().isBlank()
                    ? request.payloadJson()
                    : defaultTextPayload(rawText);
            importRequest.setFileAssetId(fileAssetId);
            importRequest.setWorkspaceId(1L);
            importRequest.setOperatorId(userId);
            importRequest.setFileName(requestedFileName);
            importRequest.setSourceType(SourceType.UPLOAD_DOC);
            importRequest.setImportMode(PipelineCode.FULL_PIPELINE);
            importRequest.setPayloadJson(payloadJson);
            importRequest.setTraceId(traceId);
        }
        fileName = truncate(fileName == null ? "" : fileName, FILE_NAME_MAX_LENGTH);

        ImportResult imported = importService.importDocument(importRequest);
        Long documentId = imported.getDocumentId();
        Long dataRecordId = imported.getDataRecordId();
        Long taskId = pipelineOrchestrator.runFullPipeline(dataRecordId, traceId);

        String taskStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId);

        Long categoryId = null;
        BigDecimal confidence = null;
        List<DataRecordMeta> dataRecords = jdbcTemplate.query(
                "SELECT category_id, confidence FROM data_record WHERE id = ?",
                (rs, rowNum) -> new DataRecordMeta(
                        rs.getObject("category_id", Long.class),
                        rs.getBigDecimal("confidence")),
                dataRecordId);
        if (!dataRecords.isEmpty()) {
            categoryId = dataRecords.get(0).categoryId();
            confidence = dataRecords.get(0).confidence();
        }
        String categoryName = null;
        if (categoryId != null) {
            List<String> names = jdbcTemplate.query(
                    "SELECT name FROM category WHERE id = ?",
                    (rs, rowNum) -> rs.getString("name"),
                    categoryId);
            categoryName = names.isEmpty() ? null : names.get(0);
        }
        List<Long> pendingReviewIds = jdbcTemplate.queryForList(
                "SELECT id FROM review_queue WHERE data_record_id = ? AND status = 'PENDING' "
                        + "ORDER BY id DESC LIMIT 1",
                Long.class,
                dataRecordId);
        Long reviewId = pendingReviewIds.isEmpty() ? null : pendingReviewIds.get(0);
        String status = TASK_DONE.equals(taskStatus) || TASK_MANUAL_REVIEW.equals(taskStatus)
                ? STATUS_PENDING_CONFIRM
                : STATUS_FAILED;
        String summary = buildSummary(fileName, taskStatus, categoryId, categoryName, confidence);
        Long resultId = insertResult(
                sessionId, userId, taskId, documentId, dataRecordId, traceId, fileName, status,
                taskStatus, categoryId, categoryName, confidence, summary, reviewId);

        String title = session.title();
        if (DEFAULT_TITLE.equals(title) && countMessages(userId, sessionId) == 0) {
            title = "处理：" + truncate(fileName, TITLE_FROM_FILE_LENGTH);
        }
        jdbcTemplate.update(
                "UPDATE assistant_session SET title = ?, trace_id = ?, "
                        + "updated_at = NOW() WHERE id = ? AND user_id = ?",
                title, traceId, sessionId, userId);
        String userContent = useFile
                ? "上传文件：" + fileName
                : "提交文本：" + truncate(rawText, SUBMIT_EXCERPT_LENGTH);
        insertMessage(sessionId, ROLE_USER, KIND_FILE, userContent, null, traceId, null);
        insertMessage(sessionId, ROLE_ASSISTANT, KIND_RESULT, summary, resultId, traceId, null);
        writeAudit(userId, "ASSISTANT_SUBMIT", resultId, traceId);

        ResultItem item = requireOwnedResult(userId, resultId);
        Map<String, Object> body = resultMap(item);
        body.put("steps", loadSteps(taskId));
        return body;
    }

    private FileAssetRow requireOwnedFileAsset(Long userId, Long fileAssetId) {
        List<FileAssetRow> rows = jdbcTemplate.query(
                "SELECT id, workspace_id, uploader_id, file_name, mime, size_bytes, object_key "
                        + "FROM file_asset WHERE id = ?",
                (rs, rowNum) -> new FileAssetRow(
                        rs.getLong("id"),
                        rs.getObject("workspace_id", Long.class),
                        rs.getObject("uploader_id", Long.class),
                        rs.getString("file_name"),
                        rs.getString("mime"),
                        rs.getObject("size_bytes", Long.class),
                        rs.getString("object_key")),
                fileAssetId);
        if (rows.isEmpty()) {
            throw new AssistantException("文件不存在或无权访问");
        }
        FileAssetRow asset = rows.get(0);
        if (!isTop(userId) && (asset.uploaderId() == null || !asset.uploaderId().equals(userId))) {
            throw new AssistantException("文件不存在或无权访问");
        }
        return asset;
    }

    private Long insertTextFileAsset(
            Long userId, String fileName, long sizeBytes, String objectKey) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO file_asset (workspace_id, uploader_id, file_name, mime, size_bytes, "
                            + "import_mode, object_key, created_at) "
                            + "VALUES (1, ?, ?, 'text/plain', ?, 'FULL_PIPELINE', ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setString(2, fileName);
            ps.setLong(3, sizeBytes);
            ps.setString(4, objectKey);
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    private String defaultFilePayload(String assetFileName) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("doc_type", "file");
        payload.put("fileName", assetFileName);
        return objectMapper.writeValueAsString(payload);
    }

    private String defaultTextPayload(String text) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("doc_type", "text");
        payload.put("content", text);
        return objectMapper.writeValueAsString(payload);
    }

    private Long insertResult(
            Long sessionId,
            Long userId,
            Long taskId,
            Long documentId,
            Long dataRecordId,
            String traceId,
            String fileName,
            String status,
            String taskStatus,
            Long categoryId,
            String categoryName,
            BigDecimal confidence,
            String summary,
            Long reviewId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO assistant_result (session_id, user_id, task_id, "
                            + "document_id, data_record_id, trace_id, file_name, status, task_status, "
                            + "category_id, category_name, confidence, summary, review_id, "
                            + "created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, sessionId);
            ps.setLong(2, userId);
            setNullableLong(ps, 3, taskId);
            setNullableLong(ps, 4, documentId);
            setNullableLong(ps, 5, dataRecordId);
            ps.setString(6, traceId);
            ps.setString(7, fileName);
            ps.setString(8, status);
            ps.setString(9, taskStatus);
            setNullableLong(ps, 10, categoryId);
            ps.setString(11, categoryName);
            if (confidence == null) {
                ps.setNull(12, Types.DECIMAL);
            } else {
                ps.setBigDecimal(12, confidence);
            }
            ps.setString(13, summary);
            setNullableLong(ps, 14, reviewId);
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    private static String buildSummary(
            String fileName,
            String taskStatus,
            Long categoryId,
            String categoryName,
            BigDecimal confidence) {
        double value = confidence == null ? 0.0 : confidence.doubleValue();
        String confidenceText = String.format(Locale.ROOT, "%.2f", value);
        if (TASK_DONE.equals(taskStatus)) {
            if (categoryId != null) {
                return "已处理《" + fileName + "》，分类为「"
                        + (categoryName == null ? "" : categoryName)
                        + "」（置信度 " + confidenceText + "）。请确认是否采纳。";
            }
            return "已处理《" + fileName + "》，暂未匹配到分类（置信度 " + confidenceText
                    + "），可以采纳、改判分类或驳回。";
        }
        if (TASK_MANUAL_REVIEW.equals(taskStatus)) {
            return "《" + fileName + "》在自动处理中被转人工确认（原因见步骤轨迹），"
                    + "请查看步骤后选择改判或驳回。";
        }
        return "《" + fileName + "》处理失败，请查看步骤轨迹中的错误信息。";
    }

    // -------------------------------------------------------------- confirm

    @Transactional
    public AcceptResult accept(Long userId, Long resultId) {
        ResultItem result = requirePendingResult(userId, resultId);
        String reviewStatus = null;
        if (result.reviewId() != null) {
            String status = findReviewStatus(result.reviewId());
            if (REVIEW_PENDING.equals(status)) {
                reviewService.approveAgent(result.reviewId());
                reviewStatus = REVIEW_APPROVED;
            }
        }
        jdbcTemplate.update(
                "UPDATE assistant_result SET status = ?, updated_at = NOW() "
                        + "WHERE id = ? AND user_id = ?",
                STATUS_CONFIRMED, resultId, userId);
        writeAudit(userId, "ASSISTANT_ACCEPT", resultId, result.traceId());
        touchSession(result.sessionId(), userId);
        insertMessage(result.sessionId(), ROLE_ASSISTANT, KIND_TEXT,
                "已采纳本次处理结果。", resultId, result.traceId(), null);
        return new AcceptResult(resultId, STATUS_CONFIRMED, reviewStatus);
    }

    @Transactional
    public ReviseResult revise(Long userId, Long resultId, ReviseRequest request) {
        ResultItem result = requirePendingResult(userId, resultId);
        ReviseRequest effective = request == null
                ? new ReviseRequest(null, null, null, null)
                : request;
        CategoryRef category = resolveCategory(
                effective.correctedCategoryId(), effective.correctedCategoryName());
        Long reviewId;
        if (result.reviewId() != null) {
            String status = findReviewStatus(result.reviewId());
            if (!REVIEW_PENDING.equals(status)) {
                throw new AssistantConflictException("复核单已处理");
            }
            reviewId = result.reviewId();
        } else {
            reviewId = insertReview(
                    result.documentId(), result.dataRecordId(), "ASSISTANT_REVISE");
        }
        String humanPayload = effective.humanPayload() == null || effective.humanPayload().isBlank()
                ? defaultRevisePayload(category.id())
                : effective.humanPayload();
        ReviewService.SubmitResult submitResult = reviewService.submit(
                reviewId, humanPayload, category.id(), effective.ruleExpr());
        Long evalDatasetId = submitResult.evalDatasetId();
        jdbcTemplate.update(
                "UPDATE assistant_result SET status = ?, final_category_id = ?, "
                        + "eval_dataset_id = ?, review_id = ?, updated_at = NOW() "
                        + "WHERE id = ? AND user_id = ?",
                STATUS_REVISED, category.id(), evalDatasetId, reviewId, resultId, userId);
        writeAudit(userId, "ASSISTANT_REVISE", resultId, result.traceId());
        touchSession(result.sessionId(), userId);
        insertMessage(result.sessionId(), ROLE_ASSISTANT, KIND_TEXT,
                "已按改判分类「" + category.name() + "」回流到评测集。",
                resultId, result.traceId(), null);
        return new ReviseResult(
                resultId, STATUS_REVISED, evalDatasetId, category.id(), reviewId);
    }

    @Transactional
    public RejectResult reject(Long userId, Long resultId, String reason) {
        ResultItem result = requirePendingResult(userId, resultId);
        Long reviewId;
        if (result.reviewId() != null) {
            String status = findReviewStatus(result.reviewId());
            if (!REVIEW_PENDING.equals(status)) {
                throw new AssistantConflictException("复核单已处理");
            }
            reviewId = result.reviewId();
        } else {
            reviewId = insertReview(
                    result.documentId(), result.dataRecordId(), "ASSISTANT_REJECT");
        }
        reviewService.reject(reviewId, reason);
        jdbcTemplate.update(
                "UPDATE assistant_result SET status = ?, review_id = ?, "
                        + "updated_at = NOW() WHERE id = ? AND user_id = ?",
                STATUS_REJECTED, reviewId, resultId, userId);
        writeAudit(userId, "ASSISTANT_REJECT", resultId, result.traceId());
        touchSession(result.sessionId(), userId);
        insertMessage(result.sessionId(), ROLE_ASSISTANT, KIND_TEXT,
                "已驳回本次处理结果。", resultId, result.traceId(), null);
        return new RejectResult(resultId, STATUS_REJECTED, reviewId);
    }

    private ResultItem requirePendingResult(Long userId, Long resultId) {
        ResultItem result = requireOwnedResult(userId, resultId);
        if (!STATUS_PENDING_CONFIRM.equals(result.status())) {
            throw new AssistantConflictException("处理结果已确认或状态不可确认");
        }
        return result;
    }

    private CategoryRef resolveCategory(Long correctedCategoryId, String correctedCategoryName) {
        if (correctedCategoryId != null) {
            List<CategoryRef> rows = jdbcTemplate.query(
                    "SELECT id, name FROM category WHERE id = ?",
                    (rs, rowNum) -> new CategoryRef(rs.getLong("id"), rs.getString("name")),
                    correctedCategoryId);
            if (rows.isEmpty()) {
                throw new IllegalArgumentException("分类不存在: " + correctedCategoryId);
            }
            return rows.get(0);
        }
        if (correctedCategoryName != null && !correctedCategoryName.isBlank()) {
            String name = correctedCategoryName.trim();
            if (name.length() > 64) {
                throw new IllegalArgumentException("correctedCategoryName 长度不能超过 64 个字符");
            }
            List<CategoryRef> existing = jdbcTemplate.query(
                    "SELECT id, name FROM category WHERE name = ? ORDER BY id LIMIT 1",
                    (rs, rowNum) -> new CategoryRef(rs.getLong("id"), rs.getString("name")),
                    name);
            if (!existing.isEmpty()) {
                return existing.get(0);
            }
            KeyHolder keyHolder = new GeneratedKeyHolder();
            jdbcTemplate.update(connection -> {
                PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO category (parent_id, name, sort, auto_classify) "
                                + "VALUES (NULL, ?, 100, 0)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, name);
                return ps;
            }, keyHolder);
            return new CategoryRef(requireKey(keyHolder), name);
        }
        throw new IllegalArgumentException("correctedCategoryId 与 correctedCategoryName 至少提供一个");
    }

    private Long insertReview(Long documentId, Long dataRecordId, String reason) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO review_queue (document_id, data_record_id, reason, status, "
                            + "created_at) VALUES (?, ?, ?, 'PENDING', NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            setNullableLong(ps, 1, documentId);
            setNullableLong(ps, 2, dataRecordId);
            ps.setString(3, reason);
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    private String defaultRevisePayload(Long categoryId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("assistant", "revised");
        payload.put("correctedCategoryId", categoryId);
        return objectMapper.writeValueAsString(payload);
    }

    private String findReviewStatus(Long reviewId) {
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT status FROM review_queue WHERE id = ?", String.class, reviewId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void touchSession(Long sessionId, Long userId) {
        jdbcTemplate.update(
                "UPDATE assistant_session SET updated_at = NOW() "
                        + "WHERE id = ? AND user_id = ?",
                sessionId, userId);
    }

    // ---------------------------------------------------------------- queries

    public Map<String, Object> getResultDetail(Long userId, Long resultId) {
        ResultItem result = requireOwnedResult(userId, resultId);
        List<StepItem> steps = loadSteps(result.taskId());
        List<AgentStepItem> agentSteps = loadAgentSteps(result.taskId());
        String reviewStatus = result.reviewId() == null
                ? null
                : findReviewStatus(result.reviewId());
        Map<String, Object> body = resultMap(result);
        body.put("steps", steps);
        body.put("agentSteps", agentSteps);
        body.put("reviewStatus", reviewStatus);
        return body;
    }

    public ResultSteps getResultSteps(Long userId, Long resultId) {
        ResultItem result = requireOwnedResult(userId, resultId);
        List<StepItem> steps = loadSteps(result.taskId());
        List<AgentStepItem> agentSteps = loadAgentSteps(result.taskId());
        List<String> snapshots = new ArrayList<>();
        for (StepItem step : steps) {
            if (step.snapshotKey() != null && !step.snapshotKey().isBlank()) {
                snapshots.add(step.stepName());
            }
        }
        return new ResultSteps(
                result.resultId(),
                result.taskId(),
                result.traceId(),
                result.taskStatus(),
                steps,
                agentSteps,
                snapshots);
    }

    public List<ResultItem> listPendingResults(Long userId) {
        return jdbcTemplate.query(
                "SELECT " + RESULT_COLUMNS + " FROM assistant_result "
                        + "WHERE user_id = ? AND status = ? ORDER BY id DESC LIMIT " + PENDING_LIMIT,
                (rs, rowNum) -> mapResult(rs),
                userId, STATUS_PENDING_CONFIRM);
    }

    public List<CategoryItem> listCategories() {
        return jdbcTemplate.query(
                "SELECT id, name FROM category ORDER BY id",
                (rs, rowNum) -> new CategoryItem(rs.getLong("id"), rs.getString("name")));
    }

    public ToolList listTools() {
        List<ToolItem> items = new ArrayList<>();
        for (String name : toolRegistry.names()) {
            AgentTool tool = toolRegistry.get(name);
            if (tool != null) {
                items.add(new ToolItem(tool.name(), tool.description()));
            }
        }
        return new ToolList(items.size(), items);
    }

    private List<StepItem> loadSteps(Long taskId) {
        if (taskId == null) {
            return List.of();
        }
        return jdbcTemplate.query(
                "SELECT step_name, status, duration_ms, snapshot_key, err_msg, created_at "
                        + "FROM task_step WHERE task_id = ? ORDER BY id ASC",
                (rs, rowNum) -> new StepItem(
                        rs.getString("step_name"),
                        rs.getString("status"),
                        rs.getObject("duration_ms", Integer.class),
                        rs.getString("snapshot_key"),
                        rs.getString("err_msg"),
                        toLocalDateTime(rs.getTimestamp("created_at"))),
                taskId);
    }

    private List<AgentStepItem> loadAgentSteps(Long taskId) {
        if (taskId == null) {
            return List.of();
        }
        return jdbcTemplate.query(
                "SELECT ar.id AS run_id, ar.status AS run_status, ar.trigger_reason, "
                        + "ast.seq, ast.tool_name, ast.thought, ast.duration_ms "
                        + "FROM agent_run ar LEFT JOIN agent_step ast ON ast.run_id = ar.id "
                        + "WHERE ar.task_id = ? ORDER BY ar.id ASC, ast.seq ASC",
                (rs, rowNum) -> new AgentStepItem(
                        rs.getObject("run_id", Long.class),
                        rs.getString("run_status"),
                        rs.getString("trigger_reason"),
                        rs.getObject("seq", Integer.class),
                        rs.getString("tool_name"),
                        rs.getString("thought"),
                        rs.getObject("duration_ms", Integer.class)),
                taskId);
    }

    // --------------------------------------------------------------- internal

    private SessionRow requireOwnedSession(Long userId, Long sessionId) {
        List<SessionRow> rows = jdbcTemplate.query(
                "SELECT id, title, trace_id, created_at, updated_at "
                        + "FROM assistant_session WHERE id = ? AND user_id = ?",
                (rs, rowNum) -> new SessionRow(
                        rs.getLong("id"),
                        rs.getString("title"),
                        rs.getString("trace_id"),
                        toLocalDateTime(rs.getTimestamp("created_at")),
                        toLocalDateTime(rs.getTimestamp("updated_at"))),
                sessionId, userId);
        if (rows.isEmpty()) {
            throw new AssistantException("会话不存在或无权访问");
        }
        return rows.get(0);
    }

    private ResultItem requireOwnedResult(Long userId, Long resultId) {
        List<ResultItem> rows = jdbcTemplate.query(
                "SELECT " + RESULT_COLUMNS + " FROM assistant_result "
                        + "WHERE id = ? AND user_id = ?",
                (rs, rowNum) -> mapResult(rs),
                resultId, userId);
        if (rows.isEmpty()) {
            throw new AssistantException("处理结果不存在或无权访问");
        }
        return rows.get(0);
    }

    private int countMessages(Long userId, Long sessionId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_message m "
                        + "JOIN assistant_session s ON s.id = m.session_id "
                        + "WHERE m.session_id = ? AND s.user_id = ?",
                Integer.class,
                sessionId, userId);
        return count == null ? 0 : count;
    }

    private List<MessageItem> loadMessagesByIds(
            Long userId, Long sessionId, Long firstId, Long secondId) {
        return jdbcTemplate.query(
                "SELECT " + MESSAGE_COLUMNS
                        + " FROM assistant_message m "
                        + "JOIN assistant_session s ON s.id = m.session_id "
                        + "WHERE m.session_id = ? AND s.user_id = ? AND m.id IN (?, ?) "
                        + "ORDER BY m.id ASC",
                (rs, rowNum) -> mapMessage(rs),
                sessionId, userId, firstId, secondId);
    }

    private Long insertMessage(
            Long sessionId,
            String role,
            String kind,
            String content,
            Long resultId,
            String traceId,
            String citationsJson) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO assistant_message (session_id, role, kind, content, "
                            + "result_id, trace_id, citations, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, sessionId);
            ps.setString(2, role);
            ps.setString(3, kind);
            ps.setString(4, content);
            setNullableLong(ps, 5, resultId);
            ps.setString(6, traceId);
            if (citationsJson == null) {
                ps.setNull(7, Types.VARCHAR);
            } else {
                ps.setString(7, citationsJson);
            }
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    private MessageItem mapMessage(ResultSet rs) throws SQLException {
        return new MessageItem(
                rs.getLong("id"),
                rs.getString("role"),
                rs.getString("kind"),
                rs.getString("content"),
                rs.getObject("result_id", Long.class),
                rs.getString("trace_id"),
                parseCitations(rs.getString("citations")),
                toLocalDateTime(rs.getTimestamp("created_at")));
    }

    private List<Object> parseCitations(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            if (parsed instanceof List<?> list) {
                return new ArrayList<>(list);
            }
            return List.of();
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    private ResultItem mapResult(ResultSet rs) throws SQLException {
        return new ResultItem(
                rs.getLong("id"),
                rs.getObject("session_id", Long.class),
                rs.getObject("task_id", Long.class),
                rs.getObject("document_id", Long.class),
                rs.getObject("data_record_id", Long.class),
                rs.getString("trace_id"),
                rs.getString("file_name"),
                rs.getString("status"),
                rs.getString("task_status"),
                rs.getObject("category_id", Long.class),
                rs.getString("category_name"),
                rs.getBigDecimal("confidence"),
                rs.getObject("review_id", Long.class),
                rs.getObject("final_category_id", Long.class),
                rs.getObject("eval_dataset_id", Long.class),
                rs.getString("summary"),
                toLocalDateTime(rs.getTimestamp("created_at")));
    }

    private static Map<String, Object> resultMap(ResultItem item) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("resultId", item.resultId());
        body.put("sessionId", item.sessionId());
        body.put("taskId", item.taskId());
        body.put("documentId", item.documentId());
        body.put("dataRecordId", item.dataRecordId());
        body.put("traceId", item.traceId());
        body.put("fileName", item.fileName());
        body.put("status", item.status());
        body.put("taskStatus", item.taskStatus());
        body.put("categoryId", item.categoryId());
        body.put("categoryName", item.categoryName());
        body.put("confidence", item.confidence());
        body.put("reviewId", item.reviewId());
        body.put("finalCategoryId", item.finalCategoryId());
        body.put("evalDatasetId", item.evalDatasetId());
        body.put("summary", item.summary());
        body.put("createdAt", item.createdAt());
        return body;
    }

    private void writeAudit(Long userId, String action, Long resultId, String traceId) {
        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, data_scope, "
                        + "trace_id, created_at) VALUES (?, ?, ?, ?, ?, ?, NOW())",
                userId, action, AUDIT_TARGET_TYPE, resultId, AUDIT_SCOPE_SELF, traceId);
    }

    private boolean isTop(Long userId) {
        RbacService.UserAccess access = rbacService.loadAccess(userId);
        return access != null && RbacService.TIER_TOP.equals(access.tier());
    }

    private static String normalizeSessionTitle(String title) {
        if (title == null || title.isBlank()) {
            return DEFAULT_TITLE;
        }
        String trimmed = title.trim();
        if (trimmed.length() > TITLE_MAX_LENGTH) {
            throw new IllegalArgumentException("标题长度不能超过 120 个字符");
        }
        return trimmed;
    }

    private static String newTraceId() {
        return "ai-" + UUID.randomUUID().toString().replace("-", "");
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value)
            throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static Long requireKey(KeyHolder keyHolder) {
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert did not return a generated key");
        }
        return key.longValue();
    }

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    // ------------------------------------------------------------------ dto

    private record SessionRow(
            Long id, String title, String traceId, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    private record FileAssetRow(
            Long id,
            Long workspaceId,
            Long uploaderId,
            String fileName,
            String mime,
            Long sizeBytes,
            String objectKey) {
    }

    private record DataRecordMeta(Long categoryId, BigDecimal confidence) {
    }

    private record LexicalRow(Long id, String title, String docType) {
    }

    private record DocMeta(
            Long id, String title, String docType, Long bizDeptId, Long uploaderId) {
    }

    private record ViewerInfo(Long userId, boolean top, Long deptId, Set<Long> subtree) {
    }

    private record Candidate(Long documentId, double score, String source) {
    }

    private record RetrievalResult(String reply, List<Citation> citations, int filteredOut) {
    }

    private record CategoryRef(Long id, String name) {
    }

    public record Citation(
            Long documentId, String title, String docType, double score, String source) {
    }

    public record MessageItem(
            Long id,
            String role,
            String kind,
            String content,
            Long resultId,
            String traceId,
            List<Object> citations,
            LocalDateTime createdAt) {
    }

    public record ResultItem(
            Long resultId,
            Long sessionId,
            Long taskId,
            Long documentId,
            Long dataRecordId,
            String traceId,
            String fileName,
            String status,
            String taskStatus,
            Long categoryId,
            String categoryName,
            BigDecimal confidence,
            Long reviewId,
            Long finalCategoryId,
            Long evalDatasetId,
            String summary,
            LocalDateTime createdAt) {
    }

    public record CreatedSession(Long id, String title, LocalDateTime createdAt) {
    }

    public record SessionSummary(
            Long id,
            String title,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            long messageCount) {
    }

    public record SessionDetail(
            Long id,
            String title,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<MessageItem> messages,
            List<ResultItem> results) {
    }

    public record AskResponse(
            List<MessageItem> messages, List<Citation> citations, int filteredOut) {
    }

    public record RagResponse(
            String answer, List<Citation> citations, int filteredOut, String traceId) {
    }

    public record StepItem(
            String stepName,
            String status,
            Integer durationMs,
            String snapshotKey,
            String errMsg,
            LocalDateTime createdAt) {
    }

    public record AgentStepItem(
            Long runId,
            String runStatus,
            String triggerReason,
            Integer seq,
            String toolName,
            String thought,
            Integer durationMs) {
    }

    public record ResultSteps(
            Long resultId,
            Long taskId,
            String traceId,
            String taskStatus,
            List<StepItem> steps,
            List<AgentStepItem> agentSteps,
            List<String> snapshots) {
    }

    public record AcceptResult(Long resultId, String status, String reviewStatus) {
    }

    public record ReviseResult(
            Long resultId, String status, Long evalDatasetId, Long categoryId, Long reviewId) {
    }

    public record RejectResult(Long resultId, String status, Long reviewId) {
    }

    public record CategoryItem(Long id, String name) {
    }

    public record ToolItem(String name, String description) {
    }

    public record ToolList(int count, List<ToolItem> tools) {
    }

    public record CreateSessionRequest(String title) {
    }

    public record AskRequest(String content) {
    }

    public record SubmitRequest(
            Long fileAssetId, String fileName, String text, String payloadJson) {
    }

    public record ReviseRequest(
            Long correctedCategoryId,
            String correctedCategoryName,
            String humanPayload,
            String ruleExpr) {
    }

    public record RejectRequest(String reason) {
    }
}
