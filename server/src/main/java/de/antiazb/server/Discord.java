package de.antiazb.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.antiazb.server.AzbServer.Spieler;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static de.antiazb.server.AzbServer.konfig;
import static de.antiazb.server.AzbServer.log;
import static de.antiazb.server.AzbServer.text;

/** Der zentrale Discord-Bot: REST, Gateway, Kanäle je Spieler, Slash-Befehle und Buttons. */
final class Discord {
	private static final String API = "https://discord.com/api/v10";
	private static final long ADMIN = 8L;
	static final String PANEL = "admin-panel";
	/** Kanalname je Nachrichtenart der Mod. */
	private static final Map<String, String> KANAL = Map.of("HAUPT", "arbeitszeit", "BLOCK", "bloecke", "INVENTAR", "inventar");

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
	/** Nachrichten und Panel nacheinander schreiben (Reihenfolge bleibt erhalten). */
	private static final ExecutorService SCHREIBEN = Executors.newSingleThreadExecutor();

	static volatile String botId = "";
	static volatile String appId = "";
	static volatile String serverName = "";

	private static WebSocket ws;
	private static ScheduledFuture<?> herzschlag;
	private static volatile Integer seq;
	private static volatile boolean ackErhalten = true;

	private Discord() {}

	// ================================================================== Start

	static void starten() {
		Antwort ich = rest("GET", "/users/@me", null);
		if (ich.code == 401) {
			log("Der Bot-Token in config.json ist ungültig.");
			System.exit(1);
		}
		if (!ich.ok()) throw new IllegalStateException("Discord nicht erreichbar (HTTP " + ich.code + ")");
		botId = text(ich.json().getAsJsonObject(), "id");
		appId = text(rest("GET", "/oauth2/applications/@me", null).json().getAsJsonObject(), "id");
		log("Angemeldet als " + text(ich.json().getAsJsonObject(), "username"));

		while (!aufServerBereit()) {
			log("Einladungslink: https://discord.com/oauth2/authorize?client_id=" + appId
					+ "&scope=bot%20applications.commands&permissions=8&guild_id=" + konfig.serverId + "&disable_guild_select=true");
			log("Neuer Versuch in 30 s…");
			try {
				Thread.sleep(30_000);
			} catch (InterruptedException e) {
				return;
			}
		}
		rolleSicherstellen();
		befehleRegistrieren();
		for (Spieler s : AzbServer.daten.spieler.values()) {
			try {
				kanaeleAnlegen(s);
			} catch (Exception e) {
				log("Kanäle für " + s.name + " fehlgeschlagen: " + e.getMessage());
			}
		}
		AzbServer.speichern();
		verbinden();
	}

	/** Prüft, ob der Bot auf dem Server ist und Admin-Rechte hat. */
	private static boolean aufServerBereit() {
		Antwort gl = rest("GET", "/users/@me/guilds", null);
		if (!gl.ok()) {
			log("Serverliste nicht abrufbar (HTTP " + gl.code + ").");
			return false;
		}
		for (JsonElement e : gl.json().getAsJsonArray()) {
			JsonObject g = e.getAsJsonObject();
			if (!konfig.serverId.equals(text(g, "id"))) continue;
			serverName = text(g, "name");
			long rechte = 0;
			try {
				rechte = Long.parseLong(text(g, "permissions"));
			} catch (Exception ignored) {}
			if ((rechte & ADMIN) == 0) {
				log("Der Bot hat auf \"" + serverName + "\" keine Administrator-Rechte.");
				return false;
			}
			log("Discord-Server: " + serverName);
			return true;
		}
		log("Der Bot ist noch nicht auf dem Discord-Server " + konfig.serverId + ".");
		return false;
	}

	// ================================================================== Kanäle

