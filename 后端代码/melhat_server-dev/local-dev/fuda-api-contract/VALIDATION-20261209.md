# 福大告警分类修订 2.0.2

本文件保留 2.0.2 的历史实现和验收记录。当前版本为 2.0.3，新增安全带 `27/44/46` 转换，详见 [2.0.3 发布记录](VALIDATION-20261209-2.0.3.md)；本目录的映射字典和 OpenAPI 已随当前版本更新。

本修订仅启用已确认的九个厂家原始码 `1/2/3/4/5/6/7/11/12`，对应脱帽、离开工作区域、高温、跌落或撞击、进入禁区、静默、SOS、近电、登高。完整字典见 [alarm-mapping.json](alarm-mapping.json)。其他原始码继续返回 `UNKNOWN`，保留原始码及已有原始名称，不推断额外告警类型或设备能力。

云端于 2026 年 12 月 9 日 18:49:44（北京时间）完成发布，运行包哈希与候选一致。仅业务后端在 18:49:19 至 18:49:44 停止重建，约 25 秒；没有恢复或重写数据库。发布后三个公网数据接口及兼容性检查全部通过。本次按用户安排暂不进行实机实时上报或物理告警触发验收。

## 实现与兼容边界

- 核心生产改动仅为 `FudaMapping.alarm()` 的响应转换及新增 `FudaAlarmTypes`。设备报文解析、接入网关、业务持久化、数据库结构、鉴权、游标及位置/状态转换均未修改。
- 按设备类型、直连协议及历史来源证据识别字典；码 `1` 仅适用安全帽，安全带同码保持 `UNKNOWN`。普通 `ca_sos/type=7` 在通用字典证据满足时与独立 SOS 路径统一为 `SOS`，独立 SOS 路径保持原优先级。
- 安全带存在经过确认的自定义告警编号配置。仅原日志标题精确为接收器默认的 `安全带告警（原始码）`（兼容配对英文括号）、标题原码一致且不存在非 `null` 的 `alarmFeature` 时，才采用通用字典。自定义标题、缺失或不明确的历史标题、配置字段异常均保守返回 `UNKNOWN`；不按中文标题推导其他类型，也不使用当前设备配置重新解释历史。
- 原始码继续按原有字段上限返回字符串，不将 `01`、`1.0`、`1e0` 等解释为 `1`。已确认映射的原始名称缺失时补充厂家字典名称；未映射的记录保留已有原名，缺失仍为 `null`。
- 九个已确认映射、十一项预留枚举及 `UNKNOWN` 合计仍为原协议的 21 个枚举值。无新增字段、接口路径或枚举值，不根据电量、佩戴、双钩状态自行生成告警。

## 已完成验证

| 验证 | 结果 |
| --- | --- |
| TDD 失败验证 | 新测试先执行：57 项、21 项预期失败、0 错误；随后才收紧映射并加入安全带保护 |
| Maven reactor 编译与白名单回归 | 160 项通过，0 失败、0 错误、0 跳过 |
| 九码矩阵与来源保护 | 九码、其他码、旧安全帽来源、协议冲突、未知/空/畸形码、独立 SOS 优先通过 |
| 安全带自定义编号保护 | 默认标题与原码一致才分类；防双解、静默等特异配置标题及不明确历史保持 `UNKNOWN`，不读取当前配置重解历史 |
| 历史分页及报警日志 | 原始日志、事件 ID、时间、授权范围、重复页、游标和水位行为保持 |
| 新旧推送兼容 | 新捕获消息共用转换；旧持久化正文不改写，重试仍投递原内容，业务处置不重复入队 |
| 鉴权与请求过滤 | 既有签名、nonce、防重放、授权及过滤测试通过 |
| 设备上报兼容 | 安全帽/安全带协议、带业务入库及功能配置测试通过；使用合成报文和隔离测试数据 |
| 协议与字典 | 两份 OpenAPI、请求/响应及推送示例通过校验；Java 与 JSON 九码字典一致，字段约束及原 21 枚举不变 |
| 云端离线 smoke | 候选 JAR 在云端原运行镜像及同 JRE、禁用网络的容器中通过 46 个合成场景；未启动 Spring、未连接数据库 |
| 与云端当前版本比较 | `FudaMapping` 除 `alarm()` 外的 15 个方法语义一致；候选仅改动三个 class 条目，其余 JAR 条目内容未修改 |
| 对外简表 | 九种已确认类型加 `UNKNOWN`，一页 Word；内容校验和逐页渲染检查通过 |

