package de.antiazb.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Zentraler Anti-AZB-Server: ein einziger Discord-Bot (nur der Admin kennt den Token) plus eine kleine HTTP-API.
 * Die Mods der Spieler melden sich mit einem Schlüssel an, den ein Admin in Discord mit /schluessel erzeugt.
 *
 * Start: java -jar anti-azb-server.jar   (legt beim ersten Start config.json an)
 */
public final class AzbServer {
	static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final Path KONFIG = Path.of("config.json");
	private static final Path DATEN = Path.of("daten.json");
	/** So lange nach der letzten Anfrage gilt ein Spieler als online. */
	private static final long ONLINE_MS = 45_000;

	static Konfig konfig;
	static Daten daten;
	static final ScheduledExecutorService PLAN = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "AZB-Plan");
		t.setDaemon(true);
		return t;
	});

	/** Befehle, die an eine Mod geschickt wurden und auf Antwort warten (id -> Interaktion). */
	private record Offen(String interaktionsToken, String befehl, String spieler) {}
	private static final Map<String, Offen> OFFEN = new ConcurrentHashMap<>();

	// ================================================================== Daten

	static final class Konfig {
		String botToken = "";
		String serverId = "";
		int port = 8080;
		/** Wie die Spieler die API erreichen, z. B. http://123.45.67.89:8080 (nur für die Anzeige bei /schluessel). */
		String oeffentlicheAdresse = "";
	}

	static final class Daten {
		Map<String, Spieler> spieler = new LinkedHashMap<>();
		/** Übersicht aller Arbeiter: eigene Kategorie mit Kanal und einer Nachricht, die laufend bearbeitet wird. */
		String uebersichtKategorie = "";
		String uebersichtKanal = "";
		String uebersichtNachricht = "";
		/** Discord-Rolle "Anti AZB": darf die Befehle benutzen und sieht alle Spieler-Kanäle. */
		String rolleId = "";
	}

	static final class Spieler {
		String name = "";
		String schluesselHash = "";
		/** Admin hat /trennen benutzt, während der Spieler offline war: beim nächsten Kontakt trennen. */
		boolean getrennt;
		String kategorieId = "";
		Map<String, String> kanaele = new LinkedHashMap<>();
		String panelNachricht = "";
		transient volatile long zuletzt;
		/** Letzte Kurzinfo der Mod: zustand (arbeitet/afk/pause/frei/offline), schicht, heute, offen, server. */
		transient volatile JsonObject info;
		/** Seit wann der aktuelle Zustand gilt. */
		transient volatile long zustandSeit;
		private transient LinkedBlockingQueue<JsonObject> befehle;

		synchronized LinkedBlockingQueue<JsonObject> befehle() {
			if (befehle == null) befehle = new LinkedBlockingQueue<>();
			return befehle;
		}

		boolean online() {
			return System.currentTimeMillis() - zuletzt < ONLINE_MS;
		}
	}

	// ================================================================== Start

	public static void main(String[] args) throws Exception {
		if (!Files.exists(KONFIG)) {
			schreiben(KONFIG, new Konfig());
			System.out.println("""
					config.json wurde angelegt. Trag dort ein:
					  botToken            – Token deines Discord-Bots (Developer Portal → Bot → Reset Token)
					  serverId            – ID deines Discord-Servers (Rechtsklick auf den Server → Server-ID kopieren)
					  port                – Port der API (Standard 8080, in der Firewall freigeben)
					  oeffentlicheAdresse – z. B. http://DEINE-IP:8080 (wird Admins bei /schluessel angezeigt)
					Danach erneut starten.""");
			System.exit(1);
		}
		konfig = lesen(KONFIG, Konfig.class, new Konfig());
		daten = lesen(DATEN, Daten.class, new Daten());
		if (konfig.botToken.isBlank() || !konfig.serverId.matches("\\d{5,25}")) {
			System.out.println("Bitte botToken und serverId in config.json eintragen.");
			System.exit(1);
		}
		if (konfig.oeffentlicheAdresse.isBlank()) konfig.oeffentlicheAdresse = "http://DEINE-SERVER-IP:" + konfig.port;

		Discord.starten();
		Api.starten(konfig.port);
		PLAN.scheduleWithFixedDelay(() -> {
			try {
				Discord.uebersicht();
			} catch (Exception e) {
				log("Übersicht fehlgeschlagen: " + e);
			}
		}, 5, 20, TimeUnit.SECONDS);
		log("Anti-AZB-Server läuft. API auf Port " + konfig.port + ", " + daten.spieler.size() + " Spieler.");
	}

	// ================================================================== Spieler und Schlüssel

	static String schluessel(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	static Spieler spielerNachSchluessel(String klartext) {
		if (klartext == null || klartext.isBlank()) return null;
		String hash = sha256(klartext.trim());
		synchronized (daten) {
			for (Spieler s : daten.spieler.values()) {
				if (!s.schluesselHash.isEmpty() && MessageDigest.isEqual(
						s.schluesselHash.getBytes(StandardCharsets.UTF_8), hash.getBytes(StandardCharsets.UTF_8))) return s;
			}
		}
		return null;
	}

	static Spieler spielerNachKanal(String kanalId) {
		synchronized (daten) {
			for (Spieler s : daten.spieler.values()) {
				if (s.kanaele.containsValue(kanalId) || kanalId.equals(s.kategorieId)) return s;
			}
		}
		return null;
	}

	/** /schluessel: legt den Spieler (mit Kanälen) an oder erneuert seinen Schlüssel. Gibt den Klartext-Schlüssel zurück. */
	static String neuerSchluessel(String name) {
		byte[] b = new byte[24];
		new SecureRandom().nextBytes(b);
		String klartext = "azb_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
		Spieler s;
		synchronized (daten) {
			s = daten.spieler.computeIfAbsent(schluessel(name), k -> new Spieler());
			s.name = name;
			s.schluesselHash = sha256(klartext);
			s.getrennt = false;
		}
		Discord.kanaeleAnlegen(s);
		speichern();
		return klartext;
	}

	// ================================================================== Befehle zwischen Discord und Mod

	/** Ein Admin hat in Discord einen Befehl für diesen Spieler ausgelöst. */
	static void weiterleiten(Spieler s, String befehl, Map<String, String> optionen, String interaktionsId, String interaktionsToken) {
		if (!s.online()) {
			if (befehl.equals("trennen")) {
				synchronized (daten) {
					s.getrennt = true;
				}
				speichern();
				Discord.antworten(interaktionsId, interaktionsToken, "**" + s.name + "** ist gerade nicht im Spiel. Der Schlüssel ist gesperrt. "
						+ "Beim nächsten Spielstart wird die Mod getrennt und der Spieler kann wieder alles selbst einstellen.");
			} else {
				Discord.antworten(interaktionsId, interaktionsToken, "**" + s.name + "** ist gerade nicht im Spiel. Der Befehl geht nur, wenn das Spiel läuft.");
			}
			return;
		}
		Discord.aufschieben(interaktionsId, interaktionsToken);
		String id = UUID.randomUUID().toString();
		OFFEN.put(id, new Offen(interaktionsToken, befehl, schluessel(s.name)));
		JsonObject b = new JsonObject();
		b.addProperty("id", id);
		b.addProperty("befehl", befehl);
		JsonObject o = new JsonObject();
		optionen.forEach(o::addProperty);
		b.add("optionen", o);
		s.befehle().add(b);
		PLAN.schedule(() -> {
			Offen weg = OFFEN.remove(id);
			if (weg != null) Discord.antwortAendern(weg.interaktionsToken(), "Das Spiel von **" + s.name + "** hat nicht geantwortet.");
		}, 25, TimeUnit.SECONDS);
	}

	/** Die Mod hat einen Befehl ausgeführt. */
	static void antwort(Spieler s, String id, String text) {
		Offen o = OFFEN.get(id);
		if (o == null || !o.spieler().equals(schluessel(s.name))) return;
		OFFEN.remove(id);
		Discord.antwortAendern(o.interaktionsToken(), text == null || text.isBlank() ? "Erledigt." : text);
		if (o.befehl().equals("trennen")) {
			synchronized (daten) {
				s.getrennt = true; // bei der nächsten Anfrage der Mod: 403 "getrennt", danach ist der Schlüssel gelöscht
			}
			speichern();
		}
	}

	static String spielerListe() {
		StringBuilder sb = new StringBuilder();
		synchronized (daten) {
			if (daten.spieler.isEmpty()) return "Noch keine Spieler. Lege einen an mit `/schluessel spieler:Name`.";
			for (Spieler s : daten.spieler.values()) {
				sb.append(s.online() ? "🟢 " : "⚫ ").append("**").append(s.name).append("**")
						.append(s.schluesselHash.isEmpty() ? " – kein Schlüssel (getrennt)" : s.getrennt ? " – wird getrennt" : "")
						.append('\n');
			}
		}
		return sb.toString();
	}

	// ================================================================== Hilfen

	static synchronized void speichern() {
		synchronized (daten) {
			schreiben(DATEN, daten);
		}
	}

	private static void schreiben(Path p, Object o) {
		try {
			Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
			Files.writeString(tmp, GSON.toJson(o), StandardCharsets.UTF_8);
			Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			log("Speichern von " + p + " fehlgeschlagen: " + e);
		}
	}

	private static <T> T lesen(Path p, Class<T> typ, T standard) {
		try {
			if (!Files.exists(p)) return standard;
			T t = GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), typ);
			return t == null ? standard : t;
		} catch (Exception e) {
			log("Lesen von " + p + " fehlgeschlagen: " + e);
			return standard;
		}
	}

	static String sha256(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	static String text(JsonObject o, String feld) {
		JsonElement e = o == null ? null : o.get(feld);
		return e == null || e.isJsonNull() ? "" : e.getAsString();
	}

	static JsonArray array(JsonElement... e) {
		JsonArray a = new JsonArray();
		for (JsonElement x : e) a.add(x);
		return a;
	}

	static void log(String text) {
		System.out.println("[" + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + "] " + text);
	}

	private AzbServer() {}
}
