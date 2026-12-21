package de.antiazb;

import de.antiazb.Daten.Eintrag;
import de.antiazb.Daten.Einstellungen;
import de.antiazb.Daten.Schicht;
import de.antiazb.Daten.Statistik;
import de.antiazb.Plattform.Zeichner;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Das Stats-Menü, geöffnet mit /antiazb. Alle Werte werden jedes Bild neu berechnet, also live. */
public class MenuScreen extends Plattform.BasisScreen {
	private static final String[] TABS = {"Übersicht", "Lohn", "Blöcke", "Inventar", "Verlauf", "Discord", "Optionen"};
	private static final int TAB_DISCORD = 5, TAB_OPTIONEN = 6;
	private static final DateTimeFormatter DATUM = DateTimeFormatter.ofPattern("dd.MM. HH:mm");

	private static final int WEISS = 0xFFFFFFFF;
	private static final int GRAU = 0xFFAAAAAA;
	private static final int GOLD = 0xFFFFAA00;
	private static final int GRUEN = 0xFF55FF55;
	private static final int ROT = 0xFFFF5555;
	private static final int GELB = 0xFFFFFF55;
	private static final int AQUA = 0xFF55FFFF;

	private static int tab = 0;

	private record Zeile(String links, String rechts, int farbe) {}

	/** Eingabefelder des aktuellen Einstellungs-Tabs mit ihrer Beschriftung. */
	private final List<String> feldNamen = new ArrayList<>();
	private final List<EditBox> felder = new ArrayList<>();
	private String meldung = "";

	/** Beim nächsten Öffnen direkt den Discord-Tab zeigen. */
	public static void discordTabWaehlen() {
		tab = TAB_DISCORD;
	}

	public MenuScreen() {
		super(Component.literal("Anti AZB"));
	}

	private int x0() { return width / 2 - 200; }
	private int x1() { return width / 2 + 200; }
	private int y0() { return 54; }
	private int y1() { return height - 34; }

