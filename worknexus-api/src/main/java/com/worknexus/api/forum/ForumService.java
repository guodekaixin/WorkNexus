package com.worknexus.api.forum;

import com.worknexus.api.auth.RbacService;
import com.worknexus.api.notify.NotificationService;
import com.worknexus.domain.rbac.DeptNode;
import com.worknexus.domain.rbac.OrgTree;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * 社交论坛服务：话题、帖子、评论、点赞；可见性规则统一在服务层判定。
 */
@Service
public class ForumService {

    private static final String VISIBILITY_COMPANY = "COMPANY";
    private static final String VISIBILITY_DEPT = "DEPT";
    private static final String VISIBILITY_PRIVATE = "PRIVATE";
    private static final Set<String> VISIBILITIES =
            Set.of(VISIBILITY_COMPANY, VISIBILITY_DEPT, VISIBILITY_PRIVATE);
    private static final int TITLE_MAX_LENGTH = 200;
    private static final int CONTENT_MAX_LENGTH = 20000;
    private static final int COMMENT_MAX_LENGTH = 2000;
    private static final int EXCERPT_LENGTH = 140;
    private static final int DEFAULT_PAGE = 1;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;
    private static final int NOTIFICATION_TITLE_MAX_LENGTH = 256;
    private static final Pattern MENTION_PATTERN =
            Pattern.compile("@([A-Za-z0-9_.-]{2,32})");

    private static final String POST_SELECT =
            "SELECT p.id, p.topic_id, t.name AS topic_name, p.author_id, "
                    + "u.real_name AS author_real_name, u.username AS author_username, "
                    + "u.dept_id AS author_dept_id, p.title, p.content, p.visibility, p.created_at, "
                    + "(SELECT COUNT(*) FROM post_comment c WHERE c.post_id = p.id) AS comment_count, "
                    + "(SELECT COUNT(*) FROM post_reaction r WHERE r.post_id = p.id) AS like_count, "
                    + "EXISTS(SELECT 1 FROM post_reaction r2 WHERE r2.post_id = p.id "
                    + "AND r2.user_id = ?) AS liked_by_me "
                    + "FROM post p "
                    + "LEFT JOIN forum_topic t ON t.id = p.topic_id "
                    + "LEFT JOIN `user` u ON u.id = p.author_id ";

    private final JdbcTemplate jdbcTemplate;
    private final NotificationService notificationService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ForumService(JdbcTemplate jdbcTemplate, NotificationService notificationService) {
        this.jdbcTemplate = jdbcTemplate;
        this.notificationService = notificationService;
    }

    public List<TopicItem> topics(Long viewerId) {
        ViewerContext viewer = loadViewer(viewerId);
        Map<Long, Long> counts = new HashMap<>();
        jdbcTemplate.query(
                "SELECT p.topic_id, p.author_id, p.visibility, u.dept_id AS author_dept_id "
                        + "FROM post p LEFT JOIN `user` u ON u.id = p.author_id",
                rs -> {
                    Long topicId = rs.getObject("topic_id", Long.class);
                    if (topicId == null) {
                        return;
                    }
                    long authorId = rs.getLong("author_id");
                    Long authorDeptId = rs.getObject("author_dept_id", Long.class);
                    String authorTier = tierOfAuthor(viewer, authorId);
                    if (canView(viewer, authorId, authorDeptId, authorTier,
                            rs.getString("visibility"))) {
                        counts.merge(topicId, 1L, Long::sum);
                    }
                });
        return jdbcTemplate.query(
                "SELECT id, name, description FROM forum_topic ORDER BY id",
                (rs, rowNum) -> new TopicItem(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("description"),
                        counts.getOrDefault(rs.getLong("id"), 0L)));
    }

    public PostPage listPosts(Long viewerId, Long topicId, String q, int page, int size) {
        ViewerContext viewer = loadViewer(viewerId);
        int safePage = page < 1 ? DEFAULT_PAGE : page;
        int safeSize = size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);