	/** Legt die private Kategorie mit den vier Kanälen des Spielers an (fehlende werden ergänzt). */
	static synchronized void kanaeleAnlegen(Spieler s) {
		String guild = konfig.serverId;
		Antwort liste = rest("GET", "/guilds/" + guild + "/channels", null);
		if (!liste.ok()) throw new IllegalStateException("Kanalliste nicht abrufbar (HTTP " + liste.code + ")");
		Map<String, JsonObject> vorhanden = new LinkedHashMap<>();
		for (JsonElement e : liste.json().getAsJsonArray()) vorhanden.put(text(e.getAsJsonObject(), "id"), e.getAsJsonObject());

		JsonArray rechte = kanalRechte();

		String name = "📋 " + s.name;
		if (!vorhanden.containsKey(s.kategorieId)) {
			s.kategorieId = "";
			for (JsonObject c : vorhanden.values()) {
				if (c.get("type").getAsInt() == 4 && name.equals(text(c, "name"))) s.kategorieId = text(c, "id");
			}
			if (s.kategorieId.isEmpty()) {
				JsonObject body = new JsonObject();
				body.addProperty("name", name);
				body.addProperty("type", 4);
				body.add("permission_overwrites", rechte);
				s.kategorieId = erstellen(body);
			}
		}

		String[] namen = {"arbeitszeit", "bloecke", "inventar", PANEL};
		String[] themen = {"Arbeitszeit, Pausen, AFK, Server-Wechsel, Verwarnungen und Lohn",
				"Block-Bericht: letzte Blöcke und Blöcke pro Stunde",
				"Inventar-Berichte und verdächtige Items",
				"Live-Übersicht: was " + s.name + " bekommt, mit Buttons"};
		for (int i = 0; i < namen.length; i++) {
			String id = s.kanaele.get(namen[i]);
			if (id != null && vorhanden.containsKey(id)) continue;
			id = null;
			for (JsonObject c : vorhanden.values()) {
				if (c.get("type").getAsInt() == 0 && namen[i].equals(text(c, "name")) && s.kategorieId.equals(text(c, "parent_id"))) id = text(c, "id");
			}
			if (id == null) {
				JsonObject body = new JsonObject();
				body.addProperty("name", namen[i]);
				body.addProperty("type", 0);
				body.addProperty("topic", themen[i]);
				body.addProperty("parent_id", s.kategorieId);
				body.add("permission_overwrites", rechte);
				id = erstellen(body);
				if (namen[i].equals(PANEL)) s.panelNachricht = "";
			}
			s.kanaele.put(namen[i], id);
		}
	}

	/** Lesen, schreiben, Embeds, Verlauf. */
	private static final String SEHEN = String.valueOf(1024 | 2048 | 16384 | 65536);

	/** @everyone sieht nichts, Bot und Rolle "Anti AZB" sehen alles. */
	private static JsonArray kanalRechte() {
		JsonArray r = new JsonArray();
		r.add(recht(konfig.serverId, 0, "0", "1024"));
		r.add(recht(botId, 1, SEHEN, "0"));
		for (String rolle : chefRollen().keySet()) r.add(recht(rolle, 0, SEHEN, "0"));
		return r;
	}

	// Rollen, die alles dürfen: die eigene "Anti AZB" und jede Rolle mit "azb" im Namen (z. B. "AZB Chef").
	private static volatile Map<String, String> chefRollenCache = Map.of();
	private static volatile long chefRollenStand;
	/** Rollen, die schon Zugriff auf alle vorhandenen Kanäle bekommen haben. */
	private static final java.util.Set<String> rollenMitZugriff = java.util.concurrent.ConcurrentHashMap.newKeySet();

	/** ID → Name aller Chef-Rollen, höchstens 60 s alt. */
	static Map<String, String> chefRollen() {
		if (System.currentTimeMillis() - chefRollenStand < 60_000) return chefRollenCache;
		Map<String, String> neu = new LinkedHashMap<>();
		Antwort liste = rest("GET", "/guilds/" + konfig.serverId + "/roles", null);
		if (liste.ok()) {
			for (JsonElement e : liste.json().getAsJsonArray()) {
				JsonObject r = e.getAsJsonObject();
				String rid = text(r, "id"), name = text(r, "name");
				boolean botRolle = r.has("managed") && r.get("managed").getAsBoolean(); // z. B. die Rolle des Bots selbst
				if (rid.equals(AzbServer.daten.rolleId) || (!botRolle && name.toLowerCase(java.util.Locale.ROOT).contains("azb"))) neu.put(rid, name);
			}
		} else {
			if (!AzbServer.daten.rolleId.isEmpty()) neu.put(AzbServer.daten.rolleId, "Anti AZB");
			neu.putAll(chefRollenCache);
		}
		chefRollenCache = neu;
		chefRollenStand = System.currentTimeMillis();
		for (Map.Entry<String, String> r : neu.entrySet()) {
			if (rollenMitZugriff.add(r.getKey())) {
				zugriffGeben(r.getKey());
				log("Rolle \"" + r.getValue() + "\" darf alle Befehle benutzen und sieht alle Spieler-Kanäle.");
			}
		}
		return neu;
	}

	private static void zugriffGeben(String rolle) {
		AzbServer.Daten d = AzbServer.daten;
		java.util.List<String> kanaele = new java.util.ArrayList<>();
		synchronized (d) {
			for (Spieler s : d.spieler.values()) {
				if (!s.kategorieId.isEmpty()) kanaele.add(s.kategorieId);
				kanaele.addAll(s.kanaele.values());
			}
		}
		if (!d.uebersichtKategorie.isEmpty()) kanaele.add(d.uebersichtKategorie);
		if (!d.uebersichtKanal.isEmpty()) kanaele.add(d.uebersichtKanal);
		JsonObject recht = new JsonObject();
		recht.addProperty("type", 0);
		recht.addProperty("allow", SEHEN);
		recht.addProperty("deny", "0");
		for (String k : kanaele) rest("PUT", "/channels/" + k + "/permissions/" + rolle, recht);
	}

