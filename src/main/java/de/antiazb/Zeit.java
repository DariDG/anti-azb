package de.antiazb;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Hilfsfunktionen für Uhrzeiten und Dauern. */
public final class Zeit {
	private static final DateTimeFormatter UHRZEIT = DateTimeFormatter.ofPattern("HH:mm");
	private static final Pattern DAUER = Pattern.compile("^(?:(\\d+)h)?\\s*(?:(\\d+)m(?:in)?)?$");

	private Zeit() {}

	public static String uhrzeit(long epochMs) {
		return UHRZEIT.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()));
	}

	/** z. B. "2 h 05 min" oder "7 min 30 s". */
	public static String dauer(long ms) {
		if (ms < 0) ms = 0;
		long sek = ms / 1000;
		long h = sek / 3600;
		long m = (sek % 3600) / 60;
		long s = sek % 60;
		if (h > 0) return String.format("%d h %02d min", h, m);
		if (m > 0) return String.format("%d min %02d s", m, s);
		return s + " s";
	}

	/** Liest "2h", "90m", "1h30m" ein. Gibt -1 zurück, wenn ungültig. */
	public static long parseDauer(String text) {
		Matcher m = DAUER.matcher(text.trim().toLowerCase());
		if (!m.matches() || (m.group(1) == null && m.group(2) == null)) return -1;
		long h = m.group(1) == null ? 0 : Long.parseLong(m.group(1));
		long min = m.group(2) == null ? 0 : Long.parseLong(m.group(2));
		long ms = (h * 60 + min) * 60_000L;
		return ms > 0 ? ms : -1;
	}
}
