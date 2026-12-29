// Optional LAN/VPN listener for a loopback QiYan server. No external npm dependencies.
import { X509Certificate } from "node:crypto";
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { Agent, request } from "node:http";
import { createServer } from "node:https";
import { BlockList, isIPv4 } from "node:net";
import { homedir } from "node:os";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const direct = new Agent({ keepAlive: false });
const dir = join(homedir(), ".config/qiyan-bot/https");
const local = "http://127.0.0.1:9520";
const check = (ok) => { if (!ok) throw new Error("Invalid configuration"); };

async function pair(origin, leaf) {
  check(process.stdout.isTTY);
  const owner = readFileSync(join(homedir(), ".qiyan-bot/data/web-token"), "utf8").trim();
  async function admin(action) {
    const result = await new Promise((accept, reject) => {
      const req = request(local + "/api/devices", {
        method: "POST", agent: direct, signal: AbortSignal.timeout(5000),
        headers: { Authorization: "Bearer " + owner, "X-QiYan-Device": "1", "Content-Type": "application/json" },
      }, accept);
      req.on("error", reject).end(JSON.stringify({ action, origin }));
    });
    check(result.statusCode === 200);
    let data = "";
    for await (const chunk of result.setEncoding("utf8")) data += chunk;
    return JSON.parse(data);
  }
  const state = await admin("list");
  check(!state.pending && !state.until);
  const invite = await admin("start");
  check(invite.origin === origin);
  const input = ["qiyan-pair-v2", origin, invite.code, leaf.raw.toString("base64url")].join("|");
  console.log("Scan within 60 seconds. Compare codes and approve in Linked devices.");
  execFileSync("qrencode", ["-t", "UTF8"], { input, stdio: ["pipe", "inherit", "ignore"] });
}

// Rebuild the upstream request. Never forward owner cookies, arbitrary authorization,
// Web UI routes or hop-by-hop headers supplied by a network peer.
function upstream(req, ws = false) {
  try {
    const options = mobileRequest(req, ws);
    if (options) return request(local + req.url, { ...options, agent: direct });
  } catch {
    return undefined;
  }
}

export function mobileRequest(req, ws = false) {
  const { url, method, headers: incoming } = req;
  if (!url.startsWith("/") || url.startsWith("//") || incoming.origin) return;
  if ((method === "GET" || ws) && (incoming["transfer-encoding"] !== undefined ||
      (incoming["content-length"] !== undefined && incoming["content-length"] !== "0"))) return;
  const parsed = new URL(url, local);
  if (parsed.origin !== local || parsed.searchParams.has("token") ||
      parsed.pathname !== url.split("?")[0] || !["GET", "POST"].includes(method)) return;
  const path = parsed.pathname;
  const headers = {};
  if (ws) {
    if (path !== "/ws" || method !== "GET" || incoming.upgrade?.toLowerCase() !== "websocket" ||
        !incoming["sec-websocket-key"] || incoming["sec-websocket-version"] !== "13") return;
    Object.assign(headers, { Connection: "Upgrade", Upgrade: "websocket",
      "Sec-WebSocket-Key": incoming["sec-websocket-key"], "Sec-WebSocket-Version": "13" });
  } else if (/^\/api\/device\/(claim|challenge|access|push|unlink)$/.test(path)) {
    if (method !== "POST" || incoming["x-qiyan-device"] !== "1") return;
    headers["X-QiYan-Device"] = "1";
  } else if (path !== "/api/upload" && !/^\/api\/v1\/conversations(\/|$)/.test(path)) return;
  if (incoming.authorization) {
    if (!/^Bearer qd_[A-Za-z0-9_-]{43}$/.test(incoming.authorization)) return;
    headers.Authorization = incoming.authorization;
  } else if (!/^\/api\/device\/(claim|challenge|access)$/.test(path)) return;
  for (const key of ["content-type", "content-length", "accept-encoding"])
    if (!ws && incoming[key]) headers[key] = incoming[key];
  return { method, headers };
}

function listen(address, subnet, cert) {
  const [net, bits, extra] = subnet.split("/");
  check(isIPv4(address) && address !== "0.0.0.0" && isIPv4(net) && !extra && +bits >= 8 && +bits <= 32);
  const clients = new BlockList();
  clients.addSubnet(net, Number(bits));
  const key = readFileSync(join(dir, "server.key"));
  const server = createServer({ key, cert, minVersion: "TLSv1.2", handshakeTimeout: 8000 }, (req, res) => {
    const out = upstream(req);
    if (!out) return res.writeHead(404).end();
    out.on("response", (reply) => {
      res.writeHead(reply.statusCode, reply.headers);
      reply.on("error", () => res.destroy()).pipe(res);
    });
    out.on("error", () => res.destroy());
    res.on("close", () => out.destroy());
    req.pipe(out);
  });
  server.on("connection", (s) => { if (!s.remoteAddress || !clients.check(s.remoteAddress)) s.destroy(); });
  server.on("upgrade", (req, socket, head) => {
    socket.on("error", () => socket.destroy());
    const out = upstream(req, true);
    if (!out) return socket.destroy();
    socket.on("close", () => out.destroy());
    out.on("error", () => socket.destroy());
    out.on("response", (reply) => {
      reply.resume();
      socket.end("HTTP/1.1 " + reply.statusCode + " Rejected\r\nConnection: close\r\n\r\n");
    });
    out.on("upgrade", (reply, peer, rest) => {
      peer.on("error", () => socket.destroy());
      peer.on("close", () => socket.destroy());
      socket.on("close", () => peer.destroy());
      if (socket.destroyed) return peer.destroy();
      socket.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " +
        reply.headers["sec-websocket-accept"] + "\r\n\r\n");
      if (rest.length) socket.write(rest);
      if (head.length) peer.write(head);
      socket.pipe(peer).pipe(socket);
    });
    out.end();
  });
  server.maxConnections = 48;
  server.on("error", () => process.exit(1));
  server.listen(9443, address);
}

if (resolve(process.argv[1]) === fileURLToPath(import.meta.url)) try {
  const [, , command, address, subnet] = process.argv;
  const host = readFileSync(join(dir, "hostname"), "utf8").trim();
  const cert = readFileSync(join(dir, "server.crt"));
  const leaf = new X509Certificate(cert);
  check(/^[a-z0-9.-]+$/.test(host) && leaf.checkHost(host, { subject: "never" }) && !leaf.ca &&
    Date.parse(leaf.validFrom) <= Date.now() && Date.parse(leaf.validTo) > Date.now());
  if (command === "pair") await pair("https://" + host + ":9443", leaf);
  else if (command === "serve") listen(address, subnet, cert);
  else throw new Error();
} catch {
  console.error("Check HTTPS files, listener arguments, local server, active invitations and terminal QR support.");
  process.exitCode = 1;
}
