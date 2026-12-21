package de.antiazb;

import de.antiazb.Daten.Eintrag;
import de.antiazb.Daten.Einstellungen;
import de.antiazb.Daten.Hook;
import de.antiazb.Daten.Schicht;
import de.antiazb.Daten.Statistik;
import de.antiazb.Daten.Status;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Die ganze Logik: Schicht, Pausen, AFK, Blöcke, Server, Lohn, Inventar. Läuft nur auf dem Client-Thread. */
public final class SchichtManager {
	private static final String CONFIG = "config.json";
	private static final String SCHICHT = "schicht.json";
	private static final String STATISTIK = "statistik.json";
	private static final DateTimeFormatter SEKUNDEN = DateTimeFormatter.ofPattern("HH:mm:ss");
	public static final int WARNUNGEN_BIS_ABZUG = 3;

	private static Einstellungen cfg = new Einstellungen();
	private static Statistik statistik = new Statistik();
	private static Schicht s;

	// Bewegungserkennung
	private static boolean hatPosition;
	private static double lx, ly, lz;
	private static float lyaw, lpitch;
	private static long letzteAktivitaet;
	/** Spieler war tot: der nächste große Sprung ist der Respawn, kein Teleport. */
	private static boolean gestorben;
	private static int ticks;

	// Berichte
	private static long letzterBlockBericht;
	private static int gesetztSeitBericht;
	private static long letzterInvBericht;

	// Server
	private static String aktuellerServer = "";
	private static boolean joinOffen;
	private static String letzteHauptPos = "unbekannt";

	// Inventar: verdächtige Items beim letzten Check (null = neu einlesen ohne Flag)
	private static Map<Item, Integer> invVorher;

	private static boolean menuOeffnen;
	private static int panelTicks;

	/** So lange (Ticks) warten, ob der Server den Block behält. In geschützten Gebieten verschwindet er wieder. */
	private static final int BESTAETIGUNG = 30;
	private record Platzierung(BlockPos[] orte, BlockState[] vorher, Block block, int start, boolean bezahlt) {}
	private static final List<Platzierung> offen = new ArrayList<>();
	/** Schon gezählte Änderungen, damit mehrere Klicks auf dieselbe Stelle nur einmal zählen. */
	private record Aenderung(BlockPos ort, BlockState vorher) {}
	private static final Map<Aenderung, Integer> gezaehlt = new HashMap<>();
	/** Bezahlte Blöcke dieser Schicht: Baut der Spieler sie selbst wieder ab, wird das Geld abgezogen. */
	private record Ort(String dim, BlockPos pos) {}
	private record Bezahlt(String schluessel, double betrag) {}
	private static final Map<Ort, List<Bezahlt>> bezahlteOrte = new HashMap<>();
	/** Zählt bei jeder Preisänderung hoch, damit Discord das Auswahlmenü zurücksetzt. */
	private static int preisStand;

	private SchichtManager() {}

	// ================================================================== Laden

	public static void laden() {
		cfg = Speicher.laden(CONFIG, Einstellungen.class, new Einstellungen());
		statistik = Speicher.laden(STATISTIK, Statistik.class, new Statistik());
		s = Speicher.laden(SCHICHT, Schicht.class, null);
		Speicher.speichern(CONFIG, cfg);

		// Lohn, Hauptserver oder erlaubte Items wurden direkt in der Datei geändert?
		String stand = stand();
		// Nur vergleichen, wenn der alte Stand schon im aktuellen Format ist (sonst Fehlalarm nach Updates).
		if (statistik.gemeldeterStand != null && statistik.gemeldeterStand.startsWith("v2|") && !statistik.gemeldeterStand.equals(stand)) {
			an(Discord.nachricht("🚩 Einstellungen außerhalb der Mod geändert",
					"Bei **" + spieler() + "** wurde die Config-Datei von Hand bearbeitet.", Discord.ROT)
					.feld("Vorher", kurz(statistik.gemeldeterStand.substring(3)), false)
					.feld("Jetzt", kurz(stand.substring(3)), false), Hook.HAUPT);
		}
		standMerken();
		DiscordBot.befehleSetzen(SchichtManager::fernbefehl);
		DiscordBot.laden();
		if (!cfg.botToken.isEmpty() || !cfg.guildId.isEmpty()) { // alter eigener Bot (bis 1.2.3): Token nicht mehr auf der Platte lassen
			cfg.botToken = "";
			cfg.guildId = "";
			Speicher.speichern(CONFIG, cfg);
		}
		if ("http://62.83.129.11:8080".equals(cfg.apiAdresse)) { // IP-Adresse wird von manchen Routern gesperrt
			cfg.apiAdresse = new Einstellungen().apiAdresse;
			Speicher.speichern(CONFIG, cfg);
		}
		if (schluesselFehlt() && DiscordBot.gekoppelt()) DiscordBot.entkoppeln(); // ohne Schlüssel nicht gesperrt lassen
		DiscordBot.starten(cfg.apiAdresse, cfg.apiSchluessel);

		// Spiel ist mit laufender Schicht abgestürzt -> ab dem letzten Lebenszeichen pausieren.
		if (s != null && s.status == Status.LAEUFT) {
			long ende = s.zuletztGesehen > 0 ? s.zuletztGesehen : jetzt();
			if (s.afkSeit > 0) {
				s.afkMs += Math.max(0, ende - s.afkSeit);
				s.afkSeit = 0;
			}
			if (s.wegSeit > 0) {
				s.wegMs += Math.max(0, ende - s.wegSeit);
				s.wegSeit = 0;
				s.wegOffen = true;
			}
			s.status = Status.PAUSE;
			s.pauseSeit = ende;
			s.autoPause = true;
			s.pausenAnzahl++;
			speichernSchicht();
			an(Discord.nachricht("⏸️ Automatisch pausiert",
					"Das Spiel wurde unerwartet beendet. **" + spieler() + "** ist seit **" + Zeit.uhrzeit(ende) + "** pausiert.",
					Discord.GELB), Hook.HAUPT);
		}
	}

	// ================================================================== Schicht-Befehle

	public static void start() {
		if (DiscordBot.vergeben()) {
			chat("Dein Schlüssel gehört einem anderen Spieler. Frag einen Admin nach deinem eigenen (/schluessel).", ChatFormatting.RED);
			MenuScreen.discordTabWaehlen();
			menuOeffnen();
			return;
		}
		if (schluesselFehlt()) {
			chat("Ohne Schlüssel vom Admin kannst du keine Schicht starten. Trag Adresse und Schlüssel im Menü unter Discord ein.", ChatFormatting.RED);
			MenuScreen.discordTabWaehlen();
			menuOeffnen();
			return;
		}
		if (s != null) {
			chat("Es läuft schon eine Schicht. Beende sie mit /arbeit stop.", ChatFormatting.RED);
			return;
		}
		long jetzt = jetzt();
		s = new Schicht();
		s.start = jetzt;
		s.arbeitetSeit = jetzt;
		s.zuletztGesehen = jetzt;
		arbeitAufnehmen(jetzt);
		bezahlteOrte.clear();
		invVorher = null;

		// Hauptserver beim ersten Start automatisch festlegen.
		if (cfg.hauptServer.isEmpty() && istMehrspieler(aktuellerServer)) {
			cfg.hauptServer = aktuellerServer;
			Speicher.speichern(CONFIG, cfg);
			standMerken();
			chat("Hauptserver festgelegt: " + cfg.hauptServer, ChatFormatting.AQUA);
			an(Discord.nachricht("ℹ️ Hauptserver festgelegt",
					"Arbeits-Server von **" + spieler() + "** ist ab jetzt **" + cfg.hauptServer + "**.", Discord.BLAU), Hook.HAUPT);
		}
		speichernSchicht();

		chat("Schicht gestartet um " + Zeit.uhrzeit(jetzt) + ". Viel Erfolg!", ChatFormatting.GREEN);
		if (!kanalAktiv(Hook.HAUPT)) chat("Kein Discord eingerichtet. Trag im Menü (/antiazb → Discord) Adresse und Schlüssel ein.", ChatFormatting.YELLOW);
		if (cfg.hauptServer.isEmpty()) chat("Kein Hauptserver gesetzt. Nutze /arbeit hauptserver hier.", ChatFormatting.YELLOW);

		Discord.Nachricht n = Discord.nachricht("🟢 Schicht gestartet",
				"**" + spieler() + "** hat um **" + Zeit.uhrzeit(jetzt) + "** angefangen.", Discord.GRUEN)
				.feld("Server", anzeigeServer(aktuellerServer), true);
		if (lohnAktiv()) n.feld("Lohn", lohnText(), true);
		an(n, Hook.HAUPT);

		LocalPlayer p = Minecraft.getInstance().player;
		if (p != null) inventarBericht(p, "bei Schichtbeginn");
	}

	public static void pause(String grund, boolean automatisch) {
		if (s == null) {
			if (!automatisch) chat("Es läuft keine Schicht. Starte mit /arbeit start.", ChatFormatting.RED);
			return;
		}
		if (s.status == Status.PAUSE) {
			if (!automatisch) chat("Du bist schon in der Pause. Weiter mit /weiter.", ChatFormatting.RED);
			return;
		}
		long jetzt = jetzt();
		afkBeenden(jetzt, false);
		if (s.wegSeit > 0) {
			s.wegMs += jetzt - s.wegSeit;
			s.wegSeit = 0;
			s.wegOffen = true;
		}
		s.status = Status.PAUSE;
		s.pauseSeit = jetzt;
		s.autoPause = automatisch;
		s.pausenAnzahl++;
		platzierungenPruefen(Minecraft.getInstance().level, true);
		speichernSchicht();

		chat("Pause seit " + Zeit.uhrzeit(jetzt) + ". Weiter mit /weiter.", ChatFormatting.YELLOW);
		String text = "**" + spieler() + "** macht seit **" + Zeit.uhrzeit(jetzt) + "** Pause.";
		if (grund != null) text += "\nGrund: " + grund;
		an(Discord.nachricht(automatisch ? "⏸️ Automatisch pausiert" : "⏸️ Pause", text, Discord.GELB)
				.feld("Netto bisher", Zeit.dauer(netto(jetzt)), true), Hook.HAUPT);
	}

	public static void weiter() {
		if (s == null) {
			chat("Es läuft keine Schicht. Starte mit /arbeit start.", ChatFormatting.RED);
			return;
		}
		if (s.status == Status.LAEUFT) {
			chat("Du bist nicht in der Pause.", ChatFormatting.RED);
			return;
		}
		long jetzt = jetzt();
		long dauer = jetzt - s.pauseSeit;
		s.pausenMs += dauer;
		s.status = Status.LAEUFT;
		s.autoPause = false;
		s.arbeitetSeit = jetzt;
		s.erinnerungenGesendet = 0;
		arbeitAufnehmen(jetzt);
		if (s.wegOffen) {
			// Vor der Pause weggeteleportiert: Zeit läuft erst wieder am Arbeitspunkt.
			s.wegOffen = false;
			s.wegSeit = jetzt;
			chat("Du bist noch nicht zurück am Arbeitspunkt (" + arbeitspunkt() + "). Die Zeit läuft erst dort weiter.", ChatFormatting.RED);
		} else {
			s.hatArbeitspunkt = false; // nach der Pause gilt die aktuelle Position
		}
		speichernSchicht();

		chat("Weiter geht's! Pause dauerte " + Zeit.dauer(dauer) + ".", ChatFormatting.GREEN);
		an(Discord.nachricht("▶️ Weiter", "**" + spieler() + "** arbeitet seit **" + Zeit.uhrzeit(jetzt) + "** weiter.", Discord.GRUEN)
				.feld("Pausendauer", Zeit.dauer(dauer), true)
				.feld("Netto bisher", Zeit.dauer(netto(jetzt)), true), Hook.HAUPT);
	}