本地 Maven 测试使用 Mockito、直接实例化及 UUID 命名的 H2 内存库，未启动业务 Spring Boot，未连接日常 MySQL/Redis 或设备网关。未运行 `FudaPushMySqlTest`，未设置其端口参数。测试记录位于 `output/福大告警发布-20261209/qa/focused-red.log`、`backend-final.log`；离线程序为同目录的 `AlarmReleaseSmoke.java`。

在后端根目录可复现本地回归：

```powershell
mvn -B -pl ruoyi-admin -am `
  '-Dtest=FudaAlarmTypesTest,FudaMappingTest,FudaQueryServiceTest,FudaAlarmJournalTest,FudaPushCaptureTest,FudaPushOutboxTest,FudaAuthTest,FudaControllerTest,FudaRepeatableFilterTest,FudaRedisNonceStoreTest,DirectHelmetProtocolTest,DirectBeltProtocolTest,BeltAlarmNamesTest,DeviceFeatureConfigurationTest,DirectBeltIngestTest' `
  '-Dsurefire.failIfNoSpecifiedTests=false' '-DfailIfNoTests=false' test
```

在已有 `jsonschema` 和 `openapi-spec-validator` 的隔离 Python 环境执行 `python local-dev/fuda-api-contract/verify_contract.py`，可复验协议、示例、结构兼容及字典一致性。离线 smoke 固定输出为：

```json
{"suite":"alarm-nine-code-release","cases":46,"passed":true}
```

## 云端候选与备份

本次沿用云端已运行 JAR 为基线，不用整个本地 JAR 覆盖现有版本。补丁仅涉及以下三个条目：

- `BOOT-INF/classes/com/ruoyi/fuda/FudaMapping.class`
- `BOOT-INF/classes/com/ruoyi/fuda/FudaAlarmTypes.class`
- `BOOT-INF/classes/com/ruoyi/fuda/FudaAlarmTypes$Result.class`

| 项目 | 已核实值 |
| --- | --- |
| 云端发布与备份目录 | `/home/admin/wearables-cloud-production-20261105/releases/fuda-alarm-20261209-20261209T104754Z` |
| 基线 JAR SHA-256 | `4106a7ee45b406e618252355b2c62b776cf63e3e9278f680c32272bdca7b9d97` |
| 候选及发布后 JAR SHA-256 | `6b3d58336bfeeea575349e69c855f06c2688f0c90cca4e62ec52ff70c35e5ceb` |
| 数据库备份 | 全量 single-transaction 导出，gzip 完整性检查通过；SQL 解压大小为 546,975,890 字节 |
| 切换前对外报警日志 | 309 条，最大/已提交序号 476，保留水位 167 |
| 切换前设备接收日志 | 58,530 条，待处理 0 条 |
| 发布状态 | `deployed`，2026-12-09T10:49:44Z，未执行数据库恢复 |

## 发布后公网验收

发布后首次外网验收 11 项全部通过，记录为 `output/福大告警发布-20261209/qa/public-after-20261209T104943Z.json`。

