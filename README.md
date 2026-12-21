# Anti AZB

Fabric-Mod für Minecraft **26.2** und **1.21.11**, nur auf dem Client. Sie erfasst Arbeitszeit, Pausen, AFK, Wegteleportieren, Server-Wechsel, Lohn, gesetzte Blöcke und das Inventar und dokumentiert alles in Discord.

Der Server dieses Projekts läuft unter `https://azb.62-83-129-11.sslip.io`, diese Adresse ist in der Mod voreingestellt.

Ein zentraler **Anti-AZB-Server** läuft beim Admin, z. B. auf einem VPS. Er besteht aus einem einzigen Discord-Bot und einer kleinen API. Die Mods der Spieler schicken ihre Daten an diese API. Den Bot-Token kennt nur der Server. Spieler tragen nur die Server-Adresse und ihren persönlichen Schlüssel ein.

## Für Spieler
1. Unter [Releases](../../releases) die passende Jar herunterladen, **nicht** die `anti-azb-server-…jar`:
   - Minecraft 26.2: `anti-azb-X.jar`
   - Minecraft 1.21.11: `anti-azb-mc1.21.11-X.jar`
2. Zusammen mit der **Fabric API** für dieselbe Minecraft-Version in den `mods`-Ordner legen. Danach aktualisiert sich die Mod selbst und bleibt bei ihrer Minecraft-Version.
3. Vom Admin die **Server-Adresse** und den **Schlüssel** holen.
4. Im Spiel `/antiazb` → Tab **Discord** öffnen, beides eintragen und **Speichern & verbinden** drücken.

Ohne Schlüssel lässt sich keine Schicht starten. Jeder Schlüssel gehört genau einem Minecraft-Namen.

## Für Admins: Server auf einem VPS einrichten

