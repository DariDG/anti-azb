package de.antiazb;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

/** Alles, was sich zwischen den Minecraft-Versionen unterscheidet (diese Datei: 1.21.11). */
public final class Plattform {
	private Plattform() {}

	public static LiteralArgumentBuilder<FabricClientCommandSource> literal(String name) {
		return ClientCommandManager.literal(name);
	}

	public static <T> RequiredArgumentBuilder<FabricClientCommandSource, T> argument(String name, ArgumentType<T> typ) {
		return ClientCommandManager.argument(name, typ);
	}

	public static net.minecraft.world.item.Item item(net.minecraft.commands.arguments.item.ItemInput in) {
		return in.getItem();
	}

	public static void bildschirm(Screen s) {
		Minecraft.getInstance().setScreen(s);
	}

	/** Ist gerade ein Inventar, eine Kiste, der Chat oder ein Menü offen? */
	public static boolean bildschirmOffen() {
		return Minecraft.getInstance().screen != null;
	}

	public static void chat(LocalPlayer p, Component text) {
		p.displayClientMessage(text, false);
	}

	/** Zeichnet etwas über das Spielbild, solange man in einer Welt ist. */
	public interface Hud {
		void zeichnen(Zeichner z, int breite, int hoehe);
	}

	public static void hudAnmelden(String name, Hud hud) {
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("antiazb", name), (g, zeit) -> hud.zeichnen(new Zeichner(g), g.guiWidth(), g.guiHeight()));
	}

	/** Zeichnen im Menü und über dem Spielbild. */
	public static final class Zeichner {
		private final GuiGraphics g;

		Zeichner(GuiGraphics g) {
			this.g = g;
		}

		public void text(Font f, String s, int x, int y, int farbe) { g.drawString(f, s, x, y, farbe); }
		public void centeredText(Font f, String s, int x, int y, int farbe) { g.drawCenteredString(f, s, x, y, farbe); }
		public void textWithWordWrap(Font f, FormattedText t, int x, int y, int breite, int farbe) { g.drawWordWrap(f, t, x, y, breite, farbe); }
		public void fill(int x0, int y0, int x1, int y1, int farbe) { g.fill(x0, y0, x1, y1, farbe); }
		public void outline(int x, int y, int b, int h, int farbe) { g.renderOutline(x, y, b, h, farbe); }
		public void item(ItemStack st, int x, int y) { g.renderItem(st, x, y); }
		public void itemDecorations(Font f, ItemStack st, int x, int y, String text) { g.renderItemDecorations(f, st, x, y, text); }
		public void enableScissor(int x0, int y0, int x1, int y1) { g.enableScissor(x0, y0, x1, y1); }
		public void disableScissor() { g.disableScissor(); }
		public void zeile(Font f, FormattedCharSequence s, int x, int y, int farbe) { g.drawString(f, s, x, y, farbe); }

		/** Alles bis {@link #zurueck()} wird um den Faktor vergrößert, mit 0/0 an der Stelle x/y. */
		public void vergroessern(float x, float y, float faktor) {
			g.pose().pushMatrix();
			g.pose().translate(x, y);
			g.pose().scale(faktor, faktor);
		}

		public void zurueck() { g.pose().popMatrix(); }
	}

	/** Bildschirm, der versionsunabhängig zeichnet. */
	public abstract static class BasisScreen extends Screen {
		protected BasisScreen(Component titel) {
			super(titel);
		}

		protected abstract void hintergrund(Zeichner z, int mx, int my, float delta);

		protected abstract void zeichnen(Zeichner z, int mx, int my, float delta);

		@Override
		public void renderBackground(GuiGraphics g, int mx, int my, float delta) {
			super.renderBackground(g, mx, my, delta);
			hintergrund(new Zeichner(g), mx, my, delta);
		}

		@Override
		public void render(GuiGraphics g, int mx, int my, float delta) {
			super.render(g, mx, my, delta);
			zeichnen(new Zeichner(g), mx, my, delta);
		}
	}
}
