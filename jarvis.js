const http = require("http");
const path = require("path");
const fs = require("fs");
const { createRequire } = require("module");
const whatsappRequire = createRequire(path.join(__dirname, "data", "whatsapp", "package.json"));
// Vision-only OCRia mode must not load Baileys or the WebSocket stack.
// These are the largest unrelated JS dependencies in the bridge process.
const OCRIA_MODE = process.argv.includes("--ocria-worker");
const WebSocket = OCRIA_MODE ? null : whatsappRequire("ws");
const baileys = OCRIA_MODE ? {} : whatsappRequire("@whiskeysockets/baileys");
const {
  default: makeWASocket,
  useMultiFileAuthState,
  DisconnectReason,
  fetchLatestWaWebVersion,
} = baileys;

const PORT = 23841;
const HOST = "127.0.0.1";
// Preserve the active consolidated runtime paths; never reset or move WhatsApp credentials.
const AUTH_DIR = path.join(__dirname, "data", "whatsapp", "auth");
const MESSAGE_STORE = path.join(__dirname, "data", "incoming_messages.json");

let sock = null;
let connectionState = "starting";
let lastError = null;
let latestQr = "";
let latestPairingCode = "";
const webSocketClients = new Set();

const EXPECTED_TOKEN = OCRIA_MODE ? "" : String(process.argv[2] || "").trim();

function isAuthorized(request) {
  const authorization = String(request.headers.authorization || "");
  const bearer = authorization.replace(/^Bearer\s+/i, "").trim();
  if (EXPECTED_TOKEN) return bearer === EXPECTED_TOKEN;

  // Legacy local-only mode for manually started bridge instances.
  const peer = String(request.socket?.remoteAddress || "");
  return peer === "127.0.0.1" || peer === "::1" || peer === "::ffff:127.0.0.1";
}

function currentStatusPayload() {
  return {
    type: "status",
    ok: true,
    connected: connectionState === "open",
    state: connectionState,
    lastError,
    qr: latestQr,
    pairingCode: latestPairingCode,
    port: PORT,
  };
}

function broadcastStatus() {
  const payload = JSON.stringify(currentStatusPayload());
  for (const client of webSocketClients) {
    if (client.readyState === WebSocket.OPEN) client.send(payload);
  }
}

function broadcastMessage(entry) {
  const payload = JSON.stringify({
    type: "message",
    id: entry.id,
    jid: entry.chatJid,
    chatJid: entry.chatJid,
    chatName: entry.groupName || entry.pushName || String(entry.chatJid || "").split("@")[0],
    senderName: entry.pushName || String(entry.senderJid || "").split("@")[0],
    senderJid: entry.senderJid,
    text: entry.text,
    isGroup: isGroupJid(entry.chatJid),
    fromMe: entry.fromMe,
    timestamp: entry.timestamp,
  });
  for (const client of webSocketClients) {
    if (client.readyState === WebSocket.OPEN) client.send(payload);
  }
}

function loadIncomingMessages() {
  try {
    if (!fs.existsSync(MESSAGE_STORE)) return [];
    const data = JSON.parse(fs.readFileSync(MESSAGE_STORE, "utf8"));
    return Array.isArray(data) ? data : [];
  } catch (error) {
    console.error("[WHATSAPP] Failed to load message store:", error);
    return [];
  }
}

function saveIncomingMessages(messages) {
  fs.mkdirSync(path.dirname(MESSAGE_STORE), {
    recursive: true,
  });

  fs.writeFileSync(
    MESSAGE_STORE,
    JSON.stringify(messages, null, 2),
    "utf8"
  );
}

function isDirectJid(jid) {
  const value = String(jid || "");
  return value.endsWith("@s.whatsapp.net") || value.endsWith("@lid");
}

function isGroupJid(jid) {
  return String(jid || "").endsWith("@g.us");
}

function extractMessageText(message) {
  if (!message) return "";

  return (
    message.conversation ||
    message.extendedTextMessage?.text ||
    message.imageMessage?.caption ||
    message.videoMessage?.caption ||
    message.documentMessage?.caption ||
    ""
  ).trim();
}