	/** Legt die Rolle "Anti AZB" an (falls nötig) und gibt ihr Zugriff auf alle vorhandenen Anti-AZB-Kanäle. */
	private static void rolleSicherstellen() {
		AzbServer.Daten d = AzbServer.daten;
		Antwort liste = rest("GET", "/guilds/" + konfig.serverId + "/roles", null);
		if (!liste.ok()) {
			log("Rollen nicht abrufbar (HTTP " + liste.code + ").");
			return;
		}
		String gefunden = "";
		for (JsonElement e : liste.json().getAsJsonArray()) {
			JsonObject r = e.getAsJsonObject();
			if (text(r, "id").equals(d.rolleId) || (d.rolleId.isEmpty() && "Anti AZB".equals(text(r, "name")))) gefunden = text(r, "id");
		}
		if (gefunden.isEmpty()) {
			JsonObject body = new JsonObject();
			body.addProperty("name", "Anti AZB");
			body.addProperty("color", 0xE67E22);
			body.addProperty("permissions", "0");
			body.addProperty("mentionable", false);
			body.addProperty("hoist", false);
			Antwort a = rest("POST", "/guilds/" + konfig.serverId + "/roles", body);
			if (!a.ok()) {
				log("Rolle \"Anti AZB\" konnte nicht angelegt werden (HTTP " + a.code + ").");
				return;
			}
			gefunden = text(a.json().getAsJsonObject(), "id");
			log("Rolle \"Anti AZB\" angelegt.");
		}
		d.rolleId = gefunden;
		AzbServer.speichern();
		chefRollenStand = 0;
		chefRollen(); // gibt allen Chef-Rollen Zugriff auf alles, was schon existiert
	}

	private static String erstellen(JsonObject body) {
		Antwort a = rest("POST", "/guilds/" + konfig.serverId + "/channels", body);
		if (!a.ok()) throw new IllegalStateException("Kanal konnte nicht angelegt werden (HTTP " + a.code + ")");
		return text(a.json().getAsJsonObject(), "id");
	}

	private static JsonObject recht(String id, int typ, String erlauben, String verbieten) {
		JsonObject o = new JsonObject();
		o.addProperty("id", id);
		o.addProperty("type", typ);
		o.addProperty("allow", erlauben);
		o.addProperty("deny", verbieten);
		return o;
	}

	// ================================================================== Übersicht aller Arbeiter

	private static String letzteUebersicht = "";

	/** Legt bei Bedarf die Kategorie "📊 Anti AZB" mit #uebersicht an und aktualisiert die Übersichts-Nachricht. */
	static synchronized void uebersicht() {
		AzbServer.Daten d = AzbServer.daten;
		chefRollen(); // neue Rollen mit "AZB" im Namen bekommen so spätestens nach einer Minute Zugriff
		if (d.uebersichtKanal.isEmpty() || !rest("GET", "/channels/" + d.uebersichtKanal, null).ok()) {
			JsonArray rechte = kanalRechte();
			if (d.uebersichtKategorie.isEmpty() || !rest("GET", "/channels/" + d.uebersichtKategorie, null).ok()) {
				JsonObject k = new JsonObject();
				k.addProperty("name", "📊 Anti AZB");
				k.addProperty("type", 4);
				k.addProperty("position", 0);
				k.add("permission_overwrites", rechte);
				d.uebersichtKategorie = erstellen(k);
			}
			JsonObject c = new JsonObject();
			c.addProperty("name", "uebersicht");
			c.addProperty("type", 0);
			c.addProperty("topic", "Wer gerade arbeitet – alle Arbeiter auf einen Blick, live");
			c.addProperty("parent_id", d.uebersichtKategorie);
			c.add("permission_overwrites", rechte);
			d.uebersichtKanal = erstellen(c);
			d.uebersichtNachricht = "";
			letzteUebersicht = "";
			AzbServer.speichern();
		}

		JsonObject embed = uebersichtEmbed();
		// Nur bearbeiten, wenn sich etwas geändert hat (Zeitstempel ausgenommen)
		String vergleich = embed.get("fields").toString() + embed.get("description").getAsString();
		if (vergleich.equals(letzteUebersicht) && !d.uebersichtNachricht.isEmpty()) return;
		JsonObject body = new JsonObject();
		body.add("embeds", AzbServer.array(embed));
		if (!d.uebersichtNachricht.isEmpty() && rest("PATCH", "/channels/" + d.uebersichtKanal + "/messages/" + d.uebersichtNachricht, body).ok()) {
			letzteUebersicht = vergleich;
			return;
		}
		Antwort a = rest("POST", "/channels/" + d.uebersichtKanal + "/messages", body);
		if (a.ok()) {
			d.uebersichtNachricht = text(a.json().getAsJsonObject(), "id");
			letzteUebersicht = vergleich;
			AzbServer.speichern();
		}
	}