	@Override
	protected void init() {
		int breite = 54, abstand = 3;
		int gesamt = TABS.length * breite + (TABS.length - 1) * abstand;
		int x = width / 2 - gesamt / 2;
		for (int i = 0; i < TABS.length; i++) {
			final int nr = i;
			addRenderableWidget(Button.builder(Component.literal(TABS[i]), b -> {
				tab = nr;
				meldung = "";
				rebuildWidgets();
			}).bounds(x + i * (breite + abstand), 28, breite, 20).build()).active = tab != i;
		}
		addRenderableWidget(Button.builder(Component.literal("Schließen"), b -> onClose())
				.bounds(width / 2 - 50, height - 28, 100, 20).build());

		feldNamen.clear();
		felder.clear();
		Einstellungen c = SchichtManager.einstellungen();
		boolean gesperrt = SchichtManager.gesperrt();
		if (tab == TAB_DISCORD && gesperrt) {
			// Gekoppelt: nur wenn der Server den Schlüssel ablehnt, darf ein neuer eingetragen werden.
			if (DiscordBot.schluesselUngueltig() || DiscordBot.vergeben()) {
				EditBox k = feld("Neuer Schlüssel", "", "vom Admin (Discord: /schluessel)", 120);
				k.addFormatter((text, pos) -> FormattedCharSequence.forward("•".repeat(text.length()), Style.EMPTY));
				addRenderableWidget(Button.builder(Component.literal("Neuen Schlüssel speichern"),
						b -> meldung = SchichtManager.neuerSchluessel(felder.get(0).getValue()))
						.bounds(x0() + 10, zeileY(1) + 6, 185, 20).build());
			}
		} else if (tab == TAB_OPTIONEN && gesperrt) {
			// nur Anzeige, keine Felder
		} else if (tab == TAB_DISCORD) {
			feld("Server-Adresse", c.apiAdresse, "Standard: https://azb.62-83-129-11.sslip.io", 200);
			EditBox k = feld("Schlüssel", c.apiSchluessel, "vom Admin (Discord: /schluessel)", 120);
			k.addFormatter((text, pos) -> FormattedCharSequence.forward("•".repeat(text.length()), Style.EMPTY));
			feld("Haupt-Webhook (Ersatz)", c.webhookUrl, "nur ohne Bot nötig", 250);
			feld("Block-Webhook (Ersatz)", c.blockWebhookUrl, "nur ohne Bot nötig", 250);
			feld("Inventar-Webhook (Ersatz)", c.inventarWebhookUrl, "nur ohne Bot nötig", 250);
			int y = zeileY(felder.size()) + 6;
			addRenderableWidget(Button.builder(Component.literal("Speichern & verbinden"), b -> meldung = SchichtManager.discordSpeichern(
					felder.get(0).getValue(), felder.get(1).getValue(), felder.get(2).getValue(), felder.get(3).getValue(), felder.get(4).getValue()))
					.bounds(x0() + 10, y, 185, 20).build());
		} else if (tab == TAB_OPTIONEN) {
			feld("Hauptserver (Adresse)", c.hauptServer, "z. B. hugosmp.net", 100);
			feld("Stundenlohn (in Mio)", fmt(c.stundenlohn), "z. B. 1,5 = 1,5 Mio pro Stunde", 20);
			feld("AFK nach (Sekunden)", String.valueOf(c.afkSekunden), "10–3600", 5);
			feld("Pausen-Erinnerung (Min.)", String.valueOf(c.pausenErinnerungMinuten), "0 = aus", 5);
			feld("Block-Bericht (Sekunden)", String.valueOf(c.blockBerichtSekunden), "30–3600", 5);
			feld("Inventar-Bericht (Min.)", String.valueOf(c.inventarBerichtMinuten), "0 = nur Start/Stop/Flags", 5);
			int y = zeileY(felder.size()) + 6;
			addRenderableWidget(Button.builder(Component.literal("Speichern"), b -> meldung = SchichtManager.optionenSpeichern(
					felder.get(0).getValue(), felder.get(1).getValue(), felder.get(2).getValue(),
					felder.get(3).getValue(), felder.get(4).getValue(), felder.get(5).getValue()))
					.bounds(x0() + 10, y, 120, 20).build());
			addRenderableWidget(Button.builder(Component.literal("Item in Hand erlauben"), b -> {
				SchichtManager.handErlauben(true);
				meldung = "§7Siehe Chat.";
			}).bounds(x0() + 140, y, 120, 20).build());
			addRenderableWidget(Button.builder(Component.literal("Item in Hand verbieten"), b -> {
				SchichtManager.handErlauben(false);
				meldung = "§7Siehe Chat.";
			}).bounds(x0() + 270, y, 120, 20).build());
		}
	}

	private int zeileY(int i) {
		return y0() + 10 + i * 24;
	}

	private EditBox feld(String name, String wert, String hinweis, int max) {
		EditBox box = new EditBox(font, x0() + 160, zeileY(felder.size()), 230, 18, Component.literal(name));
		box.setMaxLength(max);
		box.setValue(wert == null ? "" : wert);
		box.setHint(Component.literal(hinweis).withStyle(ChatFormatting.DARK_GRAY));
		addRenderableWidget(box);
		feldNamen.add(name);
		felder.add(box);
		return box;
	}

	private static String fmt(double d) {
		return d == Math.floor(d) ? String.valueOf((long) d) : String.valueOf(d).replace('.', ',');
	}

	@Override
	protected void hintergrund(Zeichner g, int mx, int my, float delta) {
		g.fill(x0(), y0(), x1(), y1(), 0xC0101010);
		g.outline(x0(), y0(), x1() - x0(), y1() - y0(), 0xFF555555);
	}