	public static void stop() {
		if (s == null) {
			chat("Es läuft keine Schicht.", ChatFormatting.RED);
			return;
		}
		long jetzt = jetzt();
		afkBeenden(jetzt, false);
		if (s.wegSeit > 0) {
			s.wegMs += jetzt - s.wegSeit;
			s.wegSeit = 0;
		}
		if (s.status == Status.PAUSE) {
			s.pausenMs += jetzt - s.pauseSeit;
			s.status = Status.LAEUFT;
		}
		platzierungenPruefen(Minecraft.getInstance().level, true);
		boolean mitLohn = lohnAktiv();
		long gesamt = jetzt - s.start;
		long netto = netto(jetzt);
		int prozent = produktivitaet(jetzt);
		double[] lohn = lohn(netto, s.abzugStunden);

		Eintrag e = new Eintrag();
		e.start = s.start;
		e.ende = jetzt;
		e.nettoMs = netto;
		e.pausenMs = s.pausenMs;
		e.afkMs = s.afkMs;
		e.wegMs = s.wegMs;
		e.bloeckeAbgebaut = s.bloeckeAbgebaut;
		e.bloeckeGesetzt = s.bloeckeGesetzt;
		e.stundenlohn = cfg.proBlock ? 0 : cfg.stundenlohn;
		e.proBlock = cfg.proBlock;
		e.abzugStunden = s.abzugStunden;
		e.auszahlung = lohn[2];
		statistik.schichten.add(e);
		statistik.offenEuro += Math.max(0, lohn[2] - s.ausgezahltEuro);
		Speicher.speichern(STATISTIK, statistik);

		LocalPlayer p = Minecraft.getInstance().player;
		if (p != null) inventarBericht(p, "bei Feierabend");

		chat("Schicht beendet. Netto: " + Zeit.dauer(netto) + " (" + prozent + " % produktiv)"
				+ (mitLohn ? " · Auszahlung: " + geld(lohn[2]) : "") + ".", ChatFormatting.AQUA);
		Discord.Nachricht n = Discord.nachricht("🔵 Schicht beendet",
				"**" + spieler() + "** hat um **" + Zeit.uhrzeit(jetzt) + "** Feierabend gemacht.", Discord.BLAU)
				.feld("Zeitraum", Zeit.uhrzeit(s.start) + " – " + Zeit.uhrzeit(jetzt), true)
				.feld("Gesamtzeit", Zeit.dauer(gesamt), true)
				.feld("Netto-Arbeitszeit", "**" + Zeit.dauer(netto) + "**", true)
				.feld("Pausen", s.pausenAnzahl + "× · " + Zeit.dauer(s.pausenMs), true)
				.feld("AFK (abgezogen)", s.afkAnzahl + "× · " + Zeit.dauer(s.afkMs), true)
				.feld("Weggeteleportiert (abgezogen)", s.wegAnzahl + "× · " + Zeit.dauer(s.wegMs), true)
				.feld("Produktivität", prozent + " % " + bewertung(prozent), true)
				.feld("Blöcke", s.bloeckeAbgebaut + " abgebaut · " + s.bloeckeGesetzt + " gesetzt · "
						+ proStunde(s.bloeckeGesetzt, netto) + " /h", false);
		if (!s.gesetztNachArt.isEmpty()) n.feld("Meiste gesetzte Blöcke", artenListe(netto, 5), false);
		n.feld("Verwarnungen", s.verwarnungen + " in dieser Schicht · " + statistik.warnungen + "/" + WARNUNGEN_BIS_ABZUG + " offen", true)
				.feld("Verdächtige Items", s.verdaechtigeFlags + "× geflaggt", true);
		if (!s.bezahltAnzahl.isEmpty()) n.feld("Bezahlte Blöcke", bezahltListe(netto), false);
		if (mitLohn) {
			n.feld("Verdienst", geld(lohn[0]) + " (" + lohnText() + ")", true)
					.feld("Abzug", s.abzugStunden + " h · " + geld(lohn[1]), true)
					.feld("Auszahlung", "**" + geld(lohn[2]) + "**", true);
		}
		n.feld("Heute gesamt", Zeit.dauer(summeAb(heuteStart())), true)
				.feld("Diese Woche", Zeit.dauer(summeAb(wocheStart())), true);
		an(n, Hook.HAUPT);

		s = null;
		offen.clear();
		bezahlteOrte.clear();
		Speicher.loeschen(SCHICHT);
		panelAktualisieren();
	}

	public static void status() {
		if (s == null) {
			chat("Keine Schicht aktiv. Starte mit /arbeit start.", ChatFormatting.GRAY);
			return;
		}
		long jetzt = jetzt();
		chat("Status: " + zustand(), ChatFormatting.GOLD);
		chat("Gestartet: " + Zeit.uhrzeit(s.start) + " · Gesamt: " + Zeit.dauer(jetzt - s.start), ChatFormatting.WHITE);
		chat("Netto: " + Zeit.dauer(netto(jetzt)) + " · Pausen: " + Zeit.dauer(pausenGesamt(jetzt))
				+ " · AFK: " + Zeit.dauer(afkGesamt(jetzt)), ChatFormatting.WHITE);
		chat("Blöcke gesetzt: " + s.bloeckeGesetzt + " · " + proStunde(s.bloeckeGesetzt, netto(jetzt)) + " /h", ChatFormatting.WHITE);
		if (lohnAktiv()) chat("Verdienst bisher: " + geld(lohn(netto(jetzt), s.abzugStunden)[2]), ChatFormatting.WHITE);
		chat("Verwarnungen: " + statistik.warnungen + "/" + WARNUNGEN_BIS_ABZUG + " · Mehr im Menü: /antiazb", ChatFormatting.GRAY);
	}

	public static void ziel(long ms) {
		if (s == null) {
			chat("Starte zuerst eine Schicht mit /arbeit start.", ChatFormatting.RED);
			return;
		}
		s.zielMs = ms;
		s.zielErreicht = false;
		speichernSchicht();
		if (ms <= 0) {
			chat("Ziel entfernt.", ChatFormatting.GRAY);
			return;
		}
		chat("Ziel gesetzt: " + Zeit.dauer(ms) + " Netto-Arbeitszeit.", ChatFormatting.LIGHT_PURPLE);
		an(Discord.nachricht("🎯 Ziel gesetzt", "**" + spieler() + "** will **" + Zeit.dauer(ms) + "** schaffen.", Discord.LILA), Hook.HAUPT);
	}

	// ================================================================== Einstellungs-Befehle

	public static void webhookSetzen(Hook h, String url) {
		if (gesperrtMelden()) return;
		url = url.trim();
		if (!Discord.istGueltig(url)) {
			chat("Das ist keine gültige Discord-Webhook-URL.", ChatFormatting.RED);
			chat("Format: https://discord.com/api/webhooks/<id>/<token>", ChatFormatting.GRAY);
			return;
		}
		cfg.setUrl(h, url);
		Speicher.speichern(CONFIG, cfg);
		chat(h.anzeige + " gespeichert. Testnachricht wird gesendet…", ChatFormatting.GREEN);
		webhookTesten(h);
	}

	public static void webhookTesten(Hook h) {
		if (!Discord.istGueltig(cfg.url(h))) {
			chat("Kein " + h.anzeige + " gesetzt.", ChatFormatting.RED);
			return;
		}
		String text = switch (h) {
			case HAUPT -> "Hier werden Arbeitszeit, Server-Wechsel, Verwarnungen und Lohn von **" + spieler() + "** dokumentiert.";
			case BLOCK -> "Hier kommt während der Arbeit alle " + cfg.blockBerichtSekunden + " s der Block-Bericht von **" + spieler() + "** an.";
			case INVENTAR -> "Hier kommen Inventar-Berichte und verdächtige Items von **" + spieler() + "** an.";
		};
		Discord.nachricht("✅ " + h.anzeige + " verbunden", text, Discord.GRUEN).senden(cfg.url(h), spieler(), SchichtManager::discordFehler);
	}

	public static void webhookEntfernen(Hook h) {
		if (gesperrtMelden()) return;
		cfg.setUrl(h, "");
		Speicher.speichern(CONFIG, cfg);
		chat(h.anzeige + " entfernt.", ChatFormatting.GRAY);
	}

	public static void lohnSetzen(double neu) {
		if (gesperrtMelden()) return;
		lohnSetzen(neu, null);
	}

	/** {@code admin} = Name des Discord-Admins oder null, wenn der Spieler selbst ändert. */
	public static String lohnSetzen(double neu, String admin) {
		neu = Math.round(neu * 1_000_000) / 1_000_000.0;
		double alt = cfg.stundenlohn;
		if (alt == neu) {
			chat("Der Stundenlohn ist schon " + geld(neu) + ".", ChatFormatting.GRAY);
			return "Der Stundenlohn ist schon " + geld(neu) + ".";
		}
		cfg.stundenlohn = neu;
		Speicher.speichern(CONFIG, cfg);
		standMerken();
		chat("Stundenlohn: " + geld(neu) + (admin != null ? " (geändert von Admin " + admin + ")" : ""), ChatFormatting.GREEN);
		an(Discord.nachricht(admin != null ? "🛠️ Stundenlohn vom Admin geändert" : "🚩 Stundenlohn geändert",
				"**" + wer(admin) + "** hat den Stundenlohn von **" + geld(alt) + "** auf **" + geld(neu) + "** geändert.",
				admin != null ? Discord.BLAU : Discord.ORANGE)
				.feld("Änderung", (neu > alt ? "+" : "") + geld(neu - alt), true)
				.feld("Schicht", s == null ? "keine aktiv" : zustand(), true), Hook.HAUPT);
		panelAktualisieren();
		return "Stundenlohn: " + geld(alt) + " → " + geld(neu);
	}

	/** Zwischen Stundenlohn und Blocklohn umschalten. Bisher Verdientes bleibt, der neue Lohn gilt ab jetzt. */
	private static String lohnartSetzen(boolean proBlock, String admin) {
		String art = proBlock ? "Blocklohn" : "Stundenlohn";
		if (cfg.proBlock == proBlock) return "**" + spieler() + "** hat schon " + art + ".";
		if (s != null) {
			platzierungenPruefen(Minecraft.getInstance().level, true); // noch zur alten Lohnart
			long netto = netto(jetzt());
			if (proBlock) s.festLohn += stundenVerdienst(netto);
			else s.stundenAbMs = netto;
		}
		cfg.proBlock = proBlock;
		Speicher.speichern(CONFIG, cfg);
		speichernSchicht();
		standMerken();
		chat("Admin " + admin + " hat dich auf " + art + " umgestellt.", ChatFormatting.AQUA);
		an(Discord.nachricht("🔁 Lohnart geändert", "**Admin " + admin + "** hat **" + spieler() + "** auf **" + art + "** umgestellt. "
				+ "Bisher Verdientes bleibt erhalten.", Discord.BLAU).feld("Lohn ab jetzt", lohnText(), true), Hook.HAUPT);
		return "**" + spieler() + "** hat jetzt **" + art + "** (" + lohnText() + ")."
				+ (proBlock && !blockpreiseGesetzt() ? "\n⚠️ Es ist noch kein Blockpreis eingestellt. Wähle im Admin-Panel einen Block aus." : "")
				+ (!proBlock && cfg.stundenlohn <= 0 ? "\n⚠️ Es ist kein Stundenlohn gesetzt. Setze ihn mit `/lohn`." : "");
	}