	private static JsonObject uebersichtEmbed() {
		Map<String, StringBuilder> gruppen = new LinkedHashMap<>();
		for (String g : new String[]{"arbeitet", "weg", "afk", "pause", "frei", "offline"}) gruppen.put(g, new StringBuilder());
		int gesamt = 0;
		synchronized (AzbServer.daten) {
			for (Spieler s : AzbServer.daten.spieler.values()) {
				if (s.schluesselHash.isEmpty()) continue;
				gesamt++;
				JsonObject i = s.info;
				String z = !s.online() || i == null ? "offline" : text(i, "zustand");
				if (!gruppen.containsKey(z)) z = "frei";
				String kanal = s.kanaele.get(PANEL);
				StringBuilder sb = gruppen.get(z);
				sb.append("**").append(s.name).append("**");
				if (kanal != null) sb.append(" <#").append(kanal).append('>');
				if (i != null) {
					if (!z.equals("offline") && i.has("rate") && !text(i, "rate").isEmpty()) sb.append(" · ").append(text(i, "rate"));
					if (z.equals("arbeitet") || z.equals("weg") || z.equals("afk") || z.equals("pause")) {
						sb.append(" · Schicht ").append(text(i, "schicht"));
						if (s.zustandSeit > 0) sb.append(" · seit <t:").append(s.zustandSeit / 1000).append(":R>");
					}
					if (!z.equals("offline")) sb.append(" · heute ").append(text(i, "heute"));
					sb.append(" · offen ").append(text(i, "offen"));
				}
				sb.append('\n');
			}
		}
		String[][] titel = {{"arbeitet", "🟢 Arbeitet"}, {"weg", "🔴 Weggeteleportiert (Zeit steht)"}, {"afk", "🟠 AFK"}, {"pause", "🟡 Pause"},
				{"frei", "⚪ Online, keine Schicht"}, {"offline", "⚫ Offline"}};
		JsonArray felder = new JsonArray();
		int arbeiten = 0;
		for (String[] t : titel) {
			StringBuilder sb = gruppen.get(t[0]);
			int anzahl = sb.isEmpty() ? 0 : sb.toString().split("\n").length;
			if (t[0].equals("arbeitet")) arbeiten = anzahl;
			JsonObject f = new JsonObject();
			f.addProperty("name", t[1] + " (" + anzahl + ")");
			String wert = sb.isEmpty() ? "–" : sb.toString();
			f.addProperty("value", wert.length() > 1000 ? wert.substring(0, 1000) + "…" : wert);
			f.addProperty("inline", false);
			felder.add(f);
		}
		JsonObject e = new JsonObject();
		e.addProperty("title", "📊 Arbeiter-Übersicht");
		e.addProperty("description", gesamt == 0 ? "Noch keine Arbeiter. Lege einen an mit `/schluessel spieler:Name`."
				: "**" + arbeiten + " von " + gesamt + "** arbeiten gerade. Aktualisiert sich automatisch.");
		e.addProperty("color", arbeiten > 0 ? 0x2ECC71 : 0x95A5A6);
		e.add("fields", felder);
		e.addProperty("timestamp", java.time.Instant.now().toString());
		return e;
	}

	// ================================================================== Nachrichten von der Mod

	static void nachricht(Spieler s, String hook, JsonObject embed) {
		String kanal = s.kanaele.get(KANAL.getOrDefault(hook, "arbeitszeit"));
		if (kanal == null || embed == null) return;
		JsonObject body = new JsonObject();
		body.add("embeds", AzbServer.array(embed));
		SCHREIBEN.submit(() -> rest("POST", "/channels/" + kanal + "/messages", body));
	}

	static void panel(Spieler s, JsonObject embed, JsonArray knoepfe) {
		String kanal = s.kanaele.get(PANEL);
		if (kanal == null || embed == null) return;
		JsonObject body = new JsonObject();
		body.add("embeds", AzbServer.array(embed));
		if (knoepfe != null) body.add("components", knoepfe);
		SCHREIBEN.submit(() -> {
			if (!s.panelNachricht.isEmpty() && rest("PATCH", "/channels/" + kanal + "/messages/" + s.panelNachricht, body).ok()) return;
			Antwort a = rest("POST", "/channels/" + kanal + "/messages", body);
			if (a.ok()) {
				s.panelNachricht = text(a.json().getAsJsonObject(), "id");
				AzbServer.speichern();
			}
		});
	}

	// ================================================================== Slash-Befehle

