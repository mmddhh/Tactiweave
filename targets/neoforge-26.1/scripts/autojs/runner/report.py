import json
from pathlib import Path
import xml.etree.ElementTree as ET


def save(path: Path, rows):
    statuses = ("PASS", "FAIL", "BLOCKED", "NOT_RUN")
    counts = {s: sum(r["status"] == s for r in rows) for s in statuses}
    suite = ET.Element("testsuite", name="AutoJS", tests=str(len(rows)), failures=str(counts["FAIL"]),
                       skipped=str(counts["BLOCKED"] + counts["NOT_RUN"]))
    summary = [" ".join(f"{k}={v}" for k, v in counts.items())]
    for row in rows:
        status = row["status"]
        case = ET.SubElement(suite, "testcase", classname=row["scenario"], name=row["action"])
        if status != "PASS":
            ET.SubElement(case, "failure" if status == "FAIL" else "skipped", message=status).text = row["reason"]
        ET.SubElement(case, "system-out").text = json.dumps(row, ensure_ascii=False)
        summary.append(f"{status} {row['scenario']} {row['action']} {row['reason']}")
    ET.ElementTree(suite).write(path / "junit.xml", encoding="utf-8", xml_declaration=True)
    (path / "summary.txt").write_text("\n".join(summary) + "\n", encoding="utf-8")
    data = json.dumps(rows, ensure_ascii=False, indent=2)
    (path / "results.json").write_text(data, encoding="utf-8")
    print(summary[0], flush=True)