function storeIncomingMessage(message, { historical = false } = {}) {
  const key = message?.key || {};
  const messageId = key.id;

  if (!messageId) return;

  const chatJid = key.remoteJid || "";

  // Ignore WhatsApp Status/Broadcast messages.
  if (chatJid === "status@broadcast") return;

  // Store direct chats and groups; the local worker enforces the explicit group allowlist.
  if (!isDirectJid(chatJid) && !isGroupJid(chatJid)) return;

  const text = extractMessageText(message.message);

  if (!text) return;

  const messages = loadIncomingMessages();

  if (messages.some(item => item.id === messageId)) {
    return;
  }

  const entry = {
    id: messageId,
    chatJid: key.remoteJid || null,
    senderJid: key.participant || key.remoteJid || null,
    // Phone-number JID when WhatsApp addresses the chat by @lid (if provided).
    altJid: key.remoteJidAlt || key.senderPn || null,
    fromMe: Boolean(key.fromMe),
    pushName: message.pushName || null,
    text,
    timestamp: Number(message.messageTimestamp || Math.floor(Date.now() / 1000)),
    receivedAt: Date.now(),
    // Own messages and old synced history are kept as chat context only;
    // they must never trigger an auto-reply.
    processed: Boolean(key.fromMe) || historical,
  };

  messages.push(entry);

  // Keep the local queue bounded.
  const trimmed = messages.slice(-3000);

  saveIncomingMessages(trimmed);

  if (!historical && !entry.fromMe) broadcastMessage(entry);

  console.log(
    `[WHATSAPP] Incoming message stored: ${entry.pushName || entry.senderJid || entry.chatJid}`
  );
}

// ---------------------------------------------------------------------------
// First-time linking. `python setup` sets JARVIS_WHATSAPP_PAIR_NUMBER so the
// account can be linked with an 8-character code (works on a single phone,
// where you cannot scan your own screen). Without it a QR code is printed.
// ---------------------------------------------------------------------------
const PAIR_NUMBER = String(
  process.env.JARVIS_WHATSAPP_PAIR_NUMBER || ""
).replace(/\D/g, "");
let pairingRequestedAt = 0;

let qrTerminal = null;
if (!OCRIA_MODE) {
  try {
    qrTerminal = whatsappRequire("qrcode-terminal");
  } catch (_) {
    qrTerminal = null;
  }
}

async function handleUnlinked(qr) {
  if (sock?.authState?.creds?.registered) return;

  if (PAIR_NUMBER) {
    // A code stays valid for a couple of minutes; ask for a fresh one after that.
    if (Date.now() - pairingRequestedAt < 100000) return;
    pairingRequestedAt = Date.now();

    try {
      const code = await sock.requestPairingCode(PAIR_NUMBER);
      latestPairingCode = String(code);
      broadcastStatus();
      const pretty = String(code).match(/.{1,4}/g)?.join("-") || code;
      console.log(`[WHATSAPP] PAIRING CODE: ${pretty}`);
      console.log(
        "[WHATSAPP] On your phone: WhatsApp > Settings > Linked devices > " +
          "Link a device > 'Link with phone number instead', then enter the code."
      );
    } catch (error) {
      pairingRequestedAt = 0;
      latestPairingCode = "";
      lastError = error?.message || String(error);
      broadcastStatus();
      console.error("[WHATSAPP] Could not request a pairing code:", error?.message || error);
    }
    return;
  }

  if (qrTerminal) {
    console.log("[WHATSAPP] Scan this QR: WhatsApp > Linked devices > Link a device");
    qrTerminal.generate(qr, { small: true });
  } else {
    console.log("[WHATSAPP] Not linked, and qrcode-terminal is missing (run npm ci).");
  }
}

