package de.antiazb;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Liest und schreibt die JSON-Dateien in config/antiazb/. */
public final class Speicher {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path ORDNER = FabricLoader.getInstance().getConfigDir().resolve("antiazb");

	private Speicher() {}

	public static Path datei(String name) {
		return ORDNER.resolve(name);
	}

	public static <T> T laden(String name, Class<T> typ, T standard) {
		Path p = datei(name);
		if (!Files.exists(p)) return standard;
		try {
			T wert = GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), typ);
			return wert != null ? wert : standard;
		} catch (Exception e) {
			AntiAzbMod.LOG.error("Konnte {} nicht lesen", p, e);
			return standard;
		}
	}

	public static void speichern(String name, Object wert) {
		try {
			Files.createDirectories(ORDNER);
			Path ziel = datei(name);
			Path tmp = ziel.resolveSibling(name + ".tmp");
			Files.writeString(tmp, GSON.toJson(wert), StandardCharsets.UTF_8);
			Files.move(tmp, ziel, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			AntiAzbMod.LOG.error("Konnte {} nicht speichern", name, e);
		}
	}

	public static void loeschen(String name) {
		try {
			Files.deleteIfExists(datei(name));
		} catch (IOException e) {
			AntiAzbMod.LOG.error("Konnte {} nicht löschen", name, e);
		}
	}
}
