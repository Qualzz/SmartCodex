import http from "node:http";
import fs from "node:fs";
import { URL } from "node:url";
import { WebSocketServer, WebSocket } from "ws";
import { AppServer } from "./appserver.js";

const PORT = Number(process.env.PORT ?? 8788);
const HOST = process.env.HOST ?? "127.0.0.1";
const AUTO_APPROVE = process.env.CODEX_AUTO_APPROVE === "1";
const app = new AppServer(process.env.CODEX_BIN ?? "codex", AUTO_APPROVE);

// ---------------------------------------------------------------------------
// Thread listing / grouping by project (cwd)
// ---------------------------------------------------------------------------

type ThreadMeta = {
  id: string;
  title: string;
  cwd: string | null;
  createdAt: number;
  updatedAt: number;
  status: string;
  path: string | null;
  running: boolean;
};

// Threads with a turn started through this bridge (watch replies).
const runningThreads = new Set<string>();

/**
 * Detect turns driven by other codex processes (Mac desktop app, CLI): they
 * append to the thread's rollout file continuously, so a fresh mtime means
 * Codex is working on it right now.
 */
function recentlyWritten(path: string | null, windowMs = 15_000): boolean {
  if (!path) return false;
  try {
    return Date.now() - fs.statSync(path).mtimeMs < windowMs;
  } catch {
    return false;
  }
}

function threadMeta(t: any): ThreadMeta {
  const path = t.path ?? null;
  return {
    id: t.id,
    title: (t.name || t.preview || "(sans titre)").trim().slice(0, 200),
    cwd: t.cwd ?? null,
    createdAt: t.createdAt ?? 0,
    updatedAt: t.updatedAt ?? t.createdAt ?? 0,
    status: t.status?.type ?? "notLoaded",
    path,
    running: runningThreads.has(t.id) || t.status?.type === "active" || recentlyWritten(path),
  };
}

async function listAllThreads(maxPages = 8): Promise<ThreadMeta[]> {
  const all: ThreadMeta[] = [];
  let cursor: string | null = null;
  for (let i = 0; i < maxPages; i++) {
    const res = await app.request("thread/list", {
      cursor,
      limit: 100,
      sortKey: "updated_at",
      modelProviders: [],
    });
    for (const t of res.data ?? []) all.push(threadMeta(t));
    cursor = res.nextCursor ?? null;
    if (!cursor) break;
  }
  return all;
}

function projectName(cwd: string | null): string {
  if (!cwd) return "Other";
  const parts = cwd.split("/").filter(Boolean);
  return parts[parts.length - 1] ?? cwd;
}

const HOME = process.env.HOME ?? "";
export const CHATS_CWD = "__chats__";

/**
 * The Codex desktop app runs out-of-project "chats" in auto-generated
 * folders under ~/Documents/Codex/<date>/<slug>. Group them (plus sessions
 * started straight from the home dir) under a single "Chats" entry, like the
 * desktop app does.
 */
function isChatCwd(cwd: string | null): boolean {
  if (!cwd) return true;
  return cwd === HOME || cwd.startsWith(`${HOME}/Documents/Codex/`);
}

// ---------------------------------------------------------------------------
// Thread content normalization for the watch
// ---------------------------------------------------------------------------

type Message = {
  role: "user" | "assistant" | "tool";
  kind: string;
  text: string;
};

function userMessageText(item: any): string {
  const content = item.content ?? [];
  return content
    .map((c: any) => (c.type === "text" ? c.text : `[${c.type}]`))
    .join("\n");
}

function normalizeItem(item: any): Message | null {
  switch (item.type) {
    case "userMessage":
      return { role: "user", kind: "message", text: userMessageText(item) };
    case "agentMessage":
      return { role: "assistant", kind: "message", text: item.text ?? "" };
    case "commandExecution": {
      const cmd = typeof item.command === "string" ? item.command : (item.command ?? []).join(" ");
      return { role: "tool", kind: "command", text: cmd.slice(0, 300) };
    }
    case "fileChange": {
      const paths = (item.changes ?? []).map((c: any) => c.path).join(", ");
      return { role: "tool", kind: "fileChange", text: paths.slice(0, 300) };
    }
    case "webSearch":
      return { role: "tool", kind: "webSearch", text: item.query ?? "" };
    default:
      return null;
  }
}

function normalizeThread(thread: any) {
  const messages: Message[] = [];
  for (const turn of thread.turns ?? []) {
    for (const item of turn.items ?? []) {
      const m = normalizeItem(item);
      if (m && m.text) messages.push(m);
    }
  }
  return {
    id: thread.id,
    title: (thread.name || thread.preview || "(sans titre)").trim(),
    cwd: thread.cwd ?? null,
    status: thread.status?.type ?? "notLoaded",
    messages,
  };
}

// ---------------------------------------------------------------------------
// WebSocket relay: notifications from app-server -> subscribed watch clients
// ---------------------------------------------------------------------------

const wss = new WebSocketServer({ noServer: true });
// threadId -> sockets
const subscribers = new Map<string, Set<WebSocket>>();
// Sockets subscribed to global activity events (notifications on the watch).
const globalSubs = new Set<WebSocket>();
// turnId -> threadId (to route notifications that only carry turnId/itemId)
const turnToThread = new Map<string, string>();

