# V1.0 原始决策核验报告（历史）

> **2026-12-03 说明：** 本报告记录定稿前的核验状态。Q-02/03/04/06 的精确语义、Q-12 相对退化阈值、Q-13 默认额度及事件游标语义已由 [`V1.0-final-baseline.md`](V1.0-final-baseline.md) 关闭；本文“待技术评审/待回查”仅作历史。

> 核验来源：用户提供的《Agent_RAG_架构决策与配额模块设计确认记录_V1.0 (2).docx》正文及10张表；需求文档、ADR、逻辑/物理设计及当前源码。范围为文档与静态代码核验；未修改代码/数据库/Flyway/ADR，也未运行迁移或测试。

## 1. 核验结论

已完整取得并核对DOCX中的Q-01至Q-13、T01至T13。Q-01、Q-05、Q-07至Q-13包含明确方案和约束；Q-02、Q-03、Q-04、Q-06只确认选择方案A，但原选项全文未收入汇编，按源文指示必须回查旧记录，不能猜测具体行为。Q-13-T01至T13均给出选定技术方向，但多个字段/唯一键/超时/通知/审计细节仍明确待技术评审。

初稿曾检出两组冲突：Q-08原始记录为SSE保留24小时，旧DR-11/接口文本为7天；Q-12原始记录的样本分类和指标门槛与旧DR-08/基线不同。经本轮基线收敛，按已确认的原始方案A统一：Q-08默认24小时且可配置；Q-12采用100条分类样本及12项初始阈值，不设20例门槛。旧值仅作历史冲突记录，不再作为当前目标或验收条件。

此前审计曾检出Q-01缺口：AuthService.refresh未核对Tenant ACTIVE。该缺口已在S1-02修复并由隔离集成测试覆盖：登录/Refresh不再选择停用租户，普通租户API继续逐请求检查Tenant和成员状态。Refresh Token在多租户用户下的全局会话撤销范围仍待业务确认；实现未绑定Tenant、未隐式切租户、未擅自撤销全部会话。Q-07上下文历史未实现；Q-09取消未实现；Q-10仅保存不完整processing_config快照；Q-11迁移未实现；Q-12评估未实现；Q-13配额账本未实现。

R01-R33及F01-F43原始编号关系/字段清单仍未找到。DOCX提及“逻辑实体与字段方向”，并列出5个配额逻辑实体及部分字段方向，但没有R/F编号映射；这些编号继续“待核对”。F43-A是用户后续明确补充，不属于该DOCX可验证的编号原文。

## 2. Q-01至Q-12决策核验

