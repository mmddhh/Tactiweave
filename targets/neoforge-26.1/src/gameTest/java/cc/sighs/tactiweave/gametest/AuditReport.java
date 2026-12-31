package cc.sighs.tactiweave.gametest;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;

/** Offline report. Registry entries and source hits are inventories, never positive test results. */
final class AuditReport {
    private final StringBuilder html = new StringBuilder();
    private static final Pattern ENTRY = Pattern.compile("\\b(?:public|protected|private)\\s+(?:static\\s+)?(?:final\\s+)?(?:void|boolean)\\s+(tick|aiStep|customServerAiStep|baseTick|serverTick|randomTick|scheduledTick|entityInside|neighborChanged|onHit|hurtServer)\\s*\\(");
    private static final Pattern CLOCK = Pattern.compile("\\b(getGameTime|getDayTime|tickCount|cooldown|remainingTicks)\\b");

    static void write(List<VanillaAudit.Row> rows, int budget, List<VanillaAudit.Frame> frames, List<EntityAudit.Result> results) {
        var report = new AuditReport();
        try {
            report.render(rows, budget, frames, results);
            Files.writeString(Path.of("vanilla-audit.html"), report.html);
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
    }

    private static String escape(Object text) {
        return text.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
    private void table(String... headers) {
        html.append("<section><table><thead><tr>");
        for (var name : headers) html.append("<th>").append(name).append("</th>");
        html.append("</tr></thead><tbody>");
    }
    private void row(String status, Object... values) {
        var style = switch (status) {
            case "通过" -> "pass";
            case "未验证" -> "skip";
            case "无法重入", "行为待查", "回合变化", "未持续入战", "对照未触发" -> "review";
            case "" -> "plain";
            default -> "fail";
        };
        html.append("<tr class='").append(style).append("'>");
        for (var value : values) html.append("<td>").append(escape(value)).append("</td>");
        if (!status.isEmpty()) html.append("<td><b>").append(escape(status)).append("</b></td>");
        html.append("</tr>");
    }
    private void endTable() { html.append("</tbody></table></section>"); }
    private void render(List<VanillaAudit.Row> rows, int budget, List<VanillaAudit.Frame> frames,
                        List<EntityAudit.Result> results) throws IOException {
        html.append("""
            <!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>Tactiweave · 原版行为审计</title><style>
            :root{color-scheme:dark}body{background:#0e1b23;color:#ebf4ee;font:15px/1.65 system-ui;margin:5vh auto;width:min(1220px,95%)}
            header,small,p{color:#a6bec6}header{letter-spacing:2px}h1{font-size:34px;margin:12px 0}h2{margin:34px 0 6px}
            table{width:100%;border-spacing:0;background:#192f38;font-variant-numeric:tabular-nums}th,td{padding:11px 14px;text-align:left;border-bottom:1px solid #38515b}
            th{color:#b7d4dc;background:#223c46;position:sticky;top:0;white-space:nowrap}tr:hover{background:#27404a}td:last-child{white-space:nowrap}
            .pass b,strong{color:#63e2b0}.fail b{color:#ff9281}.review b{color:#ffcf75}.skip{color:#9eb5bc}section{overflow:auto;max-height:65vh;border-radius:9px}
            summary{cursor:pointer;color:#96d5df;padding:12px 0}input,select{font:inherit;padding:8px 12px;background:#152e37;border:1px solid #42616a;border-radius:6px;margin:5px 8px 14px 0}
            #entities td:nth-child(6){min-width:260px;overflow-wrap:anywhere;font-size:13px}article{display:flex;gap:12px;flex-wrap:wrap}article div{padding:16px 22px;background:#192f38;border-radius:9px}
            </style><header>TACTIWEAVE &nbsp; / &nbsp; GAMETEST &nbsp; · &nbsp;
            """).append(LocalDateTime.now().withNano(0)).append("</header><h1>原版行为审计</h1><article><div>环境通过　")
            .append(rows.stream().filter(r -> r.status().equals("通过")).count()).append(" / ").append(rows.size()).append("</div>");
        var counts = new TreeMap<String, Integer>();
        for (var result : results) counts.merge(result.status(), 1, Integer::sum);
        if (!results.isEmpty()) html.append("<div>原版实体类型　").append(results.size()).append("</div>");
        counts.forEach((status, count) -> html.append("<div>AI · ").append(status).append("　").append(count).append("</div>"));
        html.append("</article><h2>环境与物理</h2><p>A 在遭遇外运行，B 位于相距 256 格的遭遇内。开关量 1 表示已触发。掉落物应同步落地，其余六项应等待环境阶段。</p>");
        table("观测量", "初始", "A · " + VanillaAudit.HOLD + " 刻", "B · 思考 " + VanillaAudit.HOLD + " 刻", "B · 环境 " + budget + " 步后", "B · 退出 " + VanillaAudit.RELEASE + " 刻后", "判定");
        for (var r : rows) row(r.status(), r.name(), r.start(), r.control(), r.held(), r.environment(), r.released());
        endTable();
        html.append("<details><summary>逐刻快照 · 每格为 A / B，环境结束后留 2 刻再退出</summary>");
        table("刻", "引信", "移出数", "中继器", "活塞", "水流", "云半径 ×100", "高度 ×100");
        for (var f : frames) {
            var a = f.outside(); var b = f.inside();
            row("", f.tick(), pair(a.fuse(), b.fuse()), pair(a.transferred(), b.transferred()), pair(a.powered(), b.powered()),
                pair(a.piston(), b.piston()), pair(a.water(), b.water()), pair(a.cloud(), b.cloud()), pair(a.height(), b.height()));
        }
        endTable();
        html.append("</details>");
        if (!results.isEmpty()) {
            entities(results);
            inventory();
            sources(Path.of(System.getProperty("tactiweave.audit.sources")));
        }
        html.append("""
            <script>function filterRows(input){const group=input.closest('details,main'), q=group.querySelector('input').value.toLowerCase(), mode=group.querySelector('select')?.value;
            for(const row of group.querySelectorAll('tbody tr'))row.hidden=!!((mode&&row.className!==mode)||!row.textContent.toLowerCase().includes(q))}</script></html>
            """);
    }
    private static String pair(int a, int b) { return a + " / " + b; }
    private void search() { html.append("<input type=search placeholder='搜索 ID 或事件' oninput='filterRows(this)'>"); }
    private void entities(List<EntityAudit.Result> results) {
        html.append("<main id=entities><h2>生物 AI · 行为选择器</h2><p>两侧主动指定生存玩家为目标，每对观测 ").append(EntityAudit.HOLD)
            .append(" 刻，退出后再看 ").append(EntityAudit.RELEASE).append(" 刻，再次入战检查 ").append(EntityAudit.REENTRY).append(" 刻。数字为探针 canUse 调用次数。仅在对照触发、B 持续入战且处于玩家回合、退出后恢复时判定。位移可能来自普通物理。伤害请求不代表扣血。</p>")
            .append("<p>通过仅覆盖这个调度入口。自然索敌、特殊技能、其他时钟仍需专用场景。未验证行的横线表示未执行。</p>");
        search();
        html.append("<select onchange='filterRows(this)'><option value=''>全部判定</option><option value=fail>泄漏或恢复失败</option><option value=review>待查与条件不足</option><option value=pass>通过</option><option value=skip>未验证</option></select>");
        table("实体 ID", "A", "B", "B 退出", "B 重入", "首轮各类事件首次出现的刻与来源", "判定");
        results.stream().sorted(Comparator.comparingInt(r -> switch (r.status()) {
            case "AI 泄漏", "恢复待查" -> 0; case "通过" -> 2; case "未验证" -> 3; default -> 1;
        })).forEach(r -> {
            boolean skip = r.status().equals("未验证");
            row(r.status(), r.type(), skip ? "—" : r.control(), skip ? "—" : r.held(), skip ? "—" : r.released(), skip || r.reentered() < 0 ? "—" : r.reentered(), r.evidence());
        });
        endTable();
        html.append("</main>");
    }
    private void inventory() {
        html.append("<h2>待设计场景</h2><p>以下注册表仅列出原版对象，数量不计入行为通过率。实体注册表见上表。</p>");
        registry("方块", BuiltInRegistries.BLOCK);
        registry("方块实体", BuiltInRegistries.BLOCK_ENTITY_TYPE);
        registry("流体", BuiltInRegistries.FLUID);
        registry("状态效果", BuiltInRegistries.MOB_EFFECT);
        registry("物品", BuiltInRegistries.ITEM);
    }
    private void registry(String name, Registry<?> registry) {
        var ids = registry.keySet().stream().filter(id -> id.getNamespace().equals("minecraft")).sorted().toList();
        html.append("<details><summary>").append(name).append(" · ").append(ids.size()).append("</summary>");
        search(); table("原版 ID");
        for (var id : ids) row("", id);
        endTable(); html.append("</details>");
    }
    private void sources(Path jar) throws IOException {
        html.append("<h2>源码候选</h2><p>按类列出入口声明和时钟关键词首次出现的行号。文本匹配可能漏报或误报，不能据此确认泄漏。</p>");
        if (!Files.isRegularFile(jar)) {
            html.append("<p>本地缺少 Minecraft 源码包，未扫描。</p>");
            return;
        }
        var hits = new TreeMap<String, Map<String, Integer>>();
        try (var zip = new ZipFile(jar.toFile())) {
            for (var entry : zip.stream().filter(e -> e.getName().endsWith(".java") && (e.getName().startsWith("net/minecraft/world/")
                    || e.getName().startsWith("net/minecraft/server/level/"))).toList()) {
                var signals = new TreeMap<String, Integer>();
                try (var reader = new BufferedReader(new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8))) {
                    int n = 0;
                    for (String line; (line = reader.readLine()) != null;) {
                        n++;
                        if (line.isBlank() || line.stripLeading().startsWith("//")) continue;
                        var method = ENTRY.matcher(line);
                        if (method.find()) signals.putIfAbsent(method.group(1), n);
                        var clock = CLOCK.matcher(line);
                        while (clock.find()) signals.putIfAbsent(clock.group(1), n);
                    }
                }
                if (!signals.isEmpty()) hits.put(entry.getName().substring("net/minecraft/".length()), signals);
            }
        }
        html.append("<details><summary>世界与服务端 · ").append(hits.size()).append(" 个源文件命中</summary>");
        search(); table("源文件", "关键词 @ 行号");
        hits.forEach((file, signals) -> {
            var labels = new ArrayList<String>();
            signals.forEach((signal, line) -> labels.add(signal + " @ " + line));
            row("", file, String.join(" · ", labels));
        });
        endTable(); html.append("</details>");
    }
}