	@Override
	protected void zeichnen(Zeichner g, int mx, int my, float delta) {
		g.centeredText(font, "§6§lAnti AZB §r§7· " + SchichtManager.spieler(), width / 2, 12, WEISS);
		int x0 = x0(), y0 = y0();

		boolean gesperrt = SchichtManager.gesperrt();
		if (tab == TAB_DISCORD && gesperrt) {
			for (int i = 0; i < feldNamen.size(); i++) g.text(font, feldNamen.get(i), x0 + 10, zeileY(i) + 5, GRAU);
			int y = felder.isEmpty() ? y0 + 10 : zeileY(1) + 34;
			Component st = Component.literal("Discord: " + DiscordBot.status());
			g.textWithWordWrap(font, st, x0 + 10, y, 380, DiscordBot.bereit() ? GRUEN : GELB);
			y += font.split(st, 380).size() * 9 + 8;
			g.text(font, "§6Mit Discord gekoppelt (gesperrt)", x0 + 10, y, WEISS);
			y += 12;
			for (String zeile : new String[]{
					"§7Adresse, Schlüssel und alle Optionen sind jetzt gesperrt.",
					"§7Admins stellen alles in Discord ein: /einstellungen, /lohn,",
					"§7/erlauben, /verbieten, /hauptserver.",
					"§7Trennen kann nur ein Admin mit /trennen."}) {
				g.text(font, zeile, x0 + 10, y, GRAU);
				y += 11;
			}
			if (DiscordBot.schluesselUngueltig() || DiscordBot.vergeben())
				g.text(font, "§cDer Schlüssel wird abgelehnt. Trag oben einen neuen vom Admin ein.", x0 + 10, y + 4, WEISS);
			if (!meldung.isEmpty()) g.text(font, meldung, x0 + 10, y + 16, WEISS);
			return;
		}
		if (tab == TAB_OPTIONEN && gesperrt) {
			// fällt unten in die normale Zeilen-Anzeige
		} else if (tab == TAB_DISCORD || tab == TAB_OPTIONEN) {
			for (int i = 0; i < feldNamen.size(); i++) g.text(font, feldNamen.get(i), x0 + 10, zeileY(i) + 5, GRAU);
			int y = zeileY(felder.size()) + 34;
			if (tab == TAB_DISCORD) {
				boolean ok = DiscordBot.bereit();
				Component st = Component.literal("Discord: " + DiscordBot.status());
				g.textWithWordWrap(font, st, x0 + 10, y, 380, ok ? GRUEN : GELB);
				y += font.split(st, 380).size() * 9 + 4;
				g.text(font, "§7Adresse und Schlüssel bekommst du vom Admin (Discord: /schluessel Name).", x0 + 10, y, GRAU);
				y += 11;
				g.text(font, "§7Ohne Schlüssel kannst du keine Schicht starten.", x0 + 10, y, GRAU);
				y += 11;
			} else {
				g.text(font, "§7Änderungen an Lohn, Hauptserver und Items werden in Discord gemeldet.", x0 + 10, y, GRAU);
				y += 11;
			}
			if (!meldung.isEmpty()) g.text(font, meldung, x0 + 10, y + 4, WEISS);
			return;
		}

		g.enableScissor(x0, y0, x1(), y1());
		List<Zeile> zeilen = switch (tab) {
			case 1 -> lohnTab();
			case 2 -> blockTab();
			case 3 -> inventarTab(g, x0, y0);
			case 4 -> verlaufTab();
			case TAB_OPTIONEN -> optionenGesperrtTab();
			default -> uebersichtTab();
		};
		int y = y0 + 8;
		for (Zeile z : zeilen) {
			if (z.rechts == null) {
				g.text(font, z.links, x0 + 10, y, z.farbe);
			} else {
				g.text(font, z.links, x0 + 10, y, GRAU);
				g.text(font, z.rechts, x0 + 170, y, z.farbe);
			}
			y += z.links.isEmpty() ? 5 : 11;
		}
		g.disableScissor();
	}

	// ------------------------------------------------------------------ Tabs

