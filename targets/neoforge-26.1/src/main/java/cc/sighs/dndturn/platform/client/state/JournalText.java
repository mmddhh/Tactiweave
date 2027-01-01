package cc.sighs.dndturn.platform.client.state;

import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord.Kind;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord.Outcome;
import cc.sighs.dndturn.domain.mob.DamageType;
import cc.sighs.dndturn.platform.network.JournalProtocol.Entry;
import cc.sighs.dndturn.platform.network.JournalProtocol.Hit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Describes captured decisions only. Never reroll or infer a hit from HP changes. */
final class JournalText {
    private JournalText() {}

    static ClientJournal.Line format(Entry e, String actor, String target) {
        var hit = e.hit();
        boolean combat = hit != null || e.kind() == Kind.ATTACK || e.kind() == Kind.DAMAGE || e.damage() > 0;
        String action = actionName(e);
        String title = e.kind() == Kind.MERGE ? "战场合并" : actor + " " + action;
        String compact = e.kind() == Kind.MERGE ? title : shortName(actor) + " " + action;
        if (!target.isEmpty() && !e.actor().equals(e.target())) {
            title += " → " + target;
            compact += " → " + shortName(target);
        }
        String style = e.kind() == Kind.TURN_START || e.kind() == Kind.END_TURN ? "turn" : "normal";
        List<String> details = new ArrayList<>();
        details.add(title);
        if (hit != null) {
            String verdict = verdict(hit);
            compact += " · " + verdict;
            style = !hit.hit() ? "miss" : hit.critical() ? "critical" : "strike";
            describeHit(details, hit, verdict);
        }
        if (e.damage() > 0) compact += "  −" + number(e.damage());
        if (hit != null && hit.absorptionLoss() > 0) compact += "  吸收 " + number(hit.absorptionLoss());
        if (e.damage() > 0 || hit != null && hit.hit() && hit.stage() != DamageTrace.Stage.UNKNOWN)
            details.add("生命损失 " + number(e.damage()) + (hit == null ? "" : "   吸收损失 " + number(hit.absorptionLoss())));
        if (e.movementTicks() > 0) {
            String movement = "消耗 " + e.movementTicks() + " 移动点";
            details.add(movement);
            if (hit == null) compact += " · " + movement;
        } else if (e.movementTicks() < 0) details.add("移动消耗记录不完整");
        String outcome = switch (e.outcome()) {
            case REJECTED -> "请求被拒绝";
            case INTERRUPTED -> "中断";
            case PARTIAL -> "部分完成";
            case UNKNOWN -> "结果待核实";
            case ACCEPTED -> "已受理";
            case COMPLETED -> "已完成";
        };
        if (e.outcome() != Outcome.COMPLETED) {
            style = "warning";
            compact += " · " + outcome;
            details.add(outcome);
            details.add(failure(e.code(), e.retry(), e.reason()));
        } else if (hit == null) {
            details.add(outcome);
            if (!e.behavior().isBlank() && e.action().isEmpty() && !e.behavior().startsWith("dndturn:"))
                details.add("能力  " + e.behavior());
        }
        return new ClientJournal.Line(e.operationId(), e.actor(), e.target(), combat, style, compact, String.join("\n", details));
    }

    private static String shortName(String name) {
        return name.codePointCount(0, name.length()) <= 7 ? name : name.substring(0, name.offsetByCodePoints(0, 6)) + "…";
    }

    private static String verdict(Hit hit) {
        if (hit.selectedDie() == 0 && hit.save() != null) return hit.save().success() ? "豁免成功" : "豁免失败";
        if (!hit.hit()) return "未命中";
        if (hit.critical()) return "暴击";
        if (hit.stage() == DamageTrace.Stage.ZERO_DAMAGE) return "零伤害";
        return hit.selectedDie() == 0 ? "伤害结算" : "命中";
    }

    private static void describeHit(List<String> lines, Hit h, String verdict) {
        if (h.selectedDie() != 0) {
            String dice = switch (h.rollMode()) {
                case NORMAL -> "d20 ";
                case ADVANTAGE -> "优势 (" + h.firstDie() + " / " + h.secondDie() + ") 取 ";
                case DISADVANTAGE -> "劣势 (" + h.firstDie() + " / " + h.secondDie() + ") 取 ";
            };
            lines.add(dice + h.selectedDie() + modifier(h.rollTotal() - h.selectedDie()) + " = " + h.rollTotal()
                + "   对 AC " + h.targetArmorClass());
            lines.add((h.selectedDie() == 1 || h.selectedDie() == 20 ? "自然 " + h.selectedDie() + " · " : "") + verdict);
        }
        var save = h.save();
        if (save != null) lines.add("豁免 " + save.die() + modifier(save.bonus()) + " = " + (save.die() + save.bonus())
            + "   对 DC " + save.dc() + (save.success() ? " · 成功" : " · 失败"));
        for (var segment : h.segments()) {
            lines.add(damageType(segment.type()) + " " + segment.rolled() + " → " + segment.applied()
                + (segment.immune() ? "  免疫" : "") + (segment.resisted() ? "  抗性" : "")
                + (segment.vulnerable() ? "  易伤" : ""));
        }
        if (h.hit()) lines.add("战术伤害 " + h.tacticalDamage()
            + (h.toughnessReduction() > 0 ? "   韧性减伤 " + h.toughnessReduction() : ""));
        if (h.shieldBlockedContribution() > 0) lines.add("盾牌格挡 " + number(h.shieldBlockedContribution()));
        switch (h.stage()) {
            case VANILLA_REJECTED -> lines.add("原版伤害未生效");
            case REPLACED -> lines.add("伤害已被替代");
            case UNKNOWN -> lines.add("实际效果待核实");
            default -> {}
        }
    }

