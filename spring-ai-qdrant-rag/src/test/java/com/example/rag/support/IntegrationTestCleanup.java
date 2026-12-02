package com.example.rag.support;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 集成测试夹具兜底清理：按 user.username / tenant.name 的 tag 前缀定位"本测试类"创建的数据，
 * 沿外键依赖逆序级联删除（citation/chat → chunk_vector/chunk → processing_task/版本/文档 →
 * KB/文件 → 令牌/成员 → profile/quota/audit → tenant → user）。
 *
 * <p>各测试类自己的 @AfterEach 已按已知 ID 精确清理；本工具只兜底一种场景——
 * 上一次测试进程被中途杀死（超时/中断）导致 @AfterEach 未执行而残留的数据，
 * 在 @BeforeEach 创建新夹具前调用，避免残留累积。tag 前缀按类隔离，不会触碰其他数据。</p>
 */
public final class IntegrationTestCleanup {

    private IntegrationTestCleanup() {
    }

    /** 按 tag 前缀级联清理夹具；prefix 例如 "chat-rag-it-"。 */
    public static void cleanByPrefix(JdbcTemplate jdbc, String... prefixes) {
        for (String prefix : prefixes) {
            String like = prefix + "%";
            // 1) 引用链末端：citation / chat
            jdbc.update("DELETE FROM citation WHERE chunk_id IN (SELECT c.id FROM chunk c "
                    + "JOIN document_version dv ON dv.id=c.document_version_id "
                    + "JOIN document d ON d.id=dv.document_id "
                    + "WHERE d.tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?))", like);
            jdbc.update("DELETE FROM citation WHERE document_version_id IN (SELECT dv.id FROM document_version dv "
                    + "JOIN document d ON d.id=dv.document_id "
                    + "WHERE d.tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?))", like);
            jdbc.update("DELETE FROM chat_message WHERE session_id IN ("
                    + "SELECT id FROM chat_session WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?))", like);
            jdbc.update("DELETE FROM chat_session WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);

            // 2) 向量与切片
            jdbc.update("DELETE FROM chunk_vector WHERE chunk_id IN (SELECT c.id FROM chunk c "
                    + "JOIN document_version dv ON dv.id=c.document_version_id "
                    + "JOIN document d ON d.id=dv.document_id "
                    + "WHERE d.tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?))", like);
            jdbc.update("DELETE FROM chunk WHERE document_version_id IN (SELECT dv.id FROM document_version dv "
                    + "JOIN document d ON d.id=dv.document_id "
                    + "WHERE d.tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?))", like);

            // 3) 处理任务 / 版本 / 文档（先断开 document.active_version_id 循环外键）
            jdbc.update("DELETE FROM processing_task WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);
            jdbc.update("UPDATE document SET active_version_id=NULL "
                    + "WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);
            jdbc.update("DELETE FROM document_version WHERE document_id IN ("
                    + "SELECT id FROM document WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?))", like);
            jdbc.update("DELETE FROM document WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);

            // 4) 知识库 / 文件对象
            jdbc.update("DELETE FROM knowledge_base_member WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);
            jdbc.update("UPDATE knowledge_base SET active_embedding_profile_id=NULL "
                    + "WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);
            jdbc.update("DELETE FROM knowledge_base WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);
            jdbc.update("DELETE FROM file_object WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);

            // 5) 用户侧令牌与成员关系（tenant / user 两个维度）
            jdbc.update("DELETE FROM auth_refresh_token WHERE user_id IN (SELECT id FROM user WHERE username LIKE ?)", like);
            jdbc.update("DELETE FROM tenant_member WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?) "
                    + "OR user_id IN (SELECT id FROM user WHERE username LIKE ?)", like, like);

            // 6) 租户侧配置与租户 / 用户本体
            jdbc.update("DELETE FROM embedding_profile WHERE owner_tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);
            jdbc.update("DELETE FROM tenant_quota WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?)", like);
            jdbc.update("DELETE FROM audit_log WHERE tenant_id IN (SELECT id FROM tenant WHERE name LIKE ?) "
                    + "OR actor_user_id IN (SELECT id FROM user WHERE username LIKE ?)", like, like);
            jdbc.update("DELETE FROM tenant WHERE name LIKE ?", like);
            jdbc.update("DELETE FROM `user` WHERE username LIKE ?", like);
        }
    }
}
