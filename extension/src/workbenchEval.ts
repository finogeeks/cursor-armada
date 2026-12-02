import { createRequire } from "module";
import { titleMatchesWorkspace } from "./cdpPage";

// 与 cdpInject.WINDOW_STAMP_READ_EXPRESSION 相同，避免把整份 CDP 注入拉进选窗。
const WINDOW_STAMP_READ_EXPRESSION = 'document.documentElement.getAttribute("data-armada-window-id")';
function windowStampWriteExpression(windowId: string): string {
  return `document.documentElement.setAttribute("data-armada-window-id", ${JSON.stringify(windowId)})`;
}

type Page = {
  getURL(): string;
  executeJavaScript(code: string, userGesture?: boolean): Promise<unknown>;
};

type ElectronLike = {
  webContents?: {
    getAllWebContents(): Page[];
  };
};

export type WorkbenchTarget = {
  /** vscode.env.sessionId。只对 data-armada-window-id 印章，不对 vscodeWindowId。 */
  windowId?: string;
  /** 工作区文件夹名，用官方窗口标题切段匹配。 */
  workspaceFolder?: string;
};

export function isWorkbenchUrl(url: string): boolean {
  return url.includes("workbench.html") || url.includes("/workbench/workbench");
}

function normalizeTarget(target?: string | WorkbenchTarget): WorkbenchTarget {
  if (typeof target === "string") return { windowId: target };
  return target ?? {};
}

function loadElectron(): ElectronLike | null {
  try {
    const req = createRequire(__filename);
    const loaded = req("electron") as ElectronLike | string;
    if (!loaded || typeof loaded === "string") return null;
    return loaded;
  } catch {
    return null;
  }
}

async function readStamp(page: Page): Promise<string> {
  try {
    const value = await page.executeJavaScript(WINDOW_STAMP_READ_EXPRESSION, true);
    return typeof value === "string" ? value : "";
  } catch {
    return "";
  }
}

async function readTitle(
  page: WorkbenchPage,
  fromWebContents?: (page: WorkbenchPage) => FocusableWindow | null | undefined,
): Promise<string> {
  const win = fromWebContents?.(page);
  try {
    const titled = win?.getTitle?.();
    if (titled) return titled;
  } catch { /* 再读 document.title */ }
  try {
    const value = await page.executeJavaScript("document.title", true);
    return typeof value === "string" ? value : "";
  } catch {
    return "";
  }
}

/**
 * 多窗口时不能拿 vscodeWindowId 去对 sessionId：前者是数字窗号，后者是 UUID，永远对不上，
 * 选窗失败后按键会打进刚刚在前台的另一扇 Cursor 窗。
 * 先看本窗写过的 data-armada-window-id，再按工作区标题切段精确匹配。
 * 同一扇 BrowserWindow 上盖了相同印章的多页不算歧义；只有一扇工作台页时即使没章、标题为空也用它。
 */
export async function pickWorkbenchPage(
  pages: WorkbenchPage[],
  target?: string | WorkbenchTarget,
  fromWebContents?: (page: WorkbenchPage) => FocusableWindow | null | undefined,
): Promise<WorkbenchPage | null> {
  if (pages.length === 0) return null;
  const opts = normalizeTarget(target);
  const windowId = opts.windowId?.trim() ?? "";
  const folder = opts.workspaceFolder?.trim() ?? "";

  if (windowId) {
    const stamped: WorkbenchPage[] = [];
    for (const page of pages) {
      if ((await readStamp(page)) === windowId) stamped.push(page);
    }
    if (stamped.length === 1) return stamped[0] ?? null;
    if (stamped.length > 1) {
      const same = uniqueWindowGroup(stamped, fromWebContents);
      if (same) return preferredPage(same, fromWebContents);
      return null;
    }
  }

  if (folder) {
    const hits: WorkbenchPage[] = [];
    for (const page of pages) {
      if (titleMatchesWorkspace(await readTitle(page, fromWebContents), folder)) hits.push(page);
    }
    if (hits.length === 1) return hits[0] ?? null;
    if (hits.length > 1) return null;
  }

  if (pages.length === 1) return pages[0] ?? null;
  return null;
}

