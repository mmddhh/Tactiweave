package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.platform.client.state.ClientJournal;
import cc.sighs.dndturn.platform.client.state.ClientJournal.Line;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import java.util.List;
import java.util.UUID;

/** Only a single page of controls is retained in AUI, independent of encounter duration. */
final class TacticalJournal {
    private static final List<String> FILTERS = List.of("log-all", "log-combat", "log-mine");
    private final Element[] rows = new Element[8];
    private final Element log, detail;
    private List<Line> rendered, filtered = List.of();
    private String filter = "log-all";
    private boolean folded;
    private Line selected;
    private int start;

    TacticalJournal(Document document) {
        log = document.getElementById("log");
        detail = document.getElementById("hit");
        for (int i = 0; i < rows.length; i++) {
            int index = i;
            rows[i] = log.appendChild(document.createElement("button"));
            rows[i].addEventListener("click", event -> {
                if (start + index >= filtered.size()) return;
                Line line = filtered.get(start + index);
                selected = selected == line ? null : line;
                detail.setScrollTop(0);
                invalidate();
            });
        }
        for (String id : FILTERS) document.getElementById(id).addEventListener("click", event -> {
            filter = id;
            page(0);
        });
        document.getElementById("log-newer").addEventListener("click", event -> page(Math.max(0, start - rows.length)));
        document.getElementById("log-older").addEventListener("click", event -> page(start + rows.length));
        document.getElementById("log-latest").addEventListener("click", event -> page(0));
        document.getElementById("log-close").addEventListener("click", event -> closeDetail());
        document.getElementById("log-toggle").addEventListener("click", event -> {
            folded = !folded;
            page(0);
        });
    }

    private void invalidate() {
        rendered = null;
        TacticalLayout.layoutKey = null;
        TacticalOverlay.projectionPending = true;
    }

    private void page(int offset) {
        if (offset != 0 && offset >= filtered.size()) return;
        start = offset;
        log.setScrollTop(0);
        selected = null;
        invalidate();
    }

    boolean closeDetail() {
        if (selected == null) return false;
        selected = null;
        invalidate();
        return true;
    }

    void clear() {
        folded = false;
        filter = "log-all";
        filtered = List.of();
        page(0);
        for (var row : rows) OverlayUi.text(row, "");
        OverlayUi.text(detail, "");
    }

    void render(UUID viewer) {
        var lines = ClientJournal.lines();
        if (rendered == lines) return;
        // Keep the same first record when reading an older page as new results arrive.
        Line anchor = start > 0 && start < filtered.size() ? filtered.get(start) : null;
        rendered = lines;
        filtered = switch (filter) {
            case "log-combat" -> lines.stream().filter(Line::combat).toList();
            case "log-mine" -> lines.stream().filter(l -> viewer.equals(l.actor()) || viewer.equals(l.target())).toList();
            default -> lines;
        };
        if (anchor != null) start = Math.max(0, filtered.indexOf(anchor));
        if (selected != null && !filtered.contains(selected)) closeDetail();
        for (String id : FILTERS) TacticalBindings.attribute(id, "class", filter.equals(id) ? "active-tab" : "");
        TacticalBindings.text("log-count", filtered.size() + " 条");
        TacticalBindings.text("log-toggle", folded ? "展开" : "收起");
        TacticalBindings.attribute("journal-body", "style", folded ? "display: none" : "display: block");
        TacticalBindings.text("log-empty", filter.equals("log-all") ? "等待行动结算" : "暂无符合条件的记录");
        TacticalBindings.attribute("log-empty", "style", filtered.isEmpty() ? "display: block" : "display: none");
        TacticalBindings.text("log-latest", start == 0 ? "点击记录看明细" : "回到最新");
        enable("log-latest", start > 0);
        enable("log-newer", start > 0);
        enable("log-older", start + rows.length < filtered.size());
        for (int i = 0; i < rows.length; i++) {
            var row = rows[i];
            if (start + i >= filtered.size()) {
                TacticalButton.style(row, "display: none");
                continue;
            }
            Line line = filtered.get(start + i);
            TacticalButton.style(row, "display: block");
            row.setAttribute("class", "log-entry " + line.style() + (line == selected ? " selected" : ""));
            OverlayUi.text(row, line.summary());
        }
        TacticalBindings.text("hit", selected == null ? "" : selected.detail());
    }

    private void enable(String id, boolean enabled) {
        var button = log.document.getElementById(id);
        if (enabled) button.removeAttribute("disabled"); else button.setAttribute("disabled", "");
    }

    void layout(int width, int top, double headerBottom) {
        int w = Math.clamp(width / 3, 208, 300);
        int available = (int) (top - headerBottom - 14);
        int h = folded ? 37 : Math.min(available, Math.clamp(top / 2, 152, 235));
        int x = width - w - 7;
        int y = top - h - 6;
        TacticalBindings.attribute("journal", "style", TacticalLayout.box(x, y, w, h));
        TacticalBindings.attribute("log", "style", "height: " + Math.max(22, h - 86) + "px");
        int card = Math.min(286, x - 12);
        int cardHeight = Math.min(available, 209);
        TacticalBindings.attribute("log-detail", "style", (selected == null ? "display: none; " : "display: block; ")
            + TacticalLayout.box(x - card - 6, top - cardHeight - 6, card, cardHeight));
        TacticalBindings.attribute("hit", "style", "height: " + Math.max(32, cardHeight - 44) + "px");
    }
}
