"""Check the private demo gateway using a temporary Demo Studio fixture."""
import argparse
import hashlib
import json
import os
import secrets
import subprocess
import time
import uuid
from decimal import Decimal, ROUND_HALF_UP
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


LOCAL = build_opener(ProxyHandler({}), NoRedirect())
ENDPOINT = "http://127.0.0.1:18080/mcp"


def sql(statement):
    args = ["sudo", "docker", "compose", "--env-file", ".env", "-p", "spotlock-demo",
            "-f", "infra/docker-compose.yml", "--profile", "infra", "exec", "-T", "postgres",
            "psql", "-XAtq", "-v", "ON_ERROR_STOP=1", "-U", "spotlock", "-d", "spotlock_booking"]
    return subprocess.run(args, input=statement, check=True, text=True, capture_output=True,
                          timeout=20).stdout.strip()


def rpc(key, method, params):
    body = {"jsonrpc": "2.0", "id": 1, "method": method, "params": params}
    headers = {"X-API-Key": key, "Content-Type": "application/json",
               "Accept": "application/json, text/event-stream"}
    with LOCAL.open(Request(ENDPOINT, json.dumps(body).encode(), headers), timeout=10) as response:
        reply = json.load(response)
    if reply.get("id") != 1 or "result" not in reply or reply["result"].get("isError"):
        raise RuntimeError("Unexpected MCP response")
    return reply["result"]


def wait_for_ai(key):
    for attempt in range(45):
        try:
            return rpc(key, "initialize", {"protocolVersion": "2025-11-25", "capabilities": {},
                                           "clientInfo": {"name": "demo-check", "version": "1"}})
        except HTTPError as error:
            if error.code < 500 or attempt == 44:
                raise
        except URLError:
            if attempt == 44:
                raise
        time.sleep(2)


def occupancy(key, *, exact_scopes=False):
    wait_for_ai(key)
    names = {tool["name"] for tool in rpc(key, "tools/list", {})["tools"]}
    sessions = {"occupancy", "list_sessions", "session_details", "sales_summary"}
    if not sessions.issubset(names) or (exact_scopes and names != sessions):
        raise RuntimeError("Unexpected tool permissions. Check the sessions:read scope.")
    result = rpc(key, "tools/call", {"name": "occupancy", "arguments": {}})
    report = json.loads(result["content"][0]["text"])
    sold, capacity = report["sold"], report["capacity"]
    if not 0 <= sold <= capacity:
        raise RuntimeError("Invalid occupancy counts")
    expected = None
    if capacity:
        expected = (Decimal(sold) * 100 / capacity).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
    actual = report["occupancyPercent"]
    if (Decimal(str(actual)) if actual is not None else None) != expected:
        raise RuntimeError("Invalid occupancy percentage")
    percent = f"{expected:.2f}%" if capacity else "no capacity"
    print(f"{report['from']} to {report['toExclusive']} (exclusive), {report['timeZone']}: "
          f"{sold}/{capacity} spots sold ({percent}).")


def check():
    # The guest VM has no owner login. Only provision a read fixture on the seeded tenant.
    business = uuid.UUID(sql("SELECT id FROM tenant WHERE slug = 'demo-studio' AND name = 'Demo Studio'"))
    key = "slk_" + secrets.token_hex(32)
    digest = hashlib.sha256(key.encode()).hexdigest()
    fixture = uuid.uuid4()
    try:
        sql(f"""INSERT INTO business_api_key (tenant_id, id, request_key, token_hash, scopes)
                VALUES ('{business}', '{fixture}', gen_random_uuid(), '{digest}', ARRAY['sessions:read'])""")
        occupancy(key, exact_scopes=True)
    finally:
        sql(f"""UPDATE business_api_key SET revoked_at = clock_timestamp()
                WHERE tenant_id = '{business}' AND id = '{fixture}' AND token_hash = '{digest}'""")
    try:
        rpc(key, "tools/list", {})
    except HTTPError as error:
        if error.code == 401:
            print("MCP scopes and revocation passed.")
            return
        raise
    raise RuntimeError("Revoked demo key still works")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--vm", action="store_true", help="Check the dedicated demo VM with a temporary key")
    mode.add_argument("--local", action="store_true", help="Read only, using an existing business key")
    args = parser.parse_args()
    if args.local:
        port = int(os.environ.get("SPOTLOCK_MCP_PORT", "8080"))
        if not 1 <= port <= 65535:
            parser.error("Invalid local gateway port")
        ENDPOINT = f"http://127.0.0.1:{port}/mcp"
        token = os.environ.get("SPOTLOCK_MCP_KEY")
        if not token:
            parser.error("Set SPOTLOCK_MCP_KEY before running the local check")
        occupancy(token)
    else:
        check()
