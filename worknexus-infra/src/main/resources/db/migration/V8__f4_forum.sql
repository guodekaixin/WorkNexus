-- F4: 社交论坛主干（话题、帖子、评论、点赞）与默认话题

CREATE TABLE forum_topic (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64) NOT NULL,
  description VARCHAR(256),
  created_by BIGINT, created_at DATETIME,
  UNIQUE KEY uk_forum_topic_name (name)
);

CREATE TABLE post (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  author_id BIGINT NOT NULL, topic_id BIGINT,
  title VARCHAR(200) NOT NULL, content TEXT,
  visibility VARCHAR(16) NOT NULL DEFAULT 'COMPANY' COMMENT 'COMPANY/DEPT/PRIVATE',
  created_at DATETIME, updated_at DATETIME,
  KEY idx_post_topic (topic_id, id), KEY idx_post_author (author_id, id)
);

CREATE TABLE post_comment (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  post_id BIGINT NOT NULL, author_id BIGINT NOT NULL,
  content TEXT, created_at DATETIME, KEY idx_comment_post (post_id, id)
);

CREATE TABLE post_reaction (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  post_id BIGINT NOT NULL, user_id BIGINT NOT NULL, created_at DATETIME,
  UNIQUE KEY uk_reaction_post_user (post_id, user_id)
);

INSERT IGNORE INTO forum_topic (id, name, description, created_by, created_at) VALUES
  (1, '公告', '平台公告与通知', NULL, NOW()),
  (2, '技术交流', '技术分享与讨论', NULL, NOW()),
  (3, '工作日常', '日常工作交流', NULL, NOW());