| 决策 | 原文确认/状态 | 当前实现核验 | 路线图映射 |
|---|---|---|---|
| Q-01 租户停用访问控制 | 已确认停用租户的普通业务访问拒绝、恢复后合格成员恢复、独立禁用仍拒绝、不删除数据。Refresh会话全局撤销范围没有明确依据：不得擅自绑定Tenant、隐式切换或撤销用户全部全局会话。 | S1-02修复后，登录/Refresh不把停用Tenant写入新上下文；没有其他可用ACTIVE租户时Refresh拒绝且不消耗令牌；仍有其他ACTIVE成员租户时只可选择有效上下文。普通API经AccessControl逐请求验证Tenant和ACTIVE成员。该多租户会话撤销范围仍待业务确认。Tenant停用不删除数据。 | S1-02覆盖单租户停用/恢复和可用成员；多租户Refresh撤销范围作为待决，不据此宣称全组合验收；S7-01最终联合验收。 |
| Q-02 MEMBER是否可创建KB | 选择A；汇编缺A选项全文，正式更新ADR前需回查原始记录，不推测。 | KB创建controller/service按租户OWNER/ADMIN路径实现；但不能判断是否等价于A的确切语义。状态：已选方案、细节待核。 | 原选项作为待决输入；业务验收映射S1-03/S2-01。验收不能先定MEMBER创建行为。 |
| Q-03 KB_ADMIN是否可授予其他KB_ADMIN | 选择A；授权边界以原始记录为准，汇编不推断。 | KnowledgeBaseMember API存在；精确角色授予边界不能由当前接口反推。状态：已选方案、细节待核。 | 原选项作为待决输入；精确矩阵测试映射S1-03。 |
| Q-04 KB逻辑删除关联数据处理 | 选择A；涉及Document/向量/会话/Citation语义需对照原始记录核准。 | KB/Document逻辑删除和向量清理有部分实现；无法判断与A的完整级联保留策略一致。状态：已选方案、细节待核。 | 原选项作为待决输入；业务实现映射S2-01/S2-02/S2-03/S4-01。 |
| Q-05 历史Citation正文快照 | 用户确认推荐方案：保留必要历史快照，但不授予源文件或Chunk原文访问权；读源文件/Chunk/下载每次校验当前权限和文档状态；快照字段/脱敏/期限待细化。 | Chat写入citation快照并在会话读取路径做会话/KB权限验证；下载及独立原文读取复核需逐入口验收。状态：部分实现。 | S1-03/S4-01；测试撤权后仍能看允许的快照但不能读源文。 |
| Q-06 会话删除 | 选择A；汇编未保留A完整选项，删除/保留需回原记录核准。 | 服务端Conversation DELETE未实现；UI删除本地会话不等于服务端删除。状态：选项细节待核，功能未实现。 | 原选项作为待决输入；服务端生命周期映射S4-01。 |
| Q-07 多轮上下文 | 已确认C：V1.0最近N轮完整对话+Token预算，不摘要；按Conversation独立从MySQL查历史；预算留系统提示/当前问题/RAG/模型输出；建议ContextBuilder；V1.1才摘要/动态选历史；N和预算结合模型与Evaluation确定。 | ChatService当前构造SystemMessage + 本次UserMessage/RAG sources；无历史消息查询。限制是MAX_CONTEXT_CHARS字符而非token预算。状态：未实现；不可将当前字符截断写成规则已实现。 | S4-01；实现ContextBuilder、同会话串行、完整轮裁剪、token计量；20条/80%仅作可配置初始默认值并由S6-01校准。 |
| Q-08 SSE断线恢复 | 已确认A：MySQL事件持久化；ID=generation_id+sequence；每次生成序列独立；默认保留24小时且可配置；Last-Event-ID重放后续；运行中补发，已完成补齐并done，失败返回已存内容及失败状态；重连重新校验user/tenant/session/task；先存后发。断网与进程崩溃区别处理，事件重放本身不恢复模型调用。 | 无事件实体/表/Mapper/API/Last-Event-ID。状态：未实现。 | S4-02；保留期验收已按24小时统一。游标超期HTTP状态/恢复动作待接口设计确认。 |
| Q-09 文档任务取消 | 已确认A：QUEUED直接CANCELLED；RUNNING转CANCEL_REQUESTED，Worker阶段边界协作检查；不可中断外呼返回后停止后续阶段；记录操作人/原因；SUCCEEDED不可取消、FAILED不需要取消；取消新版本不影响旧活动版；已产生向量由独立幂等可重试任务清理，取消不等物理清理结束。 | 无独立取消API；task只有QUEUED/RUNNING/SUCCEEDED/FAILED运行值，CANCEL_REQUESTED/CANCELLED未实际产生。状态：未实现。 | S2-03；task状态机/API/UI、阶段检查、清理任务；测试外呼后检查、旧版本保留和取消/清理分离。 |
| Q-10 Chunk参数和状态 | 已确认A：Document/Version/Task/Chunk/ChunkVector职责分离；Task status/stage分离；可配Chunk Size/Overlap/Separators/Max Chunk Size；每次保存可复现切片配置快照；参数数值由Evaluation确定；新版本失败/取消不影响旧活动版。 | Entity职责分层及status/stage已有；DocumentVersion.processing_config记录extractor、parsedUnits、策略、chunkCount、profile/model、时间，但未记录完整实际参数配置；策略目前固定代码默认。状态：部分实现。 | S2-03和S6-01；扩展配置快照且由Evaluation选值；避免直接接受ADR-015中的建议参数作为决策。 |
| Q-11 Profile迁移 | Q-11.1 A：冻结文档内容变更（新增/上传新版本/重处理）；仍可查看/RAG/Chat且继续A；允许删文档并立即屏蔽检索且同步清理A/B索引；B全量迁移验证后切换；回滚前补数据差异，不能回旧过期索引。冻结仅内容变更。Q-11.2 A：旧Collection切换后只读7天；满足无回滚、B正常、未被其他KB引用、无清理任务才删；共享Profile不能因单KB迁移误删共用集合。总体Profile不可变、一Profile一Collection、多KB共享、KB单活动Profile、不可并发迁移、维度不合拒绝；状态链及密钥约束见原文。 | EmbeddingProfile存在但仅固定collection；非配置collection拒绝；无迁移API/任务、冻结、双索引删除或回滚。状态：未实现。 | S3-01/S3-02；迁移状态、冻结写路径、删除双索引、共享引用守卫、迁移校验/回滚和7日清理。 |
| Q-12 Evaluation | Q-12.1 A：V1.0 100样本；V1.x 300-500；V2可考虑1000+；发布版本不可变；Evidence关联稳定文档版本、原文位置、证据文本并映射当前Chunk。Q-12.2 A：自动Recall/Precision/MRR，LLM Judge评价生成/Citation并留依据、支持人工抽样；Retrieval及End-to-End；保存Dataset版本、Embedding/Chat Profile、Chunk配置、Top-K、检索参数、Prompt/Evaluator版本快照；建议7逻辑实体是否一表一实体待核。Q-12.3 A：分项门槛不能被综合分掩盖；值为初始工程标准，非永久承诺；100样本不足统计稳定；迁移比较绝对值+相对退化，但退化幅度/否决项未确认；响应时间/Token暂不设硬阈值。100样本分类及指标值见下方表。 | Evaluation仅本地演示，无服务端执行/持久化。状态：未实现。 | S6-01；100样本分类、12项初始阈值和无20例通过门槛按原文统一；Profile迁移相对退化幅度/否决指标仍待决策。 |

