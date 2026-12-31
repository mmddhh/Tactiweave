# DNDTurn

Minecraft 原版世界中的战术回合制战斗。玩家通过俯视镜头、行动栏和点击计划行动；玩家与 Mob 共用能力裁决，明确托管的延迟、周期及危险过程由环境参与者推进。普通世界更新与物理默认继续运行。

主开发目标为 **Minecraft 26.1 / NeoForge 26.1.2.122 / JDK 25**，UI 使用 ApricityUI 1.2.8。具体版本以目标构建配置为准。开发约束见 [AGENTS.md](AGENTS.md)。

## 当前支持范围

26.1 已接入 `/dndturn tactical start`、`end`、`exit`、战术镜头、行动栏、能力发现与执行、基础 Mob 决策、实际仇恨驱动的 Mob 对 Mob 近战/普通箭、环境调度及检查点对账。通用 Mob、物品和方块入口默认开放，专用适配优先；仍受来源、目标、费用、保护、加载和效果范围校验。

field 使用参战玩家锚点、默认半径 35，在移动结束及回合边界跟随。成员可在场外合法行动。主动 EXIT 限自己的空闲回合，要求距本场最近存活敌人的水平距离至少达到建场捕获阈值（默认 16 格）；未知位置拒绝重试，最后玩家退出后结束场次。

角色创建使用服务端下发的选项。快捷栏选槽由服务端确认，能力和目标查询只读。近战、远程与怪物动作共享结算逻辑。已接入苦力怕引信、守卫者激光及部分持续效果，支持当前格式的活动存档恢复。

HELP、完整借机攻击、部分物种专属行动、特殊投射物和 Boss 机制仍有缺口。暂不支持 PvP 和旧存档迁移。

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
python -B scripts/autojs/runner/launch.py --suite multiplayer
python -B scripts/autojs/runner/launch.py --suite recovery
```

AutoJS 仅作为本地运行依赖。场景脚本会启动本机专服和真实客户端，结果写入 `build/autojs/`。报告含未运行分支时启动器也会以非零状态退出，请分别查看 `FAIL`、`BLOCKED` 和 `NOT_RUN`。

各工程可能共用 `common/build`，本地构建串行执行。根工程默认只构建 common；`allTargets` 不代表包含 26.1 的全版本发布。每个 target 可单独用 IDEA 打开；共享资源在 common，加载器 metadata 留在各 target，`libs/*.jar` 为本地依赖。发布使用对应 target 的 `publishMods`，项目 ID 从配置提供、令牌只来自环境变量；不自动发布，每包对应一个 loader 和 Minecraft 版本。
