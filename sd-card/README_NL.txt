Goggles 3 Eyepiece - SD-voorbereidingspakket
===========================================

Dit pakket bewaart de geteste Android-APK en de uit broncode gebouwde
Goggles-ontvanger op een microSD-kaart. Het is geen firmware-update en het
start niet automatisch wanneer je de kaart in de Goggles 3 steekt.
Op de geteste Goggles 3 is de kaart als exFAT met `noexec` aangekoppeld;
programma's kunnen dus niet direct vanaf de kaart worden uitgevoerd.

Wat nu werkt:
- De Fold stuurt via wifi Eyepiece-video naar een al gestarte ontvanger.
- Beeld op de Goggles 3 is live bevestigd met de pc via USB als tijdelijke
  starter en veiligheidsbewaking.

Wat nog ontbreekt voor gebruik zonder pc:
- Een veilige start van de ontvanger na het aanzetten van de Goggles.
- Een Goggles-watchdog die de telefoonverbinding bewaakt en de normale
  DJI-weergave herstelt als die verbinding wegvalt.
- Een gecontroleerde proef waarbij de pc-kabel los is.

De map Goggles bevat de huidige, werkende ontvangerbestanden. De patch in
Bron is alleen broncode voor een volgende proef; de aangepaste ontvanger is
niet in dit pakket opgenomen. Kopieer deze bestanden niet handmatig naar
/system of andere systeempartities. Plaatsing op microSD alleen verandert
niets aan de firmware van de Goggles.

Android/Goggles-WiFi-proef.apk is voor de Fold (Android 16+), niet voor
installatie op de Goggles. De Android-app vraagt toestemming voor schermdeling.

Broncode en licenties:
https://github.com/Axelman8/shramko-goggles-link/tree/android-prototype
De Goggles-ontvanger is gebaseerd op natartos PR #5, vastgepind op
f51ba1de3c288e4bd931928750f281b464577c9e.
