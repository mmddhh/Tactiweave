# DNDTurn 开发指南

全仓库适用。范围和构建环境见 [README.md](README.md)。玩法主目标为 `targets/neoforge-26.1/`，其他 target 只维护构建边界。用户本次明确要求优先于仓库约定。

## 开始任务

- 先看 `git status --short` 和相关文件的差异，保留已有改动。合并代码前核对目标分支、共同祖先及源提交是否已纳入。不要强推或自动发布。
- 从真实入口追到状态写入和玩家可见结果，检查失败、取消和重复请求。玩法未定时保留已确认行为，先做不受影响的部分。
- 优先扩展已有实现，不另建过程管理器、通用工作流或空转发层。移动状态时一并迁移创建、推进、取消、合并、卸载、恢复和销毁。

## 到哪里改

`common/src/main/java/cc/sighs/dndturn/` 只放 Java 17 的 `domain` 和 `application`。依赖方向为 application → domain。两者都不依赖 Minecraft、loader、Mixin、平台 Codec、网络或渲染 API。

主目标平台代码在 `src/main/java/cc/sighs/dndturn/platform/`。各 target 独立打包，不做 split package 或 universal jar。Mixin 只调用窄入口。

| 任务 | 从这些类查起 | 职责边界 |
| --- | --- | --- |
| 成员、敌对、先攻、回合、费用 | `EncounterAuthority`、`TurnScheduler`、`ActionEconomy` | Encounter 唯一裁决，缓存、索引和客户端只读派生结果 |
| 角色、资源、条件、触发 | `ActorStates`、`ActorStateAuthority`、`EffectWave` | Actor 持有状态和效果实例，Encounter 决定行动与反应资格 |
| 玩家和 AI 行动 | `ActionRequests`、`MobTurnStrategies` → `ActionExecutionCoordinator`、`PlanAdmission` | 共用能力发现、意图、校验、授权和结算。AI 不伪造玩家或网络包 |
| 移动、伤害、投射物 | `MovementExecutionCoordinator`、`DamageResolution`、`ProjectileExecutionCoordinator` | 平台执行获准步骤并记录原版结果，不重复判命中、扣费或减伤 |
| 场地、调度、合并 | `EncounterLifecycleCoordinator`、`MergeMigration`、`RegionalScheduledTicks` | `EncounterMerge` 提交规则，平台迁移世界任务并同步客户端 |
| 保存、恢复 | `RuntimeCheckpoints`、`CombatRecoveryCandidate`、`RecoveryAudit` | 分开处理纯值校验、运行状态重建和世界效果对账 |
| 输入、镜头、显示 | `ClientSession`、`ClientTacticalPlan`、`CameraRig` | 客户端提交意图，只用服务端确认事实更新表现 |

## 改行动时沿执行顺序检查

1. 能力发现、预览、调查和 AI 评分使用不可变快照与有界只读上下文，不改变世界。限制载荷和计算量。选槽走独立命令，等服务端确认后再查询，不能靠延迟一 tick 猜测结果。
2. 提交时，服务端从连接确定玩家，核验世代、规则修订、能力来源、执行者与目标实例、选槽证据及权限。拒绝请求时返回稳定原因码并说明能否重试。接近后和关键步骤前复验，目标失效不换人。
3. operation ID 负责去重，同 ID 同负载返回已有结果，冲突拒绝。permit / lease 限定执行对象、范围和期限。先完成可预判校验，再按行动接受边界扣费一次。查询和接近不扣攻击动作。
4. 规则写入避免半提交。分别观察实际伤害、吸收、免疫、取消、消耗、生成、改块和状态变化。中断保留已发生效果，证据不足保留 `UNKNOWN`，不自动退款或重放。
5. 每个操作只有一个终态。完成、中断、恢复均幂等释放，清理成功不能证明效果成功。已发布快照和历史不可改写，纠正时追加对账记录。

## 接入生物与原版行为

- 物种数据从主目标 `src/main/resources/dndturn-content/default-mobs.json` 和 `MobDefinitionLoader` 查起。检查 `ContentMobActions` 是否支持该类型、AI 能否选中该动作。
- 专属行为放在 `server/builtin/`，通过 `BuiltinAdapters` 注册。通用框架不导入具体物种，客户端显示独立注册。
- 通用 Mob、物品、方块入口默认开放，专用适配优先。限制来源、范围、保护和预算，避免类型或命名空间白名单。分清方块自身免费交互、手持物品使用和后续菜单操作。未知过程不能无限执行。对同 JVM 模组直接写世界不作沙箱保证。

## 改场地、时间或存档时

