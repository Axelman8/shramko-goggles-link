# Eyepiece via USB op de Goggles 3

Dit ontwikkelpakket voegt **Meer → Eyepiece via USB** toe aan een actieve natartos-sessie. Met die menuoptie start de bril de videodecoder en de USB-verbinding met de Fold. Daarna kies je **Start Eyepiece via USB (proef)** in APK 0.6 of nieuwer op de Fold en bevestig je Androids schermdeling. Met **Terug** eindigt de sessie. De ontvanger stopt ook als de USB-verbinding wegvalt.

## Voorwaarden voor de hardwareproef

- De Goggles 3 draaien al natartos met de menu- en overlaymod.
- Dit pakket is bedoeld voor die ontwikkelomgeving. Plaats de pakketmappen via het bestaande modbeheer in `/vendor/natartos`. Schakel `mod_eyepiece_usb_menu.so` in. Als er nog geen `apps/eyepiece-usb/phone-serial` in het pakket zit, sla je daarin het USB-serienummer van de bedoelde Fold op als één regel.
- Open de menuoptie en verbind de ontgrendelde Fold binnen 30 seconden. De hostbridge selecteert alleen het ingestelde serienummer en verwacht een Fold die zich in normale USB-modus meldt. Als de ingebouwde DJI USB-afhandeling eerder een accessoireverbinding opent, eindigt deze proef zonder die verbinding over te nemen.
- De proef gebruikt alleen de lokale ontvangerpoort 42421. De ontvanger van deze versie weigert het scherm over te nemen als een andere Eyepiece-ontvanger al actief is. De sessielog staat op `/data/local/tmp/eyepiece-usb-session.log`.

Dit pakket start vanuit een bestaande natartos-sessie. De standaard DJI-firmware start het pakket niet vanuit microSD. Na het uitzetten is een nieuwe natartos-sessie nodig. De menuoptie en het gebruik van de USB-poort moeten nog op echte Goggles worden getest.

De broncode staat in de [Android-proefbranch](https://github.com/Axelman8/shramko-goggles-link/tree/android-prototype). De ontvanger komt uit natartos op commit `f51ba1de3c288e4bd931928750f281b464577c9e` met de sessievergrendeling uit `goggles-mods/patches/android_usb_session_lock.patch`.
