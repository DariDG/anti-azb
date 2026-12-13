# Anti AZB

Fabric-Mod für Minecraft 26.2, nur auf dem Client. Sie erfasst Arbeitszeit, Pausen, AFK, Server-Wechsel, Lohn, gesetzte Blöcke und das Inventar und dokumentiert alles in Discord.

## Installation
1. Die neueste `anti-azb-*.jar` unter [Releases](../../releases) herunterladen.
2. Zusammen mit der **Fabric API** für 26.2 in den `mods`-Ordner legen.
3. Danach aktualisiert sich die Mod selbst: Beim Spielstart lädt sie ein neueres Release herunter, ab dem nächsten Start läuft die neue Version.

## Discord-Bot einrichten (jeder Spieler hat einen eigenen Bot)
1. Im [Discord Developer Portal](https://discord.com/developers/applications) auf **New Application** klicken, dann unter **Bot** den Token kopieren.
2. Im Spiel `/antiazb` öffnen, zum Tab **Discord** gehen, den Token eintragen und **Speichern & verbinden** drücken.
3. **Einladungslink kopieren** drücken, den Link im Browser öffnen und den Bot auf den Discord-Server einladen. Er braucht Admin-Rechte.
4. Noch einmal **Speichern & verbinden** drücken. Der Bot legt die Kategorie `📋 <Spieler>` mit diesen Kanälen an:
   - `#arbeitszeit`: Start, Pause, AFK, Server-Wechsel, Verwarnungen, Lohn
   - `#bloecke`: Block-Bericht jede Minute
   - `#inventar`: Inventar-Berichte und verdächtige Items
   - `#admin-panel`: Live-Übersicht mit dem offenen Lohn und Buttons (Ausgezahlt/Reset, Verwarnungen zurücksetzen, Pause, Stop …)

Die Kategorie sehen nur Admins. Die Slash-Befehle (`/status`, `/auszahlen`, `/lohn`, `/verwarnen`, `/erlauben` …) können nur Admins benutzen.
Der Bot läuft nur, solange das Spiel des Spielers offen ist.

## Neue Version veröffentlichen
```
git tag v1.2.0
git push origin v1.2.0
```
GitHub Actions baut daraus die Jar und legt das Release an.
