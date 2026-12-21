package de.antiazb;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Fasst das Inventar zusammen. */
public final class Inventar {
	private Inventar() {}

	public static String name(Item item) {
		return new ItemStack(item).getHoverName().getString();
	}

	/** Anzahl je Item, das häufigste zuerst. */
	public static List<Map.Entry<Item, Integer>> zaehlen(Inventory inv) {
		Map<Item, Integer> anzahl = new LinkedHashMap<>();
		for (int i = 0; i < inv.getContainerSize(); i++) {
			ItemStack st = inv.getItem(i);
			if (!st.isEmpty()) anzahl.merge(st.getItem(), st.getCount(), Integer::sum);
		}
		List<Map.Entry<Item, Integer>> e = new ArrayList<>(anzahl.entrySet());
		e.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
		return e;
	}

	/** Eine Zeile pro Item-Art. Höchstens ~3800 Zeichen. */
	public static String liste(Inventory inv) {
		StringBuilder sb = new StringBuilder();
		for (Map.Entry<Item, Integer> x : zaehlen(inv)) {
			String zeile = "• " + name(x.getKey()) + " ×" + x.getValue() + "\n";
			if (sb.length() + zeile.length() > 3800) {
				sb.append("…");
				break;
			}
			sb.append(zeile);
		}
		return sb.isEmpty() ? "Inventar ist leer." : sb.toString();
	}
}
