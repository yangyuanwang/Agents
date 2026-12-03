package com.example.rag.persistence.mapper;

import com.example.rag.persistence.entity.ChunkVectorEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.UUID;

@Mapper
public interface ChunkVectorMapper {
    @Select("SELECT * FROM chunk_vector WHERE chunk_id = #{chunkId} AND embedding_profile_id = #{profileId}")
    ChunkVectorEntity selectByCompositeId(@Param("chunkId") UUID chunkId, @Param("profileId") UUID profileId);

    @Insert("INSERT INTO chunk_vector (chunk_id,embedding_profile_id,index_status,last_indexed_at,last_error_code,created_at,updated_at) " +
            "VALUES (#{chunkId},#{embeddingProfileId},#{indexStatus},#{lastIndexedAt},#{lastErrorCode},#{createdAt},#{updatedAt})")
    int insert(ChunkVectorEntity entity);

    @Update("UPDATE chunk_vector SET index_status=#{indexStatus},last_indexed_at=#{lastIndexedAt},last_error_code=#{lastErrorCode},updated_at=#{updatedAt} " +
            "WHERE chunk_id=#{chunkId} AND embedding_profile_id=#{embeddingProfileId}")
    int updateByCompositeId(ChunkVectorEntity entity);

    @Delete("DELETE FROM chunk_vector WHERE chunk_id=#{chunkId} AND embedding_profile_id=#{profileId}")
    int deleteByCompositeId(@Param("chunkId") UUID chunkId, @Param("profileId") UUID profileId);

    /** 向量点确认删除后，物理清理索引状态行（chunk 行才能随之删除）。 */
    @Delete("<script>DELETE FROM chunk_vector WHERE chunk_id IN "
            + "<foreach item='id' collection='chunkIds' open='(' separator=',' close=')'>#{id}</foreach></script>")
    int deleteByChunkIds(@Param("chunkIds") List<UUID> chunkIds);

    /** 检索门禁按 profile 取回一批 chunk 的索引状态。 */
    @Select("<script>SELECT * FROM chunk_vector WHERE embedding_profile_id = #{profileId} AND chunk_id IN "
            + "<foreach item='id' collection='chunkIds' open='(' separator=',' close=')'>#{id}</foreach></script>")
    List<ChunkVectorEntity> selectByChunkIds(@Param("profileId") UUID profileId, @Param("chunkIds") List<UUID> chunkIds);

    @Update("<script>UPDATE chunk_vector SET index_status=#{indexStatus},last_indexed_at=#{lastIndexedAt},"
            + "last_error_code=#{lastErrorCode},updated_at=#{updatedAt} WHERE embedding_profile_id=#{profileId} AND chunk_id IN "
            + "<foreach item='id' collection='chunkIds' open='(' separator=',' close=')'>#{id}</foreach></script>")
    int updateStatusByChunkIds(@Param("profileId") UUID profileId, @Param("chunkIds") List<UUID> chunkIds,
                               @Param("indexStatus") String indexStatus, @Param("lastIndexedAt") java.time.LocalDateTime lastIndexedAt,
                               @Param("lastErrorCode") String lastErrorCode, @Param("updatedAt") java.time.LocalDateTime updatedAt);

    int updateStatusByChunkIdsForTask(@Param("profileId") UUID profileId, @Param("chunkIds") List<UUID> chunkIds,
                                      @Param("indexStatus") String indexStatus, @Param("lastIndexedAt") java.time.LocalDateTime lastIndexedAt,
                                      @Param("lastErrorCode") String lastErrorCode, @Param("updatedAt") java.time.LocalDateTime updatedAt,
                                      @Param("taskId") UUID taskId, @Param("owner") String owner,
                                      @Param("now") java.time.LocalDateTime now);

    int markPendingForTask(@Param("profileId") UUID profileId, @Param("chunkId") UUID chunkId,
                           @Param("taskId") UUID taskId, @Param("owner") String owner,
                           @Param("now") java.time.LocalDateTime now);

    /** 文档级清理用：不区分 profile，把该批 chunk 的所有索引记录一起改状态。 */
    @Update("<script>UPDATE chunk_vector SET index_status=#{indexStatus},last_indexed_at=#{lastIndexedAt},"
            + "last_error_code=#{lastErrorCode},updated_at=#{updatedAt} WHERE chunk_id IN "
            + "<foreach item='id' collection='chunkIds' open='(' separator=',' close=')'>#{id}</foreach></script>")
    int updateStatusAnyProfile(@Param("chunkIds") List<UUID> chunkIds, @Param("indexStatus") String indexStatus,
                               @Param("lastIndexedAt") java.time.LocalDateTime lastIndexedAt,
                               @Param("lastErrorCode") String lastErrorCode,
                               @Param("updatedAt") java.time.LocalDateTime updatedAt);

    /** 文档级清理用：该 chunk 在所有 profile 上的索引记录。 */
    @Select("SELECT * FROM chunk_vector WHERE chunk_id = #{chunkId}")
    List<ChunkVectorEntity> selectAllProfilesForChunk(@Param("chunkId") UUID chunkId);
}
