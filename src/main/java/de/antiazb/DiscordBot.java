package de.antiazb;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.antiazb.Daten.BotDaten;
import de.antiazb.Daten.Hook;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * Verbindung zum zentralen Anti-AZB-Server (Discord-Bot + API, gehostet vom Admin).
 * Der Spieler trägt nur die API-Adresse und seinen Schlüssel ein; den Bot-Token kennt nur der Server.
 */
public final class DiscordBot {
	private static final String DATEI = "bot.json";

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
			.followRedirects(HttpClient.Redirect.NORMAL).build();
	/** Nachrichten nacheinander senden, damit die Reihenfolge stimmt. */
	private static final ExecutorService SENDEN = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "AntiAZB-API");
		t.setDaemon(true);
		return t;
	});

	private static volatile String adresse = "";
	private static volatile String schluessel = "";
	private static volatile boolean bereit;
	private static volatile boolean aktiv;
	private static volatile String status = "Nicht verbunden";
	private static volatile int generation;
	private static volatile boolean gekoppelt;
	private static volatile boolean schluesselUngueltig;
	private static volatile boolean vergeben;
	private static volatile String letzterFehler = "";

	private static BotDaten daten = new BotDaten();
	private static final List<Map.Entry<Hook, JsonObject>> WARTEND = new ArrayList<>();

	/** Wird auf dem Client-Thread aufgerufen: (Befehl, Optionen) -> Antworttext. */
	private static BiFunction<String, Map<String, String>, String> befehle = (b, o) -> "Nicht bereit.";

	private DiscordBot() {}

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

	/** Einmal erfolgreich verbunden: dann sind die Einstellungen im Spiel gesperrt. */
	public static boolean gekoppelt() {
		return gekoppelt;
	}

	/** Der Server kennt den Schlüssel nicht (falsch eingetippt oder vom Admin erneuert). */
	public static boolean schluesselUngueltig() {
		return schluesselUngueltig;
	}

	/** Der Schlüssel gehört einem anderen Spieler. */
	public static boolean vergeben() {
		return vergeben;
	}

	/** Hebt die Kopplung auf und trennt die Verbindung (nur per Discord-Befehl /trennen). */
	public static void entkoppeln() {
		gekoppelt = false;
		SENDEN.submit(() -> {
			daten.gekoppelt = false;
			daten.tokenHash = "";
			Speicher.speichern(DATEI, daten);
		});
		starten("", "");
	}

	/** Adresse und Schlüssel eingetragen, Verbindung steht oder wird aufgebaut. */
	public static boolean aktiv() {
		return aktiv;
	}

	public static String status() {
		return status;
	}

	/** Startet (oder startet neu). Leerer Schlüssel = aus. */
	public static synchronized void starten(String neueAdresse, String neuerSchluessel) {
		int gen = ++generation;
		aktiv = false;
		bereit = false;
		adresse = neueAdresse == null ? "" : neueAdresse.trim().replaceAll("/+$", "");
		schluessel = neuerSchluessel == null ? "" : neuerSchluessel.trim();
		vergeben = false;
		if (adresse.isEmpty() || schluessel.isEmpty()) {
			status = adresse.isEmpty() ? "Keine API-Adresse eingetragen" : "Kein Schlüssel eingetragen";
			return;
		}
		aktiv = true;
		status = "Verbinde…";
		Thread.ofVirtual().name("AntiAZB-Abruf").start(() -> schleife(gen));
	}

	public static synchronized void stoppen() {
		generation++;
		aktiv = false;
		bereit = false;
		SENDEN.shutdown();
		try {
			SENDEN.awaitTermination(5, TimeUnit.SECONDS);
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
		JsonObject body = new JsonObject();
		body.addProperty("hook", h.name());
		body.add("embed", embed);
		SENDEN.submit(() -> anfrage("POST", "/api/nachricht", body, 15));
	}

	/** Aktualisiert die Panel-Nachricht im Admin-Panel. */
	public static void panel(JsonObject embed, JsonArray knoepfe, JsonObject info) {
		if (!bereit) return;
		JsonObject body = new JsonObject();
		body.add("embed", embed);
		body.add("knoepfe", knoepfe);
		body.add("info", info);
		SENDEN.submit(() -> anfrage("POST", "/api/panel", body, 15));
	}

	// ================================================================== Verbindung (eigener Thread)

	private static void schleife(int gen) {
		while (gen == generation && aktiv) {
			if (!bereit) {
				Antwort a = anfrage("POST", "/api/hallo", new JsonObject(), 15);
				if (gen != generation) return;
				if (!a.ok()) {
					if (!fehlerBehandeln(gen, a)) return;
					schlafen(30);
					continue;
				}
				angemeldet(gen, a);
			}
			Antwort a = anfrage("GET", "/api/befehle", null, 40);
			if (gen != generation) return;
			if (!a.ok()) {
				bereit = false;
				if (!fehlerBehandeln(gen, a)) return;
				schlafen(10);
				continue;
			}
			try {
				for (JsonElement e : a.json().getAsJsonArray()) ausfuehren(e.getAsJsonObject());
			} catch (Exception e) {
				AntiAzbMod.LOG.warn("Befehle vom Server fehlerhaft", e);
			}
		}
	}

	private static void angemeldet(int gen, Antwort a) {
		String server = "Discord";
		try {
			server = a.json().getAsJsonObject().get("server").getAsString();
		} catch (Exception ignored) {}
		bereit = true;
		schluesselUngueltig = false;
		letzterFehler = "";
		status = "Verbunden mit " + server;

		String hash = sha256(schluessel);
		boolean neuGekoppelt = !daten.gekoppelt;
		boolean gewechselt = !daten.tokenHash.isEmpty() && !daten.tokenHash.equals(hash);
		if (neuGekoppelt || gewechselt) {
			daten.gekoppelt = true;
			daten.tokenHash = hash;
			Speicher.speichern(DATEI, daten);
		}
		gekoppelt = true;
		String name = server;
		Minecraft.getInstance().execute(() -> SchichtManager.botEingerichtet(name, neuGekoppelt, gewechselt));

		List<Map.Entry<Hook, JsonObject>> nachholen;
		synchronized (WARTEND) {
			nachholen = new ArrayList<>(WARTEND);
			WARTEND.clear();
		}
		for (Map.Entry<Hook, JsonObject> e : nachholen) senden(e.getKey(), e.getValue());
		Minecraft.getInstance().execute(SchichtManager::panelAktualisieren);
	}

	/** Gibt false zurück, wenn ein erneuter Versuch sinnlos ist. */
	private static boolean fehlerBehandeln(int gen, Antwort a) {
		String fehler = "";
		try {
			fehler = a.json().getAsJsonObject().get("fehler").getAsString();
		} catch (Exception ignored) {}
		if (a.code == 401) {
			schluesselUngueltig = true;
			aktiv = false;
			fehler(gen, "Schlüssel ungültig. Frag einen Admin nach einem neuen (/schluessel) und trag ihn im Menü ein.");
			return false;
		}
		if (a.code == 403 && fehler.equals("getrennt")) {
			aktiv = false;
			Minecraft.getInstance().execute(SchichtManager::vomAdminGetrennt);
			return false;
		}
		if (a.code == 403 && fehler.equals("vergeben")) {
			String wem = "einem anderen Spieler";
			try {
				wem = a.json().getAsJsonObject().get("spieler").getAsString();
			} catch (Exception ignored) {}
			vergeben = true;
			gekoppelt = false;
			aktiv = false;
			fehler(gen, "Dieser Schlüssel gehört " + wem + ". Jeder Spieler braucht seinen eigenen Schlüssel vom Admin.");
			return false;
		}
		fehler(gen, a.code == 0 ? "Server nicht erreichbar (" + adresse + "). Neuer Versuch gleich…"
				: "Server-Fehler (HTTP " + a.code + "). Neuer Versuch gleich…");
		return true;
	}

	private static void ausfuehren(JsonObject b) {
		String id = b.get("id").getAsString();
		String befehl = b.get("befehl").getAsString();
		Map<String, String> opts = new LinkedHashMap<>();
		if (b.has("optionen")) {
			for (Map.Entry<String, JsonElement> e : b.getAsJsonObject("optionen").entrySet()) opts.put(e.getKey(), e.getValue().getAsString());
		}
		String text;
		try {
			text = CompletableFuture.supplyAsync(() -> befehle.apply(befehl, opts), Minecraft.getInstance()).get(10, TimeUnit.SECONDS);
		} catch (Exception e) {
			text = "Das Spiel konnte den Befehl nicht ausführen.";
		}
		JsonObject body = new JsonObject();
		body.addProperty("id", id);
		body.addProperty("text", text);
		SENDEN.submit(() -> anfrage("POST", "/api/antwort", body, 15));
	}

	private static void fehler(int gen, String text) {
		if (gen != generation) return;
		status = text;
		bereit = false;
		if (text.equals(letzterFehler)) return;
		letzterFehler = text;
		AntiAzbMod.LOG.warn("Anti-AZB-Server: {}", text);
		Minecraft.getInstance().execute(() -> SchichtManager.chat("Discord: " + text, ChatFormatting.RED));
	}

	private static void schlafen(int sekunden) {
		try {
			Thread.sleep(sekunden * 1000L);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	// ================================================================== HTTP

	private record Antwort(int code, String text) {
		boolean ok() {
			return code >= 200 && code < 300;
		}

		JsonElement json() {
			return JsonParser.parseString(text);
		}
	}

	private static Antwort anfrage(String methode, String pfad, JsonElement body, int timeoutSek) {
		try {
			HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(adresse + pfad))
					.timeout(Duration.ofSeconds(timeoutSek))
					.header("Authorization", "Bearer " + schluessel)
					.header("X-Spieler", SchichtManager.spieler())
					.header("Content-Type", "application/json");
			b.method(methode, body == null ? HttpRequest.BodyPublishers.noBody()
					: HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
			HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
			return new Antwort(r.statusCode(), r.body());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return new Antwort(0, "");
		} catch (Exception e) {
			AntiAzbMod.LOG.debug("API {} {} fehlgeschlagen: {}", methode, pfad, e.toString());
			return new Antwort(0, "");
		}
	}

	private static String sha256(String text) {
		try {
			byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			return java.util.HexFormat.of().formatHex(h);
		} catch (Exception e) {
			return "";
		}
	}
}