function uniqueWindowGroup(
  pages: WorkbenchPage[],
  fromWebContents?: (page: WorkbenchPage) => FocusableWindow | null | undefined,
): WorkbenchPage[] | null {
  if (!fromWebContents) return pages;
  const groups: { win: FocusableWindow; pages: WorkbenchPage[] }[] = [];
  const orphans: WorkbenchPage[] = [];
  for (const page of pages) {
    const win = fromWebContents(page) ?? null;
    if (!win) {
      orphans.push(page);
      continue;
    }
    const existing = groups.find((group) => sameFocusableWindow(group.win, win));
    if (existing) existing.pages.push(page);
    else groups.push({ win, pages: [page] });
  }
  if (orphans.length > 0 && groups.length > 0) return null;
  if (groups.length > 1) return null;
  if (groups.length === 1) return groups[0]?.pages ?? null;
  return orphans.length > 0 ? orphans : null;
}

function preferredPage(
  pages: WorkbenchPage[],
  fromWebContents?: (page: WorkbenchPage) => FocusableWindow | null | undefined,
): WorkbenchPage | null {
  if (pages.length === 0) return null;
  for (const page of pages) {
    const win = fromWebContents?.(page);
    if (win?.mainWebContents === page) return page;
  }
  return pages[0] ?? null;
}

export function workbenchEvalAvailable(): boolean {
  const electron = loadElectron();
  const pages = electron?.webContents?.getAllWebContents?.() ?? [];
  return pages.some((page) => {
    try { return isWorkbenchUrl(page.getURL()); } catch { return false; }
  });
}

type ElectronFocus = ElectronLike & {
  BrowserWindow?: {
    fromWebContents?: (page: Page) => (FocusableWindow & { webContents?: Page }) | null;
  };
};

function fromElectronWindow(page: WorkbenchPage): FocusableWindow | null {
  const electron = loadElectron() as ElectronFocus | null;
  try {
    const win = electron?.BrowserWindow?.fromWebContents?.(page) ?? null;
    if (!win) return null;
    const nativeId = (win as { id?: unknown }).id;
    return {
      show: () => { win.show(); },
      focus: () => { win.focus(); },
      restore: () => { win.restore?.(); },
      isMinimized: () => win.isMinimized?.() ?? false,
      getTitle: () => win.getTitle?.() ?? "",
      mainWebContents: win.webContents,
      windowKey: typeof nativeId === "number" || typeof nativeId === "string" ? nativeId : undefined,
    };
  } catch {
    return null;
  }
}

function allWorkbenchPages(): WorkbenchPage[] {
  const electron = loadElectron();
  return (electron?.webContents?.getAllWebContents?.() ?? []).filter((page) => {
    try { return isWorkbenchUrl(page.getURL()); } catch { return false; }
  }) as WorkbenchPage[];
}

function allPages(): WorkbenchPage[] {
  const electron = loadElectron();
  return (electron?.webContents?.getAllWebContents?.() ?? []) as WorkbenchPage[];
}

/**
 * 在本窗口的工作台页面里执行表达式。扩展宿主没有 DOM，借 Electron 的页面句柄。
 * 没有页面句柄时失败，调用方不得改走调试口。
 */
export async function evaluateInWorkbench(source: string, target?: string | WorkbenchTarget): Promise<string> {
  const pages = allWorkbenchPages();
  const page = await pickWorkbenchPage(pages, target, fromElectronWindow);
  if (!page) throw new Error("ASK_PAGE_UNREACHABLE");
  const value = await page.executeJavaScript(source, true);
  return typeof value === "string" ? value : JSON.stringify(value ?? null);
}

export type FocusableWindow = {
  show: () => void;
  focus: () => void;
  restore?: () => void;
  isMinimized?: () => boolean;
  getTitle?: () => string;
  /** 这一扇 BrowserWindow 的主 webContents，用来在同窗多页里选主工作台。 */
  mainWebContents?: unknown;
  /**
   * 稳定的窗口身份。生产里 fromElectronWindow 每次返回新包装对象，
   * 比较窗口时必须用这个或 mainWebContents，不能用包装对象的引用相等。
   */
  windowKey?: string | number;
};

/** 同一扇 BrowserWindow 的两次包装是否指向同一窗。 */
export function sameFocusableWindow(a: FocusableWindow | null | undefined, b: FocusableWindow | null | undefined): boolean {
  if (!a || !b) return false;
  if (a === b) return true;
  if (a.windowKey != null && b.windowKey != null && a.windowKey === b.windowKey) return true;
  if (a.mainWebContents != null && b.mainWebContents != null && a.mainWebContents === b.mainWebContents) return true;
  return false;
}

export type WorkbenchPage = Page & {
  focus?: () => void;
};

/**
 * 把目标工作区那一扇工作台提到前台。多窗口时不能只 activate「Cursor」应用，否则 Cmd-V / 回车会打进另一扇窗。
 */