function broadcast(threadId: string, payload: unknown) {
  const subs = subscribers.get(threadId);
  if (!subs) return;
  const data = JSON.stringify(payload);
  for (const ws of subs) {
    if (ws.readyState === WebSocket.OPEN) ws.send(data);
  }
}

app.on("notification", (method: string, params: any) => {
  let threadId: string | undefined = params.threadId ?? params.thread?.id;
  if (!threadId && params.turnId) threadId = turnToThread.get(params.turnId);
  if (!threadId && params.turn?.id) threadId = turnToThread.get(params.turn.id);

  if (threadId) {
    if (method === "turn/started") runningThreads.add(threadId);
    if (method === "turn/completed") runningThreads.delete(threadId);
  }

  if (threadId) {
    broadcast(threadId, { method, params });
  } else if (subscribers.size === 1) {
    // POC: route un-attributed notifications (e.g. item deltas) to the only
    // active conversation.
    const [only] = subscribers.keys();
    broadcast(only, { method, params });
  }
});

// ---------------------------------------------------------------------------
// Global activity watcher: polls thread state and notifies global subscribers
// when a thread starts/stops working, regardless of where the turn came from
// (watch, Mac desktop app, CLI).
// ---------------------------------------------------------------------------

function broadcastGlobal(payload: unknown) {
  const data = JSON.stringify(payload);
  for (const ws of globalSubs) {
    if (ws.readyState === WebSocket.OPEN) ws.send(data);
  }
}

async function lastAgentMessage(threadId: string): Promise<string> {
  try {
    const { thread } = await app.request("thread/read", {
      threadId,
      includeTurns: true,
    });
    const messages = normalizeThread(thread).messages.filter(
      (m) => m.role === "assistant",
    );
    return messages[messages.length - 1]?.text ?? "";
  } catch {
    return "";
  }
}

let prevRunning: Map<string, string> | null = null;

setInterval(async () => {
  if (globalSubs.size === 0) {
    prevRunning = null;
    return;
  }
  try {
    const threads = await listAllThreads(1);
    const now = new Map(
      threads.filter((t) => t.running).map((t) => [t.id, t.title]),
    );
    if (prevRunning) {
      for (const [id, title] of now) {
        if (!prevRunning.has(id)) {
          broadcastGlobal({ method: "thread/active", params: { threadId: id, title } });
        }
      }
      for (const [id, title] of prevRunning) {
        if (!now.has(id)) {
          const text = await lastAgentMessage(id);
          broadcastGlobal({
            method: "thread/idle",
            params: { threadId: id, title, text: text.slice(0, 300) },
          });
        }
      }
    }
    prevRunning = now;
  } catch (e: any) {
    console.error("[bridge] activity watcher failed:", e.message);
  }
}, 10_000);

// ---------------------------------------------------------------------------
// Quota (rate limits) from the ChatGPT backend, using the codex CLI login
// ---------------------------------------------------------------------------

const AUTH_PATH = `${HOME}/.codex/auth.json`;
let quotaCache: { at: number; data: unknown } | null = null;

async function fetchQuota(): Promise<unknown> {
  if (quotaCache && Date.now() - quotaCache.at < 30_000) return quotaCache.data;
  const auth = JSON.parse(fs.readFileSync(AUTH_PATH, "utf-8"));
  const res = await fetch("https://chatgpt.com/backend-api/wham/usage", {
    headers: {
      Authorization: `Bearer ${auth.tokens.access_token}`,
      "ChatGPT-Account-Id": auth.tokens.account_id,
      "User-Agent": "codex-cli",
    },
  });
  if (!res.ok) throw new Error(`wham/usage HTTP ${res.status}`);
  const usage: any = await res.json();
  const window = (w: any) =>
    w
      ? {
          usedPercent: w.used_percent ?? 0,
          remainingPercent: Math.max(0, 100 - (w.used_percent ?? 0)),
          resetAt: w.reset_at ?? 0,
        }
      : null;
  const data = {
    planType: usage.plan_type ?? null,
    fiveHour: window(usage.rate_limit?.primary_window),
    weekly: window(usage.rate_limit?.secondary_window),
  };
  quotaCache = { at: Date.now(), data };
  return data;
}

// ---------------------------------------------------------------------------
// HTTP API
// ---------------------------------------------------------------------------

function json(res: http.ServerResponse, status: number, body: unknown) {
  const data = JSON.stringify(body);
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": Buffer.byteLength(data),
  });
  res.end(data);
}

