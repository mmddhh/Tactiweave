# Tactiweave 与 TWClassical 重构与修补待办

远端源码复审实施文档  ·  2026 年 11 月 30 日

审查对象为 mmddhh/dndturn26.1 的 dev_ 分支，固定提交 c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a。文档只列当前待做项；各项源码链接均固定到该提交。

## 实施总览

### 下一轮实施目标

先关闭当前可玩链路中的计费、权限、治疗、弹药和恢复缺陷，再迁移规则所有权并扩展职业内容。优先让一次行动从选择、校验、扣费、世界效果到保存恢复具有一致结果。

| 编号 | 发布前优先修补 | 交付结果 |
| --- | --- | --- |
| R01 | 动作退款及费用组合漏扣 | 按操作精确退费；额外攻击不换成完整行动 |
| R02 | 行动额度与资源池分离结算 | 费用记录关联操作；中断和重启可收敛 |
| R03 | 经验命令权限与异常回血 | 非管理员不能调试加经验；刷新上限不隐式治疗 |
| R04 | 起始弓弩和铁制弹药不一致 | 仅使用起始物品即可完成一次真实发射 |
| R05 | 治疗真言目标与接近路径 | 可先选目标；候选位置视线与范围正确 |
| R06 | 治疗及休息缺少统一结算回执 | 同操作只治疗和扣费一次；未知结果不重放 |
| R07 | 缺失内容影响全局恢复和角色入口 | 保留原数据，隔离相关角色，明确不可用原因 |

P1 指下一轮发布前应关闭的正确性问题。P2 指扩大 Classical 内容规模前应完成的边界与内容任务。R11、R12 中尚无消费者的扩展，随首个需要它们的玩法一起交付。

### 后续工作分组

R08—R10：迁移角色政策和旧存档升级逻辑，建立内容驱动的预览与有界发现。R11—R12：接通资源触发、效果生命周期、可选择反应与维持关系。R13—R16：统一规则基线，落实特性授予、装备和人物选项，再交付可验收的玩家内容。R17：把对应场景纳入真实执行的验收门槛。

实施边界沿用现有 ActorStateAuthority、EncounterAuthority、执行协调器和目录绑定机制；新接口名在本文件中均为设计建议。每个修补任务须配套修改相关 owner，不另建第二套资源余额或行动状态。

**源码依据**