	private static void befehleRegistrieren() {
		JsonArray l = new JsonArray();
		l.add(befehl("schluessel", "Schlüssel für einen Spieler erzeugen (legt seine Kanäle an)",
				option(3, "spieler", "Minecraft-Name des Spielers", true)));
		l.add(befehl("spieler", "Alle Spieler mit Online-Status anzeigen"));
		l.add(befehl("status", "Aktuellen Stand anzeigen"));
		l.add(befehl("pause", "Schicht pausieren"));
		l.add(befehl("weiter", "Schicht fortsetzen"));
		l.add(befehl("stop", "Schicht beenden"));
		l.add(befehl("auszahlen", "Offenen Lohn als ausgezahlt markieren"));
		l.add(befehl("inventar", "Inventar jetzt senden"));
		l.add(befehl("verwarnungen-reset", "Verwarnungen auf 0 setzen"));
		l.add(befehl("verwarnen", "Eine Verwarnung geben", option(3, "grund", "Grund", false)));
		l.add(befehl("lohn", "Stundenlohn setzen (in Millionen)", option(3, "mio", "z. B. 1,5 = 1,5 Mio pro Stunde", true)));
		JsonObject art = option(3, "art", "Wonach bezahlt wird", true);
		art.add("choices", AzbServer.array(auswahl("Blocklohn (pro platziertem Block)", "bloecke"), auswahl("Stundenlohn", "stunden")));
		l.add(befehl("lohnart", "Zwischen Stundenlohn und Blocklohn umstellen", art));
		l.add(befehl("blockpreis", "Preis pro platziertem Block setzen",
				option(3, "block", "z. B. hopper, glass, stone_bricks oder Oak Planks", true),
				option(3, "preis", "Preis pro Block, z. B. 500 oder 1,5k (0 = kein Geld)", true)));
		l.add(befehl("blockpreise", "Alle Blockpreise anzeigen"));
		l.add(befehl("einstellungen", "Einstellungen anzeigen oder ändern (ohne Optionen = anzeigen)",
				option(3, "lohn", "Stundenlohn in Mio, z. B. 1,5", false),
				option(3, "hauptserver", "Server-Adresse, z. B. hugosmp.net", false),
				zahl("afk", "AFK nach so vielen Sekunden (10–3600)", 10, 3600),
				zahl("erinnerung", "Pausen-Erinnerung in Minuten (0 = aus)", 0, 1440),
				zahl("blockbericht", "Block-Bericht alle X Sekunden (30–3600)", 30, 3600),
				zahl("invbericht", "Inventar-Bericht alle X Minuten (0 = nur Start/Stop/Flags)", 0, 1440),
				zahl("teleport", "Teleport ab so vielen Blöcken = Arbeitszeitbetrug (0 = aus)", 0, 1000000),
				zahl("rueckkehr", "Zeit läuft wieder in diesem Umkreis um den Arbeitspunkt", 10, 10000)));
		l.add(befehl("arbeitspunkt", "Arbeitspunkt auf die aktuelle Position des Spielers setzen"));
		l.add(befehl("erlaubt", "Erlaubte Items anzeigen"));
		l.add(befehl("trennen", "Spieler trennen: Schlüssel wird ungültig, er kann im Spiel wieder alles selbst einstellen"));
		l.add(befehl("erlauben", "Item erlauben", option(3, "item", "Item-ID, z. B. minecraft:oak_planks", true)));
		l.add(befehl("verbieten", "Item verbieten", option(3, "item", "Item-ID, z. B. minecraft:diamond", true)));
		l.add(befehl("hauptserver", "Arbeits-Server setzen", option(3, "adresse", "Server-Adresse", true)));
		JsonObject text = option(3, "text", "Text, höchstens 200 Zeichen", true);
		text.addProperty("max_length", 200);
		l.add(befehl("announce", "Announcement groß auf dem Bildschirm des Spielers anzeigen", text));
		l.add(befehl("nachricht", "Nachricht im Spiel anzeigen", option(3, "text", "Text", true)));
		Antwort a = rest("PUT", "/applications/" + appId + "/guilds/" + konfig.serverId + "/commands", l);
		if (!a.ok()) log("Slash-Befehle nicht registriert: HTTP " + a.code + " " + a.text);
	}

	private static JsonObject befehl(String name, String beschreibung, JsonObject... optionen) {
		JsonObject o = new JsonObject();
		o.addProperty("name", name);
		o.addProperty("description", beschreibung);
		// Für alle sichtbar; ob jemand darf (Admin oder Rolle "Anti AZB"), prüft der Server selbst.
		o.add("default_member_permissions", JsonNull.INSTANCE);
		JsonArray opts = new JsonArray();
		for (JsonObject x : optionen) opts.add(x);
		o.add("options", opts);
		return o;
	}

	private static JsonObject option(int typ, String name, String beschreibung, boolean pflicht) {
		JsonObject o = new JsonObject();
		o.addProperty("type", typ);
		o.addProperty("name", name);
		o.addProperty("description", beschreibung);
		o.addProperty("required", pflicht);
		return o;
	}

	private static JsonObject auswahl(String name, String wert) {
		JsonObject o = new JsonObject();
		o.addProperty("name", name);
		o.addProperty("value", wert);
		return o;
	}

	private static JsonObject zahl(String name, String beschreibung, int min, int max) {
		JsonObject o = option(4, name, beschreibung, false);
		o.addProperty("min_value", min);
		o.addProperty("max_value", max);
		return o;
	}

	// ================================================================== Interaktionen