### Q-12原文量化验收内容

100条分类：直接事实30、多Chunk综合20、条件与边界15、语义表达变化15、无答案10、跨文档10。

指标：Retrieval—Recall@5/10、Precision@5/10、MRR@10；Generation—Faithfulness、Answer Relevance、Answer Correctness；Citation—Citation Precision/Recall；额外统计—无答案拒答率、有答案误拒答率、响应耗时、Token消耗。

初始工程阈值：Recall@5≥75%；Recall@10≥85%；Precision@5≥60%；Precision@10≥45%；MRR@10≥0.70；Faithfulness≥0.90；Answer Relevance≥0.85；Answer Correctness≥0.80；Citation Precision≥0.95；Citation Recall≥0.85；无答案拒答率≥90%；有答案误拒答率≤10%。每项值为初始标准，不是永久承诺；对话中响应耗时和Token消耗暂不设硬阈值。未规定至少20例整体通过规则。

## 3. Q-13与T01-T13核验

Q-13业务决策：配额按资源类型独立限制，超限只拒绝对应新增操作，不冻结租户。Chunk/Vector仅内部监控。默认模板+租户独立调整，新租户继承创建时当前模板；SYSTEM_ADMIN可调指定租户；OWNER/ADMIN只看本租户，MEMBER暂无开放；V1不做套餐订阅。存量/历史/已索引能力继续工作；调用前预占、完成按实结算、异常释放，外部调用结束后检查额度。当前使用供应商usage，缺失用模型估算并标记来源；流水逐次记录，聚合快速查询；幂等、超时释放、对账。存量资源按增删变化；Token按Asia/Shanghai自然月，未用不结转；跨月按请求创建周期，预占/结算/释放同周期；旧流水保留。模板变化只影响新租户；提额立即生效，降额未超现有使用则立即生效，降额导致超额不删数据。超额只拦对应新增，允许删除/释放/申请提额，used+reserved恢复后自动恢复；通知OWNER/ADMIN。80%/90%是建议比例，是否默认及通知去重仍待细化。

