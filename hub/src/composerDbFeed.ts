import { Database } from "bun:sqlite";
import { existsSync } from "fs";
import { homedir, hostname } from "os";
import { join } from "path";
import { parseAttachmentIds } from "./blobs";
import { listAdoptCandidates } from "./composerAdopt";
import {
  composerBindAnchor, composerFeedWatches, cursorFromEmitted, HEADER_CREATED_SKEW_MS, matchComposer, pickLocalMachineId, planComposerTick,
  readComposerHead, readComposerView, readHeaderCandidates, seedCursor,
  type ComposerCursor, type ComposerView,
} from "./composerDb";
import { ingestEvent } from "./ingest";
import type { Registry } from "./registry";
import type { RunService } from "./runs";
import type { SseHub } from "./sse";

function cursorDbPath(): string | null {
  const home = homedir();
  if (process.platform === "darwin") {
    return join(home, "Library", "Application Support", "Cursor", "User", "globalStorage", "state.vscdb");
  }
  if (process.platform === "win32") {
    return join(home, "AppData", "Roaming", "Cursor", "User", "globalStorage", "state.vscdb");
  }
  return null;
}

type RunLite = {
  id: string;
  workspace_root: string;
  prompt: string;
  status: string;
  conversation_id: string | null;
  created_at: number;
  started_at: number | null;
  attachments: string | null;
  end_reason: string | null;
  live_generation_id: string | null;
};

type FeedDb = {
  query(sql: string): { all(...args: unknown[]): unknown[]; get(...args: unknown[]): unknown };
};

/** feed 编排：扫候选人 → 落库 → 并进本拍盯梢。 */
function adoptCursorComposers(
  opts: { hub: FeedDb; runs: RunService; registry: Registry },
  localId: string,
  cursorDb: FeedDb,
  runs: RunLite[],
): RunLite[] {
  const machine = opts.registry.getMachine(localId);
  const openWorkspaces = machine ? (JSON.parse(machine.open_workspaces || "[]") as string[]) : [];
  const boundCids = new Set(
    (opts.hub.query(
      `SELECT conversation_id AS cid FROM runs
       WHERE machine_id=?1 AND archived_at IS NULL AND conversation_id IS NOT NULL`,
    ).all(localId) as { cid: string }[]).map((r) => r.cid),
  );
  const pendingWorkspaces = runs
    .filter((r) => !r.conversation_id && (
      r.status === "dispatched" || r.status === "binding" || r.end_reason === "BIND_TIMEOUT"
    ))
    .map((r) => r.workspace_root);

  const next = [...runs];
  for (const c of listAdoptCandidates(cursorDb, { openWorkspaces, boundCids, pendingWorkspaces })) {
    const adopted = opts.runs.adoptFromCursorComposer({
      machineId: localId,
      workspaceRoot: c.workspaceRoot,
      conversationId: c.conversationId,
      prompt: c.prompt,
      generationId: c.generationId,
    });
    if ("error" in adopted) {
      console.warn(`composer-db adopt skip ${c.conversationId} ${adopted.error}`);
      continue;
    }
    const run = adopted.run as RunLite;
    console.log(`composer-db adopt ${run.id} ${c.conversationId}`);
    boundCids.add(c.conversationId);
    if (!next.some((r) => r.id === run.id)) {
      next.push({
        id: run.id,
        workspace_root: run.workspace_root,
        prompt: run.prompt,
        status: run.status,
        conversation_id: run.conversation_id,
        created_at: run.created_at,
        started_at: run.started_at,
        attachments: run.attachments ?? "[]",
        end_reason: run.end_reason,
        live_generation_id: run.live_generation_id,
      });
    }
  }
  return next;
}

