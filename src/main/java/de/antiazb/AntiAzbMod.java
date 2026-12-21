package de.antiazb;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.antiazb.Daten.Hook;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.client.player.ClientPlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static de.antiazb.Plattform.argument;
import static de.antiazb.Plattform.literal;

public class AntiAzbMod implements ClientModInitializer {
	public static final Logger LOG = LoggerFactory.getLogger("antiazb");

	@Override
	public void onInitializeClient() {
		Updater.pruefenImHintergrund();
		ClientLifecycleEvents.CLIENT_STARTED.register(client -> SchichtManager.laden());
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> SchichtManager.spielBeendet());
		ClientTickEvents.END_CLIENT_TICK.register(SchichtManager::tick);

		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(SchichtManager::weltBetreten));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(SchichtManager::weltVerlassen));

		ClientPlayerBlockBreakEvents.AFTER.register((level, player, pos, state) -> SchichtManager.blockAbgebaut(level, pos));
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			if (level.isClientSide()) {
				ItemStack stack = player.getItemInHand(hand);
				if (stack.getItem() instanceof BlockItem bi) {
					SchichtManager.blockSetzenVersucht(level, hit.getBlockPos(), hit.getBlockPos().relative(hit.getDirection()), bi.getBlock());
				}
			}
			return InteractionResult.PASS;
		});

		ClientCommandRegistrationCallback.EVENT.register(AntiAzbMod::befehle);
		Plattform.hudAnmelden("announcement", Announcement::zeichnen);
		LOG.info("Anti AZB geladen");
	}

	private static void befehle(CommandDispatcher<FabricClientCommandSource> d, CommandBuildContext ctx) {
		d.register(literal("arbeit")
				.executes(c -> hilfe())
				.then(literal("start").executes(c -> ok(SchichtManager::start)))
				.then(literal("stop").executes(c -> ok(SchichtManager::stop)))
				.then(literal("pause").executes(c -> ok(() -> SchichtManager.pause(null, false))))
				.then(literal("weiter").executes(c -> ok(SchichtManager::weiter)))
				.then(literal("status").executes(c -> ok(SchichtManager::status)))
				.then(literal("menu").executes(c -> ok(SchichtManager::menuOeffnen)))
				.then(literal("hilfe").executes(c -> hilfe()))
				.then(webhook("webhook", Hook.HAUPT))
				.then(webhook("blockwebhook", Hook.BLOCK))
				.then(webhook("invwebhook", Hook.INVENTAR))
				.then(literal("lohn").then(argument("mio", StringArgumentType.greedyString()).executes(c -> {
					double mio = SchichtManager.parseMio(StringArgumentType.getString(c, "mio"));
					if (mio < 0 || mio > 100_000) SchichtManager.chat("Ungültiger Betrag. Beispiel: /arbeit lohn 1,5  (= 1,5 Mio pro Stunde)", ChatFormatting.RED);
					else SchichtManager.lohnSetzen(mio);
					return 1;
				})))
				.then(literal("hauptserver").then(argument("adresse", StringArgumentType.greedyString())
						.executes(c -> ok(() -> SchichtManager.hauptServerSetzen(StringArgumentType.getString(c, "adresse"))))))
				.then(literal("erlauben")
						.then(literal("hand").executes(c -> ok(() -> SchichtManager.handErlauben(true))))
						.then(argument("item", ItemArgument.item(ctx))
								.executes(c -> ok(() -> SchichtManager.itemErlauben(Plattform.item(ItemArgument.getItem(c, "item")), true)))))
				.then(literal("verbieten")
						.then(literal("hand").executes(c -> ok(() -> SchichtManager.handErlauben(false))))
						.then(argument("item", ItemArgument.item(ctx))
								.executes(c -> ok(() -> SchichtManager.itemErlauben(Plattform.item(ItemArgument.getItem(c, "item")), false)))))
				.then(literal("erlaubt").executes(c -> ok(SchichtManager::erlaubteZeigen)))
				.then(literal("ziel")
						.then(literal("aus").executes(c -> ok(() -> SchichtManager.ziel(0))))
						.then(argument("dauer", StringArgumentType.greedyString()).executes(c -> {
							long ms = Zeit.parseDauer(StringArgumentType.getString(c, "dauer"));
							if (ms < 0) SchichtManager.chat("Ungültige Dauer. Beispiele: 2h, 90m, 1h30m", ChatFormatting.RED);
							else SchichtManager.ziel(ms);
							return 1;
						})))
				.then(literal("afk").then(argument("sekunden", IntegerArgumentType.integer(10, 3600))
						.executes(c -> ok(() -> SchichtManager.afkGrenze(IntegerArgumentType.getInteger(c, "sekunden"))))))
				.then(literal("erinnerung").then(argument("minuten", IntegerArgumentType.integer(0, 1440))
						.executes(c -> ok(() -> SchichtManager.erinnerung(IntegerArgumentType.getInteger(c, "minuten"))))))
				.then(literal("blockintervall").then(argument("sekunden", IntegerArgumentType.integer(30, 3600))
						.executes(c -> ok(() -> SchichtManager.blockIntervall(IntegerArgumentType.getInteger(c, "sekunden"))))))
				.then(literal("invintervall").then(argument("minuten", IntegerArgumentType.integer(0, 1440))
						.executes(c -> ok(() -> SchichtManager.inventarIntervall(IntegerArgumentType.getInteger(c, "minuten"))))))
		);

		d.register(literal("antiazb").executes(c -> ok(SchichtManager::menuOeffnen)));
		d.register(literal("pause").executes(c -> ok(() -> SchichtManager.pause(null, false))));
		d.register(literal("weiter").executes(c -> ok(SchichtManager::weiter)));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> webhook(String name, Hook h) {
		return literal(name)
				.then(literal("test").executes(c -> ok(() -> SchichtManager.webhookTesten(h))))
				.then(literal("entfernen").executes(c -> ok(() -> SchichtManager.webhookEntfernen(h))))
				.then(argument("url", StringArgumentType.greedyString())
						.executes(c -> ok(() -> SchichtManager.webhookSetzen(h, StringArgumentType.getString(c, "url")))));
	}

	private static int ok(Runnable r) {
		r.run();
		return 1;
	}

	private static int hilfe() {
		ChatFormatting w = ChatFormatting.WHITE;
		SchichtManager.chat("Befehle (Menü: /antiazb):", ChatFormatting.GOLD);
		SchichtManager.chat("/arbeit start · stop · status · /pause · /weiter", w);
		SchichtManager.chat("/arbeit webhook | blockwebhook | invwebhook <url|test|entfernen>", w);
		SchichtManager.chat("/arbeit lohn <Mio, z. B. 1,5> · hauptserver <adresse|hier>", w);
		SchichtManager.chat("/arbeit erlauben <item|hand> · verbieten <item|hand> · erlaubt", w);
		SchichtManager.chat("/arbeit ziel <2h|90m|aus> · afk <sek> · erinnerung <min>", w);
		SchichtManager.chat("/arbeit blockintervall <sek> · invintervall <min>", w);
		return 1;
	}
}
