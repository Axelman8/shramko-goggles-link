# Draadloos beeld meten met APK 0.10

Deze testversie werkt aan de bestaande Wireless Streaming-route van de Goggles 3. Hij voegt metingen, een meetbeeld en herstel van een achterlopende videowachtrij toe. De wijzigingen zijn nog niet op echte Goggles getest. Er is geen gemeten verbetering van de totale beeldvertraging vastgesteld.

## Installeren en vergelijken

De debug-APK heet op de telefoon **Goggles WiFi meting** en gebruikt een apart app-ID met `.wifitest`. Daardoor kan hij naast de bestaande proef-app worden geïnstalleerd. Android 16 of hoger is vereist. Deze debugversie is voor handmatige tests; hij is niet met een bestaande releasesleutel ondertekend.

1. Stop de schermdeling in de oude app voordat je de nieuwe testversie opent.
2. Verbind de telefoon en de Goggles met hetzelfde lokale wifi-netwerk of met de hotspot die je eerder gebruikte.
3. Open in de Goggles **Meer → Wireless Streaming**.
4. Open in **Goggles WiFi meting** de tegel **Draadloos scherm**. Zoek de Goggles en start schermdeling.
5. Geef zelf toestemming in Android. Kies deze app of het hele scherm als je het ingebouwde meetbeeld wilt tonen.
6. Tik op **Toon meetbeeld**. Controleer of dezelfde lopende teller in de Goggles verschijnt.

De ingebouwde draadloze route heeft geen USB-kabel nodig. Open alleen deze route voor de vergelijking.

## Wat de cijfers betekenen

- **Encoder-fps:** hoeveel videobeelden Android daadwerkelijk afgeeft. Dit kan bij een stilstaand scherm lager zijn dan de ingestelde beeldsnelheid.
- **Mbit/s:** de gemeten gecodeerde videodatasnelheid. Meer data betekent niet automatisch een kortere vertraging.
- **Wachtrij en ouderdom:** video die in deze app nog wacht om te worden verzonden. Een lege wachtrij bewijst niet dat de speler in de Goggles geen video buffert.
- **Verzonden fps:** hoeveel videoblokken de server naar de socket heeft geschreven. Dit is geen bevestiging dat die beelden al op de displays staan.
- **Overgeslagen en herstelpogingen:** verwijderde blokken en momenten waarop de app opnieuw een sleutelbeeld nodig heeft. Een herstelpoging bewijst niet dat het beeld in de Goggles al terug is.
- **Schrijfblokkades:** een verbinding die te lang geen voortgang maakte en daarom is afgesloten. De ontvanger moet daarna opnieuw verbinden; zo nodig stop en start je schermdeling opnieuw.

De tijdsgrens voor wachtende video is 150 ms. De app controleert die leeftijd wanneer hij blokken toevoegt en uit de wachtrij haalt. Dit is geen harde grens voor de totale vertraging: onder meer encoding, socketbuffers, wifi, de speler in de Goggles en het scherm zelf tellen ook mee.

## Totale beeldvertraging schatten

Film met een tweede camera de teller op de telefoon en de teller door een lens van de Goggles tegelijk. Vergelijk beide tijden in hetzelfde videoframe. Trek de tijd in de Goggles af van de telefoontijd. Bijvoorbeeld: `12.450 − 11.930 = 0.520 seconde`.

Herhaal dat op meerdere momenten met een bewegend beeld. Schermverversing, rolling shutter en de camerabeeldsnelheid begrenzen de nauwkeurigheid; milliseconden op de teller maken dit geen laboratoriummeting.

Vergelijk de oude en nieuwe app met hetzelfde netwerk, dezelfde telefoonstand en dezelfde instellingen. Noteer per proef: zichtbare vertraging, encoder-fps, wachtrijouderdom, verwijderde blokken en eventuele vastlopers. Als de wachtrij laag blijft maar het beeld seconden achterloopt, is dat een aanwijzing om buffering verderop te onderzoeken. Het bewijst nog niet welk onderdeel de oorzaak is.

Controleer ook eenmaal stoppen en opnieuw starten, en het opnieuw openen van Wireless Streaming op de Goggles. Meld apart of de verbinding herstelt en of het eerste beeld weer actueel is.

## Grenzen van deze wijziging

De app meet geen automatische end-to-end-latency en biedt geen garantie dat Wireless Streaming geschikt wordt voor een vliegsimulator. De telefoon bepaalt de toestemming voor schermdeling. De bestaande Eyepiece- en USB-routes zijn geen onderdeel van deze draadloze verbeteringen.

Bronnen: [DJI-handleiding, Wireless Streaming](https://dl.djicdn.com/downloads/DJI_Goggles_3/20240528/DJI_Goggles_3_User_Manual_EN.pdf#page=32) en de [eerder vastgelegde proeven](README.md).