export function startComposerFeed(opts: {
  hub: Database;
  runs: RunService;
  sse: SseHub;
  registry: Registry;
  intervalMs?: number;
  cursorPath?: string | null;
}): { stop(): void } {
  const cursors = new Map<string, ComposerCursor>();
  let cursor: Database | null = null;
  let seq = Date.now() * 1000;
  const nextSeq = () => ++seq;

  const open = (): Database | null => {
    if (cursor) return cursor;
    const path = opts.cursorPath === undefined ? cursorDbPath() : opts.cursorPath;
    if (!path || !existsSync(path)) return null;
    try {
      cursor = new Database(path, { readonly: true });
      return cursor;
    } catch {
      return null;
    }
  };

  const tick = () => {
    try {
      tickBody();
    } catch (err) {
      console.error("composer-db tick", err);
      try { cursor?.close(); } catch { /* retry next tick */ }
      cursor = null;
    }
  };

  const tickBody = () => {
    const localId = pickLocalMachineId(
      opts.registry.listMachines(),
      hostname(),
      (id) => opts.registry.isMachineConnected(id),
    );
    if (!localId) {
      cursors.clear();
      return;
    }
    let runs = (opts.hub.query(
      `SELECT id, workspace_root, prompt, status, conversation_id, created_at, started_at, attachments, end_reason, live_generation_id
       FROM runs
       WHERE machine_id=?1 AND archived_at IS NULL
         AND status IN ('dispatched','binding','running','completed','error','aborted','cancelled','unknown')`,
    ).all(localId) as RunLite[]).filter((r) => composerFeedWatches(r));
    const active = new Set(runs.map((r) => r.id));
    for (const id of cursors.keys()) if (!active.has(id)) cursors.delete(id);
    const db = open();
    if (!db) return;

    const pending = runs.filter((r) => !r.conversation_id && (
      r.status === "dispatched" || r.status === "binding" || r.end_reason === "BIND_TIMEOUT"
    ));
    if (pending.length) {
      const since = Math.min(...pending.map((r) => composerBindAnchor(r))) - HEADER_CREATED_SKEW_MS;
      const headers = readHeaderCandidates(db, since);
      const bound = new Set(runs.map((r) => r.conversation_id).filter((x): x is string => !!x));
      for (const run of pending) {
        const cid = matchComposer(headers, {
          prompt: run.prompt,
          workspaceRoot: run.workspace_root,
          createdAt: composerBindAnchor(run),
          attachmentCount: parseAttachmentIds(run.attachments).length,
        }, bound);
        if (!cid) continue;
        bound.add(cid);
        opts.runs.onRunBound(localId, { runId: run.id, conversationId: cid, promptMatch: true });
        console.log(`composer-db bind ${run.id} ${cid}`);
        run.conversation_id = cid;
        run.status = "running";
      }
    }

    runs = adoptCursorComposers(opts, localId, db, runs);
    if (!runs.length) return;

    for (const run of runs) {
      const cid = run.conversation_id;
      if (!cid) continue;
      const head = readComposerHead(db, cid);
      if (!head) continue;
      let cur = cursors.get(run.id);
      if (!cur) {
        const dbEvents = opts.hub.query(
          `SELECT source, hook_event_name AS hook, payload FROM run_events
           WHERE run_id=?1 AND (
             source IN ('db','subagent-transcript')
             OR (source='hook' AND hook_event_name='beforeSubmitPrompt')
           ) ORDER BY seq`,
        ).all(run.id) as { source: string; hook: string | null; payload: string }[];
        if (dbEvents.length) {
          cur = cursorFromEmitted(dbEvents.map((e) => ({
            source: e.source,
            hook: e.hook,
            payload: JSON.parse(e.payload) as Record<string, unknown>,
          })));
        }
      }
      const openChild = !!cur && Object.values(cur.children).some((c) => !c.closed);
      if (cur && !head.generationId && cur.stopped && !openChild && cur.idleKey === head.idleKey) continue;
      const snap = readComposerView(db, cid);
      if (!snap) continue;
      const children: ComposerView[] = [];
      for (const id of snap.subagentIds) {
        const child = readComposerView(db, id);
        if (child) children.push(child);
      }
      if (!cur) {
        const n = opts.hub.query("SELECT COUNT(*) AS n FROM run_events WHERE run_id=?1").get(run.id) as { n: number };
        cur = seedCursor(snap, children, n.n);
      }
      const planned = planComposerTick(snap, children, cur, run.live_generation_id);
      planned.cursor.idleKey = !head.generationId && planned.cursor.stopped ? head.idleKey : "";
      cursors.set(run.id, planned.cursor);
      for (const ev of planned.events) {
        if (ev.hook === "stop") console.log(`composer-db stop ${run.id} ${String(ev.payload.status)}`);
        ingestEvent(opts.hub, opts.runs, opts.sse, localId, {
          type: "run.event",
          runId: run.id,
          source: ev.source,
          hookEventName: ev.hook,
          conversationId: ev.conversationId,
          payload: ev.payload,
          ts: Date.now(),
          seq: nextSeq(),
        });
      }
    }
  };

  const timer = setInterval(tick, opts.intervalMs ?? 1000);
  return {
    stop() {
      clearInterval(timer);
      try { cursor?.close(); } catch { /* already closed */ }
      cursor = null;
    },
  };
}