    private static String modifier(int value) { return value < 0 ? " − " + -value : " + " + value; }

    private static String number(float value) {
        if (value == (int) value) return Integer.toString((int) value);
        if (value < .01f) return "<0.01";
        return String.format(Locale.ROOT, "%.2f", value).replaceFirst("0$", "");
    }

    static String failure(ActionFailure.Code code, ActionFailure.Retry retry, String reason) {
        String message = switch (code) {
            case EXIT_NOT_TURN -> "轮到你行动时才能逃跑";
            case EXIT_BUSY -> "等待行动或反应结束";
            case EXIT_TOO_CLOSE -> "距离敌人太近，请先拉开距离";
            case EXIT_POSITION_UNKNOWN -> "敌人位置未知";
            case STALE_ENCOUNTER -> "战况已变化";
            case SOURCE_INVALID -> "行动来源已失效";
            case ABILITY_UNAVAILABLE -> "能力当前不可用";
            case PAYLOAD_CONFLICT -> "同一请求的行动内容不一致";
            case EXPIRED_SESSION -> "战斗会话已过期";
            case UNKNOWN_EFFECT -> "效果尚未确认，请勿重复执行";
            case CONTROL_FAULT -> "控制状态异常";
            case EVALUATION_DEFERRED -> "等待服务端重新判断";
            case REJECTED, NONE -> reason.isBlank() ? "没有更多结算信息" : reason;
        };
        return message + switch (retry) {
            case REFRESH_AND_REPROPOSE -> "\n可在战况更新后重新选择";
            case QUERY_OPERATION -> "\n请先核对原行动结果";
            case RECOVERY_REVIEW -> "\n等待服务端核对";
            case NONE -> "";
        };
    }

    private static String damageType(DamageType type) {
        return switch (type) {
            case BLUDGEONING -> "钝击"; case PIERCING -> "穿刺"; case SLASHING -> "挥砍";
            case ACID -> "强酸"; case COLD -> "寒冷"; case FIRE -> "火焰"; case FORCE -> "力场";
            case LIGHTNING -> "闪电"; case NECROTIC -> "黯蚀"; case POISON -> "毒素";
            case PSYCHIC -> "心灵"; case RADIANT -> "光耀"; case THUNDER -> "雷鸣";
        };
    }

    private static String actionName(Entry entry) {
        if (entry.kind() == Kind.MOVE) return "移动";
        return switch (entry.action().isEmpty() ? entry.behavior() : entry.action()) {
            case "acid_breath" -> "酸液吐息"; case "arrow", "dndturn:bow" -> "射箭";
            case "axe" -> "斧击"; case "bash" -> "猛击"; case "bite" -> "撕咬";
            case "blind" -> "致盲"; case "blue_burst" -> "蓝焰爆裂"; case "blue_wither_head" -> "蓝色凋灵头颅";
            case "bullet" -> "潜影弹"; case "burst" -> "爆裂"; case "claw" -> "爪击";
            case "close" -> "闭合"; case "crossbow", "dndturn:crossbow" -> "弩击"; case "curse" -> "诅咒";
            case "dndturn:snowball" -> "投掷雪球"; case "dndturn:arrow_condition_tick" -> "中毒";
            case "drink" -> "饮用药水"; case "fang_line" -> "尖牙突袭"; case "fireball" -> "火球";
            case "fireball_volley" -> "火球齐射"; case "gore" -> "顶撞"; case "jump" -> "跳跃";
            case "laser" -> "激光"; case "mirror" -> "镜像"; case "open" -> "展开";
            case "potion" -> "投掷药水"; case "slam" -> "重击"; case "slash" -> "挥砍";
            case "sniff" -> "嗅探"; case "sonic_boom" -> "音爆"; case "summon_vex" -> "召唤恼鬼";
            case "sword" -> "剑击"; case "tail" -> "扫尾"; case "teleport" -> "传送";
            case "trident" -> "三叉戟"; case "weapon" -> "武器攻击"; case "wind_charge" -> "风弹";
            case "wither_burst" -> "凋灵爆裂"; case "wither_head" -> "凋灵头颅";
            case "dndturn:intrinsic_melee" -> "徒手攻击"; case "dndturn:melee" -> "近战攻击";
            case "dndturn:consume" -> "食用或饮用"; case "dndturn:equip" -> "穿戴装备";
            default -> switch (entry.kind()) {
                case START -> "发起战斗"; case JOIN -> "加入战斗"; case MERGE -> "合并战斗";
                case MOVE -> "移动"; case ATTACK -> "攻击"; case DASH -> "疾走"; case DODGE -> "回避";
                case DISENGAGE -> "撤离"; case HELP -> "协助"; case TURN_START -> "开始回合";
                case END_TURN -> "结束回合"; case DAMAGE -> entry.actor().equals(entry.target()) ? "受到伤害" : "造成伤害";
                case ENVIRONMENT -> "环境效果";
                case INTERRUPT -> "中断行动"; case PLAN -> "行动"; case PLACE -> "放置方块";
                case BREAK -> "破坏方块"; case USE_ITEM -> "使用物品"; case USE_BLOCK -> "使用方块";
                case TRIGGERED -> "触发效果"; case NATIVE_EFFECT -> "状态变化";
            };
        };
    }
}
