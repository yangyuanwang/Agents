package com.example.rag.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.rag.persistence.entity.ChunkEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.UUID;

@Mapper
public interface ChunkMapper extends BaseMapper<ChunkEntity> {

    /**
     * 幂等插入：切片 ID 由 (版本, 序号) 派生，重试时主键与 (document_version_id, chunk_index) 唯一键都会命中，
     * INSERT IGNORE 直接跳过，保留第一次写入的 content/created_at。
     */
    @Insert("INSERT IGNORE INTO chunk (id, document_version_id, chunk_index, content, content_sha256, token_count, metadata, created_at) "
            + "VALUES (#{id}, #{documentVersionId}, #{chunkIndex}, #{content}, "
            + "#{contentSha256,typeHandler=com.example.rag.persistence.typehandler.Sha256BinaryTypeHandler}, "
            + "#{tokenCount}, #{metadata}, #{createdAt})")
    int insertIgnore(ChunkEntity entity);

    @Select("SELECT COUNT(*) FROM chunk WHERE document_version_id = #{documentVersionId}")
    long countByVersion(@Param("documentVersionId") UUID documentVersionId);

    /** 文档级清理（删除链路）用：一个文档所有版本的切片。 */
    @Select("<script>SELECT c.* FROM chunk c JOIN document_version dv ON dv.id = c.document_version_id "
            + "WHERE dv.document_id = #{documentId} ORDER BY dv.version_no, c.chunk_index</script>")
    List<ChunkEntity> selectByDocument(@Param("documentId") UUID documentId);

    @Select("SELECT COUNT(*) FROM citation WHERE chunk_id = #{chunkId}")
    long countCitations(@Param("chunkId") UUID chunkId);

    /** citation.chunk_id 是 RESTRICT 外键：被引用的切片文本必须保留，否则历史回答失去来源。 */
    @Select("<script>SELECT DISTINCT chunk_id FROM citation WHERE chunk_id IN "
            + "<foreach item='id' collection='chunkIds' open='(' separator=',' close=')'>#{id}</foreach></script>")
    List<UUID> selectCitedChunkIds(@Param("chunkIds") List<UUID> chunkIds);

    @Delete("<script>DELETE FROM chunk WHERE id IN "
            + "<foreach item='id' collection='chunkIds' open='(' separator=',' close=')'>#{id}</foreach></script>")
    int deleteByIds(@Param("chunkIds") List<UUID> chunkIds);
}