	private static String blockpreisSetzen(String block, String preis, String admin) {
		String k = Blockpreise.ausEingabe(block);
		if (k == null) return "Unbekannter Block: " + kurz(block) + ". Beispiele: `stone_bricks`, `minecraft:oak_planks` oder `Oak Planks`.";
		double neu = Blockpreise.preis(preis);
		if (neu < 0) return "Ungültiger Preis. Beispiele: `500`, `0,5`, `1.500`, `1,5k` (0 = kein Geld).";
		double alt = cfg.blockPreise.getOrDefault(k, 0.0);
		String name = Blockpreise.name(k);
		if (alt == neu) return "**" + name + "**: Preis ist schon " + preisText(neu) + ".";
		platzierungenPruefen(Minecraft.getInstance().level, true); // noch zum alten Preis
		if (neu > 0) cfg.blockPreise.put(k, neu);
		else cfg.blockPreise.remove(k);
		preisStand++;
		Speicher.speichern(CONFIG, cfg);
		speichernSchicht();
		standMerken();
		chat("Blockpreis " + name + ": " + preisText(neu) + " (geändert von Admin " + admin + ")", ChatFormatting.GREEN);
		an(Discord.nachricht("🧱 Blockpreis geändert", "**Admin " + admin + "** hat den Preis für **" + name + "** bei **" + spieler()
				+ "** von **" + preisText(alt) + "** auf **" + preisText(neu) + "** geändert. Er gilt für alle Blöcke ab jetzt.", Discord.BLAU), Hook.HAUPT);
		return "**" + name + "**: " + preisText(alt) + " → **" + preisText(neu) + "**"
				+ (cfg.proBlock ? "" : "\nℹ️ **" + spieler() + "** hat gerade Stundenlohn. Blockpreise zählen erst nach dem Umstellen auf Blocklohn.");
	}

	private static String preisText(double preis) {
		return preis > 0 ? Blockpreise.text(preis) + " pro Block" : "kein Preis";
	}

	private static String blockpreisListe() {
		StringBuilder sb = new StringBuilder("**Blockpreise von " + spieler() + "** (" + (cfg.proBlock ? "Blocklohn aktiv" : "gerade Stundenlohn") + ")\n");
		for (String k : Blockpreise.alle(cfg.blockPreise)) {
			sb.append("• ").append(Blockpreise.name(k)).append(": ").append(preisText(cfg.blockPreise.getOrDefault(k, 0.0))).append('\n');
		}
		return sb.toString();
	}

	private static boolean blockpreiseGesetzt() {
		return !cfg.blockPreise.isEmpty();
	}

	/** Gibt es in dieser Schicht etwas zu verdienen? */
	public static boolean lohnAktiv() {
		return (cfg.proBlock ? blockpreiseGesetzt() : cfg.stundenlohn > 0) || (s != null && (s.festLohn > 0 || s.blockGeld > 0));
	}

	/** "1,5 Mio/h" oder "pro Block, 3 Preise". */
	public static String lohnText() {
		if (cfg.proBlock) return blockpreiseGesetzt() ? "pro Block, " + cfg.blockPreise.size() + (cfg.blockPreise.size() == 1 ? " Preis" : " Preise") : "pro Block, noch kein Preis";
		return cfg.stundenlohn > 0 ? geld(cfg.stundenlohn) + "/h" : "nicht gesetzt";
	}

	public static void hauptServerSetzen(String eingabe) {
		if (gesperrtMelden()) return;
		hauptServerSetzen(eingabe, null);
	}

	public static String hauptServerSetzen(String eingabe, String admin) {
		String neu = eingabe.trim().equalsIgnoreCase("hier") ? aktuellerServer : normal(eingabe);
		if (!istMehrspieler(neu)) {
			chat("Du bist gerade auf keinem Server. Gib die Adresse an: /arbeit hauptserver <adresse>", ChatFormatting.RED);
			return "Ungültige Server-Adresse.";
		}
		String alt = cfg.hauptServer;
		if (neu.equals(alt)) {
			chat("Hauptserver ist schon " + neu + ".", ChatFormatting.GRAY);
			return "Hauptserver ist schon " + neu + ".";
		}
		cfg.hauptServer = neu;
		Speicher.speichern(CONFIG, cfg);
		standMerken();
		if (s != null) {
			s.fremdServerBesucht = false;
			speichernSchicht();
		}
		chat("Hauptserver: " + neu, ChatFormatting.GREEN);
		an(Discord.nachricht(admin != null ? "🛠️ Hauptserver vom Admin geändert" : "🚩 Hauptserver geändert",
				"**" + wer(admin) + "** hat den Arbeits-Server von **" + (alt.isEmpty() ? "–" : alt) + "** auf **" + neu + "** geändert.",
				admin != null ? Discord.BLAU : Discord.ORANGE), Hook.HAUPT);
		panelAktualisieren();
		return "Hauptserver: " + neu;
	}

	public static void itemErlauben(Item item, boolean erlauben) {
		if (gesperrtMelden()) return;
		itemErlauben(item, erlauben, null);
	}

