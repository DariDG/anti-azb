package de.antiazb;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.zip.ZipFile;

/**
 * Prüft beim Spielstart das neueste GitHub-Release. Ist es neuer, wird die Jar in den mods-Ordner geladen
 * und die alte Jar beim Beenden des Spiels gelöscht. Ab dem nächsten Start läuft die neue Version.
 */
public final class Updater {
	/** GitHub-Repository im Format besitzer/name. */
	public static final String REPO = "DariDG/anti-azb";

	private static volatile String meldung;

	private Updater() {}

	/** Text für den Chat, wenn ein Update heruntergeladen wurde (sonst null). */
	public static String meldung() {
		String m = meldung;
		meldung = null;
		return m;
	}

	public static void pruefenImHintergrund() {
		Thread t = new Thread(Updater::pruefen, "AntiAZB-Updater");
		t.setDaemon(true);
		t.start();
	}

	private static void pruefen() {
		try {
			ModContainer mod = FabricLoader.getInstance().getModContainer("antiazb").orElse(null);
			if (mod == null) return;
			String aktuell = mod.getMetadata().getVersion().getFriendlyString().replaceFirst("-mc.*$", "");
			// Jar für diese Minecraft-Version: "anti-azb-X.jar" (26.2) oder "anti-azb-mc1.21.11-X.jar"
			String mc = FabricLoader.getInstance().getModContainer("minecraft")
					.map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("");
			String kennung = mc.startsWith("1.") ? "anti-azb-mc" + mc + "-" : null;
			Path jar = mod.getOrigin().getPaths().isEmpty() ? null : mod.getOrigin().getPaths().get(0);
			if (jar == null || !Files.isRegularFile(jar) || !jar.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
				AntiAzbMod.LOG.info("Updater: keine Jar (Entwicklungsumgebung), überspringe.");
				return;
			}

			HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
					.connectTimeout(Duration.ofSeconds(10)).build();
			HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("https://api.github.com/repos/" + REPO + "/releases/latest"))
					.header("Accept", "application/vnd.github+json")
					.header("User-Agent", "anti-azb-updater")
					.timeout(Duration.ofSeconds(15)).build(), HttpResponse.BodyHandlers.ofString());
			if (r.statusCode() != 200) {
				AntiAzbMod.LOG.info("Updater: kein Release gefunden (HTTP {}).", r.statusCode());
				return;
			}
			JsonObject rel = JsonParser.parseString(r.body()).getAsJsonObject();
			String neu = rel.get("tag_name").getAsString().replaceFirst("^[vV]", "");
			if (!istNeuer(neu, aktuell)) {
				AntiAzbMod.LOG.info("Updater: {} ist aktuell.", aktuell);
				return;
			}

			String url = null, dateiname = null;
			for (JsonElement e : rel.getAsJsonArray("assets")) {
				JsonObject a = e.getAsJsonObject();
				String name = a.get("name").getAsString();
				if (!name.endsWith(".jar") || name.contains("sources") || name.contains("server")) continue;
				if (kennung == null ? !name.contains("-mc") : name.startsWith(kennung)) {
					url = a.get("browser_download_url").getAsString();
					dateiname = name;
					break;
				}
			}
			if (url == null || !url.startsWith("https://github.com/" + REPO + "/")) {
				AntiAzbMod.LOG.warn("Updater: Release {} hat keine passende Jar.", neu);
				return;
			}

			Path ziel = jar.resolveSibling(dateiname);
			Path tmp = jar.resolveSibling(dateiname + ".download");
			HttpResponse<InputStream> d = http.send(HttpRequest.newBuilder(URI.create(url))
					.header("User-Agent", "anti-azb-updater").timeout(Duration.ofMinutes(2)).build(),
					HttpResponse.BodyHandlers.ofInputStream());
			if (d.statusCode() != 200) {
				AntiAzbMod.LOG.warn("Updater: Download fehlgeschlagen (HTTP {}).", d.statusCode());
				return;
			}
			try (InputStream in = d.body()) {
				Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
			}
			if (!istGueltigeModJar(tmp)) {
				Files.deleteIfExists(tmp);
				AntiAzbMod.LOG.warn("Updater: heruntergeladene Datei ist keine Anti-AZB-Jar.");
				return;
			}
			Files.move(tmp, ziel, StandardCopyOption.REPLACE_EXISTING);

			if (!ziel.equals(jar)) altJarBeimBeendenLoeschen(jar);
			meldung = "Update auf Version " + neu + " wurde heruntergeladen. Starte das Spiel neu, um es zu benutzen.";
			AntiAzbMod.LOG.info("Updater: {} -> {} heruntergeladen nach {}", aktuell, neu, ziel);
		} catch (Exception e) {
			AntiAzbMod.LOG.warn("Updater fehlgeschlagen: {}", e.toString());
		}
	}

	/** Vergleicht Versionen wie 1.2.10 numerisch. */
	static boolean istNeuer(String neu, String alt) {
		String[] a = neu.split("[.+-]"), b = alt.split("[.+-]");
		for (int i = 0; i < Math.max(a.length, b.length); i++) {
			int x = i < a.length ? zahl(a[i]) : 0, y = i < b.length ? zahl(b[i]) : 0;
			if (x != y) return x > y;
		}
		return false;
	}

	private static int zahl(String s) {
		try {
			return Integer.parseInt(s.replaceAll("\\D", ""));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private static boolean istGueltigeModJar(Path p) {
		try (ZipFile z = new ZipFile(p.toFile())) {
			var e = z.getEntry("fabric.mod.json");
			if (e == null) return false;
			try (InputStream in = z.getInputStream(e)) {
				return new String(in.readAllBytes()).contains("\"antiazb\"");
			}
		} catch (Exception ex) {
			return false;
		}
	}

	/** Windows sperrt geladene Jars, darum löscht ein kleiner Hintergrundprozess sie nach dem Beenden. */
	private static void altJarBeimBeendenLoeschen(Path alt) {
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			try {
				String pfad = alt.toAbsolutePath().toString();
				ProcessBuilder pb;
				if (System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")) {
					String ps = "for($i=0;$i -lt 60;$i++){try{Remove-Item -LiteralPath '" + pfad.replace("'", "''")
							+ "' -Force -ErrorAction Stop;break}catch{Start-Sleep -Seconds 1}}";
					pb = new ProcessBuilder("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps);
				} else {
					pb = new ProcessBuilder("sh", "-c", "sleep 3; rm -f \"$0\"", pfad);
				}
				pb.start();
			} catch (Exception e) {
				AntiAzbMod.LOG.warn("Alte Jar konnte nicht zum Löschen vorgemerkt werden: {}", e.toString());
			}
		}, "AntiAZB-Update-Aufraeumen"));
	}
}
