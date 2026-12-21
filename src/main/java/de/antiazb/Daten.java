package de.antiazb;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Alle Datenklassen, die als JSON gespeichert werden. */
public final class Daten {
	private Daten() {}

	/** Die drei Discord-Webhooks. */
	public enum Hook {
		HAUPT("Haupt-Webhook"),
		BLOCK("Block-Webhook"),
		INVENTAR("Inventar-Webhook");

		public final String anzeige;

		Hook(String anzeige) {
			this.anzeige = anzeige;
		}
	}

	/** config/antiazb/config.json */
	public static class Einstellungen {
		/** Arbeitszeit, Server-Wechsel, Verwarnungen, Lohn. */
		public String webhookUrl = "";
		/** Block-Bericht. */
		public String blockWebhookUrl = "";
		/** Inventar-Berichte und verdächtige Items. */
		public String inventarWebhookUrl = "";

		/** Adresse des Anti-AZB-Servers des Admins, z. B. http://123.45.67.89:8080. */
		public String apiAdresse = "https://azb.62-83-129-11.sslip.io";
		/** Schlüssel vom Admin (Discord: /schluessel). Wenn gesetzt, ersetzt der Server die Webhooks. */
		public String apiSchluessel = "";
		/** Alt (bis 1.2.3, eigener Bot pro Spieler): wird beim Start gelöscht. */
		public String botToken = "";
		public String guildId = "";

		public int afkSekunden = 60;
		public int pausenErinnerungMinuten = 120;
		public int blockBerichtSekunden = 60;
		/** Abstand der Inventar-Berichte in Minuten (0 = nur bei Start/Stop und Flags). */
		public int inventarBerichtMinuten = 5;
		/** Sprung um mehr Blöcke auf einmal = weggeteleportiert (0 = aus). */
		public int teleportBloecke = 2000;
		/** So nah muss man wieder am Arbeitspunkt sein, damit die Zeit weiterläuft. */
		public int rueckkehrBloecke = 100;

		/** Adresse des Arbeits-Servers, z. B. hugosmp.net. Leer = wird bei /arbeit start gesetzt. */
		public String hauptServer = "";
		/** Stundenlohn in Millionen (1.5 = 1,5 Mio pro Stunde). */
		public double stundenlohn = 0;
		/** true = Bezahlung pro platziertem Block statt pro Stunde. */
		public boolean proBlock = false;
		/** Preis pro platziertem Block (voller Betrag, nicht Mio). Schlüssel siehe {@link Blockpreise}. */
		public Map<String, Double> blockPreise = new LinkedHashMap<>();
		/** Item-IDs, die zusätzlich zu den Standard-Items ins Inventar dürfen (z. B. minecraft:oak_planks). */
		public List<String> erlaubteItems = new ArrayList<>();

		public String url(Hook h) {
			return switch (h) {
				case HAUPT -> webhookUrl;
				case BLOCK -> blockWebhookUrl;
				case INVENTAR -> inventarWebhookUrl;
			};
		}

		public void setUrl(Hook h, String url) {
			switch (h) {
				case HAUPT -> webhookUrl = url;
				case BLOCK -> blockWebhookUrl = url;
				case INVENTAR -> inventarWebhookUrl = url;
			}
		}
	}

	public enum Status { LAEUFT, PAUSE }

	/** Die laufende Schicht: config/antiazb/schicht.json */
	public static class Schicht {
		public long start;
		public Status status = Status.LAEUFT;

		public long pauseSeit;
		public boolean autoPause;
		public long pausenMs;
		public int pausenAnzahl;

		public long afkSeit;
		public long afkMs;
		public int afkAnzahl;

		/** Weggeteleportiert: Zeit läuft nicht, bis man zurück am Arbeitspunkt ist. */
		public long wegSeit;
		public long wegMs;
		public int wegAnzahl;
		/** Weg, aber gerade in der Pause (oder Spiel geschlossen): nach /weiter weiter weg. */
		public boolean wegOffen;
		public boolean hatArbeitspunkt;
		public double arbeitX, arbeitZ;
		public String arbeitDim = "";

		public int bloeckeAbgebaut;
		public int bloeckeGesetzt;
		public Map<String, Integer> gesetztNachArt = new LinkedHashMap<>();
		public List<String> letzteBloecke = new ArrayList<>();

		/** Mit Blocklohn verdient (voller Betrag), insgesamt und je Preis-Schlüssel. */
		public double blockGeld;
		public Map<String, Integer> bezahltAnzahl = new LinkedHashMap<>();
		public Map<String, Double> bezahltGeld = new LinkedHashMap<>();
		/** Stundenlohn (Mio) aus Abschnitten vor einem Wechsel auf Blocklohn. */
		public double festLohn;
		/** Netto-Zeit, ab der der Stundenlohn zählt (nach einem Wechsel zurück). */
		public long stundenAbMs;

		public long zielMs;
		public boolean zielErreicht;

		public long arbeitetSeit;
		public int erinnerungenGesendet;

		/** true, solange man seit dem letzten Hauptserver-Besuch auf einem anderen Server war. */
		public boolean fremdServerBesucht;
		public String fremdServer = "";
		/** Verwarnungen in dieser Schicht. */
		public int verwarnungen;
		/** Abgezogene Stunden Lohn in dieser Schicht. */
		public int abzugStunden;
		public int verdaechtigeFlags;
		/** In dieser Schicht schon als ausgezahlt markierter Betrag. */
		public double ausgezahltEuro;

		public long zuletztGesehen;
	}

	/** Eine beendete Schicht in config/antiazb/statistik.json */
	public static class Eintrag {
		public long start;
		public long ende;
		public long nettoMs;
		public long pausenMs;
		public long afkMs;
		public long wegMs;
		public int bloeckeAbgebaut;
		public int bloeckeGesetzt;
		public double stundenlohn;
		public boolean proBlock;
		public int abzugStunden;
		public double auszahlung;
	}

	/** Discord-IDs, die der Bot angelegt hat: config/antiazb/bot.json */
	public static class BotDaten {
		public String guildId = "";
		public String kategorieId = "";
		public Map<String, String> kanaele = new LinkedHashMap<>();
		public String panelNachricht = "";
		/** Nach der ersten erfolgreichen Einrichtung: Bot lässt sich im Spiel nicht mehr trennen. */
		public boolean gekoppelt;
		/** SHA-256 des Tokens (nicht der Token selbst), um einen Token-Wechsel zu erkennen. */
		public String tokenHash = "";
	}

	public static class Statistik {
		public List<Eintrag> schichten = new ArrayList<>();
		/** Verwarnungen seit dem letzten Lohnabzug (0–2). */
		public int warnungen;
		public int abzugStundenGesamt;
		/** Noch nicht ausgezahlter Lohn aus beendeten Schichten. */
		public double offenEuro;
		public double ausgezahltGesamt;
		/** Zuletzt gemeldeter Stand von Lohn, Hauptserver und erlaubten Items, um Änderungen an der Datei zu erkennen. */
		public String gemeldeterStand;
	}
}