- **field** 以参战玩家为锚点，默认半径 35，在移动结束和回合边界跟随。成员资格与模拟范围分开，非敌对 Mob 不自动入场。场外行动仍检查阶段、实例、资源、加载、保护与效果范围。合并阈值和环境托管范围沿用场地几何。
- 场地更新或**合并**时先有界采样并校验加载与归属，再提交规则、更新内容绑定、索引、队列和持久化状态，最后通知客户端。合并规则已提交而绑定未完时，暂停相关模拟并按提交证据修复。几何变化不得多发资源或环境步。
- 每场恰有一个**环境参与者**，排在实体后，不建 Actor。托管过程只按获准步骤或指定回合边界推进。等待、未加载、全局冻结和早退都不消耗预算。同意与反应的真实时间窗口单独计时。
- 保留原版普通 tick、物理、同步交互和响应，只门控主动行为与明确托管的过程。延迟任务不继承发起许可。禁止全局冻结、长期 `setNoAi`、补跑完整实体 tick、强加载或用整个区块代替精确场地。
- 跨域、合并、释放和恢复时，逐类核对计划刻、方块事件、方块实体和投射物的**调度归属**。每项只由一方推进，保留剩余延迟、顺序、去重和自然结束条件。
- 活动场次沿用建场捕获的设置、内容和能力语义。**恢复**时先撤销旧许可，等待玩家登录和区块自然加载，再核对成员、实例、来源和任务归属。继续执行须重新授权，不能凭 UUID 或旧回执恢复许可。
- 在用户通过仓库文档明确模组已发布之前，**只维护当前格式**的活动保存与恢复。删除旧存档或配置迁移、旧协议、API 别名及兼容补值，不加 schema / protocol 格式版本。损坏或不兼容的数据保留原文并拒绝。保留服务器世代、能力语义版本、运行修订和 operation ID。此限制不涉及 Minecraft、loader 或第三方适配。

## 平台引用与客户端

- 在正确逻辑侧和线程访问原版对象，使用前核对当前实例。执行上下文与持久检查点分开。规则、存档、载荷和历史只存值，不持有 Entity、Level、Connection、Navigation 或 Brain。异步只处理已捕获的纯值。
- 重连或换世界清空过期状态，迟到响应不能复活选择或覆盖新请求。UI 消费的输入不得穿透。表现不推进实体、物品、药效或游戏时钟。战术镜头独立于玩家身体，不挪动玩家。保留空日志面板，不恢复第一人称切换或战斗文本日志。临时调试件不进入正式协议。

## 如何验证与交付

按改动选择能观察到结果的最小检查。各工程共用 `common/build` 时串行运行。平台命令在 `targets/neoforge-26.1/` 下用 JDK 25 执行。

| 改动 | 检查 |
| --- | --- |
| 纯规则 | 仓库根目录运行 `.\gradlew.bat -p common test`，需 JDK 17 toolchain |
| 平台逻辑或打包 | `.\gradlew.bat test` 或 `.\gradlew.bat build`。build 只编译 GameTest，根工程默认构建不含 26.1 |
| 原生事件、队列、世界副作用 | `.\gradlew.bat runGameTestServer`，可用 `-PgameTestSelection=dndturn:gate_melee` 选择相关用例 |
| 物种动作 | `python -B scripts/autojs/runner/launch.py --mob minecraft:guardian`，替换为目标物种。物种、动作 ID 或顺序变化时同步 `scripts/autojs/manifest.json` |
| 联机或续战 | 同一启动器分别用 `--suite multiplayer` 或 `--suite recovery`。在 `build/autojs/` 区分 `FAIL`、`BLOCKED` 和 `NOT_RUN`，未运行不算通过 |

按实际观察报告功能范围，不能仅凭套件名推断覆盖。

- **专属动作**要核对实际选招、费用、命中或豁免、世界效果和持续时间。基础战斗通过只证明该场景跑通。
- **多人合并**要先看到两个独立场次 ID，再核对合并后的先攻、资源、唯一环境参与者和两端投影。共同入场只验证入场流程。
- **跨进程续战**要看到新服务器世代、原场次恢复和下一次实际推进。核对未完成的效果没有丢失、重放或重复扣费。

**默认不新增测试文件。** 只保留长期不变量，先复用现有用例。新增断言时说明缺少的保证、现有覆盖为何不足以及为何需要该测试层。GameTest 只覆盖纯规则无法验证的平台行为。删测前核对独有回归，禁止弱化断言。临时探针、截图和像素快照不固化，测试和夹具不进发布包。

交付说明实际行为、执行过的检查和未验证范围。项目文档只维护 README 和本文件，不写阶段进度、测试计数或额外验收清单，不另建阶段测试框架。
