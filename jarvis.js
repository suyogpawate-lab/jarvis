/**
 * JARVIS Consolidated JavaScript Runtime (jarvis.js)
 *
 * Contains the complete WhatsApp Baileys bridge, HTTP API server, WebSocket server,
 * authentication state handler, message ingestion, and socket management.
 */

const http = require("http");
const WebSocket = require("ws");
const path = require("path");
const fs = require("fs");

let makeWASocket, useMultiFileAuthState, DisconnectReason, fetchLatestWaWebVersion;
try {
  const baileys = require("@whiskeysockets/baileys");
  makeWASocket = baileys.default;
  useMultiFileAuthState = baileys.useMultiFileAuthState;
  DisconnectReason = baileys.DisconnectReason;
  fetchLatestWaWebVersion = baileys.fetchLatestWaWebVersion;
} catch (e) {
  console.error("[WHATSAPP] Warning: @whiskeysockets/baileys not found. Bridge running in mock mode.", e.message);
}

const PORT = 23841;
const HOST = "127.0.0.1";
const AUTH_DIR = path.join(__dirname, "whatsapp", "auth");
const MESSAGE_STORE = path.join(__dirname, "data", "incoming_messages.json");

let sock = null;
let connectionState = "starting";
let lastError = null;
let latestQr = "";
let latestPairingCode = "";
const webSocketClients = new Set();

const EXPECTED_TOKEN = String(process.argv[2] || "").trim();

function isAuthorized(request) {
  const authorization = String(request.headers.authorization || "");
  const bearer = authorization.replace(/^Bearer\s+/i, "").trim();
  if (EXPECTED_TOKEN) return bearer === EXPECTED_TOKEN;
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
    isGroup: String(entry.chatJid || "").endsWith("@g.us"),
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
  try {
    fs.mkdirSync(path.dirname(MESSAGE_STORE), { recursive: true });
    fs.writeFileSync(MESSAGE_STORE, JSON.stringify(messages, null, 2), "utf8");
  } catch (e) {
    console.error("[WHATSAPP] Failed to save message store:", e);
  }
}

function recordIncomingMessage(entry) {
  const messages = loadIncomingMessages();
  messages.push(entry);
  if (messages.length > 500) messages.shift();
  saveIncomingMessages(messages);
  broadcastMessage(entry);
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
  );
}

async function startWhatsApp() {
  if (!makeWASocket) {
    console.log("[WHATSAPP] Baileys not installed. Skipping WhatsApp connection initialization.");
    connectionState = "mock";
    return;
  }
  try {
    const { state, saveCreds } = await useMultiFileAuthState(AUTH_DIR);
    const { version } = await fetchLatestWaWebVersion().catch(() => ({ version: [2, 3000, 1015901307] }));

    sock = makeWASocket({
      version,
      auth: state,
      printQRInTerminal: true,
      logger: require("pino")({ level: "silent" }),
    });

    sock.ev.on("creds.update", saveCreds);

    sock.ev.on("connection.update", async (update) => {
      const { connection, lastDisconnect, qr } = update;
      if (qr) {
        latestQr = qr;
        console.log("[WHATSAPP] QR code received. Scan with WhatsApp app.");
      }
      if (connection) {
        connectionState = connection;
        console.log("[WHATSAPP] Connection state update:", connection);
      }
      if (lastDisconnect) {
        const shouldReconnect = lastDisconnect.error?.output?.statusCode !== DisconnectReason.loggedOut;
        lastError = String(lastDisconnect.error?.message || lastDisconnect.error || "disconnected");
        if (shouldReconnect) {
          setTimeout(startWhatsApp, 3000);
        } else {
          connectionState = "logged_out";
        }
      }
      broadcastStatus();
    });

    sock.ev.on("messages.upsert", async ({ messages, type }) => {
      if (type !== "notify" || !messages) return;
      for (const msg of messages) {
        if (!msg.message) continue;
        const chatJid = msg.key.remoteJid;
        const senderJid = msg.key.participant || chatJid;
        const text = extractMessageText(msg.message);
        if (!text) continue;
        const entry = {
          id: msg.key.id,
          chatJid,
          senderJid,
          pushName: msg.pushName || "",
          groupName: "",
          text,
          fromMe: Boolean(msg.key.fromMe),
          timestamp: msg.messageTimestamp ? Number(msg.messageTimestamp) * 1000 : Date.now(),
        };
        recordIncomingMessage(entry);
      }
    });
  } catch (err) {
    lastError = err.message;
    connectionState = "error";
    console.error("[WHATSAPP] Error starting Baileys socket:", err);
    setTimeout(startWhatsApp, 5000);
  }
}

const server = http.createServer(async (req, res) => {
  res.setHeader("Access-Control-Allow-Origin", "*");
  res.setHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
  res.setHeader("Access-Control-Allow-Headers", "Content-Type, Authorization");

  if (req.method === "OPTIONS") {
    res.writeHead(204);
    res.end();
    return;
  }

  if (!isAuthorized(req)) {
    res.writeHead(401, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ ok: false, error: "Unauthorized" }));
    return;
  }

  const url = new URL(req.url, `http://${req.headers.host || "localhost"}`);
  const pathname = url.pathname;

  if (pathname === "/status" && req.method === "GET") {
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify(currentStatusPayload()));
    return;
  }

  if (pathname === "/messages" && req.method === "GET") {
    const limit = parseInt(url.searchParams.get("limit") || "50", 10);
    const messages = loadIncomingMessages();
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ ok: true, messages: messages.slice(-limit) }));
    return;
  }

  if (pathname === "/send" && req.method === "POST") {
    let body = "";
    req.on("data", (chunk) => { body += chunk; });
    req.on("end", async () => {
      try {
        const data = JSON.parse(body);
        const jid = data.jid || data.chatJid;
        const text = data.text;
        if (!jid || !text) {
          res.writeHead(400, { "Content-Type": "application/json" });
          res.end(JSON.stringify({ ok: false, error: "Missing jid or text" }));
          return;
        }
        if (sock && sock.sendMessage) {
          await sock.sendMessage(jid, { text });
          res.writeHead(200, { "Content-Type": "application/json" });
          res.end(JSON.stringify({ ok: true }));
        } else {
          res.writeHead(503, { "Content-Type": "application/json" });
          res.end(JSON.stringify({ ok: false, error: "WhatsApp socket not connected" }));
        }
      } catch (err) {
        res.writeHead(500, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ ok: false, error: err.message }));
      }
    });
    return;
  }

  res.writeHead(404, { "Content-Type": "application/json" });
  res.end(JSON.stringify({ ok: false, error: "Not Found" }));
});

const wss = new WebSocket.Server({ server });
wss.on("connection", (ws) => {
  webSocketClients.add(ws);
  ws.send(JSON.stringify(currentStatusPayload()));
  ws.on("close", () => { webSocketClients.delete(ws); });
});

server.listen(PORT, HOST, () => {
  console.log(`[WHATSAPP] Consolidated bridge running on http://${HOST}:${PORT}`);
  startWhatsApp();
});
