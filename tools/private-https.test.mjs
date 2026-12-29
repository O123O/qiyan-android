import { test } from "node:test";
import assert from "node:assert/strict";
import { mobileRequest } from "./private-https.mjs";

const auth = "Bearer qd_" + "x".repeat(43);
const device = { "x-qiyan-device": "1" };
const api = "/api/v1/conversations";
const authorized = { authorization: auth };
const socket = { ...authorized, upgrade: "websocket", "sec-websocket-key": "fixture", "sec-websocket-version": "13" };
function get(url, headers = authorized) {
  return mobileRequest({ method: "GET", url, headers }, url === "/ws");
}
function post(url, headers = authorized) {
  return mobileRequest({ method: "POST", url, headers });
}

test("public pairing endpoints require the device header", () => {
  for (const op of ["claim", "challenge", "access"]) {
    const path = "/api/device/" + op;
    assert.ok(post(path, device));
    assert.equal(post(path, {}), undefined);
    assert.equal(get(path, device), undefined);
  }
  assert.equal(post("/api/device/push", device), undefined);
  assert.ok(post("/api/device/push", { ...device, ...authorized }));
});

test("only device authorization crosses the listener", () => {
  assert.deepEqual(get(api, { ...authorized, cookie: "fixture" }).headers, { Authorization: auth });
  assert.ok(get(api + "/worker:a/rows?before=a"));
  assert.ok(post("/api/upload?name=a.png"));
  assert.ok(get("/ws", socket));
  assert.equal(get("/ws", { ...socket, origin: "https://example.org" }), undefined);
  assert.equal(get(api, { authorization: "Bearer owner" }), undefined);
  for (const path of ["/", "/api/devices", "/api/sessions", api + "?token=fixture",
    api + "/../devices", "//example.org/", "/api/device/claim?%74oken=fixture"]) {
    assert.equal(post(path, { ...device, ...authorized }), undefined);
  }
});

test("do not pipe GET or upgrade request bodies to loopback", () => {
  for (const h of [{ "content-length": "1" }, { "transfer-encoding": "chunked" }]) {
    assert.equal(get(api, { ...authorized, ...h }), undefined);
    assert.equal(get("/ws", { ...socket, ...h }), undefined);
  }
});
