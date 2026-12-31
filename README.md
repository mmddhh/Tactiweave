# DNDTurn

Minecraft 原版世界中的战术回合制战斗。玩家通过俯视镜头、行动栏和点击计划行动；玩家与 Mob 共用能力裁决，明确托管的延迟、周期及危险过程由环境参与者推进。普通世界更新与物理默认继续运行。

主开发目标为 **Minecraft 26.1 / NeoForge 26.1.2.122 / JDK 25**，UI 使用 ApricityUI 1.2.8。具体版本以目标构建配置为准。开发约束见 [AGENTS.md](AGENTS.md)。

## 当前支持范围

26.1 已接入 `/dndturn tactical start`、`end`、`exit`、战术镜头、行动栏、能力发现与执行、基于可用能力、感知和费用的 Mob 决策、实际仇恨驱动的 Mob 对 Mob 近战/普通箭、环境调度及检查点对账。通用 Mob、物品和方块入口默认开放，专用适配优先；仍受来源、目标、费用、保护、加载和效果范围校验。

field 使用参战玩家锚点、默认半径 35，在移动结束及回合边界跟随。成员可在场外合法行动。主动 EXIT 限自己的空闲回合，要求距本场最近存活敌人的水平距离至少达到建场捕获阈值（默认 16 格）；未知位置拒绝重试，最后玩家退出后结束场次。

角色创建使用服务端下发的选项。快捷栏选槽由服务端确认，能力和目标查询只读。近战、远程与怪物动作共享结算逻辑。主动作、附赠动作、反应和移动余额分别裁决。只有明确授予的附赠动作可以消耗每回合一次的附赠资格。

`targets/neoforge-26.1/src/main/resources/dndturn-content/default-mobs.json` 定义 44 种生物。动作的 `activation` 区分主动作、附赠动作、独立跳跃和后续效果。连击子攻击及爆炸随主动作或碰撞结算，不单独选取。缺少独立攻击的坐骑不获得通用徒手攻击。监守者依靠声源及嗅探感知敌人。普通视野丢失后，生物最多追踪两个自身回合前的已知位置。

溺尸持有的三叉戟、火球、凋灵头颅、潜影弹、风弹和药水使用实体投射物。服务器记录发射来源，在环境参与者获准推进时核对碰撞。玩家在环境步前向恶魂射出的普通箭可以在空中反弹射向自己的大火球。反弹保留恶魂的发射记录，返回伤害归属射箭玩家。风弹可以触发附近的机关，火球和凋灵头颅的方块效果与实体伤害分开结算。苦力怕引信、守卫者引导、充能和感知记忆进入当前格式检查点。重启后等待参与者和区块就绪，再核对实体连续性和能力来源。旧移动许可失效，证据不足的碰撞不会自动重放。

僵尸鹦鹉螺在水中沿直线冲向目标，接触后才可攻击。蜘蛛沿有支撑的墙面、顶面或蛛网移动，恼鬼穿过障碍时按双倍移动费用结算。史莱姆与岩浆怪在满足体型和生命要求时，可由战术挥砍或闪电命中触发分裂。末影龙按身体部件判断攻击范围，攻击后可用剩余移动拉升并绕向目标侧方。威仪按来源独立记录恐慌、回合末豁免及免疫时间。

HELP、完整借机攻击、骑乘协同、部分特殊移动、近战击回火球和部分 Boss 阶段机制仍有缺口。暂不支持 PvP 和旧存档迁移。

## 构建与调试

| 工程 | Gradle JVM | 范围 |
| --- | --- | --- |
| `common/` | JDK 21 可启动，编译/测试使用 JDK 17 toolchain | 纯规则，Java 17 兼容 |
| `targets/neoforge-26.1/` | JDK 25 | 当前战术功能主目标 |
| 其他三个 target | JDK 21 | NeoForge 1.21.1、Forge/Fabric 1.20.1，仅维护构建边界 |

根目录运行 common 测试：

```powershell
.\gradlew.bat -p common test
```

在 `targets/neoforge-26.1/` 中使用 JDK 25，并确保 Gradle 可发现 JDK 17 toolchain：

```powershell
.\gradlew.bat compileJava
.\gradlew.bat build
.\gradlew.bat runClient
# 显式启用 AutoJS 本地调试
.\gradlew.bat runClient -Pautojs=true
```

默认 `build` 运行平台 JUnit 并编译 GameTest。以下命令在 `targets/neoforge-26.1/` 下按需执行。

```powershell
.\gradlew.bat runGameTestServer
.\gradlew.bat runGameTestServer -PgameTestSelection=dndturn:gate_melee
python -B scripts/autojs/runner/launch.py --suite all
python -B scripts/autojs/runner/launch.py --mob minecraft:guardian --mob minecraft:warden
python -B scripts/autojs/runner/launch.py --suite multiplayer
python -B scripts/autojs/runner/launch.py --suite recovery
```

AutoJS 仅作为本地运行依赖。场景脚本会启动本机专服和真实客户端，结果写入 `build/autojs/`。联机场景通过客户端提交移动使两个独立场地重叠，并在合并后分批重连。续战场景使用原世界重启专服，检查活动场次、引信、引导、召唤归属、飞行中的凋灵头颅和实际推进。报告含未运行分支时启动器也会以非零状态退出，请分别查看 `FAIL`、`BLOCKED` 和 `NOT_RUN`。

各工程可能共用 `common/build`，本地构建串行执行。根工程默认只构建 common；`allTargets` 不代表包含 26.1 的全版本发布。每个 target 可单独用 IDEA 打开；共享资源在 common，加载器 metadata 留在各 target，`libs/*.jar` 为本地依赖。发布使用对应 target 的 `publishMods`，项目 ID 从配置提供、令牌只来自环境变量；不自动发布，每包对应一个 loader 和 Minecraft 版本。