| 技术决策 | 原文方案与约束 | 实现状态及路线图 |
|---|---|---|
| T01 实体划分 | A；复用AuditLog、不增TenantQuotaChangeLog；17基础+4配额逻辑实体=21，逻辑实体数不等于物理表数。五项：TenantQuotaTemplate、TemplateItem、TenantQuota深化、TenantUsage、TenantUsageLedger。 | 当前仅tenant_quota及audit_log映射；缺template/item/usage/ledger服务/实体。S5-01/S5-02、migration V5+。 |
| T02 模板版本 | A；每次修改新版本，已发布不可改；复制当前版本为草稿、修改后发布；租户绑定当时生效版本；保留历史。 | 未实现。S5-01/S5-02；不可变/发布/绑定测试。 |
| T03 初始化 | A；租户创建读当前模板并复制TenantQuota；同一MySQL事务，失败整体回滚；发布不改旧租户；管理员只改目标租户并审计；UNIQUE(tenant_id,quota_key)。 | TenantService创建租户未见配额初始化。S5-01/S5-02；同事务和失败回滚测试。 |
| T04 单位/数值 | A；limit_value BIGINT非负；enabled=false代表禁用，不用-1无限；MAX_FILE_BYTES单文件校验、不进累计usage；DB以Byte存、前端换MB/GB。 | 无服务校验。S2-01/S5-01/S5-02；单文件限制和边界测试。 |
| T05 Usage聚合 | A；一个TenantUsage；存量period=LIFETIME，Token=YYYY-MM；used/reserved分开；Available=limit-used-reserved；unique tenant/key/period；MAX_FILE_BYTES不聚合。 | 无Usage实体/表。S5-01/S5-02；聚合不变量测试。 |
| T06 Ledger | A；追加流水记录reserve/settle/release/consume/adjust；used_delta/reserved_delta；幂等key、reference_ledger_id；同事务更新Usage；历史不可改删，纠错新增adjust。 | 无Ledger。S5-01/S5-02；追加不可变、重复幂等、同事务测试。 |
| T07 并发 | A；MySQL SELECT FOR UPDATE；检查/聚合/流水同事务；幂等key唯一；多quota固定锁序，有限死锁重试；不用Redis锁；Usage不存在先唯一键安全建/upsert再锁；调整与预占统一锁序/版本控制。 | 无账务锁服务。S5-01/S5-02；并发上限和死锁重试。 |
| T08 超额状态 | A；不设over_quota字段，动态判断used+reserved>limit；降额不删；释放/调额后重算；新增在MySQL事务内检查。 | 无服务。S5-01/S5-02；动态超额恢复测试。 |
| T09 存量计量 | A；KB_COUNT当前有效KB，逻辑删释放；DOCUMENT_COUNT当前有效业务文档，逻辑删释放；MAX_FILE_BYTES不累计；STORAGE_BYTES实际持有物理文件，物理删除成功才释放；同租户hash共享、跨租户不共享；被任一DocumentVersion引用不得删；删除失败占用不变并重试。待细化FileObject引用计数/并发/唯一约束/补偿。 | KB/Document逻辑删及FileObject清理已有部分链；无Quota同步；当前F43-A明确物化ref_count。S2-02/S5-02；引用锁/计数/文件删除成功后释放storage测试。 |
| T10 Token周期 | A；请求创建固定usage_period_key；预占/结算/释放/Worker重试沿用；新月只新建月记录、不清旧账；允许迟到结算旧周期，新请求不能旧周期预占。 | 无Token账务。S5-01/S5-02；跨月和迟到结算测试。 |
| T11 审计 | A；复用AuditLog；成功/权限拒绝/操作失败都审计；成功修改记录before/after/operator/tenant/key/reason；Quota更新和成功审计同事务；失败/拒绝独立事务；不得写secret；detail JSON承载；建议字段清单见原文。 | Entity/Mapper存在但无业务写入路径。S5-01/S5-02；原子成功审计、失败独立审计、脱敏测试。 |
| T12 API/权限 | A；tenant GET /api/tenant/quotas、/{quotaKey}、/usage；tenant从principal+membership推导。admin模板GET/POST、publish、指定租户查询/PUT配额、quota audits；全部SYSTEM_ADMIN，调整必填原因。 | 无Controller/API。S5-01/S5-02；契约/权限测试。 |
| T13 Ledger终结 | A，正式确认；RESERVE/SETTLE/RELEASE各自独立追加；终结流水reference原RESERVE；每笔reserve最多一个SETTLE或RELEASE；终结引用唯一；不更新RESERVE状态，关联记录推导状态；聚合与流水同事务。 | 未实现。S5-01/S5-02；唯一约束+并发重复结算/释放测试。 |