	private static void interaktion(JsonObject d) {
		String id = text(d, "id");
		String itoken = text(d, "token");
		int typ = d.get("type").getAsInt();
		try {
			if (!konfig.serverId.equals(text(d, "guild_id"))) {
				antworten(id, itoken, "Falscher Server.");
				return;
			}
			if (!istAdmin(d)) {
				log("Abgelehnt: " + benutzer(d) + " hat keine Admin-Rechte und keine Rolle mit \"AZB\" im Namen.");
				antworten(id, itoken, "Das dürfen nur Admins und Mitglieder mit einer Rolle, die **AZB** im Namen hat (z. B. **Anti AZB**).");
				return;
			}
			String befehl;
			Map<String, String> opts = new LinkedHashMap<>();
			JsonObject data = d.getAsJsonObject("data");
			if (typ == 2) {
				befehl = text(data, "name");
				if (data.has("options")) {
					for (JsonElement e : data.getAsJsonArray("options")) opts.put(text(e.getAsJsonObject(), "name"), text(e.getAsJsonObject(), "value"));
				}
			} else if (typ == 3) {
				// Knöpfe und Menüs heißen "azb:befehl" oder "azb:befehl:zusatz"
				String[] teile = text(data, "custom_id").replaceFirst("^azb:", "").split(":", 2);
				befehl = teile[0];
				if (befehl.equals("lohnart") && teile.length == 2) opts.put("art", teile[1]);
				if (befehl.equals("block-neu") || befehl.equals("block-preis") || befehl.equals("announce")) {
					Spieler s = AzbServer.spielerNachKanal(text(d, "channel_id"));
					if (s == null || !s.online()) {
						antworten(id, itoken, "Der Spieler ist gerade nicht im Spiel. Das geht nur, wenn das Spiel läuft.");
						return;
					}
					fensterOeffnen(id, itoken, befehl.equals("announce") ? announceFenster(s.name)
							: preisFenster(d, befehl.equals("block-neu") ? null : data.getAsJsonArray("values").get(0).getAsString()));
					return;
				}
			} else if (typ == 5) { // abgeschicktes Eingabefenster (Blockpreis oder Announcement)
				String[] teile = text(data, "custom_id").replaceFirst("^azb:", "").split(":", 2);
				befehl = teile[0];
				if (teile.length == 2) opts.put("block", teile[1]);
				for (JsonElement r : data.getAsJsonArray("components")) {
					for (JsonElement f : r.getAsJsonObject().getAsJsonArray("components")) {
						opts.put(text(f.getAsJsonObject(), "custom_id"), text(f.getAsJsonObject(), "value"));
					}
				}
			} else {
				return;
			}
			String admin = text(d.getAsJsonObject("member").getAsJsonObject("user"), "username");

			switch (befehl) {
				case "schluessel" -> {
					String name = opts.getOrDefault("spieler", "").trim();
					if (!name.matches("[A-Za-z0-9_]{3,16}")) {
						antworten(id, itoken, "Ungültiger Minecraft-Name.");
						return;
					}
					aufschieben(id, itoken); // Kanäle anlegen kann etwas dauern
					String k = AzbServer.neuerSchluessel(name);
					log("Schlüssel für " + name + " erzeugt von " + admin);
					antwortAendern(itoken, "Schlüssel für **" + name + "** (gib ihn nur diesem Spieler):\n`" + k + "`\n\n"
							+ "API-Adresse: `" + konfig.oeffentlicheAdresse + "`\n"
							+ "Im Spiel: `/antiazb` → Tab **Discord** → beides eintragen → **Speichern & verbinden**.\n"
							+ "Ein neuer Schlüssel macht den alten ungültig.");
				}
				case "spieler" -> antworten(id, itoken, AzbServer.spielerListe());
				default -> {
					Spieler s = AzbServer.spielerNachKanal(text(d, "channel_id"));
					if (s == null) {
						antworten(id, itoken, "Benutze den Befehl in einem Kanal des Spielers (Kategorie 📋 Name).");
						return;
					}
					if (s.schluesselHash.isEmpty()) {
						antworten(id, itoken, "**" + s.name + "** hat keinen Schlüssel. Erzeuge einen mit `/schluessel spieler:" + s.name + "`.");
						return;
					}
					opts.put("_admin", admin);
					AzbServer.weiterleiten(s, befehl, opts, id, itoken);
				}
			}
		} catch (Exception e) {
			log("Interaktion fehlgeschlagen: " + e);
			antworten(id, itoken, "Fehler: " + e.getMessage());
		}
	}

	private static void fensterOeffnen(String id, String itoken, JsonObject fenster) {
		Antwort a = rest("POST", "/interactions/" + id + "/" + itoken + "/callback", fenster);
		if (!a.ok()) log("Eingabefenster konnte nicht geöffnet werden (HTTP " + a.code + ").");
	}

	/** Eingabefenster für ein Announcement: Der Admin schreibt den Text selbst. */
	private static JsonObject announceFenster(String spieler) {
		JsonObject zeile = eingabe("text", "Text (erscheint groß auf dem Bildschirm)", "z. B. Sofort zum Lager kommen!", 200);
		zeile.getAsJsonArray("components").get(0).getAsJsonObject().addProperty("style", 2); // mehrzeilig
		return fenster("azb:announce", "Announcement an " + spieler, AzbServer.array(zeile));
	}

