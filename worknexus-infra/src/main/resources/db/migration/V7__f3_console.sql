-- F3: 顶级控制台权限 top:console（幂等），并授予 code=CEO 的顶级角色
INSERT IGNORE INTO permission (code, name) VALUES ('top:console', '顶级控制台');

INSERT IGNORE INTO role_permission (role_id, permission_id, grant_type)
SELECT r.id, p.id, 'GRANTED'
FROM role r
JOIN permission p ON p.code = 'top:console'
WHERE r.code = 'CEO';
