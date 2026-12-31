"""Loopback-only AutoJS MCP transport. Mutating calls are never retried."""
import json
import urllib.request


class Side:
    def __init__(self, side, port, token):
        self.side = side
        self.url = f"http://127.0.0.1:{port}/mcp"
        self.headers = {"Content-Type": "application/json", "Authorization": "Bearer " + token}
        self.http = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        self.seq = 0

    def eval(self, code):
        self.seq += 1
        body = {"jsonrpc": "2.0", "id": self.seq, "method": "tools/call",
                "params": {"name": "eval_js", "arguments": {"side": self.side, "code": code}}}
        request = urllib.request.Request(self.url, json.dumps(body).encode(), self.headers)
        with self.http.open(request, timeout=12) as response:
            envelope = json.load(response)
        if "error" in envelope or envelope.get("id") != self.seq:
            raise RuntimeError(envelope.get("error", "MCP request mismatch"))
        result = envelope["result"]
        text = result["content"][0]["text"]
        if result.get("isError"):
            raise RuntimeError(text[:1200])
        value = json.loads(text)
        if not value["ok"]:
            raise RuntimeError(value["error"])
        return value["value"]

    def query(self, code):
        return json.loads(self.eval("JSON.stringify((function() {\n" + code + "\n})())"))
