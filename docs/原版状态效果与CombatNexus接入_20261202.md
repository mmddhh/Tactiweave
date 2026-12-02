# 原版状态效果与 CombatNexus 接入

范围为 NeoForge 26.1 工程实际加载的 Minecraft 26.1.2、TWClassical 和 CombatNexus 0.1.0-SNAPSHOT（构建缓存摘要 e68b835d）。专服 GameTest 遍历了本次注册表中全部 40 个 `minecraft` 状态效果，逐项读取 CombatNexus 的接管结果及 Tactiweave 的适配器选择。以下名称省略 `minecraft:`。

| 数量 | 效果 ID | 已有入口与缺口 |
| ---: | --- | --- |
| 16 | speed、slowness、haste、mining_fatigue、strength、jump_boost、resistance、fire_resistance、invisibility、blindness、weakness、health_boost、glowing、levitation、slow_falling、darkness | CombatNexus 管实例与时钟。Tactiweave 可观察原版投影；仅冻结投影不足以冻结权威时长。属性、移动和视觉各有消费入口。 |
| 4 | regeneration、poison、wither、absorption | CombatNexus 接管，同时 TWClassical 有原版回合回调。再生已复现时钟不一致。在确定周期治疗、伤害和吸收的唯一结算方之前，不能同时推进两套回调。 |
| 2 | instant_health、instant_damage | 瞬间效果没有等待时长。CombatNexus 有瞬时应用入口，Tactiweave 对动作、药水和云雾有来源和目标校验。重点是一次投递只结算一次。 |
| 4 | wind_charged、weaving、oozing、infested | CombatNexus 接管伤害或死亡触发。Tactiweave 的原版回调路径标记为需要适配。触发机会、世界位置和遭遇外目标的授权需跨模组确认。 |
| 10 | nausea、water_breathing、night_vision、luck、unluck、conduit_power、dolphins_grace、hero_of_the_village、trial_omen、breath_of_the_nautilus | 走原版实例及 Tactiweave 通用时长适配器。水下呼吸、移动、显示、试炼刷怪笼等消费者仍有自己的时机；注册表检查未逐个验证这些世界行为。 |
| 4 | hunger、saturation、bad_omen、raid_omen | 走 TWClassical 专用回合适配。饥饿与饱和使用回合刻数，凶兆与袭击之兆经过位置和世界操作校验。 |

着火是 CombatNexus 管理的环境状态，单独有时钟回归用例，未计入以上 40 项。

## 监守者黑暗

原版在监守者 AI 每 120 刻的检查中尝试给半径 20 格内的玩家施加 260 刻黑暗，剩余不足 200 刻时允许刷新。参战监守者改用自己的回合结束触发。首次结算从第 0 轮开始，此后按 120 刻折算。保持生存玩家、距离、同盟和刷新条件，目标限于同一遭遇。脱离遭遇的监守者和幽匿尖啸体仍走原有施加入口。

客户端的原版 `tickClient` 同时递减时长、处理隐藏层并推进画面渐变。此前冻结整个调用也冻结了黑暗渐变。改动将渐变留在客户端显示时钟，持续时间与隐藏层继续等待服务端确认。专服测试覆盖参战监守者给成员施加黑暗并排除旁观玩家。画面明暗过渡仍需实机客户端验收。

## 建议在 CombatNexus 交付的能力

| 优先级 | CombatNexus 的职责 | Tactiweave 对接与验收 |
| --- | --- | --- |
| P0 | 提供限定在状态效果的外部时间驱动，或公开等价的所有权交接协议。已有 `DriverScope.TIME`、`advance` 和推进收据可复用。实体级时间还会影响其他战斗系统，来源级绑定又要求已安装的来源标识。 | 入战绑定，目标自己的回合结束时按捕获的规则推进；离战和卸载释放。等待 40 个世界刻，黑暗权威时长应不变；一次结束回合仅推进一轮，重试和读档不重复推进。 |
| P0 | 在效果层明确周期触发与持续时间的执行权。对再生、毒、凋零、吸收和燃烧公开已执行或应由外部处理的结果，保留取消和结算证据。 | 用同一操作 ID 验证遇到免疫、取消、隐藏层晋升和最后一轮时，治疗、伤害、消耗各发生预期次数。回合折算规则由玩法包决定。 |
| P1 | 扩展已有只读效果快照，明确权威剩余时间、永久状态、隐藏层及当前时钟所有者，使 HUD 与存档核对相同的值。 | 遭遇 UI 据此报告剩余回合和支持状态。比较应用、刷新、离战与同存档重启后的值，不通过修改原版投影来回写权威状态。 |
| P1 | 为瞬时应用和受伤、死亡引起的世界回调提供可携带父操作、允许目标和位置范围的执行接口，复用现有操作日志和事件取消结果。 | Tactiweave 提供遭遇身份、成员、区域与动作授权；用投药、云雾、虫蚀、盘丝等场景验证重试和越界。 |

在本地试验中，给参战实体绑定现有 TIME 驱动，等待期间的再生检查得以通过，但第一次结束回合未得到预期的治疗量与时长。试验已经撤除。本次没有改动 CombatNexus 仓库。

## 验证记录

在 26.1 目标目录执行 `gradlew.bat --offline check verifyReleaseJar verifyPackagedStartup` 通过。运行 `gradlew.bat --offline runGameTestServer`，最终全量为 **82/86**。

- `vanilla_effect_registry`、`mob_ability_darkness` 单独与全量均通过，分别覆盖注册表分类和真实回合光环。
- `participant_darkness_clock` 单独与全量均复现。玩家在自己的回合等待 40 个世界刻，原版投影由 260 变为 270（30 刻向上取整），CombatNexus 快照由 260 降至 220。测试保留“等待不消耗时长”的断言，作为后续联调的验收用例。
- 其他失败为此前已记录的 `participant_effects`、`regional_entity_gate` 和 `participant_fire`。可用 `-PgameTestSelection=dndturn:participant_darkness_clock` 等参数单独复跑。