配额待细化：幂等key作用域、reference唯一物理实现、预占超时/重复回调、Token估算标记与对账、启用禁用时是否仍计量/能否超额用、80/90告警默认/去重、Audit失败审计事务及保留脱敏、MySQL隔离/索引能力。

## 4. 文档/状态冲突

| 项目 | DOCX原始决策 | 当前需求文档/代码 | 核验结果/处理 |
|---|---|---|---|
| Q-01 Refresh | 不把停用tenant写入刷新后的上下文；整体用户级Refresh会话是否撤销仍待确认。 | S1-02选取ACTIVE Tenant并拒绝无可用tenant；已有可用的其他租户不被擅自撤销；普通API实时复核Tenant/成员。 | 已确认停租单租户场景完成；多租户会话撤销范围保留待决，S1-02/S7-01映射。 |
| Q-02/03/04/06 | 只留方案A，完整原选项缺失，需回查。 | baseline/interface有细化建议矩阵/删除行为。 | 这些细节不能视作原Q确认；保留待核，不以建议反填。 |
| Q-07 上下文 | 最近N完整轮+Token预算；N和预算由模型/Evaluation确定；不摘要。 | DR-10/interface将20条消息、prompt≤80%列作可配置初始技术默认值，不能视作不可变业务规则；ChatService未加载历史且使用字符上限。 | 缺口映射S4-01；默认值由模型配置和S6-01 Evaluation校准，裁剪始终保留完整轮次。 |
| Q-08 SSE保留 | 默认24小时，可配置，generation_id+sequence；先存后发。 | 旧DR-11/接口文本曾为7天，已按原始确认记录改为24小时。事件续传调用链仍未实现；超期游标HTTP语义待设计。 | 文档冲突已解决；旧7天作为历史差异，不作验收标准。Q-11旧Embedding Collection的7天规则独立保留。 |
| Q-09 cancellation | 明确QUEUED/RUNNING/CANCEL_REQUESTED/CANCELLED，操作人/原因，清理异步。 | interface有建议取消，但旧任务/实现无入口；实际task未产生cancel状态。 | 业务决策比一般“支持取消”更具体；按Q-09补充分阶段行为。 |
| Q-10 chunk config | 可配置参数且每次处理存完整快照，数值由Evaluation选。 | ADR-015记录建议值；DocumentVersion processing_config只记录部分字段；当前实现固定策略。 | ADR-015参数Proposed，不能代替Q-10；补完整快照，参数值需Evaluation。 |
| Q-11 migration | 冻结内容修改但允许读/检索/chat/删除；删除同步A/B；rollback先补差；共享集合保护；7天只读条件清理。 | DR-14仅摘要迁移冻结/校验/切换/7天；代码无迁移。 | 需求概要遗漏删除与回滚前同步/共享集合保护条件；S3-01/S3-02须采用Q-11完整规则。 |
| Q-12 evaluation | 100样本分类、12项分项初始阈值；迁移需absolute+relative；无整体最低20、无延迟/token硬门槛。 | 旧DR-08/baseline值已按原始确认记录改为Q-12阈值；Evaluation服务端仍未实现。 | 文档冲突已解决；S6-01按12项阈值逐项报告。迁移相对退化容忍度/否决项仍待决策，未确认前不能给迁移质量最终PASS。 |
| Q-13范围 | 六类key；独立限制，不限chunk/vector；具体拦截行为见表。 | baseline旧段有10GiB/10000文档/10万调用建议，非完整六类口径。 | 以Q-13六类与行为为源规则；数值模板待技术/产品明确，不可挪用旧额度为确认值。 |
| T01实体数 | 17基础+4新增=21逻辑实体；Audit复用；逻辑实体≠表数。 | 当前逻辑/物理文档仍写17；实际SQL V4有18表（其中认证增表）。 | 计数口径不同；更新Quota逻辑模型为21总实体，不声称21物理表；DB文件表数按实际。 |
| T03初始化 | 配额初始化和租户创建同MySQL事务。 | 当前TenantService未初始化quota。 | 明确功能缺口，S5-01/S5-02。 |
| T04/T05 | BIGINT非负、enabled false、单文件不聚合；存量Lifetime/Token YYYY-MM。 | 需求文档泛化配额，代码仅静态额度表。 | 细则缺失于需求追踪；在新追踪文件中补齐。 |
| T06/T07/T13 | 追加不可变ledger；transaction、锁、idempotency、唯一终结引用。 | 无Usage/Ledger。 | 未实现；不得把可变RESERVE状态模型引入。 |
| T09/F43-A | DOCX将引用计数/并发协议列为待细化；STORAGE_BYTES删除成功才释放。 | 后续用户明确F43-A物化ref_count并事务维护。 | 该后续明确决定补充了DOCX待细化项；ref_count为物化投影，不能替代有效引用事实/锁行仲裁/异步物理删除后的对账。 |
| T11 Audit | 成功Quota更新+Audit同事务；失败/拒绝独立写审计。 | Audit Entity/Mapper存在，调用链不存在。 | 未实现；S5-01/S5-02。 |
| T12 API | 原文列出具体API和角色。 | 无quota API。 | 未实现；契约任务S5-01/S5-02。 |
| T13 | 完全追加流水、唯一引用、关联推导状态。 | 无流水表/服务。 | 未实现；S5-01/S5-02。 |