async function connectWhatsApp() {
  const { state, saveCreds } = await useMultiFileAuthState(AUTH_DIR);

  let latest;
  try {
    latest = await fetchLatestWaWebVersion({
      signal: AbortSignal.timeout(5000),
    });
  } catch (error) {
    latest = null;
    console.error("[WHATSAPP] Live version lookup failed:", error.message || error);
  }

  if (!latest?.isLatest || !Array.isArray(latest.version)) {
    connectionState = "error";
    lastError = "Could not obtain a verified live WhatsApp Web version.";
    broadcastStatus();
    console.error("[WHATSAPP]", lastError, "Retrying in 10 seconds.");
    setTimeout(() => connectWhatsApp().catch(console.error), 10000);
    return;
  }

  const version = latest.version;
  console.log(`[WHATSAPP] Using live WhatsApp Web version ${version.join(".")}`);

  sock = makeWASocket({
    auth: state,
    version,
    markOnlineOnConnect: false,
    printQRInTerminal: false,
  });

  sock.ev.on("creds.update", saveCreds);

  sock.ev.on("messages.upsert", ({ messages, type }) => {
    for (const message of messages || []) {
      try {
        // "notify" = live message; anything else is offline catch-up/history.
        storeIncomingMessage(message, { historical: type !== "notify" });
      } catch (error) {
        console.error(
          "[WHATSAPP] Failed to store incoming message:",
          error
        );
      }
    }
  });

  sock.ev.on("messaging-history.set", (data) => {
    try {
      const messages = data?.messages || [];

      console.log(
        `[WHATSAPP] History sync: ${messages.length} messages`
      );

      for (const message of messages) {
        storeIncomingMessage(message, { historical: true });
      }
    } catch (error) {
      console.error(
        "[WHATSAPP] Failed to process history sync:",
        error
      );
    }
  });

  sock.ev.on("connection.update", async ({ connection, lastDisconnect, qr }) => {
    if (qr) {
      latestQr = String(qr);
      latestPairingCode = "";
      broadcastStatus();
      await handleUnlinked(qr);
    }

    if (connection === "connecting") {
      connectionState = "connecting";
      broadcastStatus();
      console.log("[WHATSAPP] Connecting...");
    }

    if (connection === "open") {
      connectionState = "open";
      latestQr = "";
      latestPairingCode = "";
      lastError = null;
      broadcastStatus();
      console.log("[WHATSAPP] Connected.");
    }

    if (connection === "close") {
      connectionState = "closed";
      broadcastStatus();

      const statusCode =
        lastDisconnect?.error?.output?.statusCode;

      const disconnectMessage =
        lastDisconnect?.error?.message || "Unknown disconnect error";

      lastError = `Disconnect ${statusCode ?? "unknown"}: ${disconnectMessage}`;
      console.error("[WHATSAPP] Disconnect details:", {
        statusCode,
        loggedOut: statusCode === DisconnectReason.loggedOut,
        message: disconnectMessage,
        data: lastDisconnect?.error?.data || null
      });
      broadcastStatus();

      if (statusCode === DisconnectReason.loggedOut) {
        lastError = "WhatsApp session is logged out.";
        broadcastStatus();
        console.error("[WHATSAPP] Logged out. Auth was not deleted.");
        return;
      }

      console.log("[WHATSAPP] Connection closed; reconnecting...");
      setTimeout(connectWhatsApp, 3000);
    }
  });
}


function normalizeGroupName(value) {
  return String(value || "")
    .trim()
    .replace(/\s+/g, " ")
    .toLowerCase();
}

async function resolveWhatsAppGroup(name) {
  if (!sock || connectionState !== "open") {
    throw new Error("WhatsApp is not connected.");
  }

  const target = normalizeGroupName(name);

  if (!target) {
    throw new Error("Group name is required.");
  }

  const groups = await sock.groupFetchAllParticipating();

  const matches = Object.entries(groups || {}).filter(([, group]) => {
    return normalizeGroupName(group?.subject) === target;
  });

  if (matches.length === 1) {
    const [jid, group] = matches[0];

    return {
      jid,
      subject: group?.subject || name,
    };
  }

  if (matches.length > 1) {
    throw new Error(`Multiple WhatsApp groups match "${name}".`);
  }

  throw new Error(`WhatsApp group "${name}" was not found.`);
}

function sendJson(res, statusCode, data) {
  const body = JSON.stringify(data);

  res.writeHead(statusCode, {
    "Content-Type": "application/json",
    "Content-Length": Buffer.byteLength(body),
  });

  res.end(body);
}

function readBody(req, maxBytes = 1024 * 1024) {
  return new Promise((resolve, reject) => {
    let body = "";

    req.on("data", chunk => {
      body += chunk;

      if (body.length > maxBytes) {
        reject(new Error("Request body too large."));
        req.destroy();
      }
    });

    req.on("end", () => resolve(body));
    req.on("error", reject);
  });
}

