package de.antiazb.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.antiazb.server.AzbServer.Spieler;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static de.antiazb.server.AzbServer.text;

/**
 * HTTP-API für die Mods. Jede Anfrage trägt "Authorization: Bearer &lt;Schlüssel&gt;" und "X-Spieler: &lt;Name&gt;".
 * <pre>
 * POST /api/hallo                                -> {"server": "...", "spieler": "..."}
 * POST /api/nachricht {"hook": "HAUPT", "embed": {...}}
 * POST /api/panel     {"embed": {...}, "knoepfe": [...]}
 * GET  /api/befehle   (wartet bis zu 25 s)        -> [{"id", "befehl", "optionen"}]
 * POST /api/antwort   {"id": "...", "text": "..."}
 * </pre>
 * Fehler: 401 {"fehler":"ungueltig"}, 403 {"fehler":"vergeben","spieler":"..."}, 403 {"fehler":"getrennt"}.
 */
final class Api {
	private static final int MAX_KOERPER = 512 * 1024;

	private Api() {}

	static void starten(int port) throws IOException {
		HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.createContext("/api/", Api::bearbeiten);
		server.createContext("/", x -> senden(x, 200, "{\"anti-azb\":\"läuft\"}"));
		server.start();
	}

	private static void bearbeiten(HttpExchange x) throws IOException {
		try {
			String pfad = x.getRequestURI().getPath();
			String methode = x.getRequestMethod();
			String auth = x.getRequestHeaders().getFirst("Authorization");
			String name = x.getRequestHeaders().getFirst("X-Spieler");
			String klartext = auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : "";

			Spieler s = AzbServer.spielerNachSchluessel(klartext);
			if (s == null) {
				senden(x, 401, "{\"fehler\":\"ungueltig\"}");
				return;
			}
			if (s.getrennt) {
				synchronized (AzbServer.daten) {
					s.schluesselHash = "";
					s.getrennt = false;
				}
				AzbServer.speichern();
				AzbServer.log(s.name + " wurde beim Verbinden getrennt.");
				senden(x, 403, "{\"fehler\":\"getrennt\"}");
				return;
			}
			if (name == null || !name.equalsIgnoreCase(s.name)) {
				JsonObject f = new JsonObject();
				f.addProperty("fehler", "vergeben");
				f.addProperty("spieler", s.name);
				senden(x, 403, f.toString());
				return;
			}
			s.zuletzt = System.currentTimeMillis();

			switch (methode + " " + pfad) {
				case "POST /api/hallo" -> {
					AzbServer.log(s.name + " ist verbunden.");
					JsonObject a = new JsonObject();
					a.addProperty("server", Discord.serverName);
					a.addProperty("spieler", s.name);
					senden(x, 200, a.toString());
				}
				case "POST /api/nachricht" -> {
					JsonObject b = koerper(x);
					Discord.nachricht(s, text(b, "hook"), b.has("embed") ? b.getAsJsonObject("embed") : null);
					senden(x, 200, "{}");
				}
				case "POST /api/panel" -> {
					JsonObject b = koerper(x);
					Discord.panel(s, b.has("embed") ? b.getAsJsonObject("embed") : null,
							b.has("knoepfe") ? b.getAsJsonArray("knoepfe") : null);
					if (b.has("info") && b.get("info").isJsonObject()) {
						JsonObject neu = b.getAsJsonObject("info");
						JsonObject alt = s.info;
						if (alt == null || !text(alt, "zustand").equals(text(neu, "zustand"))) s.zustandSeit = System.currentTimeMillis();
						s.info = neu;
					}
					senden(x, 200, "{}");
				}
				case "GET /api/befehle" -> {
					List<JsonObject> liste = new ArrayList<>();
					JsonObject erster = s.befehle().poll(25, TimeUnit.SECONDS);
					if (erster != null) {
						liste.add(erster);
						s.befehle().drainTo(liste);
					}
					s.zuletzt = System.currentTimeMillis();
					JsonArray a = new JsonArray();
					liste.forEach(a::add);
					senden(x, 200, a.toString());
				}
				case "POST /api/antwort" -> {
					JsonObject b = koerper(x);
					AzbServer.antwort(s, text(b, "id"), text(b, "text"));
					senden(x, 200, "{}");
				}
				default -> senden(x, 404, "{\"fehler\":\"unbekannt\"}");
			}
		} catch (Exception e) {
			AzbServer.log("API-Fehler: " + e);
			senden(x, 400, "{\"fehler\":\"anfrage\"}");
		}
	}

	private static JsonObject koerper(HttpExchange x) throws IOException {
		try (InputStream in = x.getRequestBody()) {
			byte[] b = in.readNBytes(MAX_KOERPER + 1);
			if (b.length > MAX_KOERPER) throw new IOException("zu groß");
			JsonElement e = JsonParser.parseString(new String(b, StandardCharsets.UTF_8));
			return e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
		}
	}

	private static void senden(HttpExchange x, int code, String json) throws IOException {
		byte[] b = json.getBytes(StandardCharsets.UTF_8);
		x.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		x.sendResponseHeaders(code, b.length);
		try (OutputStream o = x.getResponseBody()) {
			o.write(b);
		}
	}
}
