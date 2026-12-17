// Node bridge for loading pi JS/TS extensions from the Java SDK.
// Protocol: newline-delimited JSON RPC on stdin/stdout (console output redirected to stderr).
import { pathToFileURL } from "node:url";
import path from "node:path";

const piPackagePath = process.argv[2];
const log = (...args) => process.stderr.write(args.map(String).join(" ") + "\n");
console.log = log;
console.info = log;
console.warn = log;

const loaderUrl = pathToFileURL(path.join(piPackagePath, "dist/core/extensions/loader.js")).href;
const eventBusUrl = pathToFileURL(path.join(piPackagePath, "dist/core/event-bus.js")).href;
const loader = await import(loaderUrl);
const eventBusModule = await import(eventBusUrl);

let extensions = [];

function createContext(extra = {}) {
  const noop = () => {};
  return {
    cwd: process.cwd(),
    hasUI: false,
    isIdle: () => true,
    ui: {
      notify: noop,
      setStatus: noop,
      setWidget: noop,
      setTitle: noop,
      setEditorText: noop,
      pasteToEditor: noop,
      getEditorText: () => "",
      confirm: async () => false,
      select: async () => undefined,
      input: async () => undefined,
      editor: async () => undefined,
      custom: async () => undefined,
      onTerminalInput: () => noop,
      setWorkingMessage: noop,
      setWorkingVisible: noop,
      setToolsExpanded: noop,
      setHiddenThinkingLabel: noop,
      setTheme: noop,
      getAllThemes: () => [],
      setThemeByName: () => false,
      getTheme: () => "dark",
      highlightCode: (s) => s,
      renderMarkdown: (s) => s,
    },
    sessionManager: {
      getSessionId: () => "",
      getSessionName: () => undefined,
      getSessionFile: () => undefined,
      getLeafId: () => null,
      getBranch: () => [],
      getEntries: () => [],
    },
    model: undefined,
    modelRegistry: undefined,
    ...extra,
  };
}

async function handleLoad(params) {
  const eventBus = eventBusModule.createEventBus();
  const result = await loader.discoverAndLoadExtensions(
    params.paths || [], params.cwd || process.cwd(), params.agentDir || path.join(process.env.HOME || ".", ".pi/agent"), eventBus);
  extensions = result.extensions || [];
  return {
    extensions: extensions.map((ext) => ({
      path: ext.path,
      handlers: Array.from(ext.handlers.keys()),
      tools: Array.from(ext.tools.values()).map(({ definition }) => ({
        name: definition.name,
        label: definition.label || definition.name,
        description: definition.description || "",
        parameters: definition.parameters || { type: "object", properties: {} },
      })),
      commands: Array.from(ext.commands.values()).map((cmd) => ({
        name: cmd.name,
        description: cmd.description || "",
      })),
    })),
    errors: (result.errors || []).map((e) => ({ path: e.path, error: e.error })),
  };
}

async function handleEvent(params) {
  const event = params.event || {};
  const ctx = createContext(params.cwd ? { cwd: params.cwd } : {});
  const merged = {};
  for (const ext of extensions) {
    const handlers = ext.handlers.get(event.type) || [];
    for (const handler of handlers) {
      try {
        const result = await handler(event, ctx);
        if (result && typeof result === "object") {
          if (result.block) {
            merged.block = true;
            merged.reason = result.reason || merged.reason;
          }
          if (result.cancel) merged.cancel = true;
          if (result.terminate) merged.terminate = true;
          if (result.handled) merged.handled = true;
          if (result.message !== undefined) merged.message = result.message;
          if (result.content !== undefined) merged.content = result.content;
          if (result.details !== undefined) merged.details = result.details;
          if (result.replaceInstructions !== undefined) merged.replaceInstructions = result.replaceInstructions;
          if (result.customInstructions !== undefined) merged.customInstructions = result.customInstructions;
        }
      } catch (error) {
        log(`[extension event ${event.type}]`, error && error.stack ? error.stack : error);
      }
    }
  }
  return merged;
}

async function handleTool(params) {
  const ctx = createContext(params.cwd ? { cwd: params.cwd } : {});
  for (const ext of extensions) {
    const registered = ext.tools.get(params.name);
    if (!registered) continue;
    const result = await registered.definition.execute(
      params.toolCallId || "call", params.args || {}, undefined, () => {}, ctx);
    if (typeof result === "string") {
      return { content: [{ type: "text", text: result }] };
    }
    return result || { content: [] };
  }
  throw new Error(`Extension tool not found: ${params.name}`);
}

async function handleCommand(params) {
  const ctx = createContext(params.cwd ? { cwd: params.cwd } : {});
  for (const ext of extensions) {
    const cmd = ext.commands.get(params.name);
    if (!cmd) continue;
    await cmd.handler(params.args || "", ctx);
    return {};
  }
  throw new Error(`Extension command not found: ${params.name}`);
}

let buffer = "";
process.stdin.setEncoding("utf8");
process.stdin.on("data", async (chunk) => {
  buffer += chunk;
  let index;
  while ((index = buffer.indexOf("\n")) >= 0) {
    const line = buffer.slice(0, index).trim();
    buffer = buffer.slice(index + 1);
    if (!line) continue;
    let request;
    try {
      request = JSON.parse(line);
    } catch (error) {
      continue;
    }
    const { id, method, params } = request;
    try {
      let result;
      if (method === "load") result = await handleLoad(params || {});
      else if (method === "event") result = await handleEvent(params || {});
      else if (method === "tool") result = await handleTool(params || {});
      else if (method === "command") result = await handleCommand(params || {});
      else if (method === "shutdown") {
        process.stdout.write(JSON.stringify({ id, result: {} }) + "\n");
        process.exit(0);
      } else throw new Error(`Unknown method: ${method}`);
      process.stdout.write(JSON.stringify({ id, result: result === undefined ? null : result }) + "\n");
    } catch (error) {
      process.stdout.write(JSON.stringify({ id, error: error && error.message ? error.message : String(error) }) + "\n");
    }
  }
});
process.stdin.on("end", () => process.exit(0));
