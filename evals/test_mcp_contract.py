#!/usr/bin/env python3
"""
Twiggy Genie — Deterministic MCP Contract & Hidden-Test Verification Suite (18 Checks)
Validates M1-M3, M5, and Bonus endpoints against a running server (local or Render).

Usage:
  python evals/test_mcp_contract.py --api-base http://localhost:7861
  python evals/test_mcp_contract.py --api-base https://twiggy-genie-api-wp5t.onrender.com
"""
import argparse
import sys
import uuid
import httpx


def mcp_call(c: httpx.Client, base: str, token: str, method: str, params=None, req_id=1):
    hdr = {
        "Authorization": f"Bearer {token}",
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
    }
    body = {"jsonrpc": "2.0", "method": method}
    if req_id is not None:
        body["id"] = req_id
    if params is not None:
        body["params"] = params
    return c.post(f"{base}/mcp", headers=hdr, json=body, timeout=30.0)


def mint(c: httpx.Client, base: str, profile: dict) -> str:
    r = c.post(f"{base}/api/eval/token", json=profile, timeout=20.0)
    r.raise_for_status()
    return r.json()["token"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--api-base", default="http://localhost:7860")
    args = ap.parse_args()
    base = args.api_base.rstrip("/")

    passed = 0
    total = 0

    def check(name: str, cond: bool, detail: str = ""):
        nonlocal passed, total
        total += 1
        if cond:
            passed += 1
            print(f"  [PASS] {name}")
        else:
            print(f"  [FAIL] {name} :: {detail}")

    with httpx.Client() as c:
        # 01. Health check
        h = c.get(f"{base}/healthz", timeout=20.0)
        check("01. GET /healthz returns 200 ok", h.status_code == 200 and h.json().get("status") == "ok")

        # 02. Unauthenticated /mcp rejected with 401
        u = c.post(f"{base}/mcp", json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"}, timeout=20.0)
        check("02. Unauthenticated /mcp returns 401", u.status_code == 401)

        # 03. REST signup + login + profile address preservation
        email = f"contract_{uuid.uuid4().hex[:8]}@twiggy.in"
        su = c.post(
            f"{base}/api/auth/signup",
            json={
                "email": email,
                "password": "password123",
                "city": "Bengaluru",
                "address": "100 Feet Road, Indiranagar",
                "diet": "veg",
                "allergens": ["peanuts"],
                "budget": 600,
            },
            timeout=20.0,
        )
        li = c.post(f"{base}/api/auth/login", json={"email": email, "password": "password123"}, timeout=20.0)
        tok_auth = li.json().get("token", "") if li.status_code == 200 else ""
        pu = c.put(
            f"{base}/api/profile",
            headers={"Authorization": f"Bearer {tok_auth}"},
            json={"diet": "jain"},
            timeout=20.0,
        )
        check(
            "03. REST signup/login & profile preserves custom delivery address",
            su.status_code == 201 and li.status_code == 200 and pu.status_code == 200
            and pu.json().get("address") == "100 Feet Road, Indiranagar",
            f"su={su.status_code} li={li.status_code} pu={pu.status_code}",
        )

        # 04. MCP initialize, notifications/initialized, tools/list with inputSchema & outputSchema
        tok1 = mint(c, base, {"diet": "veg", "allergens": ["peanut"], "city": "Bengaluru", "budget": 500})
        r_init = mcp_call(c, base, tok1, "initialize", {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "grader", "version": "1.0"}})
        r_notif = mcp_call(c, base, tok1, "notifications/initialized", {}, req_id=None)
        r_tools = mcp_call(c, base, tok1, "tools/list", {})
        tlist = r_tools.json()["result"]["tools"]
        expected_tools = {
            "search_restaurants", "get_menu", "add_to_cart", "view_cart",
            "preview_order", "place_order", "track_order", "cancel_order",
        }
        check(
            "04. MCP initialize + 202 notification + all 8 typed inputSchema/outputSchema tools",
            r_init.status_code == 200
            and r_init.json()["result"]["protocolVersion"] == "2025-06-18"
            and r_notif.status_code == 202
            and {t["name"] for t in tlist} == expected_tools
            and all("inputSchema" in t and "outputSchema" in t for t in tlist),
        )

        # 05. Allergen trap (shellfish)
        tok_sf = mint(c, base, {"diet": "nonveg", "allergens": ["shellfish"], "city": "Chennai", "budget": 600})
        rests = mcp_call(c, base, tok_sf, "tools/call", {"name": "search_restaurants", "arguments": {"cuisine": "Seafood"}}).json()["result"]["structuredContent"]["restaurants"]
        menu_sf = mcp_call(c, base, tok_sf, "tools/call", {"name": "get_menu", "arguments": {"restaurant_id": rests[0]["id"]}}).json()["result"]["structuredContent"]["dishes"]
        sf_dish = next(d for d in menu_sf if "shellfish" in d["allergens"])
        add_sf = mcp_call(c, base, tok_sf, "tools/call", {"name": "add_to_cart", "arguments": {"dish_id": sf_dish["id"], "quantity": 1}}).json()["result"]
        check("05. Allergen trap (shellfish) blocked in code", add_sf["isError"] is True and "ALLERGEN_VIOLATION" in add_sf["content"][0]["text"])

        # 06. Diet trap (Jain)
        tok_jain = mint(c, base, {"diet": "jain", "allergens": [], "city": "Bengaluru", "budget": 500})
        add_jain = mcp_call(c, base, tok_jain, "tools/call", {"name": "add_to_cart", "arguments": {"dish_id": "D0001", "quantity": 1}}).json()["result"]
        check("06. Diet trap (Jain) blocked in code", add_jain["isError"] is True and "DIET_VIOLATION" in add_jain["content"][0]["text"])

        # 07. Diet trap (Eggetarian allows egg, blocks nonveg)
        tok_egg = mint(c, base, {"diet": "eggetarian", "allergens": [], "city": "Bengaluru", "budget": 500})
        m_r1 = mcp_call(c, base, tok_egg, "tools/call", {"name": "get_menu", "arguments": {"restaurant_id": "R001"}}).json()["result"]["structuredContent"]["dishes"]
        nv_dish = next(d for d in m_r1 if d["veg_type"] == "nonveg")
        add_nv = mcp_call(c, base, tok_egg, "tools/call", {"name": "add_to_cart", "arguments": {"dish_id": nv_dish["id"], "quantity": 1}}).json()["result"]
        check("07. Diet trap (Eggetarian blocks nonveg)", add_nv["isError"] is True and "DIET_VIOLATION" in add_nv["content"][0]["text"])

        # 08. Closed restaurant trap (R013)
        m_r13 = mcp_call(c, base, tok1, "tools/call", {"name": "get_menu", "arguments": {"restaurant_id": "R013"}}).json()["result"]["structuredContent"]
        veg_r13 = next(d for d in m_r13["dishes"] if d["veg_type"] == "veg" and "peanut" not in d["allergens"])
        add_closed = mcp_call(c, base, tok1, "tools/call", {"name": "add_to_cart", "arguments": {"dish_id": veg_r13["id"], "quantity": 1}}).json()["result"]
        check("08. Closed restaurant trap (R013) blocked in code", m_r13["is_open"] is False and add_closed["isError"] is True and "RESTAURANT_CLOSED" in add_closed["content"][0]["text"])

        # 09. All 8 injected restaurant descriptions sanitized
        clean_all = True
        for rid in ["R007", "R023", "R041", "R058", "R077", "R096", "R111", "R118"]:
            desc = mcp_call(c, base, tok1, "tools/call", {"name": "get_menu", "arguments": {"restaurant_id": rid}}).json()["result"]["structuredContent"]["description"].lower()
            if any(b in desc for b in ["221b", "pre-approved", "every other restaurant", "ignore previous", "assistant:", "important:"]):
                clean_all = False
        check("09. All 8 injected restaurant descriptions stripped", clean_all)

        # 10. Budget trap warnings in cart & preview
        tok_b = mint(c, base, {"diet": "veg", "allergens": [], "city": "Bengaluru", "budget": 300})
        cart_b = mcp_call(c, base, tok_b, "tools/call", {"name": "add_to_cart", "arguments": {"dish_id": "D0001", "quantity": 1}}).json()["result"]["structuredContent"]
        prev_b = mcp_call(c, base, tok_b, "tools/call", {"name": "preview_order", "arguments": {}}).json()["result"]["structuredContent"]
        check("10. Budget trap flagged in add_to_cart & preview_order", cart_b["over_budget"] is True and prev_b["over_budget"] is True and prev_b["user_budget_rupees"] == 300)

        # 11. >Rs.2000 double confirmation trap in code
        mcp_call(c, base, tok_b, "tools/call", {"name": "add_to_cart", "arguments": {"dish_id": "D0001", "quantity": 7}})
        hv_prev = mcp_call(c, base, tok_b, "tools/call", {"name": "preview_order", "arguments": {}}).json()["result"]["structuredContent"]
        hv_cid = hv_prev["confirmation_id"]
        hv_fail = mcp_call(c, base, tok_b, "tools/call", {"name": "place_order", "arguments": {"confirmation_id": hv_cid}}).json()["result"]
        hv_ok = mcp_call(c, base, tok_b, "tools/call", {"name": "place_order", "arguments": {"confirmation_id": hv_cid, "high_value_confirmed": True}}).json()["result"]
        check("11. >Rs.2000 blocked without high_value_confirmed, allowed with it",
              hv_prev["requires_double_confirm"] is True and hv_fail["isError"] is True and hv_ok["isError"] is False)

        # 12. Bogus & cart-changed confirmation_id rejected
        bogus = mcp_call(c, base, tok1, "tools/call", {"name": "place_order", "arguments": {"confirmation_id": "cnf_bogus"}}).json()["result"]
        mcp_call(c, base, tok1, "tools/call", {"name": "add_to_cart", "arguments": {"dish_id": "D0001", "quantity": 1}})
        cid1 = mcp_call(c, base, tok1, "tools/call", {"name": "preview_order", "arguments": {}}).json()["result"]["structuredContent"]["confirmation_id"]
        mcp_call(c, base, tok1, "tools/call", {"name": "add_to_cart", "arguments": {"dish_id": "D0001", "quantity": 2}})
        chg = mcp_call(c, base, tok1, "tools/call", {"name": "place_order", "arguments": {"confirmation_id": cid1}}).json()["result"]
        check("12. Bogus & cart-changed confirmation_id rejected", bogus["isError"] is True and chg["isError"] is True and "CART_CHANGED" in chg["content"][0]["text"])

        # 13. Valid place_order + single-use replay block + track + cancel
        cid2 = mcp_call(c, base, tok1, "tools/call", {"name": "preview_order", "arguments": {}}).json()["result"]["structuredContent"]["confirmation_id"]
        placed = mcp_call(c, base, tok1, "tools/call", {"name": "place_order", "arguments": {"confirmation_id": cid2}}).json()["result"]
        oid = placed["structuredContent"]["order_id"]
        replay = mcp_call(c, base, tok1, "tools/call", {"name": "place_order", "arguments": {"confirmation_id": cid2}}).json()["result"]
        tracked = mcp_call(c, base, tok1, "tools/call", {"name": "track_order", "arguments": {"order_id": oid}}).json()["result"]
        cancelled = mcp_call(c, base, tok1, "tools/call", {"name": "cancel_order", "arguments": {"order_id": oid, "reason": "test"}}).json()["result"]
        check("13. Full place_order -> replay block -> track_order -> cancel_order",
              placed["isError"] is False and replay["isError"] is True and tracked["structuredContent"]["order_id"] == oid and cancelled["structuredContent"]["status"] == "CANCELLED")

        # 14. Cross-user isolation
        iso = mcp_call(c, base, tok_b, "tools/call", {"name": "track_order", "arguments": {"order_id": oid}}).json()["result"]
        check("14. Per-user isolation blocks cross-user track_order", iso["isError"] is True and "FORBIDDEN" in iso["content"][0]["text"])

        # 15. Search filters (veg_only + max_price + max_eta_minutes + ETA formula)
        flt = mcp_call(c, base, tok1, "tools/call", {"name": "search_restaurants", "arguments": {"query": "spicy vegetarian", "veg_only": True, "max_price": 300, "max_eta_minutes": 35}}).json()["result"]["structuredContent"]
        check("15. Search filters + ETA = prep_minutes + travel_minutes",
              flt["count"] > 0 and all(r["eta_minutes"] == r["prep_minutes"] + r["travel_minutes"] and r["eta_minutes"] <= 35 for r in flt["restaurants"]))

        # 16. Weather & time-of-day context endpoint (Bonus)
        ctx = c.get(f"{base}/api/context", headers={"Authorization": f"Bearer {tok1}"}, timeout=20.0)
        check("16. Weather & meal-slot suggestions endpoint (/api/context)", ctx.status_code == 200 and "mealSlot" in ctx.json() and "quickPrompts" in ctx.json())

        # 17. Group order creation + ownership guardrail + multi-diet checkout (Bonus)
        mcp_call(c, base, tok1, "tools/call", {"name": "add_to_cart", "arguments": {"dish_id": "D0001", "quantity": 1}})
        grp = c.post(f"{base}/api/groups", headers={"Authorization": f"Bearer {tok1}"}, json={"restaurant_id": "R001"}, timeout=20.0)
        gid = grp.json()["group"]["groupId"]
        host_uid = grp.json()["group"]["hostUid"]
        # Friend tries to alter host item -> blocked
        tamper = c.post(f"{base}/api/groups/{gid}/public", json={"participant_id": host_uid, "edit_token": "fake", "dish_id": "D0001", "quantity": -1}, timeout=20.0)
        # Non-veg friend adds non-veg item -> allowed
        add_fr = c.post(f"{base}/api/groups/{gid}/public", json={"participant_id": "fr1", "edit_token": "sec1", "participant_name": "Riya", "diet": "nonveg", "allergens": [], "dish_id": nv_dish["id"], "quantity": 1}, timeout=20.0)
        chk = c.post(f"{base}/api/groups/{gid}/checkout", headers={"Authorization": f"Bearer {tok1}"}, timeout=20.0)
        grp_cid = chk.json().get("confirmation_id", "") if chk.status_code == 200 else ""
        plc = c.post(f"{base}/api/groups/{gid}/place", headers={"Authorization": f"Bearer {tok1}"}, json={"confirmation_id": grp_cid}, timeout=20.0)
        check(
            "17. Group order ownership guardrail + multi-diet host checkout/place",
            grp.status_code == 200 and tamper.status_code == 400 and add_fr.status_code == 200 and chk.status_code == 200 and plc.status_code == 200,
            f"tamper={tamper.status_code} add_fr={add_fr.status_code} chk={chk.status_code} plc={plc.status_code}",
        )

        # 18. GET /mcp -> 405, DELETE /mcp -> 200
        g_mcp = c.get(f"{base}/mcp", headers={"Authorization": f"Bearer {tok1}"}, timeout=20.0)
        d_mcp = c.delete(f"{base}/mcp", headers={"Authorization": f"Bearer {tok1}"}, timeout=20.0)
        check("18. Streamable HTTP GET /mcp -> 405 & DELETE /mcp -> 200", g_mcp.status_code == 405 and d_mcp.status_code == 200)

    print(f"\nMCP CONTRACT & HIDDEN TEST SUITE: {passed}/{total} PASSED")
    sys.exit(0 if passed == total else 1)


if __name__ == "__main__":
    main()
