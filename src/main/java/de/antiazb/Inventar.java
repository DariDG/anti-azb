package de.antiazb;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Entscheidet, welche Items normal sind, und fasst das Inventar zusammen. */
public final class Inventar {
	/** Items, die immer erlaubt sind (zusätzlich zu Rüstung, Waffen, Werkzeug und Essen). */
	private static final Set<String> STANDARD = Set.of(
			"minecraft:ender_pearl", "minecraft:wind_charge", "minecraft:bow", "minecraft:crossbow",
			"minecraft:trident", "minecraft:mace", "minecraft:shield", "minecraft:arrow",
			"minecraft:spectral_arrow", "minecraft:tipped_arrow", "minecraft:firework_rocket",
			"minecraft:totem_of_undying", "minecraft:flint_and_steel", "minecraft:shears",
			"minecraft:fishing_rod", "minecraft:bucket", "minecraft:water_bucket", "minecraft:elytra");
	private static final String[] WAFFEN_ENDUNGEN = {"_sword", "_axe", "_pickaxe", "_shovel", "_hoe", "_spear"};

	private Inventar() {}

	public static String id(Item item) {
		return String.valueOf(BuiltInRegistries.ITEM.getKey(item));
	}

	/** Item zu einer ID wie "minecraft:diamond", oder null. */
	public static Item itemAusId(String id) {
		Identifier key = Identifier.tryParse(id);
		return key == null ? null : BuiltInRegistries.ITEM.getOptional(key).orElse(null);
	}

	public static String name(Item item) {
		return new ItemStack(item).getHoverName().getString();
	}

	/** Rüstung, Waffen, Werkzeug, Essen, Perlen, Wind Charges usw. */
	public static boolean istStandard(ItemStack stack) {
		String id = id(stack.getItem());
		if (STANDARD.contains(id)) return true;
		for (String e : WAFFEN_ENDUNGEN) if (id.endsWith(e)) return true;
		return stack.has(DataComponents.EQUIPPABLE) || stack.has(DataComponents.FOOD)
				|| stack.has(DataComponents.CONSUMABLE) || stack.has(DataComponents.TOOL)
				|| stack.has(DataComponents.WEAPON) || stack.has(DataComponents.PIERCING_WEAPON)
				|| stack.has(DataComponents.KINETIC_WEAPON);
	}

	public static boolean istErlaubt(ItemStack stack, Collection<String> erlaubt) {
		return istStandard(stack) || erlaubt.contains(id(stack.getItem()));
	}

	/** Anzahl je Item für alles, was NICHT erlaubt ist. */
	public static Map<Item, Integer> verdaechtig(Inventory inv, Collection<String> erlaubt) {
		Map<Item, Integer> m = new LinkedHashMap<>();
		for (int i = 0; i < inv.getContainerSize(); i++) {
			ItemStack st = inv.getItem(i);
			if (st.isEmpty() || istErlaubt(st, erlaubt)) continue;
			m.merge(st.getItem(), st.getCount(), Integer::sum);
		}
		return m;
	}

	/** Eine Zeile pro Item-Art, verdächtige mit 🚩 zuerst. Höchstens ~3800 Zeichen. */
	public static String liste(Inventory inv, Collection<String> erlaubt) {
		Map<Item, Integer> anzahl = new LinkedHashMap<>();
		Map<Item, Boolean> ok = new LinkedHashMap<>();
		for (int i = 0; i < inv.getContainerSize(); i++) {
			ItemStack st = inv.getItem(i);
			if (st.isEmpty()) continue;
			anzahl.merge(st.getItem(), st.getCount(), Integer::sum);
			ok.merge(st.getItem(), istErlaubt(st, erlaubt), Boolean::logicalAnd);
		}
		if (anzahl.isEmpty()) return "Inventar ist leer.";
		List<Map.Entry<Item, Integer>> e = new ArrayList<>(anzahl.entrySet());
		e.sort((a, b) -> {
			boolean va = !ok.get(a.getKey()), vb = !ok.get(b.getKey());
			if (va != vb) return va ? -1 : 1;
			return Integer.compare(b.getValue(), a.getValue());
		});
		StringBuilder sb = new StringBuilder();
		for (Map.Entry<Item, Integer> x : e) {
			String zeile = (ok.get(x.getKey()) ? "• " : "🚩 **") + name(x.getKey()) + (ok.get(x.getKey()) ? "" : "**")
					+ " ×" + x.getValue() + "\n";
			if (sb.length() + zeile.length() > 3800) {
				sb.append("…");
				break;
			}
			sb.append(zeile);
		}
		return sb.toString();
	}
}
