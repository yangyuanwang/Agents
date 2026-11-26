package com.example.rag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 文档处理链路（解析 / 切片 / 向量化 / 索引）的运行参数。
 *
 * <p>取值依据见 {@code Workspace/decisions/ADR-015-parsing-and-chunking.md} 与
 * {@code ADR-016-processing-task-lease.md}。这些默认值是首轮实现建议值，尚未压测验证，
 * 全部可用 {@code app.processing.*} 覆盖，不需要改代码。</p>
 */
@ConfigurationProperties(prefix = "app.processing")
public class ProcessingProperties {

    /** 关闭后 Worker 不再领取任务，接口与已入库数据不受影响（用于排障/停机演练）。 */
    private boolean enabled = true;
    /** 轮询间隔；ADR-009 选择 MySQL 轮询而非 broker。 */
    private long pollIntervalMs = 5000;
    /** 单次轮询最多领取的任务数，配合线程池形成背压。 */
    private int claimBatchSize = 5;
    /** 租约时长。执行中和结束后都会续租，见 ADR-016。 */
    private int leaseSeconds = 120;
    /** 最大执行次数（含首次）；attempt_count 达到该值后直接判 FAILED。 */
    private int maxAttempts = 3;
    /** 失败后退避时长，写回 available_at。 */
    private long retryBackoffMs = 30_000;
    /**
     * 单进程内并发执行的任务数。ADR-013 的 5 个 worker 是进程级目标；首版单机用线程池模拟，
     * 上限受 embedding 供应商限速约束，不要只调这里而忽略模型侧并发。
     */
    private int concurrency = 2;

    private final Chunk chunk = new Chunk();
    private final Parsing parsing = new Parsing();
    private final Profile profile = new Profile();

    public static class Chunk {
        /** 切片目标字符数（含重叠前的正文长度）。 */
        private int targetCharacters = 1200;
        /** 相邻切片重叠字符数，必须小于 targetCharacters。 */
        private int overlapCharacters = 150;
        /** 单切片硬上限；边界回退不会超过它，超长段落直接硬切。 */
        private int maxCharacters = 4000;
        /** token_count 的估算除数（无分词器，见 ADR-015）。 */
        private int charactersPerToken = 4;
        /** 一个版本最多切片数，防止异常文件产生海量行。 */
        private int maxChunksPerVersion = 5000;

        public int getTargetCharacters() { return targetCharacters; }
        public void setTargetCharacters(int targetCharacters) { this.targetCharacters = targetCharacters; }
        public int getOverlapCharacters() { return overlapCharacters; }
        public void setOverlapCharacters(int overlapCharacters) { this.overlapCharacters = overlapCharacters; }
        public int getMaxCharacters() { return maxCharacters; }
        public void setMaxCharacters(int maxCharacters) { this.maxCharacters = maxCharacters; }
        public int getCharactersPerToken() { return charactersPerToken; }
        public void setCharactersPerToken(int charactersPerToken) { this.charactersPerToken = charactersPerToken; }
        public int getMaxChunksPerVersion() { return maxChunksPerVersion; }
        public void setMaxChunksPerVersion(int maxChunksPerVersion) { this.maxChunksPerVersion = maxChunksPerVersion; }
    }

    public static class Parsing {
        /** 解析文本上限；0 表示不限制。防止超大文件把内存和 embedding 调用打爆。 */
        private int maxTextCharacters = 2_000_000;

        public int getMaxTextCharacters() { return maxTextCharacters; }
        public void setMaxTextCharacters(int maxTextCharacters) { this.maxTextCharacters = maxTextCharacters; }
    }

    public static class Profile {
        /**
         * KB 没有 active_embedding_profile_id 时使用的默认 profile。默认值刻意复用已有的环境变量
         * （QDRANT_COLLECTION / EMBEDDING_PROVIDER / OLLAMA_EMBEDDING_MODEL / EMBEDDING_DIMENSIONS），
         * 这样 embedding_profile 记录与实际 VectorStore 配置不会各写各的。
         */
        private String collectionName = "knowledge_base";
        private String provider = "ollama";
        private String modelName = "nomic-embed-text";
        private String modelRevision;
        private int dimensions = 768;
        private String distanceMetric = "COSINE";

        public String getCollectionName() { return collectionName; }
        public void setCollectionName(String collectionName) { this.collectionName = collectionName; }
        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getModelName() { return modelName; }
        public void setModelName(String modelName) { this.modelName = modelName; }
        public String getModelRevision() { return modelRevision; }
        public void setModelRevision(String modelRevision) { this.modelRevision = modelRevision; }
        public int getDimensions() { return dimensions; }
        public void setDimensions(int dimensions) { this.dimensions = dimensions; }
        public String getDistanceMetric() { return distanceMetric; }
        public void setDistanceMetric(String distanceMetric) { this.distanceMetric = distanceMetric; }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public long getPollIntervalMs() { return pollIntervalMs; }
    public void setPollIntervalMs(long pollIntervalMs) { this.pollIntervalMs = pollIntervalMs; }
    public int getClaimBatchSize() { return claimBatchSize; }
    public void setClaimBatchSize(int claimBatchSize) { this.claimBatchSize = claimBatchSize; }
    public int getLeaseSeconds() { return leaseSeconds; }
    public void setLeaseSeconds(int leaseSeconds) { this.leaseSeconds = leaseSeconds; }
    public int getMaxAttempts() { return maxAttempts; }
    public void setMaxAttempts(int maxAttempts) { this.maxAttempts = maxAttempts; }
    public long getRetryBackoffMs() { return retryBackoffMs; }
    public void setRetryBackoffMs(long retryBackoffMs) { this.retryBackoffMs = retryBackoffMs; }
    public int getConcurrency() { return concurrency; }
    public void setConcurrency(int concurrency) { this.concurrency = concurrency; }
    public Chunk getChunk() { return chunk; }
    public Parsing getParsing() { return parsing; }
    public Profile getProfile() { return profile; }
}