	public static String itemErlauben(Item item, boolean erlauben, String admin) {
		String id = Inventar.id(item);
		String name = Inventar.name(item);
		if (erlauben && Inventar.istStandard(new ItemStack(item))) {
			chat(name + " ist sowieso erlaubt (Standard-Item).", ChatFormatting.GRAY);
			return name + " ist sowieso erlaubt (Standard-Item).";
		}
		if (erlauben == cfg.erlaubteItems.contains(id)) {
			chat(name + (erlauben ? " ist schon erlaubt." : " ist nicht in der Liste."), ChatFormatting.GRAY);
			return name + (erlauben ? " ist schon erlaubt." : " ist nicht in der Liste.");
		}
		if (erlauben) cfg.erlaubteItems.add(id);
		else cfg.erlaubteItems.remove(id);
		Speicher.speichern(CONFIG, cfg);
		standMerken();
		invVorher = null;
		chat(name + (erlauben ? " ist jetzt erlaubt." : " ist nicht mehr erlaubt."), erlauben ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
		an(Discord.nachricht(admin != null ? "🛠️ Erlaubte Items vom Admin geändert" : "🚩 Erlaubte Items geändert",
				"**" + wer(admin) + "** hat **" + name + "** (`" + id + "`) " + (erlauben ? "erlaubt" : "verboten") + ".",
				admin != null ? Discord.BLAU : Discord.ORANGE)
				.feld("Erlaubt (" + cfg.erlaubteItems.size() + ")", kurz(erlaubteNamen()), false), Hook.HAUPT);
		return name + (erlauben ? " ist jetzt erlaubt." : " ist jetzt verboten.");
	}

	public static void handErlauben(boolean erlauben) {
		if (gesperrtMelden()) return;
		LocalPlayer p = Minecraft.getInstance().player;
		if (p == null || p.getMainHandItem().isEmpty()) {
			chat("Nimm das Item in die Hand.", ChatFormatting.RED);
			return;
		}
		itemErlauben(p.getMainHandItem().getItem(), erlauben);
	}

	public static void erlaubteZeigen() {
		chat("Immer erlaubt: Rüstung, Waffen, Werkzeug, Speere, Essen, Tränke, Pfeile, Enderperlen, Wind Charges, Totems, Schild, Elytra.", ChatFormatting.GRAY);
		chat("Zusätzlich erlaubt: " + (cfg.erlaubteItems.isEmpty() ? "nichts" : erlaubteNamen()), ChatFormatting.WHITE);
	}

	public static void afkGrenze(int sek) {
		if (gesperrtMelden()) return;
		cfg.afkSekunden = sek;
		Speicher.speichern(CONFIG, cfg);
		chat("AFK ab jetzt nach " + sek + " s ohne Bewegung.", ChatFormatting.GREEN);
	}

	public static void erinnerung(int min) {
		if (gesperrtMelden()) return;
		cfg.pausenErinnerungMinuten = min;
		Speicher.speichern(CONFIG, cfg);
		chat(min > 0 ? "Pausen-Erinnerung alle " + min + " min." : "Pausen-Erinnerung aus.", ChatFormatting.GREEN);
	}

	public static void blockIntervall(int sek) {
		if (gesperrtMelden()) return;
		cfg.blockBerichtSekunden = sek;
		Speicher.speichern(CONFIG, cfg);
		chat("Block-Bericht alle " + sek + " s.", ChatFormatting.GREEN);
	}

	public static void inventarIntervall(int min) {
		if (gesperrtMelden()) return;
		cfg.inventarBerichtMinuten = min;
		Speicher.speichern(CONFIG, cfg);
		chat(min > 0 ? "Inventar-Bericht alle " + min + " min." : "Inventar-Bericht nur bei Start, Stop und Flags.", ChatFormatting.GREEN);
	}

	/** Ohne Adresse und Schlüssel vom Admin läuft keine Schicht. */
	public static boolean schluesselFehlt() {
		return cfg.apiSchluessel == null || cfg.apiSchluessel.isBlank() || cfg.apiAdresse == null || cfg.apiAdresse.isBlank();
	}

	public static void menuOeffnen() {
		menuOeffnen = true; // erst im nächsten Tick, sonst schließt sich der Chat drüber
	}

	// ================================================================== Ereignisse

	public static void tick(Minecraft mc) {
		if (menuOeffnen) {
			menuOeffnen = false;
			Plattform.bildschirm(new MenuScreen());
		}
		LocalPlayer p = mc.player;
		if (joinOffen && p != null) {
			joinOffen = false;
			String update = Updater.meldung();
			if (update != null) chat(update, ChatFormatting.AQUA);
			if (schluesselFehlt()) chat("Anti AZB: Trag zuerst Adresse und Schlüssel vom Admin ein (/antiazb → Discord). Ohne Schlüssel kannst du keine Schicht starten.", ChatFormatting.YELLOW);
			serverBetreten(p);
		}
		if (p != null && istHaupt(aktuellerServer)) letzteHauptPos = position(p);
		if (++panelTicks % 600 == 0) panelAktualisieren();

		if (s == null) return;
		long jetzt = jetzt();
		ticks++;
		if (ticks % 20 == 0) s.zuletztGesehen = jetzt;
		if (ticks % 600 == 0) speichernSchicht();

		// Inventar auch in der Pause prüfen, aber nur auf dem Arbeits-Server.
		if (p != null && ticks % 20 == 0 && (cfg.hauptServer.isEmpty() || istHaupt(aktuellerServer))) inventarPruefen(p);

		if (s.status != Status.LAEUFT || p == null || mc.level == null) return;

		platzierungenPruefen(mc.level, false);

		double x = p.getX(), y = p.getY(), z = p.getZ();
		float yaw = p.getYRot(), pitch = p.getXRot();
		if (!hatPosition) {
			hatPosition = true;
		} else if (Math.abs(x - lx) > 0.01 || Math.abs(y - ly) > 0.01 || Math.abs(z - lz) > 0.01
				|| Math.abs(yaw - lyaw) > 0.5f || Math.abs(pitch - lpitch) > 0.5f) {
			aktivitaet();
		}
		lx = x; ly = y; lz = z; lyaw = yaw; lpitch = pitch;

		teleportPruefen(p, jetzt);
		if (s.wegSeit > 0) return; // weggeteleportiert: kein AFK, keine Berichte, Zeit steht

		if (s.afkSeit == 0 && jetzt - letzteAktivitaet >= cfg.afkSekunden * 1000L) {
			s.afkSeit = letzteAktivitaet;
			s.afkAnzahl++;
			speichernSchicht();
			chat("Du bist AFK. Die Zeit seit " + Zeit.uhrzeit(s.afkSeit) + " wird abgezogen.", ChatFormatting.GOLD);
			an(Discord.nachricht("💤 AFK", "**" + spieler() + "** bewegt sich seit **" + Zeit.uhrzeit(s.afkSeit)
					+ "** nicht mehr. Die Zeit wird von der Arbeitszeit abgezogen.", Discord.ORANGE)
					.feld("Koordinaten", position(p), true), Hook.HAUPT);
		}

		if (cfg.pausenErinnerungMinuten > 0 && s.afkSeit == 0) {
			long intervall = cfg.pausenErinnerungMinuten * 60_000L;
			if (jetzt - s.arbeitetSeit >= (s.erinnerungenGesendet + 1L) * intervall) {
				s.erinnerungenGesendet++;
				speichernSchicht();
				String dauer = Zeit.dauer(jetzt - s.arbeitetSeit);
				chat("Du arbeitest seit " + dauer + " ohne Pause. Gönn dir eine mit /pause!", ChatFormatting.YELLOW);
				an(Discord.nachricht("☕ Pausen-Erinnerung", "**" + spieler() + "** arbeitet seit **" + dauer + "** ohne Pause.", Discord.GELB), Hook.HAUPT);
			}
		}

		if (s.zielMs > 0 && !s.zielErreicht && netto(jetzt) >= s.zielMs) {
			s.zielErreicht = true;
			speichernSchicht();
			chat("✔ Ziel erreicht: " + Zeit.dauer(s.zielMs) + " Netto-Arbeitszeit!", ChatFormatting.LIGHT_PURPLE);
			an(Discord.nachricht("🎯 Ziel erreicht", "**" + spieler() + "** hat das Ziel von **" + Zeit.dauer(s.zielMs) + "** geschafft!", Discord.LILA), Hook.HAUPT);
		}

		if (s.afkSeit == 0 && kanalAktiv(Hook.BLOCK) && jetzt - letzterBlockBericht >= cfg.blockBerichtSekunden * 1000L) {
			letzterBlockBericht = jetzt;
			blockBericht(jetzt);
		}

		if (cfg.inventarBerichtMinuten > 0 && kanalAktiv(Hook.INVENTAR)
				&& jetzt - letzterInvBericht >= cfg.inventarBerichtMinuten * 60_000L) {
			letzterInvBericht = jetzt;
			inventarBericht(p, "regelmäßig");
		}
	}

	public static void blockAbgebaut(Level level, BlockPos pos) {
		if (s == null) return;
		// Auch in der Pause: selbst gesetzte und schon bezahlte Blöcke werden wieder abgezogen.
		List<Bezahlt> bezahlt = aufArbeitsServer() ? bezahlteOrte.remove(new Ort(dimension(level), pos.immutable())) : null;
		if (bezahlt != null) for (Bezahlt b : bezahlt) buchen(b.schluessel, -1, -b.betrag);
		if (s.status != Status.LAEUFT) return;
		s.bloeckeAbgebaut++;
		aktivitaet();
	}

	public static void blockSetzenVersucht(Level level, BlockPos geklickt, BlockPos daneben, Block block) {
		if (s == null || s.status != Status.LAEUFT) return;
		aktivitaet();
		offen.add(new Platzierung(new BlockPos[]{geklickt.immutable(), daneben.immutable()},
				new BlockState[]{level.getBlockState(geklickt), level.getBlockState(daneben)}, block, ticks,
				s.wegSeit == 0 && aufArbeitsServer()));
	}

	public static void weltBetreten() {
		Minecraft mc = Minecraft.getInstance();
		aktuellerServer = serverAdresse(mc);
		joinOffen = true;
		hatPosition = false;
		invVorher = null;
	}

	public static void weltVerlassen() {
		offen.clear();
		hatPosition = false;
		joinOffen = false;
		invVorher = null;
		if (s != null && s.status == Status.LAEUFT) pause("Welt/Server verlassen (" + anzeigeServer(aktuellerServer) + ")", true);
		aktuellerServer = "";
	}

	public static void spielBeendet() {
		if (s != null && s.status == Status.LAEUFT) pause("Spiel beendet", true);
		if (s != null) {
			s.zuletztGesehen = jetzt();
			speichernSchicht();
		}
		panelSenden(true);
		Discord.beenden();
		DiscordBot.stoppen();
	}

	// ================================================================== Server

	private static void serverBetreten(LocalPlayer p) {
		if (s == null) return;
		if (s.status == Status.PAUSE) {
			chat("Deine Schicht ist pausiert" + (s.autoPause ? " (automatisch)" : "") + ". Weiter mit /weiter.", ChatFormatting.YELLOW);
		}
		if (cfg.hauptServer.isEmpty()) return;

		if (!istHaupt(aktuellerServer)) {
			s.fremdServerBesucht = true;
			s.fremdServer = aktuellerServer;
			speichernSchicht();
			chat("Du bist nicht auf " + cfg.hauptServer + "! Wenn du zurückkommst, gibt es eine Verwarnung.", ChatFormatting.RED);
			an(Discord.nachricht("🌐 Anderer Server betreten",
					"**" + spieler() + "** ist während der **" + (s.status == Status.PAUSE ? "Pause" : "Arbeitszeit")
							+ "** auf einen anderen Server gegangen.", Discord.ROT)
					.feld("Server", "`" + anzeigeServer(aktuellerServer) + "`", true)
					.feld("Koordinaten dort", position(p), true)
					.feld("Letzte Position auf " + cfg.hauptServer, letzteHauptPos, false), Hook.HAUPT);
		} else if (s.fremdServerBesucht) {
			s.fremdServerBesucht = false;
			speichernSchicht();
			verwarnen(position(p), "**" + spieler() + "** war auf **" + anzeigeServer(s.fremdServer) + "** und ist zurück auf **" + cfg.hauptServer + "**.",
					"Du warst auf " + anzeigeServer(s.fremdServer) + ".");
		}
	}

	private static void verwarnen(String koordinaten, String discordText, String chatText) {
		statistik.warnungen++;
		s.verwarnungen++;
		int n = statistik.warnungen;
		chat("⚠ Verwarnung " + n + "/" + WARNUNGEN_BIS_ABZUG + ": " + chatText, ChatFormatting.RED);
		an(Discord.nachricht("⚠️ Verwarnung " + n + "/" + WARNUNGEN_BIS_ABZUG, discordText, Discord.ROT)
				.feld("Koordinaten", koordinaten, true), Hook.HAUPT);

		if (n >= WARNUNGEN_BIS_ABZUG) {
			statistik.warnungen = 0;
			statistik.abzugStundenGesamt++;
			s.abzugStunden++;
			chat("⚠ " + WARNUNGEN_BIS_ABZUG + " Verwarnungen: 1 Stunde Lohn wird abgezogen!", ChatFormatting.DARK_RED);
			an(Discord.nachricht("💸 Lohnabzug: 1 Stunde",
					WARNUNGEN_BIS_ABZUG + " Verwarnungen erreicht. **" + spieler() + "** wird 1 Stunde Lohn abgezogen"
							+ (cfg.proBlock ? " (beim Blocklohn: der Durchschnittsverdienst pro Stunde, gerade **" + geld(stundensatz(netto(jetzt()))) + "**)."
							: cfg.stundenlohn > 0 ? " (**" + geld(cfg.stundenlohn) + "**)." : " (kein Stundenlohn eingetragen)."), Discord.ROT)
					.feld("Abzug in dieser Schicht", s.abzugStunden + " h", true)
					.feld("Abzug insgesamt", statistik.abzugStundenGesamt + " h", true), Hook.HAUPT);
		}
		Speicher.speichern(STATISTIK, statistik);
		speichernSchicht();
		panelAktualisieren();
	}

	private static String serverAdresse(Minecraft mc) {
		if (mc.hasSingleplayerServer()) return "einzelspieler";
		ServerData d = mc.getCurrentServer();
		return d != null && d.ip != null ? normal(d.ip) : "unbekannt";
	}

	private static String normal(String adresse) {
		String a = adresse.trim().toLowerCase(Locale.ROOT);
		if (a.endsWith(":25565")) a = a.substring(0, a.length() - 6);
		if (a.endsWith(".")) a = a.substring(0, a.length() - 1);
		return a;
	}

	private static boolean istMehrspieler(String adresse) {
		return !adresse.isEmpty() && !adresse.equals("einzelspieler") && !adresse.equals("unbekannt");
	}

	private static boolean istHaupt(String adresse) {
		return !cfg.hauptServer.isEmpty() && normal(adresse).equals(normal(cfg.hauptServer));
	}

	private static String anzeigeServer(String adresse) {
		return adresse.equals("einzelspieler") ? "Einzelspieler-Welt" : adresse.isEmpty() ? "–" : adresse;
	}

	private static String position(LocalPlayer p) {
		BlockPos b = p.blockPosition();
		return b.getX() + " / " + b.getY() + " / " + b.getZ() + " (" + p.level().dimension().identifier().getPath() + ")";
	}

	// ================================================================== Inventar

	private static void inventarPruefen(LocalPlayer p) {
		Map<Item, Integer> jetzt = Inventar.verdaechtig(p.getInventory(), cfg.erlaubteItems);
		Map<Item, Integer> vorher = invVorher;
		invVorher = jetzt;
		if (vorher == null) return;

		StringBuilder neu = new StringBuilder();
		for (Map.Entry<Item, Integer> e : jetzt.entrySet()) {
			int plus = e.getValue() - vorher.getOrDefault(e.getKey(), 0);
			if (plus > 0) {
				neu.append("+").append(plus).append("× **").append(Inventar.name(e.getKey())).append("** (jetzt ").append(e.getValue()).append(")\n");
			}
		}
		if (neu.isEmpty()) return;

		s.verdaechtigeFlags++;
		speichernSchicht();
		chat("⚠ Nicht erlaubte Items im Inventar erkannt. Das wurde gemeldet.", ChatFormatting.RED);
		Hook ziel = kanalAktiv(Hook.INVENTAR) ? Hook.INVENTAR : Hook.HAUPT;
		an(Discord.nachricht("🚩 Verdächtige Items",
				"Bei **" + spieler() + "** sind Items aufgetaucht, die nicht erlaubt sind:\n" + neu, Discord.ROT)
				.feld("Koordinaten", position(p), true)
				.feld("Server", anzeigeServer(aktuellerServer), true)
				.feld("Status", zustand(), true), ziel);
		inventarBericht(p, "nach Flag");
	}

	private static void inventarBericht(LocalPlayer p, String anlass) {
		if (!kanalAktiv(Hook.INVENTAR)) return;
		letzterInvBericht = jetzt();
		int verdaechtig = 0;
		for (int n : Inventar.verdaechtig(p.getInventory(), cfg.erlaubteItems).values()) verdaechtig += n;
		an(Discord.nachricht("🎒 Inventar (" + anlass + ")", Inventar.liste(p.getInventory(), cfg.erlaubteItems),
				verdaechtig > 0 ? Discord.ROT : Discord.BLAU)
				.feld("Nicht erlaubt", verdaechtig > 0 ? "🚩 " + verdaechtig + " Items" : "✅ nichts", true)
				.feld("Koordinaten", position(p), true)
				.feld("Server", anzeigeServer(aktuellerServer), true), Hook.INVENTAR);
	}

	// ================================================================== Blöcke

	/** Zählt Blöcke, die nach der Wartezeit noch stehen. {@code sofort} = nicht warten (vor Pause, Feierabend, Preisänderung). */
	private static void platzierungenPruefen(Level level, boolean sofort) {
		if (s == null || level == null) {
			offen.clear();
			return;
		}
		Iterator<Platzierung> it = offen.iterator();
		while (it.hasNext()) {
			Platzierung pl = it.next();
			if (!sofort && ticks - pl.start < BESTAETIGUNG) continue;
			it.remove();
			for (int i = 0; i < pl.orte.length; i++) {
				if (!istGesetzt(pl.vorher[i], level.getBlockState(pl.orte[i]), pl.block)) continue;
				Aenderung a = new Aenderung(pl.orte[i], pl.vorher[i]);
				if (gezaehlt.getOrDefault(a, -1) >= pl.start) continue; // derselbe Block, nur mehrmals geklickt
				gezaehlt.put(a, ticks);
				blockGesetzt(pl.block);
				if (pl.bezahlt && cfg.proBlock) bezahlen(level, pl.orte[i], pl.block);
				break;
			}
		}
		if (offen.isEmpty()) gezaehlt.clear();
	}

	/** Neuer Block, oder eine zweite Stufe auf eine vorhandene (wird zur Doppelstufe). */
	private static boolean istGesetzt(BlockState vorher, BlockState jetzt, Block block) {
		if (!jetzt.is(block)) return false;
		if (!vorher.is(block)) return true;
		return jetzt.hasProperty(BlockStateProperties.SLAB_TYPE) && jetzt.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE
				&& vorher.getValue(BlockStateProperties.SLAB_TYPE) != SlabType.DOUBLE;
	}

	private static boolean aufArbeitsServer() {
		return cfg.hauptServer.isEmpty() || istHaupt(aktuellerServer);
	}

	private static void bezahlen(Level level, BlockPos pos, Block block) {
		String k = Blockpreise.bezahltAls(Blockpreise.id(block), cfg.blockPreise);
		if (k == null) return;
		double preis = cfg.blockPreise.get(k);
		buchen(k, 1, preis);
		bezahlteOrte.computeIfAbsent(new Ort(dimension(level), pos), x -> new ArrayList<>(1)).add(new Bezahlt(k, preis));
	}

	private static void buchen(String schluessel, int anzahl, double betrag) {
		s.blockGeld = Math.max(0, s.blockGeld + betrag);
		s.bezahltAnzahl.merge(schluessel, anzahl, Integer::sum);
		s.bezahltGeld.merge(schluessel, betrag, Double::sum);
	}

	/** Bezahlte Blöcke dieser Schicht: Anzahl, Rate pro Stunde und Verdienst. */
	private static String bezahltListe(long netto) {
		StringBuilder sb = new StringBuilder();
		for (Map.Entry<String, Integer> e : s.bezahltAnzahl.entrySet()) {
			sb.append("**").append(Blockpreise.name(e.getKey())).append("**: ").append(e.getValue()).append("× · ")
					.append(proStunde(e.getValue(), netto)).append(" /h · ")
					.append(Blockpreise.text(s.bezahltGeld.getOrDefault(e.getKey(), 0.0))).append('\n');
		}
		// Discord erlaubt 1024 Zeichen pro Feld, die Summe kommt noch dazu
		return sb.length() > 900 ? sb.substring(0, sb.lastIndexOf("\n", 900)) + "\n…\n" : sb.toString();
	}

	private static void blockGesetzt(Block block) {
		String name = block.getName().getString();
		s.bloeckeGesetzt++;
		gesetztSeitBericht++;
		s.gesetztNachArt.merge(name, 1, Integer::sum);
		s.letzteBloecke.add(0, name + " · " + SEKUNDEN.format(Instant.now().atZone(ZoneId.systemDefault())));
		while (s.letzteBloecke.size() > 5) s.letzteBloecke.remove(s.letzteBloecke.size() - 1);
	}

	private static void blockBericht(long jetzt) {
		long netto = netto(jetzt);
		StringBuilder letzte = new StringBuilder();
		for (int i = 0; i < s.letzteBloecke.size(); i++) letzte.append(i + 1).append(". ").append(s.letzteBloecke.get(i)).append('\n');
		Discord.Nachricht n = Discord.nachricht("🧱 Block-Bericht",
				"**" + spieler() + "** · Netto-Arbeitszeit **" + Zeit.dauer(netto) + "**", Discord.BLAU)
				.feld("Letzte 5 Blöcke", letzte.isEmpty() ? "Noch keine Blöcke gesetzt." : letzte.toString(), false)
				.feld("Seit letztem Bericht", gesetztSeitBericht + " gesetzt", true)
				.feld("Gesetzt gesamt", String.valueOf(s.bloeckeGesetzt), true)
				.feld("Blöcke pro Stunde", proStunde(s.bloeckeGesetzt, netto) + " /h", true);
		if (!s.gesetztNachArt.isEmpty()) n.feld("Pro Art", artenListe(netto, 15), false);
		if (cfg.proBlock) n.feld("Blocklohn (Schicht)", s.bezahltAnzahl.isEmpty() ? "Noch keine bezahlten Blöcke."
				: bezahltListe(netto) + "Zusammen: **" + Blockpreise.text(s.blockGeld) + "**", false);
		an(n, Hook.BLOCK);
		gesetztSeitBericht = 0;
	}

	public static List<Map.Entry<String, Integer>> artenSortiert() {
		List<Map.Entry<String, Integer>> arten = new ArrayList<>(s.gesetztNachArt.entrySet());
		arten.sort(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder()));
		return arten;
	}

