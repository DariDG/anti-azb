# Anti AZB

Fabric-Mod für Minecraft 26.2, nur auf dem Client. Sie erfasst Arbeitszeit, Pausen, AFK, Server-Wechsel, Lohn, gesetzte Blöcke und das Inventar und dokumentiert alles in Discord.

## Installation
1. Die neueste `anti-azb-*.jar` unter [Releases](../../releases) herunterladen.
2. Zusammen mit der **Fabric API** für 26.2 in den `mods`-Ordner legen.
3. Danach aktualisiert sich die Mod selbst: Beim Spielstart lädt sie ein neueres Release herunter, ab dem nächsten Start läuft die neue Version.

## Discord-Bot einrichten (jeder Spieler hat einen eigenen Bot)
1. Im [Discord Developer Portal](https://discord.com/developers/applications) auf **New Application** klicken, dann unter **Bot** den Token kopieren.
2. Im Spiel `/antiazb` öffnen, zum Tab **Discord** gehen, den Token eintragen und **Speichern & verbinden** drücken. Die Server-ID ist schon voreingestellt.
3. **Einladungslink kopieren** drücken, den Link im Browser öffnen und den Bot auf den Discord-Server einladen. Er braucht Admin-Rechte.
4. Noch einmal **Speichern & verbinden** drücken. Der Bot legt die Kategorie `📋 <Spieler>` mit diesen Kanälen an:
   - `#arbeitszeit`: Start, Pause, AFK, Server-Wechsel, Verwarnungen, Lohn
   - `#bloecke`: Block-Bericht jede Minute
   - `#inventar`: Inventar-Berichte und verdächtige Items
   - `#admin-panel`: Live-Übersicht mit dem offenen Lohn und Buttons (Ausgezahlt/Reset, Verwarnungen zurücksetzen, Pause, Stop …)

Die Kategorie sehen nur Admins. Die Slash-Befehle (`/status`, `/auszahlen`, `/lohn`, `/verwarnen`, `/erlauben` …) können nur Admins benutzen.
Der Bot läuft nur, solange das Spiel des Spielers offen ist.

### Nach dem Koppeln
Sobald sich der Bot einmal erfolgreich verbunden hat, ist er **gekoppelt**:
- Im Spiel lassen sich Bot-Token, Server, Webhooks und alle Optionen nicht mehr ändern. Das Menü zeigt sie nur noch an.
- Admins stellen alles in Discord ein:
  - `/einstellungen` ohne Optionen zeigt den aktuellen Stand.
  - Mit Optionen wird geändert, z. B. `/einstellungen lohn:1,5 afk:120 hauptserver:hugosmp.net`.
  - Dazu kommen `/lohn`, `/erlauben`, `/verbieten`, `/erlaubt` und `/hauptserver`.
- `/trennen` hebt die Kopplung auf. Danach geht der Bot offline, und der Spieler kann wieder alles selbst einstellen.
- Ist der Token ungültig (z. B. im Developer Portal zurückgesetzt), darf der Spieler einen neuen eintragen. Das wird in Discord geflaggt.

### Stundenlohn
Der Lohn wird in **Millionen** angegeben: `1,5` = 1,5 Mio pro Stunde. Diese Schreibweisen gehen auch: `1,5 Mio`, `1,5m`, `250k` oder der volle Betrag wie `1.500.000`.

## Neue Version veröffentlichen
```
git tag v1.2.0
git push origin v1.2.0
```
GitHub Actions baut daraus die Jar und legt das Release an.
