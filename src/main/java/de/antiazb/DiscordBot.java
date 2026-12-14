package de.antiazb;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.antiazb.Daten.BotDaten;
import de.antiazb.Daten.Hook;
import net.minecraft.client.Minecraft;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * Ein eigener Discord-Bot, der auf dem PC des Spielers läuft (ohne Zusatzbibliotheken).
 * Legt eine Kategorie mit Kanälen für den Spieler an, registriert Slash-Befehle und pflegt das Admin-Panel.
 */
public final class DiscordBot {
	private static final String API = "https://discord.com/api/v10";
	private static final String DATEI = "bot.json";
	/** Administrator: der Bot braucht das Recht, Kanäle und Berechtigungen anzulegen. */
	private static final String EINLADE_RECHTE = "8";
	private static final long ADMIN = 8L;
	/** Standard-Discord-Server (wird benutzt, wenn im Menü keine Server-ID eingetragen ist). */
	public static final String STANDARD_SERVER = "1524556721526276207";
	/** Die zuletzt im Menü eingetragene Server-ID (für den Einladungslink). */
	private static volatile String wunschServer = "";

	/** Kanalname je Webhook-Art. */
	private static final Map<Hook, String> KANAL = Map.of(Hook.HAUPT, "arbeitszeit", Hook.BLOCK, "bloecke", Hook.INVENTAR, "inventar");
	private static final String PANEL = "admin-panel";

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
			.followRedirects(HttpClient.Redirect.NORMAL).build();
	private static final ExecutorService REST = Executors.newSingleThreadExecutor(r -> daemon(r, "AntiAZB-Bot-REST"));
	private static final ScheduledExecutorService PLAN = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "AntiAZB-Bot-Gateway"));

	private static volatile String token = "";
	private static volatile boolean bereit;
	private static volatile boolean aktiv;
	private static volatile String status = "Nicht verbunden";
	private static volatile String appId = "";
	private static volatile String botId = "";
	/** Der eingetragene Bot gehört schon einem anderen Spieler. */
	private static volatile boolean vergeben;

	public static boolean vergeben() {
		return vergeben;
	}
	private static volatile int generation;

	private static BotDaten daten = new BotDaten();
	private static volatile boolean gekoppelt;
	private static volatile boolean tokenUngueltig;
	private static WebSocket ws;
	private static ScheduledFuture<?> herzschlag;
	private static volatile Integer seq;
	private static volatile boolean ackErhalten = true;
	private static final java.util.List<Map.Entry<Hook, JsonObject>> WARTEND = new java.util.ArrayList<>();

	/** Wird auf dem Client-Thread aufgerufen: (Befehl, Optionen) -> Antworttext. */
	private static BiFunction<String, Map<String, String>, String> befehle = (b, o) -> "Nicht bereit.";

	private DiscordBot() {}

	private static Thread daemon(Runnable r, String name) {
		Thread t = new Thread(r, name);
		t.setDaemon(true);
		return t;
	}

	// ================================================================== öffentlich

	public static void befehleSetzen(BiFunction<String, Map<String, String>, String> f) {
		befehle = f;
	}

	public static boolean bereit() {
		return bereit;
	}

	/** Lädt bot.json (beim Spielstart, vor {@link #starten}). */
	public static synchronized void laden() {
		daten = Speicher.laden(DATEI, BotDaten.class, new BotDaten());
		gekoppelt = daten.gekoppelt;
	}

	/** Der Bot wurde einmal erfolgreich eingerichtet. Dann sind die Einstellungen im Spiel gesperrt. */
	public static boolean gekoppelt() {
		return gekoppelt;
	}

	/** Discord hat den Token abgelehnt (z. B. im Developer Portal zurückgesetzt). */
	public static boolean tokenUngueltig() {
		return tokenUngueltig;
	}

	public static String guildId() {
		return daten.guildId;
	}

	/** Hebt die Kopplung auf und schaltet den Bot ab (nur per Discord-Befehl /trennen). */
	public static void entkoppeln() {
		gekoppelt = false;
		REST.submit(() -> {
			daten.gekoppelt = false;
			daten.tokenHash = "";
			Speicher.speichern(DATEI, daten);
		});
		starten("", "");
	}

	/** Token eingetragen und Bot läuft oder verbindet gerade. */
	public static boolean aktiv() {
		return aktiv;
	}

	public static String status() {
		return status;
	}

	public static String einladeLink() {
		// Gekoppelter Server > im Menü eingetragene Server-ID > Standard-Server
		String server = daten.gekoppelt && !daten.guildId.isEmpty() ? daten.guildId
				: !wunschServer.isEmpty() ? wunschServer : STANDARD_SERVER;
		return appId.isEmpty() ? "" : "https://discord.com/oauth2/authorize?client_id=" + appId
				+ "&scope=bot%20applications.commands&permissions=" + EINLADE_RECHTE
				+ "&guild_id=" + server + "&disable_guild_select=true";
	}

	/** Startet (oder startet neu) mit diesem Token. Leerer Token = Bot aus. */
	public static synchronized void starten(String neuerToken, String guildWunsch) {
		stoppenIntern();
		token = neuerToken == null ? "" : neuerToken.trim();
		wunschServer = guildWunsch == null ? "" : guildWunsch.trim();
		if (token.isEmpty()) {
			status = "Kein Bot-Token eingetragen";
			return;
		}
		aktiv = true;
		vergeben = false;
		int gen = ++generation;
		status = "Verbinde…";
		REST.submit(() -> einrichten(gen, guildWunsch == null ? "" : guildWunsch.trim()));
	}

	public static synchronized void stoppen() {
		stoppenIntern();
		REST.shutdown();
		try {
			REST.awaitTermination(5, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/** Schickt ein Embed in den passenden Kanal des Spielers. */
	public static void senden(Hook h, JsonObject embed) {
		if (!aktiv) return;
		if (!bereit) { // bis zur Verbindung aufheben
			synchronized (WARTEND) {
				if (WARTEND.size() < 50) WARTEND.add(Map.entry(h, embed));
			}
			return;
		}
		REST.submit(() -> {
			String kanal = daten.kanaele.get(KANAL.get(h));
			if (kanal == null) return;
			JsonObject body = new JsonObject();
			JsonArray embeds = new JsonArray();
			embeds.add(embed);
			body.add("embeds", embeds);
			rest("POST", "/channels/" + kanal + "/messages", body);
		});
	}

	/** Aktualisiert die Panel-Nachricht (oder legt sie neu an). */
	public static void panel(JsonObject embed, JsonArray knoepfe) {
		if (!bereit) return;
		REST.submit(() -> {
			String kanal = daten.kanaele.get(PANEL);
			if (kanal == null) return;
			JsonObject body = new JsonObject();
			JsonArray embeds = new JsonArray();
			embeds.add(embed);
			body.add("embeds", embeds);
			body.add("components", knoepfe);
			if (!daten.panelNachricht.isEmpty()) {
				Antwort a = rest("PATCH", "/channels/" + kanal + "/messages/" + daten.panelNachricht, body);
				if (a.ok()) return;
			}
			Antwort a = rest("POST", "/channels/" + kanal + "/messages", body);
			if (a.ok()) {
				daten.panelNachricht = a.json().getAsJsonObject().get("id").getAsString();
				Speicher.speichern(DATEI, daten);
			}
		});
	}

	// ================================================================== Einrichtung (REST-Thread)

	private static void einrichten(int gen, String guildWunsch) {
		try {
			// Ein gekoppelter Bot bleibt auf seinem Server, sonst gilt der Standard-Server.
			if (daten.gekoppelt && !daten.guildId.isEmpty()) guildWunsch = daten.guildId;
			if (guildWunsch.isEmpty()) guildWunsch = STANDARD_SERVER;

			Antwort ich = rest("GET", "/users/@me", null);
			if (ich.code == 401) {
				tokenUngueltig = true;
				fehler(gen, "Bot-Token ungültig." + (daten.gekoppelt ? " Neuen Token im Menü eintragen." : ""));
				return;
			}
			tokenUngueltig = false;
			if (!ich.ok()) {
				fehler(gen, "Discord nicht erreichbar (HTTP " + ich.code + ").");
				return;
			}
			botId = ich.json().getAsJsonObject().get("id").getAsString();
			appId = rest("GET", "/oauth2/applications/@me", null).json().getAsJsonObject().get("id").getAsString();

			// Server bestimmen und prüfen, ob der Bot dort ist und Admin-Rechte hat
			Antwort gl = rest("GET", "/users/@me/guilds", null);
			if (!gl.ok()) {
				fehlerMitNeuversuch(gen, guildWunsch, "Serverliste nicht abrufbar (HTTP " + gl.code + ").");
				return;
			}
			JsonArray guilds = gl.json().getAsJsonArray();
			JsonObject gefunden = null;
			if (guildWunsch.isEmpty()) {
				if (guilds.isEmpty()) {
					fehlerMitNeuversuch(gen, guildWunsch, "Bot ist auf keinem Discord-Server. Mit dem Einladungslink einladen.");
					return;
				}
				if (guilds.size() > 1) {
					fehler(gen, "Bot ist auf " + guilds.size() + " Servern. Trag die Server-ID im Menü ein.");
					return;
				}
				gefunden = guilds.get(0).getAsJsonObject();
			} else {
				for (JsonElement e : guilds) {
					if (guildWunsch.equals(e.getAsJsonObject().get("id").getAsString())) gefunden = e.getAsJsonObject();
				}
				if (gefunden == null) {
					fehlerMitNeuversuch(gen, guildWunsch, guilds.isEmpty()
							? "Bot ist auf keinem Discord-Server. Mit dem Einladungslink einladen."
							: "Bot ist noch nicht auf dem Discord-Server (ID " + guildWunsch + "). Mit dem Einladungslink einladen.");
					return;
				}
			}
			String guild = gefunden.get("id").getAsString();
			String guildName = gefunden.has("name") ? gefunden.get("name").getAsString() : guild;
			long rechte = 0;
			try {
				rechte = Long.parseLong(gefunden.get("permissions").getAsString());
			} catch (Exception ignored) {}
			if ((rechte & ADMIN) == 0) {
				fehlerMitNeuversuch(gen, guildWunsch, "Bot hat auf \"" + guildName
						+ "\" keine Admin-Rechte. Gib der Bot-Rolle \"Administrator\" oder lade ihn mit dem Link neu ein.");
				return;
			}
			if (!guild.equals(daten.guildId)) {
				daten = new BotDaten();
				daten.guildId = guild;
			}

			kanaeleAnlegen(guild);
			befehleRegistrieren(guild);

			String hash = sha256(token);
			boolean neuGekoppelt = !daten.gekoppelt;
			boolean tokenGewechselt = !daten.tokenHash.isEmpty() && !daten.tokenHash.equals(hash);
			daten.gekoppelt = true;
			daten.tokenHash = hash;
			gekoppelt = true;
			Speicher.speichern(DATEI, daten);
			Minecraft.getInstance().execute(() -> SchichtManager.botEingerichtet(guildName, neuGekoppelt, tokenGewechselt));
			if (gen != generation) return;
			verbinden(gen);
		} catch (BotVergeben e) {
			gekoppelt = false;
			vergeben = true;
			fehler(gen, "Dieser Bot gehört schon " + e.getMessage() + ". Jeder Spieler braucht seinen eigenen Bot: "
					+ "erstelle im Discord Developer Portal einen neuen und trag dessen Token ein.");
			aktiv = false;
		} catch (Exception e) {
			AntiAzbMod.LOG.error("Bot-Einrichtung fehlgeschlagen", e);
			fehlerMitNeuversuch(gen, guildWunsch, "Fehler bei der Einrichtung: " + e.getMessage());
		}
	}

	/** Zeigt den Fehler und versucht es in 30 s automatisch nochmal (z. B. nachdem der Bot eingeladen wurde). */
	private static void fehlerMitNeuversuch(int gen, String guildWunsch, String text) {
		fehler(gen, text + " Neuer Versuch in 30 s…");
		if (gen != generation || !aktiv) return;
		PLAN.schedule(() -> {
			if (gen == generation && aktiv) {
				status = "Versuche erneut…";
				REST.submit(() -> einrichten(gen, guildWunsch));
			}
		}, 30, TimeUnit.SECONDS);
	}

	/** Der Bot ist schon einem anderen Spieler zugeordnet. */
	private static final class BotVergeben extends RuntimeException {
		BotVergeben(String spieler) {
			super(spieler);
		}
	}

	private static void kanaeleAnlegen(String guild) {
		String spieler = SchichtManager.spieler();
		Antwort liste = rest("GET", "/guilds/" + guild + "/channels", null);
		if (!liste.ok()) throw new IllegalStateException("Kanalliste nicht abrufbar (HTTP " + liste.code + "). Hat der Bot Admin-Rechte?");
		Map<String, JsonObject> vorhanden = new LinkedHashMap<>();
		for (JsonElement e : liste.json().getAsJsonArray()) {
			JsonObject c = e.getAsJsonObject();
			vorhanden.put(c.get("id").getAsString(), c);
		}

		// Jeder Spieler braucht seinen eigenen Bot: gehört diesem Bot schon die Kategorie eines anderen Spielers, abbrechen.
		String meinName = "📋 " + spieler;
		for (JsonObject c : vorhanden.values()) {
			if (c.get("type").getAsInt() != 4 || !c.has("permission_overwrites")) continue;
			String n = c.get("name").getAsString();
			if (!n.startsWith("📋 ") || n.equals(meinName)) continue;
			for (JsonElement o : c.getAsJsonArray("permission_overwrites")) {
				if (botId.equals(o.getAsJsonObject().get("id").getAsString())) throw new BotVergeben(n.substring(3));
			}
		}

		// Kategorie: privat (nur Admins und der Bot sehen sie)
		JsonArray rechte = new JsonArray();
		rechte.add(recht(guild, 0, "0", "1024"));                               // @everyone: nicht sehen
		rechte.add(recht(botId, 1, String.valueOf(1024 | 2048 | 16384 | 65536), "0")); // Bot: sehen, schreiben, Embeds, Verlauf

		// Gespeicherte Kategorie gehört einem anderen Spieler (z. B. zweiter Account am selben PC): neu anlegen.
		JsonObject alt = vorhanden.get(daten.kategorieId);
		if (alt != null && !meinName.equals(alt.get("name").getAsString())) {
			daten.kategorieId = "";
			daten.kanaele.clear();
			daten.panelNachricht = "";
		}
		if (!vorhanden.containsKey(daten.kategorieId)) {
			daten.kategorieId = "";
			String name = "📋 " + spieler;
			for (JsonObject c : vorhanden.values()) {
				if (c.get("type").getAsInt() == 4 && name.equals(c.get("name").getAsString())) daten.kategorieId = c.get("id").getAsString();
			}
			if (daten.kategorieId.isEmpty()) {
				JsonObject body = new JsonObject();
				body.addProperty("name", name);
				body.addProperty("type", 4);
				body.add("permission_overwrites", rechte);
				daten.kategorieId = erstellen(guild, body);
			}
		}

		String[] namen = {"arbeitszeit", "bloecke", "inventar", PANEL};
		String[] themen = {"Arbeitszeit, Pausen, AFK, Server-Wechsel, Verwarnungen und Lohn",
				"Block-Bericht: letzte Blöcke und Blöcke pro Stunde",
				"Inventar-Berichte und verdächtige Items",
				"Live-Übersicht: was " + spieler + " bekommt, mit Buttons"};
		for (int i = 0; i < namen.length; i++) {
			String id = daten.kanaele.get(namen[i]);
			if (id != null && vorhanden.containsKey(id)) continue;
			id = null;
			for (JsonObject c : vorhanden.values()) {
				if (c.get("type").getAsInt() == 0 && namen[i].equals(c.get("name").getAsString())
						&& c.has("parent_id") && !c.get("parent_id").isJsonNull() && daten.kategorieId.equals(c.get("parent_id").getAsString())) {
					id = c.get("id").getAsString();
				}
			}
			if (id == null) {
				JsonObject body = new JsonObject();
				body.addProperty("name", namen[i]);
				body.addProperty("type", 0);
				body.addProperty("topic", themen[i]);
				body.addProperty("parent_id", daten.kategorieId);
				body.add("permission_overwrites", rechte);
				id = erstellen(guild, body);
				if (namen[i].equals(PANEL)) daten.panelNachricht = "";
			}
			daten.kanaele.put(namen[i], id);
		}
	}

	private static String erstellen(String guild, JsonObject body) {
		Antwort a = rest("POST", "/guilds/" + guild + "/channels", body);
		if (!a.ok()) throw new IllegalStateException("Kanal konnte nicht angelegt werden (HTTP " + a.code + "). Hat der Bot Admin-Rechte?");
		return a.json().getAsJsonObject().get("id").getAsString();
	}

	private static JsonObject recht(String id, int typ, String erlauben, String verbieten) {
		JsonObject o = new JsonObject();
		o.addProperty("id", id);
		o.addProperty("type", typ);
		o.addProperty("allow", erlauben);
		o.addProperty("deny", verbieten);
		return o;
	}

	private static void befehleRegistrieren(String guild) {
		JsonArray liste = new JsonArray();
		liste.add(befehl("status", "Aktuellen Stand anzeigen"));
		liste.add(befehl("pause", "Schicht pausieren"));
		liste.add(befehl("weiter", "Schicht fortsetzen"));
		liste.add(befehl("stop", "Schicht beenden"));
		liste.add(befehl("auszahlen", "Offenen Lohn als ausgezahlt markieren"));
		liste.add(befehl("inventar", "Inventar jetzt senden"));
		liste.add(befehl("verwarnungen-reset", "Verwarnungen auf 0 setzen"));
		liste.add(befehl("verwarnen", "Eine Verwarnung geben", option(3, "grund", "Grund", false)));
		liste.add(befehl("lohn", "Stundenlohn setzen (in Millionen)", option(3, "mio", "z. B. 1,5 = 1,5 Mio pro Stunde", true)));
		liste.add(befehl("einstellungen", "Einstellungen anzeigen oder ändern (ohne Optionen = anzeigen)",
				option(3, "lohn", "Stundenlohn in Mio, z. B. 1,5", false),
				option(3, "hauptserver", "Server-Adresse, z. B. hugosmp.net", false),
				zahl("afk", "AFK nach so vielen Sekunden (10–3600)", 10, 3600),
				zahl("erinnerung", "Pausen-Erinnerung in Minuten (0 = aus)", 0, 1440),
				zahl("blockbericht", "Block-Bericht alle X Sekunden (30–3600)", 30, 3600),
				zahl("invbericht", "Inventar-Bericht alle X Minuten (0 = nur Start/Stop/Flags)", 0, 1440)));
		liste.add(befehl("erlaubt", "Erlaubte Items anzeigen"));
		liste.add(befehl("trennen", "Bot trennen: Spieler kann danach im Spiel wieder alles selbst einstellen"));
		liste.add(befehl("erlauben", "Item erlauben", option(3, "item", "Item-ID, z. B. minecraft:oak_planks", true)));
		liste.add(befehl("verbieten", "Item verbieten", option(3, "item", "Item-ID, z. B. minecraft:diamond", true)));
		liste.add(befehl("hauptserver", "Arbeits-Server setzen", option(3, "adresse", "Server-Adresse", true)));
		liste.add(befehl("nachricht", "Nachricht im Spiel anzeigen", option(3, "text", "Text", true)));
		Antwort a = rest("PUT", "/applications/" + appId + "/guilds/" + guild + "/commands", liste);
		if (!a.ok()) AntiAzbMod.LOG.warn("Slash-Befehle nicht registriert: HTTP {} {}", a.code, a.text);
	}

	private static JsonObject befehl(String name, String beschreibung, JsonObject... optionen) {
		JsonObject o = new JsonObject();
		o.addProperty("name", name);
		o.addProperty("description", beschreibung);
		o.addProperty("default_member_permissions", String.valueOf(ADMIN));
		JsonArray opts = new JsonArray();
		for (JsonObject x : optionen) opts.add(x);
		o.add("options", opts);
		return o;
	}

	private static JsonObject zahl(String name, String beschreibung, int min, int max) {
		JsonObject o = option(4, name, beschreibung, false);
		o.addProperty("min_value", min);
		o.addProperty("max_value", max);
		return o;
	}

	private static String sha256(String text) {
		try {
			byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			return java.util.HexFormat.of().formatHex(h);
		} catch (Exception e) {
			return "";
		}
	}

	private static JsonObject option(int typ, String name, String beschreibung, boolean pflicht) {
		JsonObject o = new JsonObject();
		o.addProperty("type", typ);
		o.addProperty("name", name);
		o.addProperty("description", beschreibung);
		o.addProperty("required", pflicht);
		return o;
	}

	private static volatile String letzterFehler = "";

	private static void fehler(int gen, String text) {
		if (gen != generation) return;
		status = text;
		bereit = false;
		if (text.equals(letzterFehler)) return;
		letzterFehler = text;
		AntiAzbMod.LOG.warn("Discord-Bot: {}", text);
		Minecraft.getInstance().execute(() -> SchichtManager.chat("Discord-Bot: " + text, net.minecraft.ChatFormatting.RED));
	}

	// ================================================================== Gateway

	private static void verbinden(int gen) {
		if (gen != generation || !aktiv) return;
		try {
			Antwort g = rest("GET", "/gateway/bot", null);
			String url = g.ok() ? g.json().getAsJsonObject().get("url").getAsString() : "wss://gateway.discord.gg";
			HTTP.newWebSocketBuilder().buildAsync(URI.create(url + "/?v=10&encoding=json"), new Zuhoerer(gen))
					.whenComplete((sock, err) -> {
						if (err != null) neuVerbinden(gen, 10);
						else synchronized (DiscordBot.class) {
							if (gen == generation) ws = sock;
							else sock.abort();
						}
					});
		} catch (Exception e) {
			neuVerbinden(gen, 10);
		}
	}

	private static void neuVerbinden(int gen, int sekunden) {
		bereit = false;
		synchronized (DiscordBot.class) {
			if (herzschlag != null) herzschlag.cancel(false);
		}
		if (gen != generation || !aktiv) return;
		status = "Verbindung verloren, verbinde neu…";
		PLAN.schedule(() -> verbinden(gen), sekunden, TimeUnit.SECONDS);
	}

	private static synchronized void stoppenIntern() {
		generation++;
		aktiv = false;
		bereit = false;
		if (herzschlag != null) herzschlag.cancel(false);
		if (ws != null) {
			ws.abort();
			ws = null;
		}
	}

	private static synchronized void schicken(String text) {
		WebSocket w = ws;
		if (w == null) return;
		try {
			w.sendText(text, true).get(10, TimeUnit.SECONDS);
		} catch (Exception e) {
			AntiAzbMod.LOG.warn("Gateway-Senden fehlgeschlagen", e);
		}
	}

	private static final class Zuhoerer implements WebSocket.Listener {
		private final int gen;
		private final StringBuilder puffer = new StringBuilder();

		Zuhoerer(int gen) {
			this.gen = gen;
		}

		@Override
		public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
			puffer.append(data);
			if (last) {
				String text = puffer.toString();
				puffer.setLength(0);
				try {
					verarbeiten(w, JsonParser.parseString(text).getAsJsonObject());
				} catch (Exception e) {
					AntiAzbMod.LOG.warn("Gateway-Nachricht fehlerhaft", e);
				}
			}
			w.request(1);
			return null;
		}

		private void verarbeiten(WebSocket w, JsonObject m) {
			if (gen != generation) return;
			int op = m.get("op").getAsInt();
			if (m.has("s") && !m.get("s").isJsonNull()) seq = m.get("s").getAsInt();
			switch (op) {
				case 10 -> { // Hello
					long intervall = m.getAsJsonObject("d").get("heartbeat_interval").getAsLong();
					ackErhalten = true;
					synchronized (DiscordBot.class) {
						ws = w;
						if (herzschlag != null) herzschlag.cancel(false);
						herzschlag = PLAN.scheduleAtFixedRate(() -> {
							if (!ackErhalten) { // Zombie-Verbindung
								w.abort();
								neuVerbinden(gen, 5);
								return;
							}
							ackErhalten = false;
							schicken("{\"op\":1,\"d\":" + seq + "}");
						}, (long) (intervall * Math.random()), intervall, TimeUnit.MILLISECONDS);
					}
					JsonObject props = new JsonObject();
					props.addProperty("os", System.getProperty("os.name"));
					props.addProperty("browser", "anti-azb");
					props.addProperty("device", "anti-azb");
					JsonObject d = new JsonObject();
					d.addProperty("token", token);
					d.addProperty("intents", 1);
					d.add("properties", props);
					JsonObject ident = new JsonObject();
					ident.addProperty("op", 2);
					ident.add("d", d);
					PLAN.execute(() -> schicken(ident.toString()));
				}
				case 11 -> ackErhalten = true;
				case 1 -> PLAN.execute(() -> schicken("{\"op\":1,\"d\":" + seq + "}"));
				case 7, 9 -> { // Reconnect / Invalid Session
					w.abort();
					neuVerbinden(gen, 3);
				}
				case 0 -> {
					String t = m.get("t").getAsString();
					if (t.equals("READY")) {
						bereit = true;
						String name = m.getAsJsonObject("d").getAsJsonObject("user").get("username").getAsString();
						status = "Verbunden als " + name;
						tokenUngueltig = false;
						letzterFehler = "";
						java.util.List<Map.Entry<Hook, JsonObject>> nachholen;
						synchronized (WARTEND) {
							nachholen = new java.util.ArrayList<>(WARTEND);
							WARTEND.clear();
						}
						for (Map.Entry<Hook, JsonObject> e : nachholen) senden(e.getKey(), e.getValue());
						Minecraft.getInstance().execute(SchichtManager::panelAktualisieren);
					} else if (t.equals("INTERACTION_CREATE")) {
						JsonObject d = m.getAsJsonObject("d");
						CompletableFuture.runAsync(() -> interaktion(d));
					}
				}
				default -> {}
			}
		}

		@Override
		public CompletionStage<?> onClose(WebSocket w, int code, String grund) {
			if (gen != generation) return null;
			if (code == 4004) {
				tokenUngueltig = true;
				fehler(gen, "Bot-Token ungültig." + (daten.gekoppelt ? " Neuen Token im Menü eintragen." : ""));
				aktiv = false;
			} else if (code == 4014) {
				fehler(gen, "Gateway-Intent nicht erlaubt.");
				aktiv = false;
			} else {
				neuVerbinden(gen, 5);
			}
			return null;
		}

		@Override
		public void onError(WebSocket w, Throwable error) {
			AntiAzbMod.LOG.warn("Gateway-Fehler", error);
			neuVerbinden(gen, 10);
		}
	}

	// ================================================================== Slash-Befehle und Buttons

	private static void interaktion(JsonObject d) {
		String id = d.get("id").getAsString();
		String itoken = d.get("token").getAsString();
		int typ = d.get("type").getAsInt();
		String antwort;
		try {
			if (!d.has("guild_id") || !daten.guildId.equals(d.get("guild_id").getAsString())) {
				antwort = "Falscher Server.";
			} else if (!istAdmin(d)) {
				antwort = "Nur Admins dürfen das.";
			} else {
				String befehl;
				Map<String, String> opts = new LinkedHashMap<>();
				JsonObject data = d.getAsJsonObject("data");
				if (typ == 2) {
					befehl = data.get("name").getAsString();
					if (data.has("options")) {
						for (JsonElement e : data.getAsJsonArray("options")) {
							JsonObject o = e.getAsJsonObject();
							opts.put(o.get("name").getAsString(), o.get("value").getAsString());
						}
					}
				} else if (typ == 3) {
					befehl = data.get("custom_id").getAsString().replaceFirst("^azb:", "");
				} else {
					return;
				}
				String admin = d.getAsJsonObject("member").getAsJsonObject("user").get("username").getAsString();
				opts.put("_admin", admin);
				final String b = befehl;
				antwort = CompletableFuture.supplyAsync(() -> befehle.apply(b, opts), Minecraft.getInstance())
						.get(2500, TimeUnit.MILLISECONDS);
			}
		} catch (Exception e) {
			antwort = "Das Spiel hat nicht rechtzeitig geantwortet.";
		}
		JsonObject data = new JsonObject();
		data.addProperty("content", antwort.length() > 1900 ? antwort.substring(0, 1900) + "…" : antwort);
		data.addProperty("flags", 64); // nur für den Admin sichtbar
		JsonObject body = new JsonObject();
		body.addProperty("type", 4);
		body.add("data", data);
		rest("POST", "/interactions/" + id + "/" + itoken + "/callback", body);
	}

	private static boolean istAdmin(JsonObject d) {
		try {
			long rechte = Long.parseLong(d.getAsJsonObject("member").get("permissions").getAsString());
			return (rechte & ADMIN) != 0;
		} catch (Exception e) {
			return false;
		}
	}

	// ================================================================== REST

	private record Antwort(int code, String text) {
		boolean ok() {
			return code >= 200 && code < 300;
		}

		JsonElement json() {
			return JsonParser.parseString(text);
		}
	}

	private static Antwort rest(String methode, String pfad, JsonElement body) {
		for (int versuch = 0; versuch < 4; versuch++) {
			try {
				HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(API + pfad))
						.timeout(Duration.ofSeconds(15))
						.header("Authorization", "Bot " + token)
						.header("User-Agent", "DiscordBot (https://github.com, 1.0) AntiAZB")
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
				AntiAzbMod.LOG.warn("Discord-REST {} {} fehlgeschlagen: {}", methode, pfad, e.toString());
				return new Antwort(0, "");
			}
		}
		return new Antwort(429, "");
	}

}
