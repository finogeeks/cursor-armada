import { describe, expect, test } from "bun:test";
import { evaluateInWorkbench, isWorkbenchUrl, pickWorkbenchPage, raiseWorkbenchPage, stampWorkbenchByToken, workbenchEvalAvailable } from "../src/workbenchEval";

const WORKBENCH = "vscode-file://vscode-app/out/vs/code/electron-sandbox/workbench/workbench.html";

function page(opts: {
  title?: string;
  stamp?: string;
  token?: string;
  vscodeWindowId?: string;
  url?: string;
  onFocus?: () => void;
  writes?: string[];
}) {
  return {
    getURL: () => opts.url ?? WORKBENCH,
    executeJavaScript: async (source: string) => {
      if (source.includes("indexOf") && source.includes("HIT")) {
        const token = opts.token ?? "";
        return token && source.includes(JSON.stringify(token)) ? "HIT" : "MISS";
      }
      if (source.includes("setAttribute") && source.includes("data-armada-window-id")) {
        const m = source.match(/setAttribute\("data-armada-window-id", "([^"]+)"\)/);
        if (m && opts.writes) opts.writes.push(m[1]!);
        return "OK";
      }
      if (source.includes("data-armada-window-id")) return opts.stamp ?? "";
      if (source.includes("document.title")) return opts.title ?? "";
      if (source.includes("vscodeWindowId")) return opts.vscodeWindowId ?? "";
      return "";
    },
    focus: () => { opts.onFocus?.(); },
  };
}

describe("workbench eval", () => {
  test("a workbench page url is recognized", () => {
    expect(isWorkbenchUrl(WORKBENCH)).toBe(true);
    expect(isWorkbenchUrl("https://example.com")).toBe(false);
  });

  test("without a workbench page handle the ask page is unreachable", async () => {
    expect(workbenchEvalAvailable()).toBe(false);
    await expect(evaluateInWorkbench("1+1")).rejects.toThrow("ASK_PAGE_UNREACHABLE");
  });

  test("raises the matching workbench window by stamp, not vscodeWindowId", async () => {
    const shown: string[] = [];
    const pages = [
      page({ url: "https://example.com", vscodeWindowId: "2", stamp: "other", title: "other - Cursor" }),
      page({
        vscodeWindowId: "1",
        stamp: "sess-finclip",
        title: "README.md - finclip - Cursor",
        onFocus: () => { shown.push("page"); },
      }),
    ];
    const ok = await raiseWorkbenchPage(pages, { windowId: "sess-finclip", workspaceFolder: "finclip" }, (candidate) => ({
      show: () => { shown.push(`show:${candidate === pages[1] ? "target" : "other"}`); },
      focus: () => { shown.push("focus"); },
      isMinimized: () => true,
      restore: () => { shown.push("restore"); },
      getTitle: () => "README.md - finclip - Cursor",
    }));
    expect(ok).toBe(true);
    expect(shown).toEqual(["restore", "show:target", "focus"]);
  });

  test("does not treat vscodeWindowId as sessionId when two Cursor windows are open", async () => {
    const pages = [
      page({ vscodeWindowId: "sess-finclip", title: "index.ts - chatkit-middleware - Cursor" }),
      page({ vscodeWindowId: "2", title: "README.md - finclip - Cursor" }),
    ];
    // 07:48 failure: sessionId is a UUID, vscodeWindowId is a number. Matching them picks nobody, then keys hit the other window.
    const pickedById = await pickWorkbenchPage(pages, { windowId: "sess-finclip" });
    expect(pickedById).toBeNull();
    const picked = await pickWorkbenchPage(pages, { windowId: "sess-finclip", workspaceFolder: "finclip" }, (candidate) => ({
      show() {},
      focus() {},
      getTitle: () => candidate === pages[1] ? "README.md - finclip - Cursor" : "index.ts - chatkit-middleware - Cursor",
    }));
    expect(picked).toBe(pages[1]);
  });

  test("title match does not use contains, so finclip is not confused with finclip-genui", async () => {
    const pages = [
      page({ title: "src - finclip-genui - Cursor" }),
      page({ title: "README.md - finclip - Cursor" }),
    ];
    const picked = await pickWorkbenchPage(pages, { workspaceFolder: "finclip" }, (candidate) => ({
      show() {},
      focus() {},
      getTitle: () => candidate === pages[1] ? "README.md - finclip - Cursor" : "src - finclip-genui - Cursor",
    }));
    expect(picked).toBe(pages[1]);
  });

  test("falls back to page.focus when BrowserWindow is missing", async () => {
    const shown: string[] = [];
    const ok = await raiseWorkbenchPage([page({
      title: "finclip (Workspace)",
      onFocus: () => { shown.push("page"); },
    })], { workspaceFolder: "finclip" });
    expect(ok).toBe(true);
    expect(shown).toEqual(["page"]);
  });

  test("returns false when no workbench page is present", async () => {
    expect(await raiseWorkbenchPage([], { windowId: "win-1" })).toBe(false);
  });

  test("returns false when two windows are open and neither title nor stamp matches", async () => {
    const pages = [
      page({ vscodeWindowId: "1", title: "index.ts - chatkit-middleware - Cursor" }),
      page({ vscodeWindowId: "2", title: "main.ts - finsafe - Cursor" }),
    ];
    expect(await raiseWorkbenchPage(pages, { windowId: "sess-finclip", workspaceFolder: "finclip" }, (candidate) => ({
      show() {},
      focus() {},
      getTitle: () => candidate === pages[0] ? "index.ts - chatkit-middleware - Cursor" : "main.ts - finsafe - Cursor",
    }))).toBe(false);
  });

  test("picks the stamped window even when every title is empty, as when the screen is locked", async () => {
    const pages = [
      page({ stamp: "sess-finclip", title: "" }),
      page({ stamp: "sess-chatkit", title: "" }),
    ];
    const picked = await pickWorkbenchPage(pages, { windowId: "sess-chatkit", workspaceFolder: "chatkit-middleware" });
    expect(picked).toBe(pages[1]);
  });

  test("does not guess when two workbench pages have empty titles and no stamp", async () => {
    const pages = [
      page({ title: "" }),
      page({ title: "" }),
    ];
    expect(await pickWorkbenchPage(pages, { windowId: "sess-chatkit", workspaceFolder: "chatkit-middleware" })).toBeNull();
  });


  test("stampWorkbenchByToken writes the unique token page and no other page", async () => {
    const writesA: string[] = [];
    const writesB: string[] = [];
    const pages = [
      page({ title: "", token: "armada-win:other", writes: writesA }),
      page({ title: "", token: "armada-win:sess-chatkit", writes: writesB }),
    ];
    expect(await stampWorkbenchByToken(pages, "sess-chatkit", "armada-win:sess-chatkit")).toBe(true);
    expect(writesA).toEqual([]);
    expect(writesB).toEqual(["sess-chatkit"]);
  });

  test("stampWorkbenchByToken does not guess when the token hits two pages or none", async () => {
    const writes: string[] = [];
    const two = [
      page({ title: "", token: "armada-win:sess-chatkit", writes }),
      page({ title: "", token: "armada-win:sess-chatkit", writes }),
    ];
    expect(await stampWorkbenchByToken(two, "sess-chatkit", "armada-win:sess-chatkit")).toBe(false);
    expect(writes).toEqual([]);
    const none = [page({ title: "", writes }), page({ title: "", writes })];
    expect(await stampWorkbenchByToken(none, "sess-chatkit", "armada-win:sess-chatkit")).toBe(false);
    expect(writes).toEqual([]);
  });

});