const server = http.createServer(async (req, res) => {
  try {
    if (!isAuthorized(req)) {
      return sendJson(res, 401, { ok: false, error: "unauthorized" });
    }

    if (req.method === "GET" && req.url === "/status") {
      return sendJson(res, 200, currentStatusPayload());
    }

    if (req.method === "POST" && req.url === "/pair") {
      if (!sock || connectionState !== "open" && connectionState !== "connecting") {
        return sendJson(res, 503, { ok: false, error: "WhatsApp socket is not ready for pairing." });
      }
      const raw = await readBody(req);
      const data = JSON.parse(raw || "{}");
      const phone = String(data.phone || data.phoneNumber || "").replace(/\D/g, "");
      if (phone.length < 8 || phone.length > 16) {
        return sendJson(res, 400, { ok: false, error: "Provide a phone number with country code." });
      }
      try {
        pairingRequestedAt = Date.now();
        const code = await sock.requestPairingCode(phone);
        latestPairingCode = String(code);
        latestQr = "";
        lastError = null;
        broadcastStatus();
        return sendJson(res, 200, { ok: true, pairingCode: latestPairingCode });
      } catch (error) {
        pairingRequestedAt = 0;
        lastError = error?.message || String(error);
        broadcastStatus();
        return sendJson(res, 500, { ok: false, error: lastError });
      }
    }

    if (req.method === "GET" && req.url === "/groups") {
      if (!sock || connectionState !== "open") {
        return sendJson(res, 503, { ok: false, error: "WhatsApp is not connected." });
      }
      const groups = await sock.groupFetchAllParticipating();
      const items = Object.entries(groups || {}).map(([jid, group]) => ({
        jid,
        subject: group?.subject || jid,
        name: group?.subject || jid,
        isGroup: true,
      }));
      return sendJson(res, 200, { ok: true, groups: items });
    }

    if (req.method === "GET" && req.url.startsWith("/messages")) {
      if (!sock || connectionState !== "open") {
        return sendJson(res, 503, {
          ok: false,
          error: "WhatsApp is not connected.",
        });
      }

      const parsed = new URL(req.url, `http://${HOST}:${PORT}`);
      const limitRaw = Number(parsed.searchParams.get("limit") || 50);
      const limit = Math.max(1, Math.min(limitRaw || 50, 200));

      // Expose unprocessed DMs and groups to the local worker. The Python
      // worker applies the explicit autonomous-group allowlist before any
      // group message can reach Groq or be sent.
      const messages = loadIncomingMessages()
        .filter(item => !item.processed)
        .filter(item => !item.fromMe)
        .filter(item => isDirectJid(item.chatJid) || isGroupJid(item.chatJid))
        .slice(0, limit);

      return sendJson(res, 200, {
        ok: true,
        messages,
        count: messages.length,
      });
    }

    if (req.method === "GET" && req.url.startsWith("/history")) {
      const parsed = new URL(req.url, `http://${HOST}:${PORT}`);
      const chat = String(parsed.searchParams.get("chat") || "");
      const limitRaw = Number(parsed.searchParams.get("limit") || 12);
      const limit = Math.max(1, Math.min(limitRaw || 12, 50));

      // `chat` may be a JID or a bare phone number; `name` is a fallback that
      // matches the contact's WhatsApp display name (needed for @lid chats).
      const name = String(parsed.searchParams.get("name") || "").trim().toLowerCase();
      const digitsOf = value => String(value || "").split("@")[0].replace(/\D/g, "");
      const wanted = digitsOf(chat);

      if (chat.includes("@") && !isDirectJid(chat) && !isGroupJid(chat)) {
        return sendJson(res, 400, {
          ok: false,
          error: "History is available only for direct chats and groups.",
        });
      }

      if (!chat && !name) {
        return sendJson(res, 400, {
          ok: false,
          error: "Provide a chat or a contact name.",
        });
      }

      const allMessages = loadIncomingMessages();

      let rows = chat
        ? allMessages.filter(item =>
            item.chatJid === chat ||
            (wanted &&
              (digitsOf(item.chatJid) === wanted || digitsOf(item.altJid) === wanted))
          )
        : [];

      if (!rows.length && name) {
        const chats = new Set(
          allMessages
            .filter(item =>
              !item.fromMe &&
              isDirectJid(item.chatJid) &&
              String(item.pushName || "").toLowerCase().includes(name)
            )
            .map(item => item.chatJid)
        );
        rows = allMessages.filter(item => chats.has(item.chatJid));
      }

      const messages = rows
        .sort((a, b) => a.timestamp - b.timestamp)
        .slice(-limit)
        .map(item => ({
          id: item.id,
          jid: item.chatJid,
          chatJid: item.chatJid,
          altJid: item.altJid || null,
          isGroup: isGroupJid(item.chatJid),
          fromMe: item.fromMe,
          pushName: item.pushName,
          senderJid: item.senderJid,
          groupName: item.groupName || null,
          text: item.text,
          timestamp: item.timestamp,
        }));

      return sendJson(res, 200, { ok: true, messages, count: messages.length });
    }

    if (req.method === "POST" && req.url === "/messages/ack") {
      const raw = await readBody(req);
      const data = JSON.parse(raw || "{}");

      const ids = Array.isArray(data.ids)
        ? data.ids.map(String)
        : [];

      if (!ids.length) {
        return sendJson(res, 400, {
          ok: false,
          error: "Message IDs are required.",
        });
      }

      const idSet = new Set(ids);
      const messages = loadIncomingMessages();

      let acknowledged = 0;

      for (const message of messages) {
        if (idSet.has(String(message.id))) {
          if (!message.processed) {
            message.processed = true;
            message.processedAt = Date.now();
            acknowledged += 1;
          }
        }
      }

      saveIncomingMessages(messages);

      return sendJson(res, 200, {
        ok: true,
        acknowledged,
      });
    }

    if (req.method === "POST" && req.url === "/resolve-group") {
      if (!sock || connectionState !== "open") {
        return sendJson(res, 503, {
          ok: false,
          error: "WhatsApp is not connected.",
        });
      }

      const raw = await readBody(req);
      const data = JSON.parse(raw || "{}");
      const name = String(data.name || "").trim();

      if (!name) {
        return sendJson(res, 400, {
          ok: false,
          error: "Group name is required.",
        });
      }

      const group = await resolveWhatsAppGroup(name);

      return sendJson(res, 200, {
        ok: true,
        group,
      });
    }

    if (req.method === "POST" && req.url === "/send") {
      if (!sock || connectionState !== "open") {
        return sendJson(res, 503, {
          ok: false,
          error: "WhatsApp is not connected.",
        });
      }

      const raw = await readBody(req);
      const data = JSON.parse(raw || "{}");

      const to = String(data.to || "").trim();
      const message = String(data.message || "").trim();

      if (!to) {
        return sendJson(res, 400, {
          ok: false,
          error: "Recipient is required.",
        });
      }

      if (!message) {
        return sendJson(res, 400, {
          ok: false,
          error: "Message is required.",
        });
      }

      let jid = to;

      if (!jid.includes("@")) {
        jid = `${jid.replace(/\D/g, "")}@s.whatsapp.net`;
      }

      const result = await sock.sendMessage(jid, {
        text: message,
      });

      return sendJson(res, 200, {
        ok: true,
        result: {
          key: result?.key || null,
          status: "sent",
          to: jid,
        },
      });
    }

    if (req.method === "POST" && req.url === "/send-media") {
      if (!sock || connectionState !== "open") {
        return sendJson(res, 503, {
          ok: false,
          error: "WhatsApp is not connected.",
        });
      }

      // base64 payload: ~25 MB file => ~34 MB body.
      const raw = await readBody(req, 40 * 1024 * 1024);
      const data = JSON.parse(raw || "{}");

      const to = String(data.to || "").trim();
      const caption = String(data.caption || "").trim();
      const fileName = String(data.file_name || "file").trim();
      const mimetype = String(data.mimetype || "application/octet-stream");
      const kind = ["image", "video", "audio"].includes(data.kind)
        ? data.kind
        : "document";
      const gifPlayback = data.gif_playback === true;

      // Same rule as the rest of the bridge: media goes to DMs only.
      if (!isDirectJid(to)) {
        return sendJson(res, 400, {
          ok: false,
          error: "Media can only be sent to direct chats.",
        });
      }

      const buffer = Buffer.from(String(data.data_base64 || ""), "base64");

      if (!buffer.length) {
        return sendJson(res, 400, {
          ok: false,
          error: "File data is required.",
        });
      }

      let content;
      if (kind === "image") {
        content = { image: buffer, mimetype, caption: caption || undefined };
      } else if (kind === "video") {
        content = {
          video: buffer,
          mimetype,
          caption: caption || undefined,
          gifPlayback,
        };
      } else if (kind === "audio") {
        content = { audio: buffer, mimetype, ptt: false };
      } else {
        content = { document: buffer, mimetype, fileName, caption: caption || undefined };
      }

      const result = await sock.sendMessage(to, content);

      return sendJson(res, 200, {
        ok: true,
        result: { key: result?.key || null, status: "sent", to, kind },
      });
    }

    return sendJson(res, 404, {
      ok: false,
      error: "Not found.",
    });
  } catch (error) {
    console.error("[WHATSAPP] Request error:", error);

    return sendJson(res, 500, {
      ok: false,
      error: error.message || String(error),
    });
  }
});