### 1. Discord-Bot erstellen (einmal)
1. Im [Discord Developer Portal](https://discord.com/developers/applications) auf **New Application** klicken, dann unter **Bot** auf **Reset Token** und den Token kopieren.
2. In Discord die **Server-ID** kopieren: Einstellungen → Erweitert → Entwicklermodus an, dann Rechtsklick auf den Server → **Server-ID kopieren**.

### 2. Java 25 auf dem VPS installieren (Ubuntu/Debian)
```
sudo apt install -y wget gpg
wget -qO - https://packages.adoptium.net/artifactory/api/gpg/key/public | gpg --dearmor | sudo tee /etc/apt/trusted.gpg.d/adoptium.gpg > /dev/null
echo "deb https://packages.adoptium.net/artifactory/deb $(awk -F= '/^VERSION_CODENAME/{print$2}' /etc/os-release) main" | sudo tee /etc/apt/sources.list.d/adoptium.list
sudo apt update && sudo apt install -y temurin-25-jdk
```

### 3. Server starten
```
sudo mkdir -p /opt/anti-azb && cd /opt/anti-azb
sudo wget -O anti-azb-server.jar https://github.com/DariDG/anti-azb/releases/latest/download/anti-azb-server-X.jar
sudo java -jar anti-azb-server.jar
```
Statt `X` die aktuelle Versionsnummer aus den Releases einsetzen.

Beim ersten Start entsteht `config.json`. Darin eintragen:

| Feld | Inhalt |
| --- | --- |
| `botToken` | Token aus Schritt 1 |
| `serverId` | Discord-Server-ID |
| `port` | Port der API, Standard `8080` |
| `oeffentlicheAdresse` | z. B. `http://123.45.67.89:8080`, das sehen Admins bei `/schluessel` |

Dann den Port freigeben (`sudo ufw allow 8080/tcp`) und erneut `sudo java -jar anti-azb-server.jar` starten. Solange der Bot noch nicht auf dem Discord-Server ist, gibt der Server einen **Einladungslink** aus. Diesen öffnen und den Bot mit **Administrator** einladen.

### 4. Dauerhaft laufen lassen (systemd)
```
sudo tee /etc/systemd/system/anti-azb.service > /dev/null <<'EOF'
[Unit]
Description=Anti AZB Server
After=network-online.target

[Service]
WorkingDirectory=/opt/anti-azb
ExecStart=/usr/bin/java -jar /opt/anti-azb/anti-azb-server.jar
Restart=always

[Install]
WantedBy=multi-user.target
EOF
sudo systemctl enable --now anti-azb
```
Logs ansehen: `journalctl -u anti-azb -f`

### 5. Spieler anlegen
In Discord `/schluessel spieler:<Minecraft-Name>` eingeben. Der Server legt die Kategorie `📋 <Name>` an mit `#arbeitszeit`, `#bloecke`, `#inventar` und `#admin-panel`. Du bekommst den Schlüssel und die Adresse, nur für dich sichtbar. Beides gibst du dem Spieler. Ein neuer `/schluessel` für denselben Namen macht den alten ungültig.

## Discord-Befehle (nur Admins)
| Befehl | Wirkung |
| --- | --- |
| `/schluessel spieler:Name` | Spieler anlegen bzw. neuen Schlüssel erzeugen |
| `/spieler` | alle Spieler mit Online-Status |
| `/status`, `/auszahlen`, `/inventar` | Stand, Lohn auszahlen, Inventar senden |
| `/einstellungen lohn:1,5 afk:120 hauptserver:server.net` | Einstellungen ändern (ohne Optionen: anzeigen) |
| `/lohn`, `/erlauben`, `/verbieten`, `/erlaubt`, `/hauptserver` | einzelne Einstellungen |
| `/verwarnen`, `/verwarnungen-reset`, `/pause`, `/weiter`, `/stop`, `/nachricht` | Spieler steuern |
| `/einstellungen teleport:2000 rueckkehr:100` | Teleport-Erkennung einstellen (0 = aus) |
| `/lohnart`, `/blockpreis`, `/blockpreise` | Stundenlohn oder Blocklohn, Preis pro platziertem Block (geht auch im Admin-Panel) |
| `/announce text:…` | Text groß auf dem Bildschirm des Spielers anzeigen (geht auch im Admin-Panel) |
| `/arbeitspunkt` | Arbeitspunkt auf die aktuelle Position des Spielers setzen |
| `/trennen` | Schlüssel ungültig machen; der Spieler kann wieder alles selbst einstellen |

Alle Befehle außer `/schluessel` und `/spieler` benutzt man in einem Kanal des Spielers. Sie wirken nur, solange sein Spiel läuft.

Sobald ein Spieler verbunden ist, sind seine Optionen im Spiel **gesperrt** und werden nur noch in Discord eingestellt.

### Blocklohn
Im `#admin-panel` jedes Spielers lässt sich mit einem Knopf zwischen **Stundenlohn** und **Blocklohn** umschalten. Bisher Verdientes bleibt dabei erhalten. Beim Blocklohn gibt es Geld pro platziertem Block:
- **Preis einstellen:** im Auswahlmenü einen Block wählen und den Preis eingeben. Zur Auswahl stehen immer Hopper, Mud, Sweet Berries, Glass, Carpets, Cherry Slabs, Oak Slabs und Obsidian. Glass und Carpets gelten für alle Farben, Glasscheiben gehören nicht dazu.
- **Eigene Blöcke:** mit „➕ Eigener Block“ per ID oder Name hinzufügen. Der Preis `0` entfernt sie wieder.
- **Beträge** sind hier volle Beträge, nicht Millionen: `500`, `0,5`, `1.500` oder `1,5k`. Ein neuer Preis gilt ab dem nächsten Block, nicht rückwirkend.
- **Was zählt:** Ein Block zählt, wenn er nach 1,5 Sekunden noch steht. Baut der Spieler ihn selbst wieder ab, wird das Geld abgezogen (nach einem Neustart des Spiels nicht mehr für die Blöcke davor). Auf anderen Servern oder weggeteleportiert gibt es kein Geld.
- **Lohnabzug** (1 Stunde bei 3 Verwarnungen) ist beim Blocklohn der Durchschnittsverdienst pro Stunde in dieser Schicht.

Wie viele Blöcke pro Stunde gesetzt werden, steht bei beiden Lohnarten im Admin-Panel, im Block-Bericht und in `#uebersicht`.

### Announcement
Mit „📢 Announcement“ im Admin-Panel schreibt ein Admin dem Spieler einen Text, der 12 Sekunden lang groß auf dessen Bildschirm steht. Er steht zusätzlich im Chat.

### Wegteleportieren
Springt ein Spieler während der Schicht auf einmal mehr als **2000 Blöcke** weit, etwa mit `/home`, `/spawn` oder `/tpa`, gilt das als Arbeitszeitbetrug: Er bekommt eine Verwarnung, und die Zeit bleibt stehen. Sie läuft erst weiter, wenn er wieder im Umkreis von **100 Blöcken** um den Arbeitspunkt ist, also die Stelle vor dem Teleport. Laufen und Fliegen verschieben den Arbeitspunkt mit. Nether-Portale zählen nicht, weil Nether-Koordinaten mal 8 gerechnet werden. Wer stirbt und am Spawnpunkt wieder auftaucht, bekommt keine Verwarnung; das wird nur gemeldet. Nach einer normalen Pause gilt die neue Position als Arbeitspunkt. Schickt ein Admin einen Spieler woanders hin, setzt er mit `/arbeitspunkt` den Arbeitspunkt neu.

### Stundenlohn
Der Lohn wird in **Millionen** angegeben: `1,5` = 1,5 Mio pro Stunde. Diese Schreibweisen gehen auch: `1,5 Mio`, `1,5m`, `250k` oder `1.500.000`.

### HTTPS (empfohlen)
Ohne Proxy läuft die API über einfaches HTTP an einer IP-Adresse. Die Schlüssel sind dann nicht verschlüsselt, und manche Router sperren reine IP-Adressen ganz, z. B. die FRITZ!Box mit Kinderschutz. Besser ist eine Domain mit [Caddy](https://caddyserver.com) davor. Ohne eigene Domain geht das kostenlos über sslip.io:
```
azb.1-2-3-4.sslip.io {
	reverse_proxy 127.0.0.1:8080
}
```
Danach Port 8080 in der Firewall wieder schließen und `oeffentlicheAdresse` auf `https://azb.1-2-3-4.sslip.io` setzen.

## Neue Version veröffentlichen
```
git tag v1.3.0
git push origin v1.3.0
```
GitHub Actions baut Mod und Server und legt das Release an.