| 验证 | 真实公网结果 |
| --- | --- |
| 位置接口 | HTTP 200、code=0，返回两台授权设备；位置均为 `STALE` |
| 设备状态接口 | HTTP 200、code=0，返回两台授权设备；均为 `OFFLINE` |
| 报警接口 | HTTP 200、code=0；首 100 条保留的真实历史报警从 100 条 `UNKNOWN` 更新为 22 条 `IMMOBILITY`、1 条 `HELMET_REMOVED`、77 条 `TEMPERATURE_HIGH` |
| 历史身份、时间及位置 | `historicalIdentityTimePositionPreserved` 通过 |
| 相同游标重复读取 | `sameCursorRepeat` 通过 |
| 持续分页去重 | `continuationWithoutDuplicates` 通过 |
| 缺失及错误签名 | 均拒绝，HTTP 401 |
| 未授权设备 | 拒绝，HTTP 403 |
| 重放请求 | 拒绝，HTTP 409 |
| 全量保留历史分页 | 四页分别为 100、100、100、9 条，合计 309 条，309 个唯一事件 ID，无重复；各页 HTTP 200、code=0 |
| 全量历史分类 | 143 条 `IMMOBILITY`、1 条 `HELMET_REMOVED`、164 条 `TEMPERATURE_HIGH`、1 条 `SOS`；本次保留的 309 条记录中无 `UNKNOWN` |
| 发布后短时连续查询 | 随后以约 10 秒间隔执行三轮位置、状态、报警查询，全部 HTTP 200、code=0；位置/状态各返回两台，报警末游标均返回 0 条，正常表示无新增 |

两台设备本次未进行实机测试，因此离线、陈旧数据按实际状态返回。历史快照及分类查询成功不代表已重新验收实机持续上报或九类物理告警能力。

完整历史及连续查询证据为 `output/福大告警发布-20261209/qa/public-fullhistory-after.json`。本次使用合法历史起点分页，未清空或重置福大的现用游标。

## 发布后云端观察与对账

脱敏发布回执已下载至 `output/福大告警发布-20261209/qa/cloud-receipt.json`，观察完成时间为 2026 年 12 月 9 日 18:52:04（北京时间）。

| 对账项目 | 切换前、切换后、观察阶段 |
| --- | --- |
| 设备接收日志 | 三个阶段均为 58,530 条，最高接收序号 58,530，待处理 0 条 |
| 对外报警日志 | 三个阶段均为 309 条，最大导出序号 476 |
| 报警游标水位 | 三个阶段已提交序号均为 476，保留水位均为 167 |
| 后端运行状态 | `running=true`、`restartCount=0`、`oomKilled=false`，运行包哈希与候选一致 |
| 其他容器保护 | 除本次业务后端外的 48 个容器（包括原已停用容器）身份、运行状态、启动时间和重启次数均保持切换前状态 |

备份、候选测试、正式切换、授权公网查询、全量历史分页及发布后观察均已完成。原数据和水位对账一致，未执行数据库恢复。上述短时观察与历史查询不能替代后续实机持续上报及各类告警的现场验收。

## 历史兼容与回滚

1. 此修订没有数据库迁移。保留的历史报警在查询时动态分类，重读同一事件可能获得更具体的类型及名称，但原始日志、事件 ID、发生时间、接收时间和游标不变。缺少足够来源证据的历史记录继续 `UNKNOWN`。
2. 已消费的旧事件不会自动重发。福大如需补齐历史分类，应共同确定仍保留的数据范围与合法重读游标，按 `sourcePlatform + eventId` 更新分类；不清空现用游标，不将旧事件当作新增报警。
3. 升级前已进入推送队列的正文保持冻结。旧推送仍可能携带 `UNKNOWN`，新生成消息使用本次映射。本次发布不启用推送，也不补推历史。
4. 若需要回滚，恢复本次保存的基线运行包及对应配置；不要求改写、清理报警日志或重置游标。已向福大输出的分类不会因回滚被自动撤回。

同版本配套协议文件为 `openapi.json`、`alarm-mapping.json` 及 `examples/` 下的示例。新版九码说明为本次实际发布范围；此前 2.0.1 的十三码说明不作为本次发布依据。
