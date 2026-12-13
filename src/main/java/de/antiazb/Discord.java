package de.antiazb;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Schickt Nachrichten an den Discord-Webhook des Spielers, nacheinander in einem eigenen Thread. */
public final class Discord {
	public static final int GRUEN = 0x2ECC71;
	public static final int GELB = 0xF1C40F;
	public static final int ORANGE = 0xE67E22;
	public static final int ROT = 0xE74C3C;
	public static final int BLAU = 0x3498DB;
	public static final int LILA = 0x9B59B6;

	private static final Pattern WEBHOOK = Pattern.compile(
			"^https://(?:(?:ptb|canary)\\.)?discord(?:app)?\\.com/api/webhooks/\\d+/[\\w-]+$");

	private static final HttpClient HTTP = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(10))
			.build();
	private static final ExecutorService WARTESCHLANGE = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "AntiAZB-Discord");
		t.setDaemon(true);
		return t;
	});

	private Discord() {}

	public static boolean istGueltig(String url) {
		return url != null && WEBHOOK.matcher(url.trim()).matches();
	}

	/** Baut eine Nachricht. Felder per {@link Nachricht#feld} anhängen, dann {@link Nachricht#senden}. */
	public static Nachricht nachricht(String titel, String text, int farbe) {
		return new Nachricht(titel, text, farbe);
	}

	public static void beenden() {
		WARTESCHLANGE.shutdown();
		try {
			WARTESCHLANGE.awaitTermination(5, TimeUnit.SECONDS);
		} catch (InterruptedException ignored) {
			Thread.currentThread().interrupt();
		}
	}

	public static final class Nachricht {
		private final JsonObject embed = new JsonObject();
		private final JsonArray felder = new JsonArray();

		private Nachricht(String titel, String text, int farbe) {
			embed.addProperty("title", titel);
			if (text != null && !text.isEmpty()) embed.addProperty("description", text);
			embed.addProperty("color", farbe);
			embed.addProperty("timestamp", Instant.now().toString());
		}

		public Nachricht feld(String name, String wert, boolean nebeneinander) {
			JsonObject f = new JsonObject();
			f.addProperty("name", name);
			f.addProperty("value", wert);
			f.addProperty("inline", nebeneinander);
			felder.add(f);
			return this;
		}

		/** Das fertige Embed (für Webhook oder Bot). */
		public JsonObject embed(String spieler) {
			if (!felder.isEmpty()) embed.add("fields", felder);
			JsonObject footer = new JsonObject();
			footer.addProperty("text", "Spieler: " + spieler);
			embed.add("footer", footer);
			return embed;
		}

		/** Schickt die Nachricht an die URL. {@code fehler} wird auf dem Discord-Thread aufgerufen. */
		public void senden(String url, String spieler, Consumer<String> fehler) {
			if (!istGueltig(url)) return;
			embed(spieler);

			JsonObject body = new JsonObject();
			body.addProperty("username", "Anti AZB · " + spieler);
			body.addProperty("avatar_url", "https://mc-heads.net/avatar/" + spieler);
			JsonArray embeds = new JsonArray();
			embeds.add(embed);
			body.add("embeds", embeds);
			String json = body.toString();

			WARTESCHLANGE.submit(() -> schicken(url.trim(), json, fehler, 0));
		}
	}

	private static void schicken(String url, String json, Consumer<String> fehler, int versuch) {
		try {
			HttpRequest req = HttpRequest.newBuilder(URI.create(url))
					.timeout(Duration.ofSeconds(15))
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(json))
					.build();
			HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
			int code = res.statusCode();
			if (code == 429 && versuch < 3) {
				// Discord-Ratelimit: warten und nochmal probieren.
				double warten = 1.0;
				try {
					warten = JsonParser.parseString(res.body()).getAsJsonObject().get("retry_after").getAsDouble();
				} catch (Exception ignored) {}
				Thread.sleep((long) (Math.min(warten, 30) * 1000) + 100);
				schicken(url, json, fehler, versuch + 1);
			} else if (code == 401 || code == 404) {
				fehler.accept("Webhook ungültig oder gelöscht (HTTP " + code + "). Bitte mit /arbeit webhook <url> neu setzen.");
			} else if (code >= 300) {
				fehler.accept("Discord hat die Nachricht abgelehnt (HTTP " + code + ").");
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception e) {
			AntiAzbMod.LOG.warn("Discord-Nachricht fehlgeschlagen", e);
			fehler.accept("Discord nicht erreichbar: " + e.getClass().getSimpleName());
		}
	}
}