## 5. R/F来源查找

项目Workspace内的逻辑模型、物理设计、field reviews、DDL/schema、ADR和需求文档均未检索到R01-R33或F01-F43编号映射。DOCX本身未给出R/F编号映射；第4部分只有实体/字段方向和配额实体表，不能据此推断编号语义。

- R01-R33：全部继续标记“待核对原始编号映射”；已知存在的外键和业务关系只能作为结构事实，不能认定分别满足某R号。
- F01-F42：全部继续标记“待核对原始编号映射”；存在的Entity/列不能证明对应确认字段通过。
- F43-A：用户单独明确补充，作为已确认目标，不反向推断F43-B或F01-F42。
- 配额DOCX附表中的字段方向可直接作为T01-T13的技术方向依据，但字段类型/精确DDL仍需物理设计评审；不能冒充F编号字典。

## 6. 对实施任务和验收的影响

| 任务 | 补充映射 |
|---|---|
| 待决输入（非开发任务） | Q-02/03/04/06缺少方案A原选项；取得原文后更新对应S任务验收，未取得前不得推断。R/F编号来源继续待核。 |
| S1-02/S1-03 权限 | S1-02已完成停用Tenant上下文与无可用活动租户Refresh阻断；S1-03验证逐端点ACL；Q-01多租户会话范围及Q-02/03细节仍待决。 |
| S2-02 文件 | T09→ref_count、同租户SHA去重、DocumentVersion引用、清理claim竞争；F43-A明确物化计数但需对账。 |
| S2-03 Worker | Q-09全状态/协作取消/操作人原因/异步向量清理；Q-10状态职责及完整processing_config快照。 |
| S3-01/S3-02 Profile | Q-11.1/.2完整冻结/删除两套索引/补差回滚/共享集合保护/七天条件清理。 |
| S4-01/S4-02 Chat | Q-05快照权限；Q-07动态N和Token预算、当前会话MySQL历史；20条/80%仅可配置初始技术默认值并由模型配置/Evaluation校准；Q-08已统一为默认24小时且可配置；Q-06删除方案细节待回查。 |
| S5-01/S5-02 Quota | Q-13及T01-T13全部作为验收追踪；TenantQuota模板版本/新租户事务初始化/Usage/不可变Ledger/锁/审计/API/角色/月份/六key。 |
| S6-01 Evaluation | Q-12 100条及分类、12项初始门槛和无20例规则已统一；Profile迁移相对退化阈值仍待决。最终任务映射S6-01。 |
| S6-02 Dashboard | 读取Q-13/Quota聚合数据，不得估算Token；不得突破Q-01停租户边界。 |
| S1-01 Flyway | T01五逻辑实体不等于五新增表；结合已有AuditLog和TenantQuota确定物理表方案。 |
| S7-02/S7-03 发布 | Q-11旧Collection只读与清理条件、Q-13历史流水保留及对账、Q-08事件保存期，纳入备份/保留策略协调。 |

