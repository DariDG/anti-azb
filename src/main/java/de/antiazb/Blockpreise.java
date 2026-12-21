package de.antiazb;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bezahlung pro platziertem Block. Ein Schlüssel ist eine Block-ID ("minecraft:hopper")
 * oder eine Gruppe ("#glass", "#carpets"). Preise sind volle Beträge (500 = 500 pro Block), nicht Millionen.
 */
public final class Blockpreise {
	private static final String GLAS = "#glass", TEPPICH = "#carpets";
	public static final double MAX_PREIS = 1_000_000_000d;

	/** Diese Blöcke stehen immer zur Auswahl. */
	public static final Map<String, String> STANDARD = new LinkedHashMap<>();
	static {
		STANDARD.put("minecraft:hopper", "Hopper");
		STANDARD.put("minecraft:mud", "Mud");
		STANDARD.put("minecraft:sweet_berry_bush", "Sweet Berries");
		STANDARD.put(GLAS, "Glass (alle Farben)");
		STANDARD.put(TEPPICH, "Carpets (alle Farben)");
		STANDARD.put("minecraft:cherry_slab", "Cherry Slabs");
		STANDARD.put("minecraft:oak_slab", "Oak Slabs");
		STANDARD.put("minecraft:obsidian", "Obsidian");
	}

	private Blockpreise() {}

	public static String id(Block b) {
		return String.valueOf(BuiltInRegistries.BLOCK.getKey(b));
	}

	/** Der Schlüssel, nach dem dieser Block bezahlt wird, oder null. Ein eigener Eintrag geht vor der Gruppe. */
	public static String bezahltAls(String id, Map<String, Double> preise) {
		if (preise.getOrDefault(id, 0.0) > 0) return id;
		String gruppe = gruppe(id);
		return gruppe != null && preise.getOrDefault(gruppe, 0.0) > 0 ? gruppe : null;
	}

	static String gruppe(String id) {
		if (id.equals("minecraft:glass") || id.equals("minecraft:tinted_glass") || id.endsWith("_stained_glass")) return GLAS;
		if (id.endsWith("_carpet") && !id.endsWith("moss_carpet")) return TEPPICH;
		return null;
	}

	/** Alle Schlüssel zur Auswahl: erst die Standard-Blöcke, dann die eigenen. */
	public static List<String> alle(Map<String, Double> preise) {
		List<String> l = new ArrayList<>(STANDARD.keySet());
		for (String k : preise.keySet()) if (!STANDARD.containsKey(k)) l.add(k);
		return l;
	}

	public static String name(String schluessel) {
		String n = STANDARD.get(schluessel);
		if (n != null) return n;
		Block b = block(schluessel);
		return b == null ? schluessel : b.getName().getString();
	}

	/** Eingabe eines Admins (Schlüssel, ID oder Name wie "Oak Planks") → Schlüssel, oder null. */
	public static String ausEingabe(String eingabe) {
		String t = eingabe.trim();
		String klein = t.toLowerCase(Locale.ROOT);
		if (STANDARD.containsKey(klein)) return klein;
		switch (klein) {
			case "glass", "glas" -> { return GLAS; }
			case "carpet", "carpets", "teppich", "teppiche" -> { return TEPPICH; }
			default -> { }
		}
		for (Map.Entry<String, String> e : STANDARD.entrySet()) if (e.getValue().equalsIgnoreCase(t)) return e.getKey();
		Block b = block(klein.replace(' ', '_'));
		if (b == null) {
			for (Block x : BuiltInRegistries.BLOCK) {
				if (x.getName().getString().equalsIgnoreCase(t)) {
					b = x;
					break;
				}
			}
		}
		return b == null || b == Blocks.AIR ? null : id(b);
	}

	/** Auch Item-IDs gehen, deren Block anders heißt (sweet_berries → sweet_berry_bush). */
	private static Block block(String id) {
		Identifier key = Identifier.tryParse(id);
		if (key == null) return null;
		Block b = BuiltInRegistries.BLOCK.getOptional(key).orElse(null);
		if (b != null) return b;
		Item i = BuiltInRegistries.ITEM.getOptional(key).orElse(null);
		return i instanceof BlockItem bi ? bi.getBlock() : null;
	}

	/** "500", "1.500", "0,5", "1,5k" oder "2m" → voller Betrag. -1 = ungültig. */
	public static double preis(String text) {
		String t = text.trim().toLowerCase(Locale.ROOT).replace(" ", "").replace("$", "");
		double faktor = 1;
		if (t.endsWith("mio")) {
			t = t.substring(0, t.length() - 3);
			faktor = 1_000_000;
		} else if (t.endsWith("m")) {
			t = t.substring(0, t.length() - 1);
			faktor = 1_000_000;
		} else if (t.endsWith("k")) {
			t = t.substring(0, t.length() - 1);
			faktor = 1_000;
		}
		if (t.matches("\\d{1,3}(\\.\\d{3})+(,\\d+)?")) t = t.replace(".", "");
		t = t.replace(',', '.');
		if (!t.matches("\\d+(\\.\\d+)?")) return -1;
		double v = Math.round(Double.parseDouble(t) * faktor * 100) / 100.0;
		return v <= MAX_PREIS ? v : -1;
	}

	/** 1500 → "1.500", 0.5 → "0,5". */
	public static String text(double betrag) {
		String s = String.format(Locale.GERMANY, "%,.2f", betrag);
		return s.replaceAll("0+$", "").replaceAll(",$", "");
	}
}
