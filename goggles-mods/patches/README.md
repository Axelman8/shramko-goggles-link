# Android Eyepiece-ontvanger: experimentele bronpatch

`android_lan_heartbeat.patch` past de Eyepiece-ontvanger uit de vastgepinde
natartos-bron (`f51ba1de3c288e4bd931928750f281b464577c9e`) aan. Nadat een client
een videoframe heeft gestuurd, maakt elk geldig `EP_PING`-bericht het bestand
`/data/local/tmp/natartos_watchdog.phone` aan. De bestaande Goggles-watchdog
leest dit bestand **nog niet**. De patch is daarom alleen gebouwd en niet op
de Goggles geïnstalleerd.

De originele ontvanger is opnieuw uit dezelfde bron gebouwd en had exact de
SHA-256 van `goggles-mods/dist/eyepiece_bridge`. De gepatchte ontvanger
compileert met Android NDK r26d. Een proef zonder pc vereist daarnaast een
beveiligde watchdog voor telefoonhartslagen en een veilige manier om de
ontvanger buiten de tijdelijke USB-service te starten. Na een herstart is
servicemodus opnieuw nodig. Een microSD-kaart met deze bestanden start de
ontvanger niet vanzelf.