	private List<Zeile> uebersichtTab() {
		List<Zeile> z = new ArrayList<>();
		Schicht s = SchichtManager.schicht();
		Einstellungen c = SchichtManager.einstellungen();
		long jetzt = SchichtManager.jetzt();

		z.add(titel("Aktuelle Schicht"));
		if (s == null) {
			z.add(new Zeile("Status", "Keine Schicht · /arbeit start", GRAU));
		} else {
			String zustand = SchichtManager.zustand();
			z.add(new Zeile("Status", zustand, zustand.startsWith("Arbeitet") ? GRUEN : zustand.startsWith("AFK") ? ROT : GELB));
			z.add(new Zeile("Gestartet", Zeit.uhrzeit(s.start), WEISS));
			z.add(new Zeile("Gesamtzeit", Zeit.dauer(jetzt - s.start), WEISS));
			z.add(new Zeile("Netto-Arbeitszeit", Zeit.dauer(SchichtManager.netto(jetzt)), GRUEN));
			z.add(new Zeile("Pausen", s.pausenAnzahl + "× · " + Zeit.dauer(SchichtManager.pausenGesamt(jetzt)), GELB));
			z.add(new Zeile("AFK (abgezogen)", s.afkAnzahl + "× · " + Zeit.dauer(SchichtManager.afkGesamt(jetzt)), ROT));
			int p = SchichtManager.produktivitaet(jetzt);
			z.add(new Zeile("Produktivität", p + " %", p >= 75 ? GRUEN : p >= 50 ? GELB : ROT));
			if (s.zielMs > 0) {
				long rest = s.zielMs - SchichtManager.netto(jetzt);
				z.add(new Zeile("Ziel", Zeit.dauer(s.zielMs) + (s.zielErreicht || rest <= 0 ? " ✔ erreicht" : " · noch " + Zeit.dauer(rest)), AQUA));
			}
		}
		z.add(leer());
		z.add(titel("Zeiten"));
		z.add(new Zeile("Heute", Zeit.dauer(SchichtManager.summeAb(SchichtManager.heuteStart())), WEISS));
		z.add(new Zeile("Diese Woche", Zeit.dauer(SchichtManager.summeAb(SchichtManager.wocheStart())), WEISS));
		z.add(leer());
		z.add(titel("Verbindung"));
		z.add(new Zeile("Aktueller Server", SchichtManager.aktuellerServer(), WEISS));
		z.add(new Zeile("Hauptserver", c.hauptServer.isEmpty() ? "nicht gesetzt" : c.hauptServer, c.hauptServer.isEmpty() ? ROT : WEISS));
		z.add(new Zeile("Discord-Bot", DiscordBot.status(), DiscordBot.bereit() ? GRUEN : GELB));
		z.add(new Zeile("Webhooks", hook("Haupt", c.webhookUrl) + "  " + hook("Block", c.blockWebhookUrl) + "  " + hook("Inventar", c.inventarWebhookUrl), WEISS));
		return z;
	}

	private List<Zeile> lohnTab() {
		List<Zeile> z = new ArrayList<>();
		Schicht s = SchichtManager.schicht();
		Einstellungen c = SchichtManager.einstellungen();
		Statistik st = SchichtManager.statistik();

		z.add(titel("Lohn"));
		z.add(new Zeile("Lohnart", c.proBlock ? "Blocklohn" : "Stundenlohn", WEISS));
		z.add(new Zeile("Lohn", SchichtManager.lohnText(), SchichtManager.lohnAktiv() ? WEISS : GRAU));
		if (s != null && SchichtManager.lohnAktiv()) {
			double[] l = SchichtManager.lohn(SchichtManager.netto(SchichtManager.jetzt()), s.abzugStunden);
			z.add(new Zeile("Verdienst (Schicht)", SchichtManager.geld(l[0]), WEISS));
			z.add(new Zeile("Abzug (Schicht)", s.abzugStunden + " h · " + SchichtManager.geld(l[1]), s.abzugStunden > 0 ? ROT : WEISS));
			z.add(new Zeile("Auszahlung (Schicht)", SchichtManager.geld(l[2]), GRUEN));
		}
		z.add(new Zeile("Offen zu zahlen", SchichtManager.geld(SchichtManager.offenerLohn()), GOLD));
		z.add(new Zeile("Ausgezahlt gesamt", SchichtManager.geld(st.ausgezahltGesamt), WEISS));
		z.add(leer());

		z.add(titel("Verstöße"));
		int w = st.warnungen;
		z.add(new Zeile("Verwarnungen", w + " / " + SchichtManager.WARNUNGEN_BIS_ABZUG + "  (bei " + SchichtManager.WARNUNGEN_BIS_ABZUG
				+ " → 1 h Lohnabzug)", w == 0 ? GRUEN : w == 1 ? GELB : ROT));
		if (s != null) {
			z.add(new Zeile("Verwarnungen (Schicht)", String.valueOf(s.verwarnungen), s.verwarnungen > 0 ? ROT : WEISS));
			z.add(new Zeile("Gerade auf fremdem Server", s.fremdServerBesucht ? "Ja: " + s.fremdServer : "Nein", s.fremdServerBesucht ? ROT : GRUEN));
			z.add(new Zeile("Verdächtige Items (Schicht)", s.verdaechtigeFlags + "× geflaggt", s.verdaechtigeFlags > 0 ? ROT : GRUEN));
		}
		z.add(new Zeile("Lohnabzüge gesamt", st.abzugStundenGesamt + " h", st.abzugStundenGesamt > 0 ? ROT : WEISS));
		if (c.proBlock) {
			long netto = s == null ? 0 : SchichtManager.netto(SchichtManager.jetzt());
			z.add(leer());
			z.add(titel("Blockpreise"));
			if (c.blockPreise.isEmpty()) z.add(new Zeile("Noch kein Preis eingestellt.", null, GRAU));
			for (Map.Entry<String, Double> e : c.blockPreise.entrySet()) {
				int n = s == null ? 0 : s.bezahltAnzahl.getOrDefault(e.getKey(), 0);
				z.add(new Zeile(Blockpreise.name(e.getKey()), Blockpreise.text(e.getValue()) + " pro Block"
						+ (s == null ? "" : "  ·  " + n + "×  ·  " + SchichtManager.proStunde(n, netto) + " /h"), AQUA));
			}
		}
		return z;
	}