export async function raiseWorkbenchPage(
  pages: WorkbenchPage[],
  target: string | WorkbenchTarget | undefined,
  fromWebContents?: (page: WorkbenchPage) => FocusableWindow | null | undefined,
): Promise<boolean> {
  const workbench = pages.filter((page) => {
    try { return isWorkbenchUrl(page.getURL()); } catch { return false; }
  });
  const page = await pickWorkbenchPage(workbench, target, fromWebContents);
  if (!page) return false;
  const win = fromWebContents?.(page);
  if (win) {
    try {
      if (win.isMinimized?.()) win.restore?.();
      win.show();
      win.focus();
      return true;
    } catch {
      return false;
    }
  }
  if (typeof page.focus === "function") {
    try {
      page.focus();
      return true;
    } catch {
      return false;
    }
  }
  return false;
}

/** 聚焦本扩展所在的 Cursor 窗口。失败时返回 false，调用方再走后备路径。 */
export async function focusWorkbenchWindow(windowId?: string, workspaceFolder?: string): Promise<boolean> {
  const electron = loadElectron() as ElectronFocus | null;
  const pages = (electron?.webContents?.getAllWebContents?.() ?? []) as WorkbenchPage[];
  return raiseWorkbenchPage(pages, { windowId, workspaceFolder }, fromElectronWindow);
}

type DebuggablePage = WorkbenchPage & {
  debugger?: {
    isAttached: () => boolean;
    attach: (protocolVersion?: string) => void;
    detach: () => void;
    sendCommand: (method: string, params?: Record<string, unknown>) => Promise<unknown>;
  };
};

async function pickTargetPage(target?: string | WorkbenchTarget): Promise<DebuggablePage | null> {
  const pages = allWorkbenchPages();
  return (await pickWorkbenchPage(pages, target, fromElectronWindow)) as DebuggablePage | null;
}

/**
 * 在已经选中的工作台页上用 Electron 自带的 debugger 写入文本。
 * 这不是远程调试口 9222，也不会去开那个口。
 */
export async function insertTextInWorkbench(text: string, target?: string | WorkbenchTarget): Promise<void> {
  const page = await pickTargetPage(target);
  if (!page) throw new Error("ASK_PAGE_UNREACHABLE");
  const dbg = page.debugger;
  if (!dbg) throw new Error("WORKBENCH_DEBUGGER_UNAVAILABLE");
  const wasAttached = dbg.isAttached();
  if (!wasAttached) dbg.attach("1.3");
  try {
    await dbg.sendCommand("Input.insertText", { text });
  } finally {
    if (!wasAttached) {
      try { dbg.detach(); } catch { /* already gone */ }
    }
  }
}

/** 在选中的工作台页里派系统修饰键的粘贴（Cmd/Ctrl+V），同样不经过 9222。 */
export async function pasteInWorkbench(target?: string | WorkbenchTarget): Promise<void> {
  const page = await pickTargetPage(target);
  if (!page) throw new Error("ASK_PAGE_UNREACHABLE");
  const dbg = page.debugger;
  if (!dbg) throw new Error("WORKBENCH_DEBUGGER_UNAVAILABLE");
  const wasAttached = dbg.isAttached();
  if (!wasAttached) dbg.attach("1.3");
  const meta = process.platform === "darwin" ? 4 : 2; // CDP Input.Modifier: Meta=4, Control=2
  try {
    const ev = { modifiers: meta, key: "v", code: "KeyV", windowsVirtualKeyCode: 86, nativeVirtualKeyCode: 86, unmodifiedText: "v", text: "v" };
    await dbg.sendCommand("Input.dispatchKeyEvent", { type: "keyDown", ...ev });
    await dbg.sendCommand("Input.dispatchKeyEvent", { type: "keyUp", ...ev });
  } finally {
    if (!wasAttached) {
      try { dbg.detach(); } catch { /* already gone */ }
    }
  }
}

/**
 * 用本窗独有的可见标记（例如状态栏 token）认出工作台页，再写上 data-armada-window-id。
 * 锁屏后标题常为空，多窗必须靠这枚章才能选中正确的页；认不出唯一匹配就失败，绝不猜。
 */
