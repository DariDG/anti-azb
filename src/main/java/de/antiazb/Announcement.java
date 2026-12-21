package de.antiazb;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/** Text eines Admins, groß und fett mitten auf dem Bildschirm. Die Schrift ist so groß, wie der Text es zulässt. */
public final class Announcement {
	static final int MAX_ZEICHEN = 200;
	private static final long DAUER_MS = 12_000, AUSBLENDEN_MS = 1_000;
	private static final int ZEILE = 10;
	private static final float GROESSTE_SCHRIFT = 6;

	private static Component text;
	private static long bis, zuletzt;

	private Announcement() {}

	static void zeigen(LocalPlayer p, String inhalt) {
		text = Component.literal(inhalt).withStyle(ChatFormatting.BOLD);
		zuletzt = System.currentTimeMillis();
		bis = zuletzt + DAUER_MS;
		p.playSound(SoundEvents.PLAYER_LEVELUP, 1, 0.8f);
	}

	static void zeichnen(Plattform.Zeichner z, int breite, int hoehe) {
		if (text == null) return;
		long jetzt = System.currentTimeMillis();
		if (Plattform.bildschirmOffen()) bis += jetzt - zuletzt; // hinter Kiste oder Menü schlecht zu sehen: Zeit anhalten
		zuletzt = jetzt;
		long rest = bis - jetzt;
		if (rest <= 0) {
			text = null;
			return;
		}
		Font f = Minecraft.getInstance().font;
		float faktor = faktor(f, text, breite, hoehe);
		List<FormattedCharSequence> zeilen = f.split(text, (int) (breite * 0.9f / faktor));

		int deckkraft = (int) (255 * Math.min(1, rest / (double) AUSBLENDEN_MS));
		if (deckkraft < 8) return; // fast durchsichtigen Text zeichnet Minecraft sonst voll
		int textHoehe = Math.round(zeilen.size() * ZEILE * faktor);
		int oben = (hoehe - textHoehe) / 2 - hoehe / 12;
		z.fill(0, oben - 24, breite, oben + textHoehe + 8, (deckkraft * 3 / 4) << 24);
		z.fill(0, oben - 24, breite, oben - 22, deckkraft << 24 | 0xFF3030);
		z.fill(0, oben + textHoehe + 6, breite, oben + textHoehe + 8, deckkraft << 24 | 0xFF3030);
		z.centeredText(f, "§lANNOUNCEMENT", breite / 2, oben - 15, deckkraft << 24 | 0xFFAA00);
		z.vergroessern(breite / 2f, oben, faktor);
		for (int i = 0; i < zeilen.size(); i++) {
			z.zeile(f, zeilen.get(i), -f.width(zeilen.get(i)) / 2, i * ZEILE, deckkraft << 24 | 0xFF5555);
		}
		z.zurueck();
	}

	/** Größte Schrift, bei der der Text höchstens die halbe Höhe braucht und kein Wort zerteilt wird. */
	static float faktor(Font f, Component text, int breite, int hoehe) {
		int laengstesWort = 0;
		for (String wort : text.getString().split("\\s+")) {
			laengstesWort = Math.max(laengstesWort, f.width(Component.literal(wort).withStyle(ChatFormatting.BOLD)));
		}
		for (float s = GROESSTE_SCHRIFT; s > 1; s -= 0.5f) {
			int platz = (int) (breite * 0.9f / s);
			if (laengstesWort <= platz && f.split(text, platz).size() * ZEILE * s <= hoehe * 0.5f) return s;
		}
		return 1;
	}
}