## 7. 未改动与待决事项

本报告区分了用户请求与附件内部的执行边界说明：实际范围由本轮用户请求决定，因此只更新需求文档和路线图；未按附件文字自行修改代码、数据库、migration或ADR状态。

Q-08与Q-12的原始规则已统一；事件超期HTTP语义待接口设计确认，Q-12迁移相对退化幅度/否决项、Q-02/03/04/06缺失的原始选项、Q-13默认额度和告警细节、T06/T07/T11/T13实现级约束仍待确认。R01-R33、F01-F42及F43其他子项没有权威编号映射；F43-A仅由后续用户明确确认。


源码进一步核查表明，文件清理并非完全没有竞争控制：FileObjectService.upload按tenant+SHA对FileObject行加锁；DocumentService.createVersion在同一事务内锁定FileObject并要求AVAILABLE；claimForDeletion锁行并重查DocumentVersion引用，然后置DELETING。F43-A实现应延续此仲裁，而不是另建不相关锁。缺口是ref_count实体/DDL/增减维护与周期性对账；当前清理仍以COUNT引用为准。cleanupClaimed在事务持锁期间执行文件系统删除，需在S2-02中评估崩溃恢复与行锁时长，并维持文件删除成功后才完成状态/释放STORAGE_BYTES的规则。


### Q-11迁移状态机及来源定位补充

DOCX建议的迁移状态链为 QUEUED → COPYING → VALIDATING → SWITCHED → COMPLETED；失败进入 FAILED 或 ROLLED_BACK。具体校验阈值、迁移水位、失败回滚步骤和清理任务仍待细化。S3-01/S3-02的验收按此状态链及Q-11.1/.2数据规则核对，不把ADR-015/016状态或旧设计建议替代Q-11。

来源文件：C:\Users\91947\Downloads\Agent_RAG_架构决策与配额模块设计确认记录_V1.0 (2).docx。已抽取全部236个非空段落及10张表；Q/T范围包括表格内Q-12样本分类、指标阈值和配额实体字段方向。



## 最终基线更正（2026-12-02）

原始DOCX中的明确确认足以解决Q-08和Q-12冲突，不再把它们列为待决策：
- Q-08按已确认方案A：SSE事件默认保留24小时且可配置。decision-register的DR-11、baseline及interface trace已同步；此前7天事件保留仅为派生文档值，现已被原始确认覆盖。Q-11旧Embedding Collection保留7天是另一条规则，保持不变。
- Q-12按已确认方案A：100条分类、12项初始指标阈值逐项判定、不设至少20例门槛；阈值为初始工程标准而非永久承诺。DR-08、baseline、interface trace及S6-01已同步。Profile迁移相对退化幅度/否决指标仍待决策。
- R01-R33、F01-F42及F43其他子项仍未在需求、历史决策、ADR、数据库和实现文档中找到可靠编号映射，全部待核对。F43-A只依据后续明确要求映射到S2-02，不外推其他F编号。

