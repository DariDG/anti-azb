package de.antiazb;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.world.item.ItemStack;

/**
 * Alles, was sich zwischen den Minecraft-Versionen unterscheidet (diese Datei: 26.2).
 * Die Variante für 1.21.11 liegt in mod-1.21.11/src/main/java/de/antiazb/Plattform.java.
 */
public final class Plattform {
	private Plattform() {}

	public static LiteralArgumentBuilder<FabricClientCommandSource> literal(String name) {
		return ClientCommands.literal(name);
	}

	public static <T> RequiredArgumentBuilder<FabricClientCommandSource, T> argument(String name, ArgumentType<T> typ) {
		return ClientCommands.argument(name, typ);
	}

	public static net.minecraft.world.item.Item item(net.minecraft.commands.arguments.item.ItemInput in) {
		return in.item().value();
	}

	public static void bildschirm(Screen s) {
		Minecraft.getInstance().gui.setScreen(s);
	}

	public static void chat(LocalPlayer p, Component text) {
		p.sendSystemMessage(text);
	}

	/** Zeichnen im Menü. */
	public static final class Zeichner {
		private final GuiGraphicsExtractor g;

		Zeichner(GuiGraphicsExtractor g) {
			this.g = g;
		}

		public void text(Font f, String s, int x, int y, int farbe) { g.text(f, s, x, y, farbe); }
		public void centeredText(Font f, String s, int x, int y, int farbe) { g.centeredText(f, s, x, y, farbe); }
		public void textWithWordWrap(Font f, FormattedText t, int x, int y, int breite, int farbe) { g.textWithWordWrap(f, t, x, y, breite, farbe); }
		public void fill(int x0, int y0, int x1, int y1, int farbe) { g.fill(x0, y0, x1, y1, farbe); }
		public void outline(int x, int y, int b, int h, int farbe) { g.outline(x, y, b, h, farbe); }
		public void item(ItemStack st, int x, int y) { g.item(st, x, y); }
		public void itemDecorations(Font f, ItemStack st, int x, int y, String text) { g.itemDecorations(f, st, x, y, text); }
		public void enableScissor(int x0, int y0, int x1, int y1) { g.enableScissor(x0, y0, x1, y1); }
		public void disableScissor() { g.disableScissor(); }
	}

	/** Bildschirm, der versionsunabhängig zeichnet. */
	public abstract static class BasisScreen extends Screen {
		protected BasisScreen(Component titel) {
			super(titel);
		}

		protected abstract void hintergrund(Zeichner z, int mx, int my, float delta);

		protected abstract void zeichnen(Zeichner z, int mx, int my, float delta);

		@Override
		public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float delta) {
			super.extractBackground(g, mx, my, delta);
			hintergrund(new Zeichner(g), mx, my, delta);
		}

		@Override
		public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float delta) {
			super.extractRenderState(g, mx, my, delta);
			zeichnen(new Zeichner(g), mx, my, delta);
		}
	}
}