const webSocketServer = WebSocket ? new WebSocket.Server({ noServer: true }) : null;

server.on("upgrade", (request, socket, head) => {
  if (!isAuthorized(request)) {
    socket.write("HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n");
    socket.destroy();
    return;
  }

  let pathname = "";
  try {
    pathname = new URL(request.url || "/", `http://${HOST}:${PORT}`).pathname;
  } catch (_) {
    socket.destroy();
    return;
  }
  if (pathname !== "/ws") {
    socket.destroy();
    return;
  }
  webSocketServer.handleUpgrade(request, socket, head, client => {
    webSocketServer.emit("connection", client, request);
  });
});

if (webSocketServer) {
  webSocketServer.on("connection", client => {
    webSocketClients.add(client);
    client.send(JSON.stringify(currentStatusPayload()));
    client.on("close", () => webSocketClients.delete(client));
    client.on("error", () => webSocketClients.delete(client));
  });
}

async function runOcriaWorker() {
  const readline = require("readline");
  const { pathToFileURL } = require("url");
  const ocriaRequire = createRequire(path.join(__dirname, "data", "knowledge_hub", "package.json"));
  const packageJsonPath = ocriaRequire.resolve("@llamaindex/liteparse-wasm/package.json");
  const packageRoot = path.dirname(packageJsonPath);
  const packageJson = JSON.parse(fs.readFileSync(packageJsonPath, "utf8"));
  const importEntry = packageJson.exports?.["."]?.import || packageJson.module || packageJson.main;
  if (!importEntry) throw new Error("OCRia LiteParse package has no ESM entry point.");
  const libraryPath = path.resolve(packageRoot, importEntry);
  const wasmPath = ocriaRequire.resolve("@llamaindex/liteparse-wasm/liteparse_wasm_bg.wasm");
  const { initSync, LiteParse, OcriaNano } = await import(pathToFileURL(libraryPath).href);

  initSync({ module: fs.readFileSync(wasmPath) });
  const ocria = await OcriaNano.fromUrl({ verify: true });
  const parser = LiteParse.withOcriaNano(
    { ocrEnabled: true, outputFormat: "markdown", numWorkers: 1 },
    ocria
  );

  process.stdout.write(JSON.stringify({ ready: true }) + "\n");
  const input = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
  for await (const line of input) {
    try {
      const request = JSON.parse(line);
      const bytes = new Uint8Array(fs.readFileSync(request.path));
      const result = await parser.parse(bytes);
      process.stdout.write(JSON.stringify({ ok: true, text: result.text || "" }) + "\n");
    } catch (error) {
      process.stdout.write(JSON.stringify({
        ok: false,
        error: String(error?.message || error).slice(0, 500)
      }) + "\n");
    }
  }
}

if (process.argv.includes("--ocria-worker")) {
  runOcriaWorker().catch(error => {
    process.stdout.write(JSON.stringify({
      ready: false,
      error: String(error?.message || error).slice(0, 500)
    }) + "\n");
    process.exitCode = 1;
  });
} else {
server.listen(PORT, HOST, () => {
  console.log(`[WHATSAPP] Consolidated bridge listening on ${HOST}:${PORT}`);
});

function shutdown(signal) {
  console.log(`[WHATSAPP] ${signal} received; closing bridge.`);
  try { sock?.end?.(undefined); } catch (_) {}
  webSocketServer.close(() => server.close(() => process.exit(0)));
  setTimeout(() => process.exit(0), 3000).unref();
}
process.once("SIGINT", () => shutdown("SIGINT"));
process.once("SIGTERM", () => shutdown("SIGTERM"));

connectWhatsApp().catch(error => {
  connectionState = "error";
  lastError = error.message || String(error);
  console.error("[WHATSAPP] Startup error:", error);
});
}