	private static String artenListe(long netto, int max) {
		List<Map.Entry<String, Integer>> arten = artenSortiert();
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < arten.size() && i < max; i++) {
			Map.Entry<String, Integer> e = arten.get(i);
			sb.append("**").append(e.getKey()).append("**: ").append(e.getValue()).append(" gesetzt · ")
					.append(proStunde(e.getValue(), netto)).append(" /h\n");
		}
		if (arten.size() > max) sb.append("… und ").append(arten.size() - max).append(" weitere Arten");
		return sb.toString();
	}

	// ================================================================== AFK

	private static void arbeitAufnehmen(long jetzt) {
		letzteAktivitaet = jetzt;
		letzterBlockBericht = jetzt;
		letzterInvBericht = jetzt;
		gesetztSeitBericht = 0;
		hatPosition = false;
	}

	private static void aktivitaet() {
		long jetzt = jetzt();
		letzteAktivitaet = jetzt;
		if (s != null && s.afkSeit > 0) afkBeenden(jetzt, true);
	}

	private static void afkBeenden(long jetzt, boolean melden) {
		if (s.afkSeit == 0) return;
		long von = s.afkSeit;
		long dauer = jetzt - von;
		s.afkMs += dauer;
		s.afkSeit = 0;
		letzterBlockBericht = jetzt;
		speichernSchicht();
		if (melden) {
			chat("Willkommen zurück! " + Zeit.dauer(dauer) + " AFK wurden abgezogen.", ChatFormatting.GREEN);
			an(Discord.nachricht("✅ Wieder da", "**" + spieler() + "** war von **" + Zeit.uhrzeit(von) + "** bis **" + Zeit.uhrzeit(jetzt)
					+ "** AFK (" + Zeit.dauer(dauer) + "). Die Zeit wurde abgezogen.", Discord.ORANGE)
					.feld("AFK gesamt (Schicht)", Zeit.dauer(s.afkMs), true), Hook.HAUPT);
		}
	}

	// ================================================================== Wegteleportieren

	/** Position in Oberwelt-Blöcken (Nether × 8), damit Portale nicht als Teleport zählen. */
	private static double[] oberwelt(LocalPlayer p) {
		String dim = dimension(p);
		double f = dim.equals("minecraft:the_nether") ? 8 : 1;
		return new double[]{p.getX() * f, p.getZ() * f};
	}

	private static String dimension(LocalPlayer p) {
		return dimension(p.level());
	}

	private static String dimension(Level level) {
		return level.dimension().identifier().toString();
	}

	/** Abstand zum Arbeitspunkt; das Ende zählt immer als weit weg (außer man arbeitet dort). */
	private static double abstandArbeitspunkt(LocalPlayer p) {
		String dim = dimension(p);
		boolean ende = dim.equals("minecraft:the_end"), punktEnde = s.arbeitDim.equals("minecraft:the_end");
		if (ende != punktEnde) return Double.MAX_VALUE;
		double[] o = oberwelt(p);
		return Math.hypot(o[0] - s.arbeitX, o[1] - s.arbeitZ);
	}

	private static void arbeitspunktSetzen(LocalPlayer p) {
		double[] o = oberwelt(p);
		s.arbeitX = o[0];
		s.arbeitZ = o[1];
		s.arbeitDim = dimension(p);
		s.hatArbeitspunkt = true;
	}

	static String arbeitspunkt() {
		if (s == null || !s.hatArbeitspunkt) return "–";
		boolean nether = s.arbeitDim.equals("minecraft:the_nether");
		double f = nether ? 8 : 1;
		return Math.round(s.arbeitX / f) + " / " + Math.round(s.arbeitZ / f) + " (" + s.arbeitDim.replace("minecraft:", "") + ")";
	}

	private static void teleportPruefen(LocalPlayer p, long jetzt) {
		if (p.isDeadOrDying()) {
			gestorben = true;
			return;
		}
		// Nach Weltwechsel/Respawn ist der Spieler kurz bei 0/0, bis der Server die Position schickt.
		if (p.tickCount < 40) return;
		if (cfg.teleportBloecke <= 0) {
			if (s.wegSeit > 0) wegBeenden(jetzt, p, "Teleport-Erkennung ausgeschaltet");
			arbeitspunktSetzen(p);
			return;
		}
		if (!s.hatArbeitspunkt) {
			arbeitspunktSetzen(p);
			return;
		}
		double abstand = abstandArbeitspunkt(p);
		if (s.wegSeit > 0) {
			if (abstand <= Math.max(10, cfg.rueckkehrBloecke)) wegBeenden(jetzt, p, null);
			return;
		}
		if (abstand <= cfg.teleportBloecke) {
			// Normal bewegt (laufen, fliegen): der Arbeitspunkt wandert mit.
			gestorben = false;
			arbeitspunktSetzen(p);
			return;
		}
		if (gestorben) {
			// Nach dem Tod am Spawnpunkt: kein Betrug, aber melden.
			gestorben = false;
			String alt = arbeitspunkt();
			arbeitspunktSetzen(p);
			an(Discord.nachricht("💀 Gestorben", "**" + spieler() + "** ist gestorben und am Spawnpunkt wieder aufgetaucht. "
					+ "Der Arbeitspunkt ist jetzt dort.", Discord.ORANGE)
					.feld("Vorher", alt, true).feld("Jetzt", position(p), true), Hook.HAUPT);
			return;
		}
		// Sprung um mehr als die Grenze in einem Tick = Teleport.
		afkBeenden(jetzt, false);
		s.wegSeit = jetzt;
		s.wegAnzahl++;
		speichernSchicht();
		String text = abstand == Double.MAX_VALUE ? "in eine andere Dimension" : "um **" + Math.round(abstand) + " Blöcke**";
		chat("Du hast dich während der Arbeitszeit weggeteleportiert. Die Zeit läuft erst wieder, wenn du zurück am Arbeitspunkt bist ("
				+ arbeitspunkt() + ").", ChatFormatting.RED);
		verwarnen(position(p), "**" + spieler() + "** hat sich während der Arbeitszeit " + text
				+ " vom Arbeitspunkt weggeteleportiert (Arbeitszeitbetrug). Die Zeit wird abgezogen, bis er zurück ist.\nArbeitspunkt: "
				+ arbeitspunkt(), "Weggeteleportiert während der Arbeitszeit.");
	}

	private static void wegBeenden(long jetzt, LocalPlayer p, String grund) {
		long von = s.wegSeit;
		long dauer = jetzt - von;
		s.wegMs += dauer;
		s.wegSeit = 0;
		s.wegOffen = false;
		letzteAktivitaet = jetzt;
		letzterBlockBericht = jetzt;
		speichernSchicht();
		chat("Zurück am Arbeitspunkt. " + Zeit.dauer(dauer) + " wurden abgezogen, die Zeit läuft wieder.", ChatFormatting.GREEN);
		an(Discord.nachricht("✅ Zurück am Arbeitspunkt", "**" + spieler() + "** war von **" + Zeit.uhrzeit(von) + "** bis **"
				+ Zeit.uhrzeit(jetzt) + "** weg (" + Zeit.dauer(dauer) + "). Die Zeit wurde abgezogen."
				+ (grund != null ? "\nGrund: " + grund : ""), Discord.ORANGE)
				.feld("Position", position(p), true)
				.feld("Weg gesamt (Schicht)", Zeit.dauer(s.wegMs), true), Hook.HAUPT);
		panelAktualisieren();
	}

	/** Admin setzt den Arbeitspunkt auf die aktuelle Position (z. B. neuer Auftrag woanders). */
	private static String arbeitspunktHier(String admin) {
		LocalPlayer p = Minecraft.getInstance().player;
		if (s == null) return "Keine Schicht aktiv.";
		if (p == null) return "Spieler ist gerade nicht in einer Welt.";
		String alt = arbeitspunkt();
		long jetzt = jetzt();
		if (s.wegSeit > 0) wegBeenden(jetzt, p, "Admin " + admin + " hat den Arbeitspunkt verlegt");
		s.wegOffen = false;
		arbeitspunktSetzen(p);
		speichernSchicht();
		chat("Admin " + admin + " hat deinen Arbeitspunkt auf deine Position gesetzt.", ChatFormatting.AQUA);
		an(Discord.nachricht("📍 Arbeitspunkt verlegt", "**Admin " + admin + "** hat den Arbeitspunkt von **" + spieler() + "** verlegt.", Discord.BLAU)
				.feld("Vorher", alt, true).feld("Jetzt", arbeitspunkt(), true), Hook.HAUPT);
		return "Arbeitspunkt ist jetzt " + arbeitspunkt() + ".";
	}

	// ================================================================== Werte für Menü und Nachrichten

	public static Einstellungen einstellungen() { return cfg; }
	public static Statistik statistik() { return statistik; }
	public static Schicht schicht() { return s; }
	public static String aktuellerServer() { return anzeigeServer(aktuellerServer); }

	public static String zustand() {
		if (s == null) return "Keine Schicht";
		if (s.status == Status.PAUSE) return "Pause seit " + Zeit.uhrzeit(s.pauseSeit);
		if (s.wegSeit > 0) return "Weggeteleportiert seit " + Zeit.uhrzeit(s.wegSeit);
		if (s.afkSeit > 0) return "AFK seit " + Zeit.uhrzeit(s.afkSeit);
		return "Arbeitet";
	}

	public static long jetzt() { return System.currentTimeMillis(); }

	public static long netto(long jetzt) {
		return Math.max(0, (jetzt - s.start) - pausenGesamt(jetzt) - afkGesamt(jetzt) - wegGesamt(jetzt));
	}

	public static long pausenGesamt(long jetzt) {
		return s.pausenMs + (s.status == Status.PAUSE ? jetzt - s.pauseSeit : 0);
	}

	public static long wegGesamt(long jetzt) {
		return s.wegMs + (s.wegSeit > 0 ? jetzt - s.wegSeit : 0);
	}

	public static long afkGesamt(long jetzt) {
		return s.afkMs + (s.afkSeit > 0 ? jetzt - s.afkSeit : 0);
	}

	/** Netto ÷ (Gesamtzeit − Pausen) in Prozent. */
	public static int produktivitaet(long jetzt) {
		long ohnePause = (jetzt - s.start) - pausenGesamt(jetzt);
		return ohnePause > 0 ? (int) Math.round(100.0 * netto(jetzt) / ohnePause) : 100;
	}

	/** [Verdienst, Abzug, Auszahlung] in Millionen. */
	public static double[] lohn(long nettoMs, int abzugStunden) {
		double brutto = brutto(nettoMs);
		double abzug = abzugStunden * stundensatz(nettoMs);
		return new double[]{brutto, abzug, Math.max(0, brutto - abzug)};
	}

	/** Verdienst der Schicht in Mio: Stundenlohn, Blocklohn und alles aus der Zeit vor einem Wechsel. */
	private static double brutto(long nettoMs) {
		return s.festLohn + s.blockGeld / 1_000_000 + (cfg.proBlock ? 0 : stundenVerdienst(nettoMs));
	}

	private static double stundenVerdienst(long nettoMs) {
		return Math.max(0, nettoMs - s.stundenAbMs) / 3_600_000.0 * cfg.stundenlohn;
	}

	/** Was eine Stunde Abzug kostet: der Stundenlohn, beim Blocklohn der Durchschnittsverdienst pro Stunde. */
	private static double stundensatz(long nettoMs) {
		return cfg.proBlock ? brutto(nettoMs) * 3_600_000.0 / Math.max(nettoMs, 60_000L) : cfg.stundenlohn;
	}

	public static long proStunde(int anzahl, long nettoMs) {
		return Math.round(anzahl * 3_600_000.0 / Math.max(nettoMs, 60_000L));
	}

	public static long summeAb(long ab) {
		long summe = 0;
		for (Eintrag e : statistik.schichten) if (e.ende >= ab) summe += e.nettoMs;
		if (s != null) summe += netto(jetzt());
		return summe;
	}

	public static long heuteStart() {
		return LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
	}

	public static long wocheStart() {
		return LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
				.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
	}

	/** Beträge werden in Millionen gespeichert. Anzeige: "1,5 Mio" oder unter 1 Mio "250.000". */
	public static String geld(double mio) {
		if (Math.abs(mio) >= 1) {
			String s = String.format(Locale.GERMANY, "%,.2f", mio);
			s = s.replaceAll("0+$", "").replaceAll(",$", "");
			return s + " Mio";
		}
		return String.format(Locale.GERMANY, "%,.0f", mio * 1_000_000);
	}

	/**
	 * Liest einen Betrag in Millionen: "1,5", "1.5", "1,5 Mio", "1,5m", "250k", "1.500.000" oder "1500000".
	 * Eine Zahl ohne Einheit ab 100.000 gilt als voller Betrag. Gibt -1 zurück, wenn ungültig.
	 */
	public static double parseMio(String text) {
		String t = text.trim().toLowerCase(Locale.ROOT).replace(" ", "").replace("$", "");
		double faktor = 1;
		boolean einheit = false;
		if (t.endsWith("mio")) {
			t = t.substring(0, t.length() - 3);
			einheit = true;
		} else if (t.endsWith("m")) {
			t = t.substring(0, t.length() - 1);
			einheit = true;
		} else if (t.endsWith("k")) {
			t = t.substring(0, t.length() - 1);
			faktor = 0.001;
			einheit = true;
		}
		if (t.matches("\\d{1,3}(\\.\\d{3})+(,\\d+)?")) t = t.replace(".", "");
		t = t.replace(',', '.');
		try {
			double v = Double.parseDouble(t) * faktor;
			if (!einheit && v >= 100_000) v /= 1_000_000;
			return v >= 0 && Double.isFinite(v) ? v : -1;
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	public static String erlaubteNamen() {
		List<String> namen = new ArrayList<>();
		for (String id : cfg.erlaubteItems) {
			Item item = Inventar.itemAusId(id);
			namen.add(item != null ? Inventar.name(item) : id);
		}
		return namen.isEmpty() ? "nichts" : String.join(", ", namen);
	}

	private static String bewertung(int prozent) {
		if (prozent >= 90) return "🔥";
		if (prozent >= 75) return "👍";
		if (prozent >= 50) return "😐";
		return "😴";
	}

	// ================================================================== Discord-Bot: Fernbefehle und Admin-Panel

	/** Läuft auf dem Client-Thread. Gibt die (nur für den Admin sichtbare) Antwort zurück. */
	private static String fernbefehl(String befehl, Map<String, String> o) {
		String admin = o.getOrDefault("_admin", "Admin");
		LocalPlayer p = Minecraft.getInstance().player;
		String antwort = switch (befehl) {
			case "status", "aktualisieren" -> statusText();
			case "arbeitspunkt" -> arbeitspunktHier(admin);
			case "pause" -> {
				if (s == null) yield "Keine Schicht aktiv.";
				if (s.status == Status.PAUSE) yield "Ist schon in der Pause.";
				pause("Von Admin " + admin + " pausiert", false);
				yield "Schicht pausiert.";
			}
			case "weiter" -> {
				if (s == null) yield "Keine Schicht aktiv.";
				if (s.status == Status.LAEUFT) yield "Schicht läuft schon.";
				weiter();
				yield "Schicht fortgesetzt.";
			}
			case "stop" -> {
				if (s == null) yield "Keine Schicht aktiv.";
				chat("Deine Schicht wurde von Admin " + admin + " beendet.", ChatFormatting.YELLOW);
				stop();
				yield "Schicht beendet. Die Zusammenfassung steht in #arbeitszeit.";
			}
			case "auszahlen" -> auszahlen(admin);
			case "inventar" -> {
				if (p == null) yield "Spieler ist gerade nicht in einer Welt.";
				inventarBericht(p, "auf Anfrage von " + admin);
				yield "Inventar wurde in #inventar geschickt.";
			}
			case "verwarnungen-reset" -> {
				int alt = statistik.warnungen;
				statistik.warnungen = 0;
				Speicher.speichern(STATISTIK, statistik);
				chat("Deine Verwarnungen wurden von Admin " + admin + " zurückgesetzt.", ChatFormatting.GREEN);
				an(Discord.nachricht("♻️ Verwarnungen zurückgesetzt", "**Admin " + admin + "** hat die Verwarnungen von **"
						+ spieler() + "** von " + alt + " auf 0 gesetzt.", Discord.GRUEN), Hook.HAUPT);
				yield "Verwarnungen: " + alt + " → 0";
			}
			case "verwarnen" -> {
				if (s == null) yield "Verwarnungen gehen nur während einer Schicht.";
				String grund = o.getOrDefault("grund", "ohne Grund");
				verwarnen(p != null ? position(p) : "unbekannt", "**Admin " + admin + "** hat **" + spieler() + "** verwarnt: " + grund,
						"Admin " + admin + ": " + grund);
				yield "Verwarnung gegeben (" + statistik.warnungen + "/" + WARNUNGEN_BIS_ABZUG + ").";
			}
			case "lohn" -> {
				double mio = parseMio(o.getOrDefault("mio", ""));
				yield mio < 0 || mio > 100_000 ? "Ungültiger Betrag. Beispiel: 1,5 (= 1,5 Mio pro Stunde)" : lohnSetzen(mio, admin);
			}
			case "lohnart" -> switch (o.getOrDefault("art", "")) {
				case "bloecke" -> lohnartSetzen(true, admin);
				case "stunden" -> lohnartSetzen(false, admin);
				default -> "Unbekannte Lohnart.";
			};
			case "blockpreis" -> blockpreisSetzen(o.getOrDefault("block", ""), o.getOrDefault("preis", ""), admin);
			case "blockpreise" -> blockpreisListe();
			case "erlauben", "verbieten" -> {
				Item item = Inventar.itemAusId(o.getOrDefault("item", "").trim().toLowerCase(Locale.ROOT));
				yield item == null ? "Unbekannte Item-ID. Beispiel: minecraft:oak_planks" : itemErlauben(item, befehl.equals("erlauben"), admin);
			}
			case "hauptserver" -> hauptServerSetzen(o.getOrDefault("adresse", ""), admin);
			case "einstellungen" -> einstellungenPerDiscord(o, admin);
			case "erlaubt" -> "**Immer erlaubt:** Rüstung, Waffen, Werkzeug, Speere, Essen, Tränke, Pfeile, Enderperlen, Wind Charges, Totems, Schild, Elytra\n"
					+ "**Zusätzlich erlaubt (" + cfg.erlaubteItems.size() + "):** " + kurz(erlaubteNamen());
			case "trennen" -> {
				an(Discord.nachricht("🔌 Getrennt", "**Admin " + admin + "** hat **" + spieler()
						+ "** getrennt. Der Schlüssel ist ungültig, der Spieler kann die Optionen wieder selbst einstellen.", Discord.ORANGE), Hook.HAUPT);
				yield "**" + spieler() + "** wird getrennt. Die Kanäle bleiben bestehen; mit `/schluessel` bekommt er einen neuen Schlüssel.";
			}
			case "announce" -> {
				if (p == null) yield "Spieler ist gerade nicht in einer Welt.";
				String text = o.getOrDefault("text", "").trim();
				if (text.isEmpty()) yield "Bitte einen Text eingeben.";
				if (text.length() > Announcement.MAX_ZEICHEN) yield "Der Text ist zu lang (höchstens " + Announcement.MAX_ZEICHEN + " Zeichen).";
				Announcement.zeigen(p, text);
				chat("Announcement von Admin " + admin + ": " + text, ChatFormatting.RED); // zum Nachlesen
				an(Discord.nachricht("📢 Announcement", "**Admin " + admin + "** an **" + spieler() + "**:\n" + text, Discord.LILA), Hook.HAUPT);
				yield "📢 Announcement wird **" + spieler() + "** groß angezeigt:\n" + text;
			}
			case "nachricht" -> {
				if (p == null) yield "Spieler ist gerade nicht in einer Welt.";
				chat("Nachricht von Admin " + admin + ": " + o.getOrDefault("text", ""), ChatFormatting.LIGHT_PURPLE);
				yield "Nachricht angezeigt.";
			}
			default -> "Unbekannter Befehl.";
		};
		panelAktualisieren();
		return antwort;
	}

	private static String statusText() {
		StringBuilder sb = new StringBuilder("**" + spieler() + "**: " + zustand() + "\n");
		if (s != null) {
			long j = jetzt();
			sb.append("Netto: ").append(Zeit.dauer(netto(j))).append(" · Pausen: ").append(Zeit.dauer(pausenGesamt(j)))
					.append(" · AFK: ").append(Zeit.dauer(afkGesamt(j)))
					.append(" · Weg: ").append(Zeit.dauer(wegGesamt(j))).append("\n")
					.append("Arbeitspunkt: ").append(arbeitspunkt()).append("\n")
					.append("Gesetzt: ").append(s.bloeckeGesetzt).append(" Blöcke · ").append(proStunde(s.bloeckeGesetzt, netto(j))).append(" /h\n");
		}
		sb.append("Lohn: ").append(lohnText()).append("\n");
		sb.append("Offen zu zahlen: **").append(geld(offenerLohn())).append("** · Verwarnungen: ")
				.append(statistik.warnungen).append("/").append(WARNUNGEN_BIS_ABZUG);
		return sb.toString();
	}

	/** Noch nicht ausgezahlter Lohn, inklusive der laufenden Schicht. */
	public static double offenerLohn() {
		double offen = statistik.offenEuro;
		if (s != null) offen += Math.max(0, lohn(netto(jetzt()), s.abzugStunden)[2] - s.ausgezahltEuro);
		return offen;
	}

	private static String auszahlen(String admin) {
		double betrag = offenerLohn();
		if (betrag < 0.000001) return "Es ist nichts offen.";
		statistik.ausgezahltGesamt += betrag;
		statistik.offenEuro = 0;
		if (s != null) {
			s.ausgezahltEuro = lohn(netto(jetzt()), s.abzugStunden)[2];
			speichernSchicht();
		}
		Speicher.speichern(STATISTIK, statistik);
		chat("Dir wurden " + geld(betrag) + " ausgezahlt (Admin " + admin + ").", ChatFormatting.GREEN);
		an(Discord.nachricht("💰 Ausgezahlt", "**Admin " + admin + "** hat **" + geld(betrag) + "** an **" + spieler()
				+ "** ausgezahlt. Offen ist jetzt 0.", Discord.GRUEN)
				.feld("Ausgezahlt insgesamt", geld(statistik.ausgezahltGesamt), true), Hook.HAUPT);
		return "Als ausgezahlt markiert: " + geld(betrag);
	}

	public static void panelAktualisieren() {
		panelSenden(false);
	}

	private static void panelSenden(boolean offline) {
		if (!DiscordBot.bereit()) return;
		long j = jetzt();
		String zustand = offline ? "⚫ Offline (Spiel geschlossen)" : s == null ? "⚪ Keine Schicht"
				: s.status == Status.PAUSE ? "🟡 " + zustand() : s.wegSeit > 0 ? "🔴 " + zustand()
				: s.afkSeit > 0 ? "🟠 " + zustand() : "🟢 Arbeitet";
		int farbe = offline ? 0x95A5A6 : s == null ? Discord.BLAU : s.status == Status.PAUSE ? Discord.GELB
				: s.wegSeit > 0 ? Discord.ROT : s.afkSeit > 0 ? Discord.ORANGE : Discord.GRUEN;
		Discord.Nachricht n = Discord.nachricht("🛠️ Admin-Panel · " + spieler(), "Live-Stand, aktualisiert alle 30 Sekunden.", farbe)
				.feld("Status", zustand, true)
				.feld("Server", offline ? "–" : aktuellerServer(), true)
				.feld("Hauptserver", cfg.hauptServer.isEmpty() ? "–" : cfg.hauptServer, true);
		if (s != null) {
			n.feld("Schicht seit", Zeit.uhrzeit(s.start), true)
					.feld("Netto (Schicht)", Zeit.dauer(netto(j)), true)
					.feld("Produktivität", produktivitaet(j) + " %", true)
					.feld("Arbeitspunkt", arbeitspunkt(), true);
		}
		n.feld("Heute", Zeit.dauer(summeAb(heuteStart())), true)
				.feld("Diese Woche", Zeit.dauer(summeAb(wocheStart())), true)
				.feld("Lohnart", (cfg.proBlock ? "🧱 " : "⏱️ ") + lohnText(), true)
				.feld("💰 Offen zu zahlen", "**" + geld(offenerLohn()) + "**", true)
				.feld("Ausgezahlt insgesamt", geld(statistik.ausgezahltGesamt), true)
				.feld("Verwarnungen", statistik.warnungen + " / " + WARNUNGEN_BIS_ABZUG, true)
				.feld("Lohnabzüge insgesamt", statistik.abzugStundenGesamt + " h", true)
				.feld("Verdächtige Items (Schicht)", s == null ? "–" : s.verdaechtigeFlags + "×", true);
		if (s != null) {
			n.feld("🧱 Gesetzt pro Stunde", "**Alle Blöcke**: " + s.bloeckeGesetzt + " gesetzt · " + proStunde(s.bloeckeGesetzt, netto(j)) + " /h\n"
					+ artenListe(netto(j), 10), false);
			if (!s.bezahltAnzahl.isEmpty()) n.feld("🧱 Bezahlte Blöcke (Schicht)", bezahltListe(netto(j)) + "Zusammen: **" + Blockpreise.text(s.blockGeld) + "**", false);
		}

		JsonArray reihen = new JsonArray();
		reihen.add(reihe(knopf(3, "💰 Ausgezahlt (Reset)", "auszahlen"), knopf(2, "♻️ Verwarnungen reset", "verwarnungen-reset"),
				knopf(2, "🎒 Inventar", "inventar"), knopf(1, "🔄 Aktualisieren", "aktualisieren")));
		reihen.add(reihe(knopf(2, "⏸️ Pause", "pause"), knopf(2, "▶️ Weiter", "weiter"),
				knopf(4, "⚠️ Verwarnen", "verwarnen"), knopf(4, "⏹️ Schicht beenden", "stop")));
		reihen.add(reihe(cfg.proBlock ? knopf(1, "⏱️ Auf Stundenlohn umstellen", "lohnart:stunden") : knopf(1, "🧱 Auf Blocklohn umstellen", "lohnart:bloecke"),
				knopf(2, "➕ Eigener Block", "block-neu"), knopf(2, "📋 Alle Blockpreise", "blockpreise"),
				knopf(3, "📢 Announcement", "announce")));
		reihen.add(reihe(blockAuswahl()));
		// Kurzinfo für die Übersicht aller Arbeiter auf dem Server
		JsonObject info = new JsonObject();
		info.addProperty("zustand", offline ? "offline" : s == null ? "frei" : s.status == Status.PAUSE ? "pause" : s.wegSeit > 0 ? "weg" : s.afkSeit > 0 ? "afk" : "arbeitet");
		info.addProperty("schicht", s == null ? "" : Zeit.dauer(netto(j)));
		info.addProperty("heute", Zeit.dauer(summeAb(heuteStart())));
		info.addProperty("offen", geld(offenerLohn()));
		info.addProperty("rate", s == null ? "" : proStunde(s.bloeckeGesetzt, netto(j)) + " Blöcke/h");
		info.addProperty("server", offline ? "" : aktuellerServer());
		DiscordBot.panel(n.embed(spieler()), reihen, info);
	}

	/** Auswahlmenü: Block wählen, dann fragt der Server nach dem Preis. Discord erlaubt höchstens 25 Einträge. */
	private static JsonObject blockAuswahl() {
		JsonArray optionen = new JsonArray();
		for (String k : Blockpreise.alle(cfg.blockPreise)) {
			if (optionen.size() == 25) break;
			JsonObject o = new JsonObject();
			o.addProperty("label", Blockpreise.name(k));
			o.addProperty("value", k);
			o.addProperty("description", preisText(cfg.blockPreise.getOrDefault(k, 0.0)));
			optionen.add(o);
		}
		JsonObject m = new JsonObject();
		m.addProperty("type", 3);
		m.addProperty("custom_id", "azb:block-preis:" + preisStand);
		m.addProperty("placeholder", "🧱 Blockpreis einstellen: Block wählen…");
		m.add("options", optionen);
		return m;
	}

	private static JsonObject knopf(int stil, String text, String id) {
		JsonObject b = new JsonObject();
		b.addProperty("type", 2);
		b.addProperty("style", stil);
		b.addProperty("label", text);
		b.addProperty("custom_id", "azb:" + id);
		return b;
	}

	private static JsonObject reihe(JsonObject... knoepfe) {
		JsonObject r = new JsonObject();
		r.addProperty("type", 1);
		JsonArray a = new JsonArray();
		for (JsonObject k : knoepfe) a.add(k);
		r.add("components", a);
		return r;
	}

	/** /einstellungen in Discord: ohne Optionen anzeigen, sonst ändern. */
	private static String einstellungenPerDiscord(Map<String, String> o, String admin) {
		List<String> aenderungen = new ArrayList<>();
		List<String> fehler = new ArrayList<>();
		if (o.containsKey("lohn")) {
			double mio = parseMio(o.get("lohn"));
			if (mio < 0 || mio > 100_000) fehler.add("Lohn ungültig (Beispiel: 1,5)");
			else if (Math.round(mio * 1_000_000) != Math.round(cfg.stundenlohn * 1_000_000)) aenderungen.add(lohnSetzen(mio, admin));
		}
		if (o.containsKey("hauptserver")) aenderungen.add(hauptServerSetzen(o.get("hauptserver"), admin));
		int[] werte = new int[6];
		String[] namen = {"afk", "erinnerung", "blockbericht", "invbericht", "teleport", "rueckkehr"};
		for (int i = 0; i < namen.length; i++) {
			werte[i] = -1;
			if (o.containsKey(namen[i])) {
				try {
					werte[i] = Integer.parseInt(o.get(namen[i]));
				} catch (NumberFormatException e) {
					fehler.add(namen[i] + " ungültig");
				}
			}
		}
		if (werte[0] >= 0) {
			cfg.afkSekunden = werte[0];
			aenderungen.add("AFK nach " + werte[0] + " s");
		}
		if (werte[1] >= 0) {
			cfg.pausenErinnerungMinuten = werte[1];
			aenderungen.add("Pausen-Erinnerung " + (werte[1] == 0 ? "aus" : "alle " + werte[1] + " min"));
		}
		if (werte[2] >= 0) {
			cfg.blockBerichtSekunden = werte[2];
			aenderungen.add("Block-Bericht alle " + werte[2] + " s");
		}
		if (werte[3] >= 0) {
			cfg.inventarBerichtMinuten = werte[3];
			aenderungen.add("Inventar-Bericht " + (werte[3] == 0 ? "nur bei Start/Stop/Flags" : "alle " + werte[3] + " min"));
		}
		if (werte[4] >= 0) {
			cfg.teleportBloecke = werte[4];
			aenderungen.add("Teleport-Erkennung " + (werte[4] == 0 ? "aus" : "ab " + werte[4] + " Blöcken"));
		}
		if (werte[5] >= 0) {
			cfg.rueckkehrBloecke = werte[5];
			aenderungen.add("Zeit läuft wieder im Umkreis von " + werte[5] + " Blöcken um den Arbeitspunkt");
		}
		Speicher.speichern(CONFIG, cfg);

		if (aenderungen.isEmpty() && fehler.isEmpty()) return einstellungenText();
		if (werte[0] >= 0 || werte[1] >= 0 || werte[2] >= 0 || werte[3] >= 0 || werte[4] >= 0 || werte[5] >= 0) {
			chat("Admin " + admin + " hat deine Einstellungen geändert.", ChatFormatting.AQUA);
			an(Discord.nachricht("🛠️ Einstellungen geändert", "**Admin " + admin + "** hat die Einstellungen von **" + spieler() + "** geändert.",
					Discord.BLAU).feld("Änderungen", String.join("\n", aenderungen), false), Hook.HAUPT);
		}
		StringBuilder sb = new StringBuilder();
		if (!aenderungen.isEmpty()) sb.append("✅ ").append(String.join("\n✅ ", aenderungen));
		if (!fehler.isEmpty()) sb.append(sb.isEmpty() ? "" : "\n").append("❌ ").append(String.join("\n❌ ", fehler));
		return sb.toString();
	}

	private static String einstellungenText() {
		return "**Einstellungen von " + spieler() + "**\n"
				+ "Lohnart: **" + (cfg.proBlock ? "Blocklohn" : "Stundenlohn") + "** (ändern im Admin-Panel oder mit /lohnart)\n"
				+ "Stundenlohn: **" + (cfg.stundenlohn > 0 ? geld(cfg.stundenlohn) : "nicht gesetzt") + "** · Blockpreise: **"
				+ cfg.blockPreise.size() + "** (siehe /blockpreise)\n"
				+ "Hauptserver: **" + (cfg.hauptServer.isEmpty() ? "–" : cfg.hauptServer) + "**\n"
				+ "AFK nach: **" + cfg.afkSekunden + " s** · Pausen-Erinnerung: **"
				+ (cfg.pausenErinnerungMinuten == 0 ? "aus" : cfg.pausenErinnerungMinuten + " min") + "**\n"
				+ "Block-Bericht: **" + cfg.blockBerichtSekunden + " s** · Inventar-Bericht: **"
				+ (cfg.inventarBerichtMinuten == 0 ? "nur Start/Stop/Flags" : cfg.inventarBerichtMinuten + " min") + "**\n"
				+ "Teleport-Erkennung: **" + (cfg.teleportBloecke == 0 ? "aus" : "ab " + cfg.teleportBloecke + " Blöcken") + "** · Zurück im Umkreis: **"
				+ cfg.rueckkehrBloecke + " Blöcke**\n"
				+ "Erlaubte Items: " + cfg.erlaubteItems.size() + " (siehe /erlaubt)\n"
				+ "Ändern z. B.: `/einstellungen lohn:1,5 afk:120`";
	}

	// ================================================================== Kopplung mit dem Discord-Bot

	/** Sobald ein Bot gekoppelt ist, stellen Admins alles in Discord ein. */
	public static boolean gesperrt() {
		return DiscordBot.gekoppelt();
	}

	private static boolean gesperrtMelden() {
		if (!gesperrt()) return false;
		chat("Gesperrt: Das stellen Admins in Discord ein (/einstellungen, /erlauben, /lohn).", ChatFormatting.RED);
		return true;
	}

	/** Vom Bot nach erfolgreicher Einrichtung aufgerufen (Client-Thread). */
	static void botEingerichtet(String server, boolean neuGekoppelt, boolean tokenGewechselt) {
		if (neuGekoppelt) {
			chat("Mit Discord-Server \"" + server + "\" gekoppelt. Deine Optionen stellen ab jetzt Admins in Discord ein.", ChatFormatting.AQUA);
			an(Discord.nachricht("🔗 Gekoppelt", "**" + spieler() + "** ist jetzt mit diesem Server gekoppelt. "
					+ "Einstellungen gehen nur noch hier: `/einstellungen`, `/lohn`, `/erlauben`, `/verbieten`, `/hauptserver`.", Discord.GRUEN)
					.feld("Aktuell", einstellungenText().replace("**Einstellungen von " + spieler() + "**\n", ""), false), Hook.HAUPT);
		}
		if (tokenGewechselt) {
			an(Discord.nachricht("🚩 Schlüssel geändert", "**" + spieler() + "** hat einen neuen Schlüssel eingetragen "
					+ "(der alte war ungültig).", Discord.ORANGE), Hook.HAUPT);
		}
		panelAktualisieren();
	}

	/** Nur erlaubt, wenn der Server den Schlüssel ablehnt (z. B. vom Admin erneuert). */
	public static String neuerSchluessel(String schluessel) {
		if (!DiscordBot.schluesselUngueltig() && !DiscordBot.vergeben())
			return "§cDer aktuelle Schlüssel funktioniert. Ändern geht nur über einen Admin (/trennen).";
		if (schluessel.isBlank()) return "§cBitte Schlüssel eintragen.";
		cfg.apiSchluessel = schluessel.trim();
		Speicher.speichern(CONFIG, cfg);
		DiscordBot.starten(cfg.apiAdresse, cfg.apiSchluessel);
		return "§aGespeichert. Verbinde…";
	}

	/** Ein Admin hat mit /trennen getrennt: Schlüssel löschen, Einstellungen wieder freigeben. */
	static void vomAdminGetrennt() {
		DiscordBot.entkoppeln();
		cfg.apiSchluessel = "";
		Speicher.speichern(CONFIG, cfg);
		chat("Ein Admin hat dich vom Discord getrennt. Du kannst die Optionen wieder selbst einstellen.", ChatFormatting.YELLOW);
	}

	// ================================================================== Speichern aus dem Menü

	/** Speichert die Discord-Einstellungen und startet den Bot neu, wenn nötig. Gibt eine Meldung zurück. */
	public static String discordSpeichern(String adresse, String schluessel, String haupt, String block, String inv) {
		if (gesperrt()) return "§cGesperrt: Du bist mit Discord gekoppelt. Trennen kann nur ein Admin mit /trennen.";
		String[] urls = {haupt.trim(), block.trim(), inv.trim()};
		for (String u : urls) if (!u.isEmpty() && !Discord.istGueltig(u)) return "§cUngültige Webhook-URL: " + kurz(u);
		adresse = adresse.trim().replaceAll("/+$", "");
		schluessel = schluessel.trim();
		if (adresse.isEmpty()) return "§cDie Server-Adresse ist Pflicht (vom Admin, z. B. http://1.2.3.4:8080).";
		if (!adresse.matches("https?://[^\\s/]+(:\\d+)?(/.*)?")) adresse = "http://" + adresse;
		if (!adresse.matches("https?://[^\\s/]+(:\\d+)?(/.*)?")) return "§cUngültige Adresse. Beispiel: http://1.2.3.4:8080";
		if (schluessel.isEmpty()) return "§cDer Schlüssel ist Pflicht. Ein Admin erzeugt ihn in Discord mit /schluessel.";
		if (!schluessel.startsWith("azb_")) return "§cDas ist kein Anti-AZB-Schlüssel (beginnt mit azb_).";
		boolean neustart = !schluessel.equals(cfg.apiSchluessel) || !adresse.equals(cfg.apiAdresse) || !DiscordBot.bereit();
		cfg.apiAdresse = adresse;
		cfg.apiSchluessel = schluessel;
		cfg.webhookUrl = urls[0];
		cfg.blockWebhookUrl = urls[1];
		cfg.inventarWebhookUrl = urls[2];
		Speicher.speichern(CONFIG, cfg);
		if (neustart) DiscordBot.starten(cfg.apiAdresse, cfg.apiSchluessel);
		return "§aGespeichert." + (neustart ? " Verbinde…" : "");
	}

	/** Speichert die Arbeits-Einstellungen. Lohn und Hauptserver werden wie gewohnt gemeldet. */
	public static String optionenSpeichern(String server, String lohn, String afk, String erinnerung, String block, String inv) {
		if (gesperrt()) return "§cGesperrt: Das stellen Admins in Discord mit /einstellungen ein.";
		double euro = parseMio(lohn);
		int afkS, erinnerungM, blockS, invM;
		if (euro < 0) return "§cStundenlohn ungültig. Beispiel: 1,5 (= 1,5 Mio)";
		try {
			afkS = Integer.parseInt(afk.trim());
			erinnerungM = Integer.parseInt(erinnerung.trim());
			blockS = Integer.parseInt(block.trim());
			invM = Integer.parseInt(inv.trim());
		} catch (NumberFormatException e) {
			return "§cBitte nur Zahlen eintragen.";
		}
		if (euro > 100_000) return "§cStundenlohn zu hoch.";
		if (afkS < 10 || afkS > 3600) return "§cAFK-Zeit: 10 bis 3600 Sekunden.";
		if (erinnerungM < 0 || erinnerungM > 1440) return "§cPausen-Erinnerung: 0 bis 1440 Minuten.";
		if (blockS < 30 || blockS > 3600) return "§cBlock-Bericht: 30 bis 3600 Sekunden.";
		if (invM < 0 || invM > 1440) return "§cInventar-Bericht: 0 bis 1440 Minuten.";

		if (!server.trim().isEmpty() && !normal(server).equals(cfg.hauptServer)) hauptServerSetzen(server);
		if (Math.round(euro * 1_000_000) != Math.round(cfg.stundenlohn * 1_000_000)) lohnSetzen(euro);
		cfg.afkSekunden = afkS;
		cfg.pausenErinnerungMinuten = erinnerungM;
		cfg.blockBerichtSekunden = blockS;
		cfg.inventarBerichtMinuten = invM;
		Speicher.speichern(CONFIG, cfg);
		panelAktualisieren();
		return "§aGespeichert.";
	}

	// ================================================================== intern

	/** Vergleichs-Stand (Format v2, unabhängig von der Anzeige). */
	private static String stand() {
		List<String> items = new ArrayList<>(cfg.erlaubteItems);
		items.sort(null);
		return "v2|Lohn: " + cfg.stundenlohn + " Mio · Hauptserver: " + (cfg.hauptServer.isEmpty() ? "–" : cfg.hauptServer)
				+ (cfg.proBlock ? " · Lohnart: pro Block" : "")
				+ (cfg.blockPreise.isEmpty() ? "" : " · Blockpreise: " + new TreeMap<>(cfg.blockPreise))
				+ " · Erlaubte Items: " + (items.isEmpty() ? "–" : String.join(", ", items));
	}

	private static void standMerken() {
		statistik.gemeldeterStand = stand();
		Speicher.speichern(STATISTIK, statistik);
	}

	private static String kurz(String text) {
		return text.length() > 1000 ? text.substring(0, 1000) + "…" : text;
	}

	private static void an(Discord.Nachricht n, Hook h) {
		if (DiscordBot.aktiv()) DiscordBot.senden(h, n.embed(spieler()));
		else n.senden(cfg.url(h), spieler(), SchichtManager::discordFehler);
	}

	/** Gibt es für diese Art einen Discord-Kanal (Bot oder Webhook)? */
	private static boolean kanalAktiv(Hook h) {
		return DiscordBot.aktiv() || Discord.istGueltig(cfg.url(h));
	}

	private static String wer(String admin) {
		return admin != null ? "Admin " + admin : spieler();
	}

	private static void speichernSchicht() {
		if (s != null) Speicher.speichern(SCHICHT, s);
	}

	public static String spieler() {
		return Minecraft.getInstance().getUser().getName();
	}

	private static void discordFehler(String meldung) {
		Minecraft.getInstance().execute(() -> chat(meldung, ChatFormatting.RED));
	}

	public static void chat(String text, ChatFormatting farbe) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			AntiAzbMod.LOG.info("[Anti AZB] {}", text);
			return;
		}
		Plattform.chat(mc.player, Component.literal("[Anti AZB] ").withStyle(ChatFormatting.GOLD)
				.append(Component.literal(text).withStyle(farbe)));
	}
}