	/** Eingabefenster für einen Blockpreis. {@code block} null = der Admin gibt auch den Block ein. */
	private static JsonObject preisFenster(JsonObject d, String block) {
		String name = "", bisher = "";
		if (block != null) { // Name und bisheriger Preis stehen im Auswahlmenü der Nachricht
			name = block;
			for (JsonElement r : d.getAsJsonObject("message").getAsJsonArray("components")) {
				for (JsonElement k : r.getAsJsonObject().getAsJsonArray("components")) {
					if (!k.getAsJsonObject().has("options")) continue;
					for (JsonElement o : k.getAsJsonObject().getAsJsonArray("options")) {
						if (!block.equals(text(o.getAsJsonObject(), "value"))) continue;
						name = text(o.getAsJsonObject(), "label");
						bisher = text(o.getAsJsonObject(), "description");
					}
				}
			}
		}
		JsonArray reihen = new JsonArray();
		if (block == null) reihen.add(eingabe("block", "Block (ID oder Name)", "z. B. stone_bricks oder Oak Planks", 80));
		reihen.add(eingabe("preis", "Preis pro platziertem Block (0 = kein Geld)",
				bisher.isEmpty() ? "z. B. 500 oder 1,5k" : "Bisher: " + bisher, 20));
		return fenster(block == null ? "azb:blockpreis" : "azb:blockpreis:" + block,
				block == null ? "Eigenen Block hinzufügen" : "Blockpreis: " + name, reihen);
	}

	private static JsonObject fenster(String customId, String titel, JsonArray reihen) {
		JsonObject data = new JsonObject();
		data.addProperty("custom_id", customId);
		data.addProperty("title", titel.length() > 45 ? titel.substring(0, 44) + "…" : titel);
		data.add("components", reihen);
		JsonObject body = new JsonObject();
		body.addProperty("type", 9);
		body.add("data", data);
		return body;
	}

	private static JsonObject eingabe(String feld, String titel, String hinweis, int max) {
		JsonObject t = new JsonObject();
		t.addProperty("type", 4);
		t.addProperty("custom_id", feld);
		t.addProperty("label", titel);
		t.addProperty("style", 1);
		t.addProperty("required", true);
		t.addProperty("min_length", 1);
		t.addProperty("max_length", max);
		t.addProperty("placeholder", hinweis);
		JsonObject r = new JsonObject();
		r.addProperty("type", 1);
		r.add("components", AzbServer.array(t));
		return r;
	}

	private static String benutzer(JsonObject d) {
		try {
			JsonObject u = d.getAsJsonObject("member").getAsJsonObject("user");
			return text(u, "username");
		} catch (Exception e) {
			return "?";
		}
	}

	private static boolean istAdmin(JsonObject d) {
		try {
			if (d.getAsJsonObject("member").has("roles")) {
				Map<String, String> chef = chefRollen();
				for (JsonElement r : d.getAsJsonObject("member").getAsJsonArray("roles")) if (chef.containsKey(r.getAsString())) return true;
			}
			return (Long.parseLong(text(d.getAsJsonObject("member"), "permissions")) & ADMIN) != 0;
		} catch (Exception e) {
			return false;
		}
	}

	/** Sofortige Antwort (nur für den Admin sichtbar). */
	static void antworten(String id, String itoken, String text) {
		JsonObject data = new JsonObject();
		data.addProperty("content", kuerzen(text));
		data.addProperty("flags", 64);
		JsonObject body = new JsonObject();
		body.addProperty("type", 4);
		body.add("data", data);
		rest("POST", "/interactions/" + id + "/" + itoken + "/callback", body);
	}

	/** "Bot denkt nach…" – die eigentliche Antwort kommt später über {@link #antwortAendern}. */
	static void aufschieben(String id, String itoken) {
		JsonObject data = new JsonObject();
		data.addProperty("flags", 64);
		JsonObject body = new JsonObject();
		body.addProperty("type", 5);
		body.add("data", data);
		rest("POST", "/interactions/" + id + "/" + itoken + "/callback", body);
	}

	static void antwortAendern(String itoken, String text) {
		JsonObject body = new JsonObject();
		body.addProperty("content", kuerzen(text));
		rest("PATCH", "/webhooks/" + appId + "/" + itoken + "/messages/@original", body);
	}

	private static String kuerzen(String t) {
		return t.length() > 1900 ? t.substring(0, 1900) + "…" : t;
	}

	// ================================================================== Gateway

	private static void verbinden() {
		try {
			Antwort g = rest("GET", "/gateway/bot", null);
			String url = g.ok() ? text(g.json().getAsJsonObject(), "url") : "wss://gateway.discord.gg";
			HTTP.newWebSocketBuilder().buildAsync(URI.create(url + "/?v=10&encoding=json"), new Zuhoerer())
					.whenComplete((sock, err) -> {
						if (err != null) neuVerbinden(10);
						else synchronized (Discord.class) {
							ws = sock;
						}
					});
		} catch (Exception e) {
			neuVerbinden(10);
		}
	}

