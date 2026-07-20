import { spawn, type ChildProcessWithoutNullStreams } from "node:child_process";
import { EventEmitter } from "node:events";
import readline from "node:readline";

type Pending = {
  resolve: (v: unknown) => void;
  reject: (e: Error) => void;
};

/**
 * Minimal JSON-RPC client over stdio for `codex app-server`.
 * Emits "notification" events: (method: string, params: any).
 */
export class AppServer extends EventEmitter {
  private proc: ChildProcessWithoutNullStreams;
  private nextId = 1;
  private pending = new Map<number, Pending>();
  private ready: Promise<void>;

  constructor(
    codexBin = "codex",
    private readonly autoApprove = false,
  ) {
    super();
    this.proc = spawn(codexBin, ["app-server"], {
      stdio: ["pipe", "pipe", "pipe"],
    });

    this.proc.stderr.on("data", (d: Buffer) => {
      process.stderr.write(`[app-server] ${d}`);
    });
    this.proc.on("exit", (code) => {
      const err = new Error(`codex app-server exited with code ${code}`);
      for (const p of this.pending.values()) p.reject(err);
      this.pending.clear();
      this.emit("exit", code);
    });

    const rl = readline.createInterface({ input: this.proc.stdout });
    rl.on("line", (line) => {
      if (!line.trim()) return;
      let msg: any;
      try {
        msg = JSON.parse(line);
      } catch {
        console.error("[bridge] unparseable line from app-server:", line.slice(0, 200));
        return;
      }
      this.handleMessage(msg);
    });

    this.ready = this.initialize();
  }

  private handleMessage(msg: any) {
    // Response to one of our requests
    if (msg.id !== undefined && msg.method === undefined) {
      const p = this.pending.get(msg.id);
      if (!p) return;
      this.pending.delete(msg.id);
      if (msg.error) {
        p.reject(new Error(msg.error.message ?? JSON.stringify(msg.error)));
      } else {
        p.resolve(msg.result);
      }
      return;
    }
    // Server-initiated request (approvals, tool calls...)
    if (msg.id !== undefined && msg.method !== undefined) {
      this.handleServerRequest(msg);
      return;
    }
    // Notification
    if (msg.method !== undefined) {
      this.emit("notification", msg.method, msg.params ?? {});
    }
  }

  /**
   * Answer server requests deterministically. Dangerous approvals are denied
   * unless the bridge was explicitly started in trusted-LAN demo mode.
   */
  private handleServerRequest(msg: any) {
    const { id, method } = msg;
    let result: unknown = {};
    if (
      method === "item/commandExecution/requestApproval" ||
      method === "item/fileChange/requestApproval"
    ) {
      result = { decision: this.autoApprove ? "accept" : "decline" };
    } else if (method === "item/permissions/requestApproval") {
      result = {
        permissions: this.autoApprove ? (msg.params?.permissions ?? {}) : {},
      };
    } else if (method === "mcpServer/elicitation/request") {
      result = { action: "decline", content: null };
    } else if (method === "tool/requestUserInput" || method === "item/tool/requestUserInput") {
      result = { answers: [] };
    }
    console.log(`[bridge] answering server request ${method}`);
    this.send({ id, result });
    this.emit("serverRequest", method, msg.params ?? {});
  }

  private send(obj: unknown) {
    this.proc.stdin.write(JSON.stringify(obj) + "\n");
  }

  private async initialize() {
    const result = await this.rawRequest("initialize", {
      clientInfo: {
        name: "smartcodex_watch_bridge",
        title: "SmartCodex Watch Bridge",
        version: "0.1.0",
      },
    });
    this.send({ method: "initialized" });
    console.log("[bridge] app-server initialized:", JSON.stringify(result).slice(0, 200));
  }

  private rawRequest(method: string, params?: unknown): Promise<unknown> {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.send({ method, id, params });
    });
  }

  async request(method: string, params?: unknown): Promise<any> {
    await this.ready;
    return this.rawRequest(method, params);
  }
}