        StringBuilder sql = new StringBuilder(POST_SELECT);
        List<Object> args = new ArrayList<>();
        args.add(viewerId);
        List<String> conditions = new ArrayList<>();
        if (topicId != null) {
            conditions.add("p.topic_id = ?");
            args.add(topicId);
        }
        if (q != null && !q.isBlank()) {
            conditions.add("(LOWER(p.title) LIKE ? OR LOWER(COALESCE(p.content, '')) LIKE ?)");
            String pattern = "%" + q.trim().toLowerCase() + "%";
            args.add(pattern);
            args.add(pattern);
        }
        if (!conditions.isEmpty()) {
            sql.append("WHERE ").append(String.join(" AND ", conditions)).append(" ");
        }
        sql.append("ORDER BY p.id DESC");

        List<PostRow> rows = jdbcTemplate.query(
                sql.toString(),
                (rs, rowNum) -> mapPost(rs, viewer),
                args.toArray());
        List<PostRow> visible = new ArrayList<>();
        for (PostRow row : rows) {
            if (canView(viewer, row)) {
                visible.add(row);
            }
        }
        long total = visible.size();
        long fromLong = (long) (safePage - 1) * safeSize;
        int from = (int) Math.min(fromLong, total);
        int to = (int) Math.min(fromLong + safeSize, total);
        List<PostSummary> items = new ArrayList<>();
        for (PostRow row : visible.subList(from, to)) {
            items.add(toSummary(row));
        }
        return new PostPage(items, total, safePage, safeSize);
    }

    public PostDetail createPost(Long viewerId, CreatePostRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String title = validateTitle(request.title());
        String content = validateContent(request.content());
        String visibility = normalizeVisibility(request.visibility());
        if (request.topicId() != null) {
            Integer topicCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM forum_topic WHERE id = ?",
                    Integer.class,
                    request.topicId());
            if (topicCount == null || topicCount == 0) {
                throw new IllegalArgumentException("话题不存在: " + request.topicId());
            }
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO post (author_id, topic_id, title, content, visibility, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, NOW(), NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, viewerId);
            if (request.topicId() == null) {
                ps.setNull(2, Types.BIGINT);
            } else {
                ps.setLong(2, request.topicId());
            }
            ps.setString(3, title);
            ps.setString(4, content);
            ps.setString(5, visibility);
            return ps;
        }, keyHolder);
        Long postId = requireKey(keyHolder);
        return detail(viewerId, postId);
    }

    public PostDetail detail(Long viewerId, Long postId) {
        ViewerContext viewer = loadViewer(viewerId);
        PostRow row = findVisiblePost(viewer, postId);
        if (row == null) {
            throw new ForumNotFoundException("帖子不存在或不可见");
        }
        List<CommentItem> comments = listComments(viewer, postId);
        return new PostDetail(
                row.id(),
                row.topicId(),
                row.topicName(),
                row.authorId(),
                row.authorName(),
                row.authorTier(),
                row.title(),
                excerpt(row.content()),
                row.visibility(),
                row.commentCount(),
                row.likeCount(),
                row.likedByMe(),
                row.createdAt(),
                row.content(),
                comments);
    }

    public CreatedComment createComment(Long viewerId, Long postId, String content) {
        String validContent = validateCommentContent(content);
        ViewerContext viewer = loadViewer(viewerId);
        PostRow post = findVisiblePost(viewer, postId);
        if (post == null) {
            throw new ForumNotFoundException("帖子不存在或不可见");
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO post_comment (post_id, author_id, content, created_at) "
                            + "VALUES (?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, postId);
            ps.setLong(2, viewerId);
            ps.setString(3, validContent);
            return ps;
        }, keyHolder);
        Long commentId = requireKey(keyHolder);
        List<Timestamp> created = jdbcTemplate.query(
                "SELECT created_at FROM post_comment WHERE id = ?",
                (rs, rowNum) -> rs.getTimestamp("created_at"),
                commentId);
        LocalDateTime createdAt = created.isEmpty() || created.get(0) == null
                ? null
                : created.get(0).toLocalDateTime();
        writeMentions(viewer, post, commentId, validContent);
        return new CreatedComment(
                commentId,
                postId,
                viewerId,
                viewer.name(),
                viewer.tier(),
                validContent,
                createdAt);
    }

    public LikeResult like(Long viewerId, Long postId) {
        ViewerContext viewer = loadViewer(viewerId);
        PostRow post = findVisiblePost(viewer, postId);
        if (post == null) {
            throw new ForumNotFoundException("帖子不存在或不可见");
        }
        jdbcTemplate.update(
                "INSERT IGNORE INTO post_reaction (post_id, user_id, created_at) "
                        + "VALUES (?, ?, NOW())",
                postId,
                viewerId);
        return new LikeResult(true, likeCount(postId));
    }

    public LikeResult unlike(Long viewerId, Long postId) {
        ViewerContext viewer = loadViewer(viewerId);
        PostRow post = findVisiblePost(viewer, postId);
        if (post == null) {
            throw new ForumNotFoundException("帖子不存在或不可见");
        }
        jdbcTemplate.update(
                "DELETE FROM post_reaction WHERE post_id = ? AND user_id = ?",
                postId,
                viewerId);
        return new LikeResult(false, likeCount(postId));
    }

    private void writeMentions(
            ViewerContext viewer, PostRow post, Long commentId, String content) {
        Matcher matcher = MENTION_PATTERN.matcher(content);
        Set<String> seenUsernames = new LinkedHashSet<>();
        Set<Long> notifiedUserIds = new LinkedHashSet<>();
        while (matcher.find()) {
            String username = matcher.group(1);
            if (!seenUsernames.add(username)) {
                continue;
            }
            List<MentionTarget> targets = jdbcTemplate.query(
                    "SELECT id, username, real_name FROM `user` WHERE username = ?",
                    (rs, rowNum) -> new MentionTarget(
                            rs.getLong("id"),
                            rs.getString("username"),
                            rs.getString("real_name")),
                    username);
            if (targets.isEmpty()) {
                continue;
            }
            MentionTarget target = targets.get(0);
            if (target.id().equals(viewer.userId()) || !notifiedUserIds.add(target.id())) {
                continue;
            }
            String fromName = viewer.name() == null ? "" : viewer.name();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("postId", post.id());
            payload.put("commentId", commentId);
            payload.put("fromUserId", viewer.userId());
            payload.put("fromName", fromName);
            String title = fromName + " 在帖子「" + post.title() + "」中提到了你";
            if (title.length() > NOTIFICATION_TITLE_MAX_LENGTH) {
                title = title.substring(0, NOTIFICATION_TITLE_MAX_LENGTH);
            }
            notificationService.insert(
                    target.id(),
                    "MENTION",
                    title,
                    objectMapper.writeValueAsString(payload));
        }
    }

    private List<CommentItem> listComments(ViewerContext viewer, Long postId) {
        return jdbcTemplate.query(
                "SELECT c.id, c.author_id, c.content, c.created_at, "
                        + "u.real_name, u.username "
                        + "FROM post_comment c LEFT JOIN `user` u ON u.id = c.author_id "
                        + "WHERE c.post_id = ? ORDER BY c.id ASC",
                (rs, rowNum) -> {
                    long authorId = rs.getLong("author_id");
                    String realName = rs.getString("real_name");
                    String username = rs.getString("username");
                    String authorName = realName != null && !realName.isBlank()
                            ? realName
                            : username;
                    String authorTier = tierOfAuthor(viewer, authorId);
                    Timestamp createdAt = rs.getTimestamp("created_at");
                    return new CommentItem(
                            rs.getLong("id"),
                            authorId,
                            authorName,
                            authorTier,
                            rs.getString("content"),
                            createdAt == null ? null : createdAt.toLocalDateTime());
                },
                postId);
    }

    private PostRow findVisiblePost(ViewerContext viewer, Long postId) {
        if (postId == null) {
            return null;
        }
        List<PostRow> rows = jdbcTemplate.query(
                POST_SELECT + "WHERE p.id = ?",
                (rs, rowNum) -> mapPost(rs, viewer),
                viewer.userId(),
                postId);
        if (rows.isEmpty()) {
            return null;
        }
        PostRow row = rows.get(0);
        return canView(viewer, row) ? row : null;
    }

    private ViewerContext loadViewer(Long userId) {
        String name = null;
        Long deptId = null;
        List<Map<String, Object>> users = jdbcTemplate.query(
                "SELECT username, real_name, dept_id FROM `user` WHERE id = ?",
                (rs, rowNum) -> {
                    Map<String, Object> map = new HashMap<>();
                    map.put("username", rs.getString("username"));
                    map.put("real_name", rs.getString("real_name"));
                    map.put("dept_id", rs.getObject("dept_id", Long.class));
                    return map;
                },
                userId);
        if (!users.isEmpty()) {
            Map<String, Object> user = users.get(0);
            Object realName = user.get("real_name");
            Object username = user.get("username");
            if (realName != null && !String.valueOf(realName).isBlank()) {
                name = String.valueOf(realName);
            } else if (username != null) {
                name = String.valueOf(username);
            }
            Object dept = user.get("dept_id");
            deptId = dept instanceof Number number ? number.longValue() : null;
        }
        Map<Long, List<String>> roleCodesByUser = loadRoleCodesByUser();
        String tier = RbacService.tierOf(roleCodesByUser.getOrDefault(userId, List.of()));
        OrgTree orgTree = loadOrgTree();
        Set<Long> subtree = orgTree.subtreeIds(deptId);
        return new ViewerContext(
                userId,
                name,
                deptId,
                tier,
                tierWeight(tier),
                subtree,
                roleCodesByUser);
    }

    private Map<Long, List<String>> loadRoleCodesByUser() {
        Map<Long, List<String>> result = new HashMap<>();
        jdbcTemplate.query(
                "SELECT ur.user_id, r.code FROM user_role ur "
                        + "JOIN `role` r ON r.id = ur.role_id",
                rs -> {
                    long userId = rs.getLong("user_id");
                    String code = rs.getString("code");
                    if (code != null) {
                        result.computeIfAbsent(userId, key -> new ArrayList<>()).add(code);
                    }
                });
        return result;
    }

    private OrgTree loadOrgTree() {
        List<DeptNode> nodes = jdbcTemplate.query(
                "SELECT id, parent_id, name FROM dept",
                (rs, rowNum) -> new DeptNode(
                        rs.getObject("id", Long.class),
                        rs.getObject("parent_id", Long.class),
                        rs.getString("name")));
        return new OrgTree(nodes);
    }

    private boolean canView(ViewerContext viewer, PostRow row) {
        return canView(
                viewer,
                row.authorId(),
                row.authorDeptId(),
                row.authorTier(),
                row.visibility());
    }

    private boolean canView(
            ViewerContext viewer,
            long authorId,
            Long authorDeptId,
            String authorTier,
            String visibility) {
        if (VISIBILITY_COMPANY.equals(visibility)) {
            return true;
        }
        if (VISIBILITY_PRIVATE.equals(visibility)) {
            return viewer.userId().equals(authorId);
        }
        if (VISIBILITY_DEPT.equals(visibility)) {
            if (viewer.deptId() == null || authorDeptId == null) {
                return false;
            }
            if (!viewer.subtree().contains(authorDeptId)) {
                return false;
            }
            return viewer.weight() >= tierWeight(authorTier);
        }
        return false;
    }

    private String tierOfAuthor(ViewerContext viewer, long authorId) {
        return RbacService.tierOf(viewer.roleCodesByUser().getOrDefault(authorId, List.of()));
    }

    private PostRow mapPost(ResultSet rs, ViewerContext viewer) throws SQLException {
        long authorId = rs.getLong("author_id");
        String realName = rs.getString("author_real_name");
        String username = rs.getString("author_username");
        String authorName = realName != null && !realName.isBlank() ? realName : username;
        Long authorDeptId = rs.getObject("author_dept_id", Long.class);
        String authorTier = tierOfAuthor(viewer, authorId);
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new PostRow(
                rs.getLong("id"),
                rs.getObject("topic_id", Long.class),
                rs.getString("topic_name"),
                authorId,
                authorName,
                authorDeptId,
                authorTier,
                rs.getString("title"),
                rs.getString("content"),
                rs.getString("visibility"),
                rs.getLong("comment_count"),
                rs.getLong("like_count"),
                rs.getInt("liked_by_me") == 1,
                createdAt == null ? null : createdAt.toLocalDateTime());
    }

    private PostSummary toSummary(PostRow row) {
        return new PostSummary(
                row.id(),
                row.topicId(),
                row.topicName(),
                row.authorId(),
                row.authorName(),
                row.authorTier(),
                row.title(),
                excerpt(row.content()),
                row.visibility(),
                row.commentCount(),
                row.likeCount(),
                row.likedByMe(),
                row.createdAt());
    }

    private long likeCount(Long postId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM post_reaction WHERE post_id = ?",
                Long.class,
                postId);
        return count == null ? 0L : count;
    }

    private static String validateTitle(String title) {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("标题不能为空");
        }
        String trimmed = title.trim();
        if (trimmed.length() > TITLE_MAX_LENGTH) {
            throw new IllegalArgumentException("标题长度不能超过 200 个字符");
        }
        return trimmed;
    }

    private static String validateContent(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("正文不能为空");
        }
        if (content.length() > CONTENT_MAX_LENGTH) {
            throw new IllegalArgumentException("正文长度不能超过 20000 个字符");
        }
        return content;
    }

    private static String validateCommentContent(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("评论内容不能为空");
        }
        if (content.length() > COMMENT_MAX_LENGTH) {
            throw new IllegalArgumentException("评论内容长度不能超过 2000 个字符");
        }
        return content;
    }

    private static String normalizeVisibility(String visibility) {
        if (visibility == null || visibility.isBlank()) {
            return VISIBILITY_COMPANY;
        }
        String normalized = visibility.trim();
        if (!VISIBILITIES.contains(normalized)) {
            throw new IllegalArgumentException("visibility 只能为 COMPANY/DEPT/PRIVATE");
        }
        return normalized;
    }

    private static String excerpt(String content) {
        if (content == null) {
            return "";
        }
        if (content.length() <= EXCERPT_LENGTH) {
            return content;
        }
        return content.substring(0, EXCERPT_LENGTH);
    }

    private static int tierWeight(String tier) {
        if (RbacService.TIER_TOP.equals(tier)) {
            return 3;
        }
        if (RbacService.TIER_UPPER.equals(tier)) {
            return 2;
        }
        return 1;
    }

    private static Long requireKey(KeyHolder keyHolder) {
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert did not return a generated key");
        }
        return key.longValue();
    }

    private record ViewerContext(
            Long userId,
            String name,
            Long deptId,
            String tier,
            int weight,
            Set<Long> subtree,
            Map<Long, List<String>> roleCodesByUser) {
    }

    private record PostRow(
            Long id,
            Long topicId,
            String topicName,
            Long authorId,
            String authorName,
            Long authorDeptId,
            String authorTier,
            String title,
            String content,
            String visibility,
            long commentCount,
            long likeCount,
            boolean likedByMe,
            LocalDateTime createdAt) {
    }

    private record MentionTarget(Long id, String username, String realName) {
    }

    public record TopicItem(Long id, String name, String description, long postCount) {
    }

    public record PostSummary(
            Long id,
            Long topicId,
            String topicName,
            Long authorId,
            String authorName,
            String authorTier,
            String title,
            String excerpt,
            String visibility,
            long commentCount,
            long likeCount,
            boolean likedByMe,
            LocalDateTime createdAt) {
    }

    public record CommentItem(
            Long id,
            Long authorId,
            String authorName,
            String authorTier,
            String content,
            LocalDateTime createdAt) {
    }

    public record PostDetail(
            Long id,
            Long topicId,
            String topicName,
            Long authorId,
            String authorName,
            String authorTier,
            String title,
            String excerpt,
            String visibility,
            long commentCount,
            long likeCount,
            boolean likedByMe,
            LocalDateTime createdAt,
            String content,
            List<CommentItem> comments) {
    }

    public record CreatedComment(
            Long id,
            Long postId,
            Long authorId,
            String authorName,
            String authorTier,
            String content,
            LocalDateTime createdAt) {
    }

    public record LikeResult(boolean liked, long likeCount) {
    }

    public record PostPage(List<PostSummary> items, long total, int page, int size) {
    }

    public record CreatePostRequest(
            Long topicId, String title, String content, String visibility) {
    }
}