async function readBody(req: http.IncomingMessage): Promise<any> {
  const chunks: Buffer[] = [];
  for await (const c of req) chunks.push(c as Buffer);
  const raw = Buffer.concat(chunks).toString("utf-8");
  return raw ? JSON.parse(raw) : {};
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url ?? "/", `http://${req.headers.host}`);
  const path = url.pathname;
  try {
    if (req.method === "GET" && path === "/health") {
      return json(res, 200, { ok: true });
    }

    if (req.method === "GET" && path === "/quota") {
      return json(res, 200, await fetchQuota());
    }

    if (req.method === "GET" && path === "/running") {
      const threads = await listAllThreads(3);
      const running = threads.filter((t) => t.running);
      return json(res, 200, {
        count: running.length,
        titles: running.slice(0, 3).map((t) => t.title),
      });
    }

    if (req.method === "GET" && path === "/projects") {
      const threads = await listAllThreads();
      const chats = threads.filter((t) => isChatCwd(t.cwd));
      const projectThreads = threads.filter((t) => !isChatCwd(t.cwd));

      const byCwd = new Map<string, ThreadMeta[]>();
      for (const t of projectThreads) {
        const key = t.cwd ?? "";
        if (!byCwd.has(key)) byCwd.set(key, []);
        byCwd.get(key)!.push(t);
      }
      const projects = [...byCwd.entries()]
        .map(([cwd, list]) => ({
          cwd: cwd || null,
          name: projectName(cwd || null),
          threadCount: list.length,
          lastActivity: Math.max(...list.map((t) => t.updatedAt)),
          running: list.some((t) => t.running),
        }))
        .sort((a, b) => b.lastActivity - a.lastActivity);

      if (chats.length > 0) {
        projects.unshift({
          cwd: CHATS_CWD,
          name: "Chats",
          threadCount: chats.length,
          lastActivity: Math.max(...chats.map((t) => t.updatedAt)),
          running: chats.some((t) => t.running),
        });
      }
      return json(res, 200, { projects });
    }

    if (req.method === "GET" && path === "/threads") {
      const cwd = url.searchParams.get("cwd");
      const limit = Number(url.searchParams.get("limit") ?? 0);
      // A small limit only needs the first page (already sorted by updated_at).
      const threads = await listAllThreads(limit > 0 && limit <= 100 ? 1 : 8);
      const filtered =
        cwd === CHATS_CWD
          ? threads.filter((t) => isChatCwd(t.cwd))
          : cwd !== null
            ? threads.filter((t) => (t.cwd ?? "") === cwd)
            : threads;
      filtered.sort((a, b) => b.updatedAt - a.updatedAt);
      return json(res, 200, {
        threads: limit > 0 ? filtered.slice(0, limit) : filtered,
      });
    }

    const threadMatch = path.match(/^\/threads\/([^/]+)(\/(reply|interrupt))?$/);
    if (threadMatch) {
      const threadId = decodeURIComponent(threadMatch[1]);
      const action = threadMatch[3];

      if (req.method === "GET" && !action) {
        const { thread } = await app.request("thread/read", {
          threadId,
          includeTurns: true,
        });
        return json(res, 200, normalizeThread(thread));
      }

      if (req.method === "POST" && action === "reply") {
        const body = await readBody(req);
        const text = String(body.text ?? "").trim();
        if (!text) return json(res, 400, { error: "text is required" });

        await app.request("thread/resume", { threadId });
        const { turn } = await app.request("turn/start", {
          threadId,
          input: [{ type: "text", text }],
        });
        turnToThread.set(turn.id, threadId);
        runningThreads.add(threadId);
        return json(res, 200, { turnId: turn.id, status: turn.status });
      }

      if (req.method === "POST" && action === "interrupt") {
        const body = await readBody(req);
        await app.request("turn/interrupt", { threadId, turnId: body.turnId });
        return json(res, 200, { ok: true });
      }
    }

    json(res, 404, { error: "not found" });
  } catch (e: any) {
    console.error(`[bridge] ${req.method} ${path} failed:`, e.message);
    json(res, 500, { error: e.message });
  }
});

server.on("upgrade", (req, socket, head) => {
  const url = new URL(req.url ?? "/", `http://${req.headers.host}`);
  if (url.pathname !== "/ws") {
    socket.destroy();
    return;
  }
  const threadId = url.searchParams.get("threadId");
  if (!threadId) {
    // Global subscription: thread activity events for notifications.
    wss.handleUpgrade(req, socket, head, (ws) => {
      globalSubs.add(ws);
      console.log(`[bridge] ws global subscriber (${globalSubs.size})`);
      ws.on("close", () => globalSubs.delete(ws));
    });
    return;
  }
  wss.handleUpgrade(req, socket, head, async (ws) => {
    if (!subscribers.has(threadId)) subscribers.set(threadId, new Set());
    subscribers.get(threadId)!.add(ws);
    console.log(`[bridge] ws subscribed to ${threadId}`);
    // Resume so the app-server connection receives this thread's events.
    try {
      await app.request("thread/resume", { threadId });
    } catch (e: any) {
      ws.send(JSON.stringify({ method: "bridge/error", params: { message: e.message } }));
    }
    ws.on("close", () => {
      const subs = subscribers.get(threadId);
      subs?.delete(ws);
      if (subs && subs.size === 0) subscribers.delete(threadId);
    });
  });
});

server.listen(PORT, HOST, () => {
  console.log(
    `[bridge] listening on http://${HOST}:${PORT} (auto-approve: ${AUTO_APPROVE ? "enabled" : "disabled"})`,
  );
});