- [AGENTS.md（1-24 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/AGENTS.md#L1-L24)

## R01 修正动作计费与退款

P1  ·  core  ·  两个退款不变量已用当前实际 Java 类复现

### 待修补问题

拉弓开始时，首次攻击消耗完整行动，额外攻击只消耗动作序列中的一次步骤。取消时却只按 actor 调用 refundAction，统一增加 actions，并以基础回合额度限制退款。退款没有绑定被取消操作实际扣除的费用。

| 取消场景 | 当前实际结果 | 应保持的状态 |
| --- | --- | --- |
| 完成第一箭后取消第二箭 | actions 1<br>stepsLeft 0 | actions 0<br>stepsLeft 1 |
| 动作如潮获得第二行动后<br>取消一次尚未发射的拉弓 | refund 返回 false<br>actions 1 | 恢复本次扣除<br>actions 2 |

另一个费用漏洞来自允许声明的 BONUS + LEGAL_ATTACK：手动通道会检查 bonus，但在该提交边界只扣 ACTION；publish 又只处理 ACCEPTED_EFFECT。后续副手攻击或第三方内容可成功执行而保留 bonus。此项来自源码追踪，尚未运行平台端复现。

### 实施步骤

1. 为接受的操作保存扣费回执，记录完整行动、序列步骤、bonus 或 reaction，以及对应 sequence、step 和是否已撤销。回执随操作历史和 checkpoint 保存。
2. 取消按该回执执行一次性逆操作。首次动作取消应撤回它创建的未执行序列；续次攻击取消只返还该步骤。不要用 isUsingItem 推断是否可以退款。
3. 统一手动与触发通道的 Resource × CommitPoint 分派。每种允许构造的组合都必须有明确校验与扣费逻辑；暂不支持的组合在注册阶段拒绝。

### 验收条件

- 首次拉弓、续次拉弓、额外行动后的拉弓分别取消，精确恢复对应额度；重复取消不能重复退款。
- 已发射、已经产生副作用或结果 UNKNOWN 的操作不退款；保存恢复和遭遇合并不改变判定。
- 注册 MANUAL + BONUS + LEGAL_ATTACK 测试能力，首次扣费、第二次拒绝；所有允许的费用组合执行参数化测试。

**源码依据**

- [common/src/main/java/cc/sighs/tactiweave/domain/encounter/ActionEconomy.java（48-60 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/encounter/ActionEconomy.java#L48-L60)
- [common/src/main/java/cc/sighs/tactiweave/domain/encounter/ActionEconomy.java（112-116 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/encounter/ActionEconomy.java#L112-L116)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/ActionExecutionCoordinator.java（915-936 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/ActionExecutionCoordinator.java#L915-L936)
- [common/src/main/java/cc/sighs/tactiweave/domain/encounter/EncounterAuthority.java（1308-1322 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/encounter/EncounterAuthority.java#L1308-L1322)
- [common/src/main/java/cc/sighs/tactiweave/domain/encounter/EncounterAuthority.java（1426-1441 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/encounter/EncounterAuthority.java#L1426-L1441)
- [common/src/main/java/cc/sighs/tactiweave/domain/ability/ActionCost.java（15-20 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/ability/ActionCost.java#L15-L20)

## R02 统一多项费用的结算与恢复

P1  ·  core 主责  ·  Classical 接入  ·  依赖 R01 的精确扣费回执

### 待修补问题

CharacterResources.reserve 自行生成 reservation UUID。ClassFeatures 和 HealingWord 先预留资源，再接受行动或回合增益，之后确认资源并执行治疗。这些步骤分属不同账本。resourceHolds 仅保存 reservation 到 costs 的映射；AbilityCheckpoint 不引用该预留，取消和恢复流程也缺少按操作查找 hold 的关联。

因此，多池资源内部校验不能覆盖“回合额度、职业资源、世界效果”的整体一致性。接受记录已写入而通知失败、资源确认失败或进程在中间阶段终止时，当前记录不足以安全决定释放、确认或保留未知。

### 实施步骤

1. 以根操作建立唯一费用记录，关联 actor 实例、遭遇、绑定的规则版本、回合扣费回执、资源预留、接受边界和最终结果。内容动作提交费用声明，不再自己组合随机预留与局部 try/catch。
2. 先预检全部费用和前置条件，再建立可恢复的预留记录。接受时按同一记录确认各账本；通知客户端放在提交结果之外，通知失败不能改变费用事实。
3. 把拒绝、取消、退出、死亡、合并、卸载和重启接到同一结算入口。恢复逐项对账，不依据“找不到执行对象”就退款。
4. 不要假设 Minecraft 世界与多个 SavedData 文件具有物理原子性。用持久化阶段和结果证据处理中断窗口；仅缺少 ACCEPTED 记录不足以退款，不确定时保留 UNKNOWN。

| 可恢复阶段 | 必须保持的规则 |
| --- | --- |
| 确认未接受且未执行 | 证据确认未接受且未开始世界效果，未确认占用才可释放 |
| 已经接受 | 费用只确认一次；重试返回同一操作结果 |
| 世界效果未知 | 保留费用与效果关联证据；禁止自动退款或重放 |
| 已经终结 | 重复请求、取消和恢复不能再次改变余额或世界 |

### 验收条件

在预检后、预留后、ACCEPTED 后、资源确认后、世界效果后和终结后分别注入失败，再以同一存档启动第二个普通专服进程。要求无孤立 hold、无重复收费、无自动重放未知效果。动作如潮、回气、防御特性和治疗真言都必须使用同一协议。

**源码依据**

- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterResources.java（49-65 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterResources.java#L49-L65)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassFeatures.java（59-72 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassFeatures.java#L59-L72)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java（103-121 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java#L103-L121)
- [common/src/main/java/cc/sighs/tactiweave/domain/actor/ActorPersistentState.java（8-27 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/actor/ActorPersistentState.java#L8-L27)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/checkpoint/AbilityCheckpoint.java（11-17 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/checkpoint/AbilityCheckpoint.java#L11-L17)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/ActionExecutionCoordinator.java（758-762 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/ActionExecutionCoordinator.java#L758-L762)

## R03 与 R04 修补经验和起始弹药

P1  ·  两项可独立推进的当前玩法修补

### R03 限制调试经验并分离生命值刷新

TacticalCommands 的 character xp add 分支没有管理员权限条件。PlayerCharacterService.addExperience 每次都调用 applyMaxHealth，后者在设置最大生命值后把当前生命值设为 min(maxHp, getMaxHealth)，通常恢复到满血；增加 1 XP 且没有升级也会触发。

1. 给调试加经验命令增加管理员门槛，或仅在明确的开发配置中注册。正常奖励接入带稳定 operation ID 的奖励入口。
2. 分开“创建时初始化生命值”“更新最大生命值”和“治疗”。升级或体质变化如何影响当前生命值，由 Classical 的规则明确决定。
3. 对未升级、升级、体质变更和其他属性变更分别验证。非管理员不能调试加 XP；受伤角色加 1 XP 不升级时当前 HP 不变；同一奖励不能重复入账。

**源码依据**

- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/bootstrap/TacticalCommands.java（53-56 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/bootstrap/TacticalCommands.java#L53-L56)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/PlayerCharacterService.java（79-117 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/PlayerCharacterService.java#L79-L117)

### R04 统一武器与弹药的发放发射和命中

起始包给出自制长短弓配铁箭、轻弩配铁弩矢；RangedBehavior 的弹药检查仅接受 Items.ARROW。铁箭、弩矢注册为普通 Item，命中端又识别这些物品 ID。现有箭 tag 不能消除这三段语义不一致。

1. 让 Classical 定义武器与弹药的兼容关系、投射物工厂和数值来源。发射校验、选择、消耗与命中共同使用发射时绑定的数据，core 负责发射过程、飞行和结果回执。
2. 核对当前 Minecraft API 对 ArrowItem 或其他投射物创建契约的要求；仅删除 Items.ARROW 判断不足以证明可发射。将 core 命中端的铁箭和铁弩矢特判移到内容适配器。
3. 新建生存模式游侠、游荡者及使用轻弩的起始包，仅用起始物品完成发现、预览、发射和命中。验证错配弹药、空弹药、取消、已发射后取消及相同请求重试；正确弹药只扣一次。

**源码依据**

- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/action/RangedBehavior.java（25-42 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/action/RangedBehavior.java#L25-L42)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/characters/DndEquipmentItems.java（32-35 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/characters/DndEquipmentItems.java#L32-L35)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/projectile/ProjectileExecutionCoordinator.java（660-670 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/projectile/ProjectileExecutionCoordinator.java#L660-L670)
- [targets/neoforge-26.1/TWClassical/src/main/resources/data/twclassical/tactiweave/catalog.json（10-14 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/resources/data/twclassical/tactiweave/catalog.json#L10-L14)

## R05 修正治疗真言的目标与接近路径

P1  ·  客户端状态与服务端几何共同修补  ·  长期预览契约见 R10

### 待修补问题

HealingWord 同时支持 SELF 与 ENTITY。ClientTacticalPlan.selectBehavior 只要发现 SELF 就调用自目标提交路径，因此从能力栏选择治疗真言会进入自施法，而不是先让玩家选择受术者。实体右键 offer 路径也应纳入验收，避免只验证一条入口。

服务端 canExecute 的距离使用候选 feet，但视线使用施法者当前实体的 hasLineOfSight。当前站位被墙阻挡时，可绕到的候选位置也会被否决。同时，技能范围为 12 格，却继承 approachRadius 为 4 的默认值，搜索会遗漏更近的合法施法站位。

### 实施步骤

1. 只有 SELF_ONLY 或显式声明“立即自用”的能力可以选中即提交。SELF + ENTITY 必须进入目标选择，选自己也应由明确输入触发。
2. 从候选脚点加眼高计算候选视线；范围、LOS 与候选搜索范围使用同一份绑定参数。真实提交和接近完成后，再从实际实体位置验证。
3. 调整 SELF + ENTITY 选择时保留 queryId、revision、encounter generation 和 round 的过期回复检查，补混合目标回归：取消后旧查询不能触发施法，切换目标后旧 offer 不能替代新选择。
4. 保持原选目标身份与来源版本；接近期间目标失效时返回明确拒绝，不静默改成自己或其他目标。

### 验收场景

| 场景 | 必须观察到的结果 |
| --- | --- |
| 能力栏选择治疗真言 | 不施法不扣费，等待选中自己或另一参与者 |
| 12 格内无遮挡 | 直接施法，没有不必要的接近移动 |
| 超出范围 | 到最近可施法位置停止，不强制进入目标 4 格内 |
| 隔墙但存在绕行路线 | 候选站位可见即可进入合法路线搜索 |
| 取消后旧查询返回 | 旧回复不提交、不治疗、不消耗法术位 |
| 另一个真实玩家成为目标 | 能力栏与实体菜单的合法性、费用和治疗结果一致 |

当前相邻怪物治疗的 GameTest 不能代替以上输入、多人和路径场景。几何单元测试与真实客户端输入应分别验证。

**源码依据**

- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java（31-34 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java#L31-L34)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java（98-101 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java#L98-L101)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/client/action/ClientTacticalPlan.java（224-232 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/client/action/ClientTacticalPlan.java#L224-L232)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/ability/MinecraftAbilityFacts.java（38-40 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/ability/MinecraftAbilityFacts.java#L38-L40)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/ActionExecutionCoordinator.java（460-468 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/ActionExecutionCoordinator.java#L460-L468)
- [targets/neoforge-26.1/src/gameTest/java/cc/sighs/tactiweave/platform/server/encounter/GateMeleeChecks.java（210-227 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/gameTest/java/cc/sighs/tactiweave/platform/server/encounter/GateMeleeChecks.java#L210-L227)

## R06 为治疗和休息建立统一结算回执

P1  ·  core 数值端口与 Classical 规则协作  ·  依赖 R02

### 待修补问题

回气、治疗真言和生命骰治疗在内容代码中直接调用 heal；长休直接 setHealth(max)。AbilityObservations 已能采样主体和实体目标的 HP，仍需补齐治疗请求自身的稳定身份、已解析数值、接受结果和恢复语义。当前 CombatNexusAdapter 只有伤害提交与回执入口。

### 实施步骤

1. 由 Classical 计算治疗规则，形成绑定施法者、目标实例、技能来源、已掷骰结果、最终量和根操作 ID 的请求。core 负责授权、去重、提交阶段与结果证据。
2. 核实当前 CombatNexus 公开能力，将数值应用接入统一端口。若当前依赖没有治疗接口，应先明确并补充公开适配契约，不在文档或实现中假设不存在的 API。
3. 将治疗与 R02 的费用记录关联。费用已接受、治疗被修改或拒绝、调用后结果未知等情况，要有明确回执；恢复不能重新掷骰或自动治疗。
4. 把整次休息关联到稳定结算记录：当前先标记本 tick 已处理，再执行资源恢复、生命骰、治疗和长休完成标记，最后写 elapsed。后续失败时，新 tick 可能以新操作 ID 再次跨过相同计时边界。单次资源交换的原子命令不足以覆盖这些阶段；须补整次休息的恢复判据。

### 治疗验收

- 同一操作重试只治疗、扣费一次；插件修改或拒绝治疗后，回执与实际 HP 一致。
- 在预留后、接受后、治疗调用后和完成回执前注入异常，不能退款后再次治疗。
- 自己、另一玩家和怪物目标均保留正确来源；恢复已提交操作时不重新掷骰，UNKNOWN 不自动重放。

### 休息验收

在实际连续经过 1000 与 8000 ticks 的路径上验证短休和长休，并测试移动、受伤、进入遭遇、死亡、换维度和掉线中断。睡眠投票未通过不得通过睡眠跳时结算长休，正常计时恢复另按 elapsed 验证；重复事件不能重复恢复或消耗生命骰；24 小时长休限制要跨重启保持。法师与术士的恢复交换必须同时验证消耗和恢复量，资源不足时不能部分恢复。

休息规则仍归 Classical。core 提供可恢复的费用与数值应用机制，不把“一小时”“长休”或职业恢复公式写回框架。

**源码依据**

- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassFeatures.java（59-72 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassFeatures.java#L59-L72)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java（103-121 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java#L103-L121)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassicalRest.java（55-105 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassicalRest.java#L55-L105)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassicalRest.java（145-171 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassicalRest.java#L145-L171)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/AbilityObservations.java（34-46 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/AbilityObservations.java#L34-L46)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/damage/CombatNexusAdapter.java（43-86 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/damage/CombatNexusAdapter.java#L43-L86)

## R07 隔离缺失内容并统一角色入口

P1  ·  core 持久化与界面可用性  ·  与 R02 共用恢复语义

### 待修补问题

准备治疗真言会把 twclassical 的 learned grants 持久化。ActorSavedData 解码和恢复时立即 require 当前定义；一个定义缺失可进入 ActorStateAuthority 的全局 recoveryFailure，导致所有 actor 的 state 查询不可用。原存档会被保留，但故障范围没有限制到真正相关的角色与遭遇。

仅 core 的手动角色入口也不完整：C 键请求可直接进入 CharacterOptions.send；已有角色的角色卡会 requireClass。没有角色内容或引用内容缺失时，仍可能收到空页面或晚期异常。

### 实施步骤

1. 先解码 definition reference 等值数据，再单独进行 provider、定义 ID 与语义版本的依赖预检。缺失引用不能使整个 actor 文件解码失败。
2. 对受影响角色及相关遭遇建立不可执行状态，保留 grants、准备状态、资源占用、因果历史与原始数据。共享因果记录必须一起检查，不能丢弃单个 actor 后盲目继续。
3. 统一角色流程可用性查询：无角色内容、目录无效、角色依赖缺失、可创建、可查看或升级。自动提示、C 键、命令和重试使用同一结果。
4. 重新安装缺失内容时重新验证并恢复原状态；不重复发起始装备，不重放未知操作，不擅自清除资源占用。

### 验收场景

| 存档或入口 | 验收结果 |
| --- | --- |
| 仅 core 登录并反复按 C | 明确说明没有角色内容；没有空建角页或异常 |
| A 学会治疗真言后移除包 | A 进入可诊断的受限状态，原数据完整保留 |
| B 使用独立测试 provider | 不因 A 的缺失能力而禁用 B 的无依赖行为 |
| 同一存档重新安装包 | A 原有选择恢复；资源和历史不重放、不退款 |
| A 与其他 actor 共享未完成因果链 | 只阻断真实相关范围，明确列出依赖原因 |

卸载与重新安装必须使用同一存档、第二个普通专服进程验证；仅新世界启动成功不能证明这项完成。手动入口须使用真实客户端，不能依赖会跳过自动建角提示的 GameTest 玩家。

**源码依据**

- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java（64-79 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java#L64-L79)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/ActorSavedData.java（43-61 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/ActorSavedData.java#L43-L61)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/ActorSavedData.java（134-140 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/ActorSavedData.java#L134-L140)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/actor/ActorStateAuthority.java（77-108 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/actor/ActorStateAuthority.java#L77-L108)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterOptions.java（42-58 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterOptions.java#L42-L58)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/network/CombatIntentHandler.java（37-44 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/network/CombatIntentHandler.java#L37-L44)

## R08 迁移角色规则与业务界面的所有权

P2  ·  拆成规则迁移和状态扩展两个可评审变更

### 待迁移边界

core 仍直接实现 27 点购点、六属性、等级上限、熟练、HP、AC、DC、武器加值及角色业务协议。通用 actor 持久化直接携带 CharacterState，目录加载还调用 CharacterOptions 的页面投影。字节码不引用 twclassical 只能验证依赖方向，不能证明这些规则已经内容化。

| 归属 | 应负责的内容 |
| --- | --- |
| core | actor 与遭遇状态、授权、操作与费用、效果机制、固定版本目录、过程时钟、恢复与通用投影传输 |
| TWClassical | 购点与人物选项、职业升级和授予、HP/AC/DC、熟练与装备规则、法术及休息、角色页面业务 |
| 平台适配层 | Minecraft 实体与世界事实、网络编解码、输入渲染、CombatNexus 数值提交和实际观察 |

### 第一步 迁移规则计算与投影

由 Classical 注册创建校验、升级、HP/AC/DC、装备政策和角色页面投影；core 消费已绑定版本的规则结果，通过现有 actor、effect 和 fact owner 生效。目录合法性校验与 UI payload 校验分离，避免页面格式约束决定目录是否有效。

CharacterState 可先作为兼容 DTO 暂留。迁移先保持已确认玩法和历史数据可读，随后再移除固定六属性和单职业假设。

### 第二步 定义内容扩展状态

明确 provider 扩展值的所有者、尺寸界限、序列化、校验、版本和迁移接口；规定战斗绑定和恢复如何保留它。再迁移角色选择数据。不要以一个无约束 JSON 字段替代当前类型检查，也不要新建一套与 ActorStateAuthority 并行的可写角色状态。

### 验收条件

- 小型第二规则 provider 可改变购点与 HP 公式，无需修改 core。
- 相同 Classical 输入得到约定结果；规则只叠加一次，不重复叠加原版属性。
- 目录发布保持原子性；有效目录的某个 UI 投影超限时返回该视图错误，不偷偷发布部分目录。
- 卸下 Classical 后，core 编译、专服启动及通用操作不依赖其页面或公式。

**源码依据**

- [common/src/main/java/cc/sighs/tactiweave/domain/character/CharacterCreation.java（31-42 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/character/CharacterCreation.java#L31-L42)
- [common/src/main/java/cc/sighs/tactiweave/domain/character/CharacterRules.java（14-45 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/character/CharacterRules.java#L14-L45)
- [common/src/main/java/cc/sighs/tactiweave/domain/character/DndLeveling.java（5-24 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/character/DndLeveling.java#L5-L24)
- [common/src/main/java/cc/sighs/tactiweave/domain/actor/ActorPersistentState.java（8-9 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/actor/ActorPersistentState.java#L8-L9)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterContentLoader.java（95-98 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterContentLoader.java#L95-L98)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/network/CombatIntentHandler.java（65-80 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/network/CombatIntentHandler.java#L65-L80)

## R09 让旧存档迁移由规则所有者提供

P2  ·  core 迁移协议与 Classical 升级器  ·  旧存档必须参与验收

### 待修补问题

CombatSavedData 读取缺少 defaults 的旧 catalog 时，取当前安装的 defaults，并要求默认怪物 ID 为 twclassical:default_mob，再注入旧快照。core 因而知道具体内容包；相同 ID 也不足以证明当前默认参数等于旧战斗应使用的语义。

直接删除该条件不能解决兼容问题。迁移必须能解释旧规则来源，不能把正在进行的旧战斗悄悄替换为当前内容规则。

### 实施步骤

1. 定义有界的旧格式升级入口，由拥有旧规则的 provider 注册升级器。输入明确包含旧格式版本、可用规则 revision 与旧值数据。
2. 升级器输出完整、可验证的值快照，包含旧成员行动额度、已花费用、目录绑定和攻击参数。无法确定旧语义时返回明确不可恢复原因。
3. 把 core 中 twclassical:default_mob 的兼容特判移到对应 provider 升级器。保存数据本身不依赖加载出来的 Java 内容对象。
4. 保留原文件和迁移前证据；升级失败不覆盖原记录。与 R07 的内容缺失状态衔接，避免增加另一套隔离标志。

### 兼容验收矩阵

| 输入条件 | 允许结果 |
| --- | --- |
| 旧格式与对应旧规则均可识别 | 生成完整新快照，战斗余额和语义保持一致 |
| 当前 defaults 已变化 | 仍使用可重建的旧值，或明确拒绝恢复 |
| 升级 provider 缺失 | 原始文件逐字节保留，相关遭遇不可执行 |
| 同一文件重复迁移 | 生成相同语义结果，不重复发放或退款 |
| 存在未确认费用或 UNKNOWN 效果 | 保留因果和费用关联，不自动重放或结算 |

### 实施约束

保留已公开的 dndturn 内容 ID、actor_state 与 combat_state 存档键，以及世界配置位置；后续确需改名时另做显式迁移。检索出旧名称不能直接作为批量替换依据。验收 core 不再判断具体默认怪物 ID，但仍可读取历史公共标识。

**源码依据**

- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/CombatSavedData.java（59-75 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/CombatSavedData.java#L59-L75)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/ActorSavedData.java（92-93 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/ActorSavedData.java#L92-L93)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/CombatSavedData.java（21-23 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/persistence/CombatSavedData.java#L21-L23)

## R10 建立能力预览契约并拆开容量限制

P2  ·  core 对外能力接口  ·  扩展法术目录前完成

### 待修补问题

ActionProtocol.Ability 携带目标类别集合，但没有范围、视线、立即自用或等待选点等选择策略，以及轨迹描述。LocalActionPreview 依据固定 melee、ProjectileProfiles 和 entity_item ID 决定实体目标可用性；ProjectileProfiles 也是固定表。新内容仍需修改 core 白名单才能获得相符的本地预览与默认选择。

AbilityRegistry 的全局定义上限仍为 64。治疗真言按九个升环版本注册，进一步增加目录占用。这里需要调整规模与查询协议的关系；当前证据不表明已经超过 64。

### 实施步骤

1. 定义有界、不可变、随能力语义版本绑定的预览描述。至少覆盖目标选择模式、范围、LOS、直接作用或近战或投射物参数，以及默认选择优先级。
2. 客户端只用这些描述计算候选与反馈；服务器保留发现、授权、提交和接近后的复验。未知描述返回明确不支持，不能误套近战范围。
3. 投射物速度、重力、碰撞尺度等由内容注册的同一份参数投影；默认行为选择不再依赖固定 item 或行为 ID。
4. 分离全局注册容量、单次发现预算、分页游标、网络载荷上限和客户端显示数量。允许有界的大目录，拒绝无界一次性扫描。
5. 评估把升环作为有界调用参数。若迁移九个旧 ID，必须保留 learned grant 与旧请求的明确兼容映射，不能直接删除已有能力标识。

| 验收对象 | 通过条件 |
| --- | --- |
| 新 namespace 的 SELF + ENTITY 能力 | 不改 core 即可选目标、预览并提交 |
| 自定义投射物 | 速度和重力预览与实际执行使用同一参数版本 |
| 至少 65 个测试定义 | 支持约定扩容规模并按预算分页；超过新上限才报容量错误 |
| 旧升环请求和 learned grants | 兼容映射可验证，版本不符时不偷换语义 |
| 目录变化或过期查询 | 游标和版本失效可诊断，旧回复不触发执行 |

**源码依据**

- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/network/ActionProtocol.java（48 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/network/ActionProtocol.java#L48)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/client/action/LocalActionPreview.java（77-97 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/client/action/LocalActionPreview.java#L77-L97)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/spatial/ProjectileProfiles.java（8-15 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/spatial/ProjectileProfiles.java#L8-L15)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/ActionExecutionCoordinator.java（285-294 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/ActionExecutionCoordinator.java#L285-L294)
- [common/src/main/java/cc/sighs/tactiweave/domain/ability/AbilityRegistry.java（19-24 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/ability/AbilityRegistry.java#L19-L24)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java（38-41 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java#L38-L41)

## R11 接通资源触发与效果生命周期

P2  ·  先确定交易边界  ·  以真实内容消费者驱动扩展

### 资源变更与效果波的契约缺口

ActorStates 将 ReserveCosts、SettleCosts、RecoverPools 声明为 Change，规则因而可以返回这些类型。EffectWave.key 未覆盖它们，会落入 EFFECT_LIFECYCLE_WRITE_DENIED。资源型触发不能仅依据 Change 类型表面上可返回就视为受支持。

1. 明确效果波是否可直接发起资源交易。若允许，定义资源键、reservation 和 settle 的整组冲突规则，并接到 R02 的费用协调器。
2. 若不允许直接交易，分开普通状态变更与需要协调的交易请求，并在注册或验证时明确拒绝；不要等到真实回合中才使 actor 进入故障状态。
3. 验收回合恢复或击杀恢复的真实消费者；两个触发竞争同一有限资源时结果确定，无部分提交；同一 reservation 的冲突结算必须拒绝。

**源码依据**

- [common/src/main/java/cc/sighs/tactiweave/domain/actor/ActorStates.java（35-59 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/actor/ActorStates.java#L35-L59)
- [common/src/main/java/cc/sighs/tactiweave/domain/effect/EffectWave.java（67-83 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/effect/EffectWave.java#L67-L83)

### 非周期原生效果的生命周期

EffectAdapters.supported 仍会拒绝覆盖 onMobHurt、onMobRemoved、onEffectStarted 或 onEffectAdded 的自定义实现，只有原版吸收效果存在特例。周期 tick 的声明不足以描述启动、受伤触发、失效与释放。

1. 先选择一个确实需要这些阶段的 Classical 效果，扩展它所需的生命周期声明。provider 给出效果逻辑，core 保留 source、时钟、permit、操作证据和终止权限。
2. 同时定义正常到期、驱散、死亡、卸载和恢复路径。禁止通过开放任意世界写入来跳过现有授权模型。
3. 验证每种终止方式最多释放一次；未知结果不重新执行回调；不同来源的同类效果不能互相误删。

### 完成边界

本项应交付一个真实消费者、必要接口和覆盖其生命周期的测试。没有内容需求的回调暂不扩大。资源交易的类型契约应先澄清，避免后续职业特性继续依赖当前运行时拒绝路径。

**源码依据**

- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/effect/vanilla/EffectAdapters.java（59-70 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/effect/vanilla/EffectAdapters.java#L59-L70)

## R12 支持可选择反应和维持型效果

P2  ·  在反制保护或专注法术进入可玩范围前完成

### 玩家反应窗口

当前触发执行为同步通道，时机只有 IMMEDIATE 和 OWNER_TURN_END；伤害尝试需立即完成。reaction owner 也限于父操作主体或目标。玩家选择、第三方队友保护和多人响应顺序仍需通用机制。

1. 由 core 生成合法响应候选，保存父操作暂停点，支持接受、拒绝和超时。候选须带目标、距离、来源与费用证据。
2. 确定多名参与者的响应顺序，响应结束后重新验证并恢复父操作。第三方响应通过证据授权，不以删除 owner 检查绕过边界。
3. 把窗口、费用占用和已选择结果纳入 checkpoint，处理断线、取消、合并及进程恢复。具体反应条件和规则归 Classical。

验收：自己受击和第三方保护共用授权与费用流程；重复或过期回复不能重启父操作；多名玩家的顺序可复现；窗口中保存后由第二进程恢复，不重复执行或收费。

**源码依据**

- [common/src/main/java/cc/sighs/tactiweave/domain/actor/TriggeredAbilityInvocation.java（8-10 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/actor/TriggeredAbilityInvocation.java#L8-L10)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/AbilityExecutor.java（82-88 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/AbilityExecutor.java#L82-L88)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/TriggeredAbilities.java（53-65 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/TriggeredAbilities.java#L53-L65)
- [common/src/main/java/cc/sighs/tactiweave/domain/encounter/EncounterAuthority.java（994-995 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/encounter/EncounterAuthority.java#L994-L995)

### 源与多个受术者之间的维持关系

EffectInstance 保存 sourceActor、sourceAbility 和 sourceOperation，但来源身份尚未形成跨多个受术者的联动终止关系；现有 GroupEffects 是给分组成员装卸本人被动。效果时钟也需要明确锚定施法者还是受术者。

1. 建立一次施放或维持会话与多个效果实例的关联，支持排他组、替换、幂等撤销和明确的时钟锚点。
2. 源死亡、主动结束或替换施法按规则触发统一撤销。卸载、合并和恢复应保留关系与剩余时长，重新绑定后继续；除非规则明确要求，不把卸载当成终止。
3. Classical 定义“专注”的排他、受伤检定和具体规则；core 仅提供关联、授权、时钟和释放机制。

验收：一个施法者影响两名受术者，逐一测试上述终止与恢复场景。每个效果最多撤销一次，其他来源授予的同类效果仍保持正确。

**源码依据**

- [common/src/main/java/cc/sighs/tactiweave/domain/effect/EffectDefinition.java（8-24 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/effect/EffectDefinition.java#L8-L24)
- [common/src/main/java/cc/sighs/tactiweave/domain/effect/EffectInstance.java（8-36 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/effect/EffectInstance.java#L8-L36)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/actor/ActorStateAuthority.java（182-203 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/actor/ActorStateAuthority.java#L182-L203)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/effect/GroupEffects.java（32-70 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/effect/GroupEffects.java#L32-L70)

## R13 与 R14 统一规则基线和能力授予

P2  ·  TWClassical 主责  ·  与 R08 的规则迁移同步

### R13 确定并实施一个一致的规则版本

ClassicalProgression 明确标注单职业 2024 资源表；目录仍让部分职业在 1 级或 2 级选择子职业，并保留 race/subrace 和种族属性加点。CharacterSubclass 和 CharacterCreation 会实际消费这些字段，因此规则版本会影响真实角色，而不仅是说明文字。

1. 以当前资源表声明的 2024 方向为候选，列出创建、子职业、资源、准备与休息的规则差异，确定统一基线；若保留混合设计，应把它明确命名和版本化为 Classical 的改编规则。
2. 让目录、创建、升级、法术和说明共同消费该基线。对已有角色选择提供迁移或保留政策，禁止静默改写旧角色。
3. 建立同一角色从 1 级到 5 级的规则验收：属性来源、子职业获得时机、资源容量、动作额度、法术准备与升级结果必须一致。

**源码依据**

- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassicalProgression.java（8-20 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassicalProgression.java#L8-L20)
- [targets/neoforge-26.1/TWClassical/src/main/resources/data/twclassical/tactiweave/catalog.json（5-14 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/resources/data/twclassical/tactiweave/catalog.json#L5-L14)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterSubclass.java（40-50 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterSubclass.java#L40-L50)
- [common/src/main/java/cc/sighs/tactiweave/domain/character/CharacterCreation.java（31-42 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/character/CharacterCreation.java#L31-L42)

### R14 将掌握能力与能够支付分开

ClassFeatures 通过“存在同名资源池”返回 intrinsic source。这样，资源池实际上同时决定是否掌握动作如潮、回气或防御特性。职业与子职业目前缺少统一的 level 到 feature grants 链，子职业选择主要保存 ID。后续特性替换、撤销和共享资源会使这一隐式关系变得脆弱。

1. 基于现有 Learned、Effect grants 和 ActorStateAuthority 实现内容所有的等级与选择授予规则。职业、子职业、种族或专长授予能力；能力费用再引用资源池。
2. grant 记录来源、版本、取得等级或选择依据。先把现有三个职业能力与治疗真言接入，再扩大目录。
3. 升级、重连、重复命令不重复授予；撤销一个来源只移除其贡献；有同名资源不等于获得未授予能力。
4. 验收子职业选择产生可观察的动作或被动差异，并验证撤销后旧请求被拒绝、另一来源的同能力仍可使用。

**源码依据**

- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassFeatures.java（42-50 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassFeatures.java#L42-L50)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java（64-79 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java#L64-L79)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterSubclass.java（16-50 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterSubclass.java#L16-L50)

## R15 接通装备和人物选项的规则消费者

P2  ·  内容定义与平台事实分工  ·  先交付可测的最小集合

### 待实施的实际规则

PlayerWeaponRules 对登记武器直接加入熟练加值，并把负属性伤害修正夹到 0；近战可用距离仍统一一格。装备数据中的多种武器性质尚未形成完整动作规则。护甲力量要求与隐匿惩罚有展示，种族速度和体型有数据，仍需明确对应的玩法消费者。

| 内容项 | 本轮实施范围 | 验收差异 |
| --- | --- | --- |
| 武器熟练 | 由角色授予来源决定熟练；统一命中与伤害规则 | 两个不同熟练的职业装备同武器时结果按规则区分 |
| REACH 与其他武器性质 | 先完成 REACH；其余逐项绑定具体动作消费者 | 长柄和普通武器的边界距离不同，预览与服务端一致 |
| 自制远程装备 | 执行 R04，补投射物创建与弹药兼容 | 起始包可直接完成一次攻击，费用与来源正确 |
| 种族速度和被动 | 让速度进入服务端额度与预览，选择一个真实被动 | 换种族或获得被动后产生可验证差异，重连仍正确 |
| 护甲规则 | 根据规则基线接入熟练、力量要求与惩罚 | 换装立即重验，不重复叠加原版属性 |
| 背景技能工具语言和专长 | 建立选择、授予、合法性与展示链；分批实现 | 选择不是仅保存名称，至少一个实际检定或能力使用它 |

### 实施步骤

1. 为每个目录字段登记消费者和验收场景。字段尚无消费者时，UI 明确标示未提供玩法效果，或暂不开放对应选项。
2. 规则由 Classical 计算，平台采集装备、姿态和世界事实；最终结果进入已有快照与数值结算，避免两处同时加熟练、护甲或伤害修正。
3. 优先完成武器熟练、REACH、自制弹药、种族移动速度和一个种族被动。THROWN、LOADING、TWO_HANDED、LIGHT、HEAVY、SPECIAL 随实际动作逐项验收。

负属性伤害修正是否允许、体型与移动如何映射到 Minecraft，都应列入 R13 的明确改编规则；在规则基线未定前，不把单一版本差异一概当成实现错误。

**源码依据**

- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/PlayerWeaponRules.java（28-34 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/PlayerWeaponRules.java#L28-L34)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/VanillaBehaviors.java（59 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/action/VanillaBehaviors.java#L59)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/characters/DndEquipmentItems.java（70-71 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/characters/DndEquipmentItems.java#L70-L71)
- [common/src/main/java/cc/sighs/tactiweave/domain/character/CharacterRace.java（1-50 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/src/main/java/cc/sighs/tactiweave/domain/character/CharacterRace.java#L1-L50)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterAsi.java（1-78 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterAsi.java#L1-L78)

## R16 交付可验收的玩家内容闭环

P2  ·  建议以战士与牧师 1 至 5 级作为下一阶段范围

### 建议范围与依赖

优先交付两个能覆盖不同基础机制的角色切片：战士检验行动序列、额外行动、资源与装备；牧师检验选择与授予、法术准备、治疗与目标、休息和资源恢复。范围外职业仍可保留目录，但开放程度应与实际实现相符。

| 内容切片 | 仍需落实的内容 | 前置任务 |
| --- | --- | --- |
| 职业与子职业 | 按等级授予主动和被动特性；子职业有实际差异；升级选择可保存恢复 | R08 R13 R14 |
| 法术学习与准备 | 职业法术来源、准备数量和更换时机、可用环阶、失去来源后的撤销与旧请求处理 | R02 R10 R13 R14 |
| 可施放法术集合 | 完成治疗真言端到端链；再选一个攻击或豁免法术；维持型和反应法术在机制就绪后加入 | R05 R06 R11 R12 |
| 成长与奖励 | 选择遭遇奖励或里程碑之一接入正常游玩；奖励 ID 防重；战斗中获得奖励的应用时机明确 | R03 R14 |
| 休息与资源 | 将现有计时、中断、资源交换和生命骰纳入实际验收；补整次休息的稳定结算与跨进程一致性 | R02 R06 |
| 人物构建选项 | 为选定角色补背景、技能或工具、种族特性和升级选项；未实现选项不冒充完整玩法 | R13 R15 |

### 每个内容条目的完成定义

- 具备获得或授予来源，玩家能发现、选择并理解不可用原因。
- 服务器校验等级、准备、装备、目标、费用和版本；输入重试不会重复执行。
- 执行后可观察到数值或状态变化，并具有正确来源、持续时间和释放结果。
- 离开遭遇、取消、死亡、重连和存档恢复均符合该条目的规则；涉及未知效果时不自动重放。

当前 addExperience 的生产调用来自调试命令，HealingWord 的准备通过专用命令办理。下一步要把正常奖励和玩家可见的法术准备流程接起来；不必同时实现击杀、任务和里程碑三套奖励系统。

**源码依据**

- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/bootstrap/TacticalCommands.java（122-134 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/bootstrap/TacticalCommands.java#L122-L134)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java（45-80 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/HealingWord.java#L45-L80)
- [targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterSubclass.java（16-50 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/src/main/java/cc/sighs/tactiweave/platform/server/character/CharacterSubclass.java#L16-L50)
- [targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassicalRest.java（126-171 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/TWClassical/src/main/java/cc/sighs/twclassical/ClassicalRest.java#L126-L171)

## 实施批次与合并顺序

按依赖拆分评审  ·  每批只扩大到其具体风险所需的验证层

| 批次 | 交付内容 | 前置与合并条件 |
| --- | --- | --- |
| A 当前入口修补 | R03 经验与 HP<br>R04 起始弹药<br>R05 目标与几何<br>R07 角色入口判断 | 可并行；各自必须有直接场景验收，不等待全量规则迁移 |
| B 精确行动账本 | R01 操作扣费回执<br>费用组合统一分派 | 合并前关闭两处退款复现，覆盖所有允许成本组合 |
| C 费用与世界结果 | R02 联合费用与恢复<br>R06 治疗和休息回执 | 依赖 B；故障注入与同存档第二进程恢复通过 |
| D 内容缺失与迁移 | R07 依赖隔离<br>R09 provider 升级器 | 与 C 协调记录格式；旧存档、去包与复装均验证 |
| E 规则与预览接口 | R08 规则和页面所有权<br>R10 预览与目录容量<br>R13 规则基线 | 以第二 provider 验证扩展性，保持旧公共 ID 与状态兼容 |
| F 玩家内容闭环 | R14 授予<br>R15 装备与人物选项<br>R16 角色切片 | 依赖所需 C/E 接口；每个条目达到可玩完成定义 |
| G 受触发内容扩展 | R11 资源触发与生命周期<br>R12 反应和维持 | 随第一个相关真实特性或法术交付；不提前开放无界回调 |

### 每个变更的评审材料

- 列出解决的待办编号、触发路径、状态所有者与用户可见结果。
- 说明新增或改变的记录、版本和迁移；对重复请求、部分生效与 UNKNOWN 给出确定处理。
- 附最小复现与相关验收结果。客户端、GameTest、跨进程分别标识，不以编译替代运行。
- 说明剩余依赖和未开放玩法；涉及公开内容 ID 或存档格式时提供真实旧样本。

### 持续遵守的边界

沿用已有目录注册、原子发布和规则绑定；第一方内容与外部 provider 使用同一路径。遭遇持有成员、顺序和回合额度，actor 持有选择、资源与效果，执行过程持有阶段与释放。Minecraft 世界状态经平台观察与统一数值入口应用。任务进展和验证记录写入对应变更描述，不恢复已移除的旧进度文档。

**源码依据**

- [AGENTS.md（1-24 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/AGENTS.md#L1-L24)
- [gradle/target-conventions/boundaries.gradle（35-57 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/gradle/target-conventions/boundaries.gradle#L35-L57)

## R17 补齐真正执行的验收门槛

P1 贯穿各批次  ·  现有测试通过不等于本文件中的待办已验收

### 需要补入执行任务的场景

| 验证层 | 本轮必须覆盖 |
| --- | --- |
| common 规则与恢复 | 退款两个回归、费用组合、效果波冲突、记录幂等、旧快照和依赖隔离 |
| 目标与客户端状态 | SELF + ENTITY 不自动自施法、取消后旧回复、自定义 namespace、范围与候选视线 |
| NeoForge GameTest | 起始弹药实发、资源与治疗结果、休息中断、原生效果释放、异常注入 |
| 真实双客户端 | 友方治疗、能力栏与右键入口、取消蓄力、目标离场、无内容时按 C |
| 普通专服第二进程 | 同存档恢复 hold 与 UNKNOWN、去包隔离、复装、旧格式迁移 |
| 实际发布产物 | JiJ 完整包与仅 core 分别启动；第二 provider；资源、Mixin 与依赖一致 |

当前 check 依赖 gameTestClasses，但编译 GameTest 不会执行它们。CI 明确执行的 GameTest 为 verifyScheduledTick。新增 fixture 必须同时进入明确执行任务，并校验报告中的场景名、数量及 failure、error、skipped；尚未建立的任务名由对应 PR 确定。

### 沿用的基础命令

仓库根目录执行：

```powershell
.\gradlew.bat -p common clean check --console plain --no-daemon
```

```powershell
.\scripts\build-target.ps1 -Target neoforge-26.1
```

targets/neoforge-26.1 目录执行：

```powershell
.\gradlew.bat verifyUiProjection --console plain --no-daemon
```

```powershell
.\gradlew.bat verifyScheduledTick --console plain --no-daemon
```

### 本次审查对验收的约束

当前 common 与 Classical 纯规则源码已在本地编译，120 个 JUnit 测试运行通过；另对实际 ActionEconomy 执行的两个退款不变量均失败。编译使用裁剪 Java 21 的编译器模块及 source 17、target 17；环境缺少 release 17 符号支持，因此这些结果不替代正式 JDK 17 的 Gradle check。

尚需执行 JDK 25 目标构建、NeoForge 加载与 GameTest、真实客户端、双客户端和普通专服跨进程恢复。本次 JSON 与 Mixin 源文件完整性检查也不能代替实际 jar 加载。以上应作为对应待办的关闭条件，不能继承其他提交的通过记录。

**源码依据**

- [common/build.gradle（12-32 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/common/build.gradle#L12-L32)
- [targets/neoforge-26.1/build.gradle（198-240 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/targets/neoforge-26.1/build.gradle#L198-L240)
- [.github/workflows/verify-common.yml（67-103 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/.github/workflows/verify-common.yml#L67-L103)
- [scripts/build-target.ps1（1-34 行）](https://github.com/mmddhh/dndturn26.1/blob/c2dc4d4cd8d0725cab2ac7bd88bc5857157f259a/scripts/build-target.ps1#L1-L34)