	private List<Zeile> blockTab() {
		List<Zeile> z = new ArrayList<>();
		Schicht s = SchichtManager.schicht();
		if (s == null) {
			z.add(new Zeile("Keine Schicht aktiv.", null, GRAU));
			return z;
		}
		long netto = SchichtManager.netto(SchichtManager.jetzt());
		z.add(titel("Blöcke"));
		z.add(new Zeile("Abgebaut", String.valueOf(s.bloeckeAbgebaut), WEISS));
		z.add(new Zeile("Gesetzt", s.bloeckeGesetzt + "  ·  " + SchichtManager.proStunde(s.bloeckeGesetzt, netto) + " /h", GRUEN));
		z.add(leer());
		z.add(titel("Letzte 5 Blöcke"));
		if (s.letzteBloecke.isEmpty()) z.add(new Zeile("Noch keine Blöcke gesetzt.", null, GRAU));
		for (int i = 0; i < s.letzteBloecke.size(); i++) z.add(new Zeile((i + 1) + ". " + s.letzteBloecke.get(i), null, WEISS));
		z.add(leer());
		z.add(titel("Pro Art"));
		for (Map.Entry<String, Integer> e : SchichtManager.artenSortiert()) {
			z.add(new Zeile(e.getKey(), e.getValue() + " gesetzt  ·  " + SchichtManager.proStunde(e.getValue(), netto) + " /h", AQUA));
		}
		return z;
	}

	private List<Zeile> inventarTab(Zeichner g, int x0, int y0) {
		List<Zeile> z = new ArrayList<>();
		Einstellungen c = SchichtManager.einstellungen();
		LocalPlayer p = minecraft.player;
		z.add(titel("Nicht erlaubte Items im Inventar"));
		Map<Item, Integer> v = p == null ? Map.of() : Inventar.verdaechtig(p.getInventory(), c.erlaubteItems);
		if (v.isEmpty()) {
			z.add(new Zeile("✔ Nichts Verdächtiges", null, GRUEN));
		} else {
			// Item-Symbole in einer Reihe, darunter Platz lassen
			int x = x0 + 10;
			for (Map.Entry<Item, Integer> e : v.entrySet()) {
				if (x > x0 + 350) break;
				ItemStack st = new ItemStack(e.getKey(), Math.min(e.getValue(), 99));
				g.item(st, x, y0 + 21);
				g.itemDecorations(font, st, x, y0 + 21, e.getValue() > 99 ? "99+" : null);
				x += 20;
			}
			z.add(new Zeile("", null, 0));
			z.add(new Zeile("", null, 0));
			z.add(new Zeile("", null, 0));
			for (Map.Entry<Item, Integer> e : v.entrySet()) z.add(new Zeile("⚠ " + Inventar.name(e.getKey()), "×" + e.getValue(), ROT));
		}
		z.add(leer());
		z.add(titel("Erlaubt"));
		z.add(new Zeile("Immer: Rüstung, Waffen, Werkzeug, Speere, Essen, Tränke,", null, GRAU));
		z.add(new Zeile("Pfeile, Enderperlen, Wind Charges, Totems, Schild, Elytra", null, GRAU));
		z.add(new Zeile("Zusätzlich (" + c.erlaubteItems.size() + "):", null, WEISS));
		for (String name : SchichtManager.erlaubteNamen().split(", ")) z.add(new Zeile("  • " + name, null, AQUA));
		z.add(leer());
		z.add(new Zeile(SchichtManager.gesperrt() ? "Ändern: Admins in Discord mit /erlauben · /verbieten"
				: "Ändern: /arbeit erlauben hand · /arbeit verbieten hand", null, GRAU));
		return z;
	}