	private static void neuVerbinden(int sekunden) {
		synchronized (Discord.class) {
			if (herzschlag != null) herzschlag.cancel(false);
			if (ws != null) ws.abort();
			ws = null;
		}
		log("Gateway getrennt, verbinde in " + sekunden + " s neu…");
		AzbServer.PLAN.schedule(Discord::verbinden, sekunden, TimeUnit.SECONDS);
	}

	private static synchronized void schicken(String text) {
		if (ws == null) return;
		try {
			ws.sendText(text, true).get(10, TimeUnit.SECONDS);
		} catch (Exception e) {
			log("Gateway-Senden fehlgeschlagen: " + e);
		}
	}

	private static final class Zuhoerer implements WebSocket.Listener {
		private final StringBuilder puffer = new StringBuilder();

		@Override
		public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
			puffer.append(data);
			if (last) {
				String t = puffer.toString();
				puffer.setLength(0);
				try {
					verarbeiten(w, JsonParser.parseString(t).getAsJsonObject());
				} catch (Exception e) {
					log("Gateway-Nachricht fehlerhaft: " + e);
				}
			}
			w.request(1);
			return null;
		}

		private void verarbeiten(WebSocket w, JsonObject m) {
			int op = m.get("op").getAsInt();
			if (m.has("s") && !m.get("s").isJsonNull()) seq = m.get("s").getAsInt();
			switch (op) {
				case 10 -> {
					long intervall = m.getAsJsonObject("d").get("heartbeat_interval").getAsLong();
					ackErhalten = true;
					synchronized (Discord.class) {
						ws = w;
						if (herzschlag != null) herzschlag.cancel(false);
						herzschlag = AzbServer.PLAN.scheduleAtFixedRate(() -> {
							if (!ackErhalten) {
								neuVerbinden(5);
								return;
							}
							ackErhalten = false;
							schicken("{\"op\":1,\"d\":" + seq + "}");
						}, (long) (intervall * Math.random()), intervall, TimeUnit.MILLISECONDS);
					}
					JsonObject props = new JsonObject();
					props.addProperty("os", System.getProperty("os.name"));
					props.addProperty("browser", "anti-azb-server");
					props.addProperty("device", "anti-azb-server");
					JsonObject d = new JsonObject();
					d.addProperty("token", konfig.botToken);
					d.addProperty("intents", 1);
					d.add("properties", props);
					JsonObject ident = new JsonObject();
					ident.addProperty("op", 2);
					ident.add("d", d);
					AzbServer.PLAN.execute(() -> schicken(ident.toString()));
				}
				case 11 -> ackErhalten = true;
				case 1 -> AzbServer.PLAN.execute(() -> schicken("{\"op\":1,\"d\":" + seq + "}"));
				case 7, 9 -> neuVerbinden(3);
				case 0 -> {
					String t = text(m, "t");
					if (t.equals("READY")) log("Gateway verbunden. Bot ist online.");
					else if (t.equals("INTERACTION_CREATE")) {
						JsonObject d = m.getAsJsonObject("d");
						Thread.ofVirtual().start(() -> interaktion(d));
					}
				}
				default -> {}
			}
		}

		@Override
		public CompletionStage<?> onClose(WebSocket w, int code, String grund) {
			if (code == 4004) {
				log("Bot-Token ungültig (Gateway 4004).");
				System.exit(1);
			}
			neuVerbinden(5);
			return null;
		}

		@Override
		public void onError(WebSocket w, Throwable error) {
			log("Gateway-Fehler: " + error);
			neuVerbinden(10);
		}
	}

	// ================================================================== REST

	record Antwort(int code, String text) {
		boolean ok() {
			return code >= 200 && code < 300;
		}

		JsonElement json() {
			return JsonParser.parseString(text);
		}
	}

	static Antwort rest(String methode, String pfad, JsonElement body) {
		for (int versuch = 0; versuch < 4; versuch++) {
			try {
				HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(API + pfad))
						.timeout(Duration.ofSeconds(15))
						.header("Authorization", "Bot " + konfig.botToken)
						.header("User-Agent", "DiscordBot (https://github.com/DariDG/anti-azb, 1.0) AntiAZB-Server")
						.header("Content-Type", "application/json");
				b.method(methode, body == null ? HttpRequest.BodyPublishers.noBody()
						: HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
				HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
				if (r.statusCode() == 429) {
					double warten = 1;
					try {
						warten = JsonParser.parseString(r.body()).getAsJsonObject().get("retry_after").getAsDouble();
					} catch (Exception ignored) {}
					Thread.sleep((long) (Math.min(warten, 30) * 1000) + 100);
					continue;
				}
				return new Antwort(r.statusCode(), r.body());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return new Antwort(0, "");
			} catch (Exception e) {
				log("Discord-REST " + methode + " " + pfad + " fehlgeschlagen: " + e);
				return new Antwort(0, "");
			}
		}
		return new Antwort(429, "");
	}
}