export async function stampWorkbenchByToken(
  pages: WorkbenchPage[],
  windowId: string,
  token: string,
): Promise<boolean> {
  const id = windowId.trim();
  const mark = token.trim();
  if (!id || !mark) return false;
  const workbench = pages.filter((page) => {
    try { return isWorkbenchUrl(page.getURL()); } catch { return false; }
  });
  const expr = `(function () { return document.body && String(document.body.innerText || "").indexOf(${JSON.stringify(mark)}) >= 0 ? "HIT" : "MISS"; })()`;
  const hits: WorkbenchPage[] = [];
  for (const page of workbench) {
    try {
      const value = await page.executeJavaScript(expr, true);
      if (value === "HIT") hits.push(page);
    } catch {
      /* skip pages that cannot evaluate */
    }
  }
  if (hits.length !== 1) return false;
  await hits[0]!.executeJavaScript(windowStampWriteExpression(id), true);
  return true;
}

/** 在本扩展创建的短命 webview 里找唯一标记，用来认出「这一扇」BrowserWindow。 */
export async function findPageWithMarker(pages: WorkbenchPage[], marker: string): Promise<WorkbenchPage | null> {
  const mark = marker.trim();
  if (!mark) return null;
  const expr = `(function () {
    var attr = document.documentElement && document.documentElement.getAttribute("data-armada-claim");
    if (!attr && document.body) attr = document.body.getAttribute("data-armada-claim");
    if (attr === ${JSON.stringify(mark)}) return "HIT";
    return document.body && String(document.body.innerText || "").indexOf(${JSON.stringify(mark)}) >= 0 ? "HIT" : "MISS";
  })()`;
  const hits: WorkbenchPage[] = [];
  for (const page of pages) {
    try {
      const value = await page.executeJavaScript(expr, true);
      if (value === "HIT") hits.push(page);
    } catch {
      /* skip pages that cannot evaluate */
    }
  }
  return hits.length === 1 ? hits[0] ?? null : null;
}

/**
 * 按短命 webview 所在的 BrowserWindow，给同一扇窗里所有工作台页盖上本窗 sessionId。
 * 不读状态栏、不猜标题；认不出所属窗或没有工作台页就失败。
 */
export async function stampWorkbenchByOwnerWindow(
  pages: WorkbenchPage[],
  windowId: string,
  owner: WorkbenchPage,
  fromWebContents: (page: WorkbenchPage) => FocusableWindow | null | undefined,
): Promise<boolean> {
  const id = windowId.trim();
  if (!id) return false;
  const ownerWin = fromWebContents(owner) ?? null;
  if (!ownerWin) return false;
  const workbench = pages.filter((page) => {
    try { return isWorkbenchUrl(page.getURL()); } catch { return false; }
  });
  const same = workbench.filter((page) => sameFocusableWindow(fromWebContents(page), ownerWin));
  if (same.length === 0) return false;
  for (const page of same) {
    await page.executeJavaScript(windowStampWriteExpression(id), true);
  }
  return true;
}

/** 启动或提交前给本窗工作台盖章。已经能按章（或仅一页）认出就跳过。多窗不再靠状态栏 innerText。 */
export async function ensureWorkbenchStamp(windowId: string, _token?: string): Promise<boolean> {
  const pages = allWorkbenchPages();
  if (pages.length === 0) return false;
  const already = await pickWorkbenchPage(pages, { windowId }, fromElectronWindow);
  if (already) return true;
  if (pages.length === 1) {
    try {
      await pages[0]!.executeJavaScript(windowStampWriteExpression(windowId), true);
      return true;
    } catch {
      return false;
    }
  }
  return false;
}

/**
 * 在本窗放一个只属于这一扇窗的短命 webview，用它的 BrowserWindow 给工作台盖章。
 * 激活时和每次进程内提交前都可以再跑，reload 丢章后能补盖。
 */
export async function claimWorkbenchForThisWindow(
  windowId: string,
  deps: {
    revealMarker: (marker: string) => Promise<{ dispose: () => void }>;
    sleep: (ms: number) => Promise<void>;
  },
): Promise<boolean> {
  const id = windowId.trim();
  if (!id) return false;
  if (await ensureWorkbenchStamp(id)) return true;
  const marker = `armada-claim-marker:${id}:${Date.now().toString(36)}`;
  const handle = await deps.revealMarker(marker);
  try {
    for (const delay of [50, 200, 800]) {
      await deps.sleep(delay);
      if (await ensureWorkbenchStamp(id)) return true;
      const owner = await findPageWithMarker(allPages(), marker);
      if (!owner) continue;
      if (await stampWorkbenchByOwnerWindow(allWorkbenchPages(), id, owner, fromElectronWindow)) return true;
    }
    return false;
  } finally {
    try { handle.dispose(); } catch { /* already gone */ }
  }
}