	private List<Zeile> optionenGesperrtTab() {
		List<Zeile> z = new ArrayList<>();
		Einstellungen c = SchichtManager.einstellungen();
		z.add(titel("Optionen: gesperrt (Admins stellen sie in Discord ein)"));
		z.add(new Zeile("Hauptserver", c.hauptServer.isEmpty() ? "–" : c.hauptServer, WEISS));
		z.add(new Zeile(c.proBlock ? "Blocklohn" : "Stundenlohn", SchichtManager.lohnText(), GOLD));
		z.add(new Zeile("AFK nach", c.afkSekunden + " s", WEISS));
		z.add(new Zeile("Pausen-Erinnerung", c.pausenErinnerungMinuten == 0 ? "aus" : c.pausenErinnerungMinuten + " min", WEISS));
		z.add(new Zeile("Block-Bericht", "alle " + c.blockBerichtSekunden + " s", WEISS));
		z.add(new Zeile("Inventar-Bericht", c.inventarBerichtMinuten == 0 ? "nur Start/Stop/Flags" : "alle " + c.inventarBerichtMinuten + " min", WEISS));
		z.add(new Zeile("Teleport-Erkennung", c.teleportBloecke == 0 ? "aus" : "ab " + c.teleportBloecke + " Blöcken", WEISS));
		z.add(new Zeile("Arbeitspunkt", SchichtManager.arbeitspunkt(), WEISS));
		z.add(new Zeile("Erlaubte Items", String.valueOf(c.erlaubteItems.size()), WEISS));
		z.add(leer());
		z.add(new Zeile("Ändern geht nur in Discord mit /einstellungen.", null, GRAU));
		return z;
	}

	private List<Zeile> verlaufTab() {
		List<Zeile> z = new ArrayList<>();
		Statistik st = SchichtManager.statistik();
		z.add(titel("Letzte Schichten"));
		if (st.schichten.isEmpty()) z.add(new Zeile("Noch keine Schicht beendet.", null, GRAU));
		long summe = 0;
		for (Eintrag e : st.schichten) summe += e.nettoMs;
		for (int i = st.schichten.size() - 1; i >= 0 && i >= st.schichten.size() - 12; i--) {
			Eintrag e = st.schichten.get(i);
			String datum = DATUM.format(Instant.ofEpochMilli(e.start).atZone(ZoneId.systemDefault()));
			String rechts = Zeit.dauer(e.nettoMs) + " netto · " + e.bloeckeGesetzt + " Blöcke"
					+ (e.stundenlohn > 0 || e.auszahlung > 0 ? " · " + SchichtManager.geld(e.auszahlung) : "")
					+ (e.abzugStunden > 0 ? " (−" + e.abzugStunden + " h)" : "");
			z.add(new Zeile(datum + " – " + Zeit.uhrzeit(e.ende), rechts, e.abzugStunden > 0 ? ROT : WEISS));
		}
		z.add(leer());
		z.add(new Zeile("Schichten gesamt", String.valueOf(st.schichten.size()), WEISS));
		if (!st.schichten.isEmpty()) z.add(new Zeile("Ø Netto pro Schicht", Zeit.dauer(summe / st.schichten.size()), WEISS));
		z.add(new Zeile("Netto gesamt", Zeit.dauer(summe), GRUEN));
		return z;
	}

	// ------------------------------------------------------------------ Hilfen

	private static Zeile titel(String text) {
		return new Zeile(text, null, GOLD);
	}

	private static Zeile leer() {
		return new Zeile("", null, 0);
	}

	private static String hook(String name, String url) {
		return (Discord.istGueltig(url) ? "§a✔ " : "§c✘ ") + name + "§r";
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
